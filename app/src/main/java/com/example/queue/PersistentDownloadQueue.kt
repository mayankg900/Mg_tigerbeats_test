package com.example.queue

import android.content.Context
import android.content.Intent
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.example.ConversionService
import com.example.MediaLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Room + WorkManager-backed persistent download queue supporting pause, resume, retry, and cancel
 * so queued MP3/MP4 conversion jobs survive process death.
 */
object PersistentDownloadQueue {

    private const val UNIQUE_WORK_PREFIX = "tb_dl_job_"
    private const val DEFAULT_MAX_RETRY_BACKOFF_SECONDS = 15L
    internal const val MAX_AUTO_NETWORK_RETRIES = 3
    private val queueScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var activeJobId: String? = null

    fun observeJobs(context: Context): Flow<List<DownloadQueueEntity>> =
        repository(context).allJobs

    fun repository(context: Context): DownloadQueueRepository =
        DownloadQueueRepository(DownloadQueueDatabase.getInstance(context).downloadQueueDao())

    internal fun uniqueWorkName(jobId: String): String = "$UNIQUE_WORK_PREFIX$jobId"

    suspend fun enqueue(
        context: Context,
        rawUrl: String,
        mode: String = "yt-mp3",
        quality: Int = 320,
        customTitle: String? = null,
        existingId: String = UUID.randomUUID().toString(),
        scheduleImmediately: Boolean = true
    ): DownloadQueueEntity? {
        val cleanUrl = MediaLink.canonicalOrDirectMedia(rawUrl) ?: return null
        val title = customTitle?.trim()?.takeIf { it.isNotEmpty() }
            ?: MediaLink.extractVideoId(cleanUrl)?.let { "YouTube · $it" }
            ?: cleanUrl.removePrefix("https://").removePrefix("http://").take(42)

        val entity = DownloadQueueEntity(
            id = existingId,
            url = cleanUrl,
            title = title,
            mode = mode,
            quality = quality,
            status = PersistentJobStatus.QUEUED,
            progress = 0,
            message = "Queued"
        )
        repository(context).upsert(entity)
        if (scheduleImmediately) {
            scheduleWork(context, entity.id)
        }
        return entity
    }

    suspend fun pause(context: Context, jobId: String): Boolean {
        val repo = repository(context)
        val existing = repo.getById(jobId) ?: return false
        cancelWork(context, jobId)
        stopServiceIfActive(context, jobId)
        repo.updateState(
            id = jobId,
            status = PersistentJobStatus.PAUSED,
            progress = existing.progress,
            message = "Paused by user",
            lastError = existing.lastError
        )
        return true
    }

    suspend fun resume(context: Context, jobId: String): Boolean {
        val repo = repository(context)
        val existing = repo.getById(jobId) ?: return false
        if (existing.status == PersistentJobStatus.COMPLETED) return false
        repo.updateState(
            id = jobId,
            status = PersistentJobStatus.QUEUED,
            progress = existing.progress,
            message = "Resuming download…"
        )
        scheduleWork(context, jobId)
        return true
    }

    suspend fun retry(context: Context, jobId: String): Boolean {
        val repo = repository(context)
        val existing = repo.getById(jobId) ?: return false
        val updated = existing.copy(
            status = PersistentJobStatus.QUEUED,
            progress = 0,
            message = "Queued for retry…",
            lastError = "",
            isBotCheckError = false,
            retryCount = existing.retryCount + 1,
            updatedAtMs = System.currentTimeMillis()
        )
        repo.upsert(updated)
        scheduleWork(context, jobId)
        return true
    }

    suspend fun cancel(context: Context, jobId: String): Boolean {
        val repo = repository(context)
        val existing = repo.getById(jobId) ?: return false
        cancelWork(context, jobId)
        stopServiceIfActive(context, jobId)
        repo.updateState(
            id = jobId,
            status = PersistentJobStatus.CANCELLED,
            progress = 0,
            message = "Cancelled by user",
            lastError = existing.lastError
        )
        return true
    }

