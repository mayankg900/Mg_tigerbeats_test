package com.example.queue

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

object PersistentJobStatus {
    const val QUEUED = "QUEUED"
    const val RUNNING = "RUNNING"
    const val PAUSED = "PAUSED"
    const val COMPLETED = "COMPLETED"
    const val FAILED = "FAILED"
    const val CANCELLED = "CANCELLED"
}

@Entity(tableName = "download_queue_jobs")
data class DownloadQueueEntity(
    @PrimaryKey val id: String,
    val url: String,
    val title: String,
    val mode: String = "yt-mp3",
    val quality: Int = 320,
    val status: String = PersistentJobStatus.QUEUED,
    val progress: Int = 0,
    val message: String = "Queued",
    val savedUri: String = "",
    val lastError: String = "",
    val retryCount: Int = 0,
    val workRequestId: String = "",
    val isBotCheckError: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Dao
interface DownloadQueueDao {
    @Query("SELECT * FROM download_queue_jobs ORDER BY createdAtMs DESC")
    fun observeAll(): Flow<List<DownloadQueueEntity>>

    @Query("SELECT * FROM download_queue_jobs ORDER BY createdAtMs DESC")
    suspend fun getAll(): List<DownloadQueueEntity>

    @Query("SELECT * FROM download_queue_jobs WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): DownloadQueueEntity?

    @Query("SELECT * FROM download_queue_jobs WHERE workRequestId = :workRequestId LIMIT 1")
    suspend fun getByWorkRequestId(workRequestId: String): DownloadQueueEntity?

    @Query(
        "SELECT * FROM download_queue_jobs " +
            "WHERE status = :queuedStatus " +
            "ORDER BY createdAtMs ASC LIMIT 1"
    )
    suspend fun getNextQueued(queuedStatus: String = PersistentJobStatus.QUEUED): DownloadQueueEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: DownloadQueueEntity)

    @Query(
        "UPDATE download_queue_jobs " +
            "SET status = :status, progress = :progress, message = :message, " +
            "savedUri = :savedUri, lastError = :lastError, isBotCheckError = :isBotCheckError, " +
            "updatedAtMs = :updatedAtMs " +
            "WHERE id = :id"
    )
    suspend fun updateProgressState(
        id: String,
        status: String,
        progress: Int,
        message: String,
        savedUri: String,
        lastError: String,
        isBotCheckError: Boolean,
        updatedAtMs: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE download_queue_jobs " +
            "SET status = :status, workRequestId = :workRequestId, message = :message, " +
            "updatedAtMs = :updatedAtMs " +
            "WHERE id = :id"
    )
    suspend fun updateWorkAssignment(
        id: String,
        status: String,
        workRequestId: String,
        message: String,
        updatedAtMs: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE download_queue_jobs " +
            "SET status = :pausedStatus, message = :message, updatedAtMs = :updatedAtMs " +
            "WHERE status = :runningStatus"
    )
    suspend fun markOrphanedRunningAsPaused(
        runningStatus: String = PersistentJobStatus.RUNNING,
        pausedStatus: String = PersistentJobStatus.PAUSED,
        message: String = "Paused (process restarted)",
        updatedAtMs: Long = System.currentTimeMillis()
    ): Int

    @Query("DELETE FROM download_queue_jobs WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM download_queue_jobs WHERE status = :completedStatus")
    suspend fun deleteByStatus(completedStatus: String = PersistentJobStatus.COMPLETED)
}

@Database(entities = [DownloadQueueEntity::class], version = 1, exportSchema = false)
abstract class DownloadQueueDatabase : RoomDatabase() {
    abstract fun downloadQueueDao(): DownloadQueueDao

    companion object {
        private const val DB_NAME = "tigerbeats_download_queue.db"

        @Volatile
        private var instance: DownloadQueueDatabase? = null

        fun getInstance(context: Context): DownloadQueueDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    DownloadQueueDatabase::class.java,
                    DB_NAME
                ).build().also { instance = it }
            }
        }
    }
}
