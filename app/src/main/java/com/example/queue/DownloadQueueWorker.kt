package com.example.queue

import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.ConversionService

/**
 * WorkManager worker that dispatches persisted Room download jobs into [ConversionService]
 * so queued MP3/MP4 jobs survive process death and system restarts.
 */
class DownloadQueueWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val jobId = inputData.getString(KEY_JOB_ID)?.trim().orEmpty()
        if (jobId.isEmpty()) return Result.failure()

        val repo = DownloadQueueRepository(DownloadQueueDatabase.getInstance(applicationContext).downloadQueueDao())
        val job = repo.getById(jobId) ?: return Result.success()

        // Respect user-initiated pause, cancel, or already completed states.
        if (job.status == PersistentJobStatus.PAUSED ||
            job.status == PersistentJobStatus.CANCELLED ||
            job.status == PersistentJobStatus.COMPLETED
        ) {
            return Result.success()
        }

        // If another conversion is currently active, retry with exponential backoff; if still busy
        // at the retry cap, reset back to QUEUED so PersistentDownloadQueue dispatches it automatically
        // once ConversionService finishes instead of silently dropping the job.
        if (ConversionService.isConversionRunning()) {
            if (runAttemptCount < MAX_BUSY_RETRIES) {
                val msg = "Waiting for active conversion to finish…"
                setProgress(workDataOf(KEY_JOB_ID to job.id, KEY_PROGRESS to job.progress, KEY_MESSAGE to msg))
                return Result.retry()
            }
            val queuedMsg = "Queued — waiting for current download"
            repo.updateState(
                id = job.id,
                status = PersistentJobStatus.QUEUED,
                progress = job.progress,
                message = queuedMsg,
                savedUri = job.savedUri,
                lastError = ""
            )
            setProgress(workDataOf(KEY_JOB_ID to job.id, KEY_PROGRESS to job.progress, KEY_MESSAGE to queuedMsg))
            return Result.success()
        }

        val intent = Intent(applicationContext, ConversionService::class.java).apply {
            action = ConversionService.ACTION_START
            putExtra(ConversionService.EXTRA_QUEUE_JOB_ID, job.id)
            putExtra(ConversionService.EXTRA_WORK_REQUEST_ID, id.toString())
            putExtra("input", job.url)
            putExtra("mode", job.mode)
            putExtra("quality", job.quality)
            putExtra("bitrate", job.quality)
            putExtra("outName", job.title.take(80))
        }

        return try {
            val dispatchProgress = job.progress.coerceAtLeast(2)
            val dispatchMsg = "Dispatching queued download…"
            repo.updateState(
                id = job.id,
                status = PersistentJobStatus.RUNNING,
                progress = dispatchProgress,
                message = dispatchMsg
            )
            setProgress(
                workDataOf(
                    KEY_JOB_ID to job.id,
                    KEY_PROGRESS to dispatchProgress,
                    KEY_MESSAGE to dispatchMsg
                )
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                applicationContext.startForegroundService(intent)
            } else {
                applicationContext.startService(intent)
            }
            Result.success()
        } catch (e: Exception) {
            val err = e.message ?: e.javaClass.simpleName
            Log.w(TAG, "Failed to dispatch queued job ${job.id}: $err")
            if (runAttemptCount < MAX_START_RETRIES) {
                val retryMsg = "Waiting to retry ($err)…"
                repo.updateState(
                    id = job.id,
                    status = PersistentJobStatus.QUEUED,
                    progress = 0,
                    message = retryMsg,
                    lastError = err
                )
                setProgress(workDataOf(KEY_JOB_ID to job.id, KEY_PROGRESS to 0, KEY_MESSAGE to retryMsg))
                Result.retry()
            } else {
                val failMsg = "Failed to start queued job: $err"
                repo.updateState(
                    id = job.id,
                    status = PersistentJobStatus.FAILED,
                    progress = 0,
                    message = failMsg,
                    lastError = err
                )
                Result.failure(workDataOf(KEY_JOB_ID to job.id, KEY_MESSAGE to failMsg))
            }
        }
    }

    companion object {
        const val KEY_JOB_ID = "queue_job_id"
        const val KEY_PROGRESS = "queue_progress"
        const val KEY_MESSAGE = "queue_message"
        private const val TAG = "DownloadQueueWorker"
        private const val MAX_BUSY_RETRIES = 24
        private const val MAX_START_RETRIES = 3
    }
}