    suspend fun pauseByWorkId(context: Context, workRequestId: String): Boolean {
        val cleanWorkId = workRequestId.trim()
        if (cleanWorkId.isEmpty()) return false
        cancelWorkByUuid(context, cleanWorkId)
        val job = repository(context).getByWorkRequestId(cleanWorkId) ?: return false
        return pause(context, job.id)
    }

    suspend fun cancelByWorkId(context: Context, workRequestId: String): Boolean {
        val cleanWorkId = workRequestId.trim()
        if (cleanWorkId.isEmpty()) return false
        cancelWorkByUuid(context, cleanWorkId)
        val job = repository(context).getByWorkRequestId(cleanWorkId) ?: return false
        return cancel(context, job.id)
    }

    /**
     * Classifies transient network errors eligible for WorkManager exponential-backoff retry.
     * Never matches FFmpeg transcode exit errors, bot checks, invalid URLs, or user cancellations.
     */
    internal fun isTransientNetworkError(message: String?): Boolean {
        val msg = message?.lowercase().orEmpty()
        if (msg.isBlank()) return false
        if (msg.contains("ffmpeg") || msg.contains("exit=") || msg.contains("invalid url") || msg.contains("cancelled")) {
            return false
        }
        return msg.contains("timeout") ||
            msg.contains("timed out") ||
            msg.contains("sockettimeout") ||
            msg.contains("unknownhost") ||
            msg.contains("unable to resolve host") ||
            msg.contains("connection reset") ||
            msg.contains("connection aborted") ||
            msg.contains("connection refused") ||
            msg.contains("network is unreachable") ||
            msg.contains("broken pipe") ||
            msg.contains("eofexception") ||
            msg.contains("http 429") ||
            msg.contains("http 502") ||
            msg.contains("http 503") ||
            msg.contains("http 504") ||
            msg.contains("temporary failure")
    }

    internal fun shouldAutoRetry(
        existing: DownloadQueueEntity,
        errorMessage: String?,
        isBotCheckError: Boolean
    ): Boolean {
        if (isBotCheckError) return false
        if (existing.status == PersistentJobStatus.PAUSED || existing.status == PersistentJobStatus.CANCELLED) {
            return false
        }
        if (existing.retryCount >= MAX_AUTO_NETWORK_RETRIES) return false
        return isTransientNetworkError(errorMessage)
    }

    suspend fun remove(context: Context, jobId: String) {
        cancel(context, jobId)
        repository(context).deleteById(jobId)
    }

    suspend fun clearCompleted(context: Context) {
        repository(context).clearCompleted()
    }

    /**
     * Marks any orphaned RUNNING rows left behind after process death as PAUSED,
     * and re-enqueues QUEUED jobs with WorkManager.
     */
    suspend fun recoverAfterProcessDeath(context: Context) {
        if (ConversionService.isConversionRunning()) return
        val repo = repository(context)
        repo.markOrphanedRunningAsPaused()
        val queued = repo.getAll().filter { it.status == PersistentJobStatus.QUEUED }
        for (job in queued) {
            scheduleWork(context, job.id)
        }
    }

