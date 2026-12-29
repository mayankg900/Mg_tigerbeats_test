package com.example.queue

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/**
 * Repository abstracting Room persistence for MP3/MP4 download queue jobs.
 */
class DownloadQueueRepository(private val dao: DownloadQueueDao) {

    val allJobs: Flow<List<DownloadQueueEntity>> = dao.observeAll()

    suspend fun getAll(): List<DownloadQueueEntity> = withContext(Dispatchers.IO) {
        dao.getAll()
    }

    suspend fun getById(id: String): DownloadQueueEntity? = withContext(Dispatchers.IO) {
        dao.getById(id)
    }

    suspend fun getByWorkRequestId(workRequestId: String): DownloadQueueEntity? = withContext(Dispatchers.IO) {
        dao.getByWorkRequestId(workRequestId)
    }

    suspend fun getNextQueued(): DownloadQueueEntity? = withContext(Dispatchers.IO) {
        dao.getNextQueued()
    }

    suspend fun upsert(job: DownloadQueueEntity) = withContext(Dispatchers.IO) {
        dao.upsert(job)
    }

    suspend fun updateState(
        id: String,
        status: String,
        progress: Int,
        message: String,
        savedUri: String = "",
        lastError: String = "",
        isBotCheckError: Boolean = false
    ) = withContext(Dispatchers.IO) {
        dao.updateProgressState(
            id = id,
            status = status,
            progress = progress.coerceIn(0, 100),
            message = message,
            savedUri = savedUri,
            lastError = lastError,
            isBotCheckError = isBotCheckError
        )
    }

    suspend fun updateWorkAssignment(
        id: String,
        status: String,
        workRequestId: String,
        message: String
    ) = withContext(Dispatchers.IO) {
        dao.updateWorkAssignment(
            id = id,
            status = status,
            workRequestId = workRequestId,
            message = message
        )
    }

    suspend fun markOrphanedRunningAsPaused(): Int = withContext(Dispatchers.IO) {
        dao.markOrphanedRunningAsPaused()
    }

    suspend fun deleteById(id: String) = withContext(Dispatchers.IO) {
        dao.deleteById(id)
    }

    suspend fun clearCompleted() = withContext(Dispatchers.IO) {
        dao.deleteByStatus(PersistentJobStatus.COMPLETED)
    }
}