    fun recordServiceStateAsync(
        context: Context,
        jobId: String?,
        state: String,
        message: String,
        progress: Int,
        savedUri: String = "",
        isBotCheckError: Boolean = false
    ) {
        if (jobId.isNullOrBlank()) return
        val appCtx = context.applicationContext
        val mappedStatus = when (state) {
            "running" -> PersistentJobStatus.RUNNING
            "complete" -> PersistentJobStatus.COMPLETED
            "cancelled" -> PersistentJobStatus.CANCELLED
            "paused" -> PersistentJobStatus.PAUSED
            "error" -> PersistentJobStatus.FAILED
            else -> return
        }
        if (mappedStatus == PersistentJobStatus.RUNNING) {
            activeJobId = jobId
        } else if (activeJobId == jobId) {
            activeJobId = null
        }
        queueScope.launch {
            val repo = repository(appCtx)
            val existing = repo.getById(jobId) ?: return@launch
            // Auto-retry transient network errors with WorkManager exponential backoff up to retry cap.
            if (mappedStatus == PersistentJobStatus.FAILED &&
                shouldAutoRetry(existing, message, isBotCheckError)
            ) {
                val nextAttempt = existing.retryCount + 1
                val retryMsg = "Network error — auto-retry $nextAttempt/$MAX_AUTO_NETWORK_RETRIES scheduled"
                repo.upsert(
                    existing.copy(
                        status = PersistentJobStatus.QUEUED,
                        progress = existing.progress,
                        message = retryMsg,
                        lastError = message,
                        isBotCheckError = false,
                        retryCount = nextAttempt,
                        updatedAtMs = System.currentTimeMillis()
                    )
                )
                scheduleWork(appCtx, jobId)
                return@launch
            }
            // Never overwrite an explicit PAUSED/CANCELLED state with a late cancellation callback.
            val finalStatus = if (mappedStatus == PersistentJobStatus.CANCELLED &&
                existing.status == PersistentJobStatus.PAUSED
            ) {
                PersistentJobStatus.PAUSED
            } else {
                mappedStatus
            }
            repo.updateState(
                id = jobId,
                status = finalStatus,
                progress = if (finalStatus == PersistentJobStatus.COMPLETED) 100 else progress.coerceIn(0, 100),
                message = message.ifBlank { finalStatus.lowercase() },
                savedUri = if (finalStatus == PersistentJobStatus.COMPLETED) savedUri else existing.savedUri,
                lastError = if (finalStatus == PersistentJobStatus.FAILED) message else "",
                isBotCheckError = finalStatus == PersistentJobStatus.FAILED && isBotCheckError
            )
            if (finalStatus == PersistentJobStatus.COMPLETED ||
                finalStatus == PersistentJobStatus.FAILED ||
                finalStatus == PersistentJobStatus.CANCELLED
            ) {
                val next = repo.getNextQueued()
                if (next != null) {
                    scheduleWork(appCtx, next.id)
                }
            }
        }
    }

    fun mirrorAsync(block: suspend () -> Unit) {
        queueScope.launch {
            runCatching { block() }
        }
    }

    private fun scheduleWork(context: Context, jobId: String) {
        val appCtx = context.applicationContext
        val request = OneTimeWorkRequestBuilder<DownloadQueueWorker>()
            .setInputData(Data.Builder().putString(DownloadQueueWorker.KEY_JOB_ID, jobId).build())
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, DEFAULT_MAX_RETRY_BACKOFF_SECONDS, TimeUnit.SECONDS)
            .addTag(uniqueWorkName(jobId))
            .build()

        runCatching {
            WorkManager.getInstance(appCtx).enqueueUniqueWork(
                uniqueWorkName(jobId),
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
        queueScope.launch {
            runCatching {
                repository(appCtx).updateWorkAssignment(
                    id = jobId,
                    status = PersistentJobStatus.QUEUED,
                    workRequestId = request.id.toString(),
                    message = "Scheduled"
                )
            }
        }
    }

    private fun cancelWork(context: Context, jobId: String) {
        runCatching {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(uniqueWorkName(jobId))
        }
    }

    private fun cancelWorkByUuid(context: Context, workRequestId: String) {
        runCatching {
            val uuid = UUID.fromString(workRequestId)
            WorkManager.getInstance(context.applicationContext).cancelWorkById(uuid)
        }
    }

    private fun stopServiceIfActive(context: Context, jobId: String) {
        if (activeJobId == jobId) {
            activeJobId = null
            runCatching {
                context.applicationContext.startService(
                    Intent(context.applicationContext, ConversionService::class.java)
                        .setAction(ConversionService.ACTION_CANCEL)
                )
            }
        }
    }
}
