package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.queue.DownloadQueueDatabase
import com.example.queue.DownloadQueueEntity
import com.example.queue.DownloadQueueRepository
import com.example.queue.PersistentDownloadQueue
import com.example.queue.PersistentJobStatus
import kotlinx.coroutines.test.runTest
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PipelineHardeningQueueTest {

    private lateinit var db: DownloadQueueDatabase
    private lateinit var repo: DownloadQueueRepository

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, DownloadQueueDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = DownloadQueueRepository(db.downloadQueueDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `deduplicateJsRuntimeOptions emits js-runtimes at most once`() {
        val input = listOf(
            "--no-playlist" to null,
            "--js-runtimes" to "quickjs:/lib/libqjs.so",
            "--js-runtimes" to "deno:/lib/libdeno.so",
            "--js-runtimes=node:/lib/libnode.so" to null,
            "-o" to "/tmp/out.%(ext)s"
        )
        val out = SealYtDlpEngine.deduplicateJsRuntimeOptions(input)
        val jsFlags = out.filter { it.first == "--js-runtimes" || it.first.startsWith("--js-runtimes=") }
        assertEquals(1, jsFlags.size)
        assertEquals("quickjs:/lib/libqjs.so", jsFlags.first().second)

        val specNoRuntime = SealYtDlpEngine.buildCommandSpec(
            url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            wantVideo = false,
            quality = 320,
            outputTemplate = "/tmp/tb.%(ext)s",
            tokenBundle = null,
            enableRemoteEjs = true,
            jsRuntimeArg = null
        )
        assertEquals(0, specNoRuntime.options.count { it.first == "--js-runtimes" || it.first.startsWith("--js-runtimes=") })

        val specWithRuntime = SealYtDlpEngine.buildCommandSpec(
            url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            wantVideo = false,
            quality = 320,
            outputTemplate = "/tmp/tb.%(ext)s",
            tokenBundle = null,
            enableRemoteEjs = true,
            jsRuntimeArg = "quickjs:/lib/libqjs.so"
        )
        assertEquals(0, specWithRuntime.options.count { it.first == "--js-runtimes" || it.first.startsWith("--js-runtimes=") })
    }

    @Test
    fun `ffmpeg non-zero exit detection and verbatim stderr tail formatting`() {
        val stderrTail = "exit=1\n[mp3 @ 0x7f12] Invalid data found when processing input\nError initializing output stream 0:0"
        assertTrue(ConversionService.hasFfmpegNonZeroExit(stderrTail))
        assertFalse(ConversionService.hasFfmpegNonZeroExit("exit=0\ndone"))
        assertFalse(ConversionService.hasFfmpegNonZeroExit("FFmpeg binary missing"))

        val formatted = ConversionService.formatFfmpegFailureMessage("mp3", stderrTail)
        assertTrue(formatted.contains("MP3"))
        assertTrue(formatted.contains("exit=1"))
        assertTrue(formatted.contains("Invalid data found when processing input"))
        assertTrue(formatted.contains("Error initializing output stream 0:0"))

        val detailed = ConversionFailure.formatDetailedError(IllegalStateException(formatted))
        assertTrue(detailed.contains("[FFMPEG]"))
        assertTrue(detailed.contains("Error initializing output stream 0:0"))
    }

    @Test
    fun `room download queue supports pause resume retry cancel and restart recovery`() = runTest {
        val job = DownloadQueueEntity(
            id = "job-mp3-1",
            url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            title = "Test Track",
            mode = "yt-mp3",
            quality = 320,
            status = PersistentJobStatus.QUEUED,
            message = "Queued"
        )
        repo.upsert(job)
        val next = repo.getNextQueued()
        assertNotNull(next)
        assertEquals("job-mp3-1", next?.id)

        // Running -> crash recovery marks orphaned RUNNING rows as PAUSED
        repo.updateState(job.id, PersistentJobStatus.RUNNING, progress = 42, message = "Downloading")
        val recoveredCount = repo.markOrphanedRunningAsPaused()
        assertEquals(1, recoveredCount)
        assertEquals(PersistentJobStatus.PAUSED, repo.getById(job.id)?.status)

        // Resume -> QUEUED -> FAILED -> RETRY -> CANCELLED -> delete
        repo.updateState(job.id, PersistentJobStatus.QUEUED, progress = 42, message = "Resuming")
        assertEquals(PersistentJobStatus.QUEUED, repo.getById(job.id)?.status)

        repo.updateState(job.id, PersistentJobStatus.FAILED, progress = 0, message = "exit=1", lastError = "exit=1")
        assertEquals("exit=1", repo.getById(job.id)?.lastError)

        repo.upsert(repo.getById(job.id)!!.copy(status = PersistentJobStatus.QUEUED, retryCount = 1, lastError = ""))
        assertEquals(1, repo.getById(job.id)?.retryCount)

        repo.updateState(job.id, PersistentJobStatus.CANCELLED, progress = 0, message = "Cancelled by user")
        assertEquals(PersistentJobStatus.CANCELLED, repo.getById(job.id)?.status)

        repo.deleteById(job.id)
        assertEquals(0, repo.getAll().size)
    }

    @Test
    fun `room download queue lookup by workRequestId persists across database reopen`() = runTest {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = File(ctx.cacheDir, "test_persistent_queue_${System.nanoTime()}.db")
        val workId = "11111111-2222-3333-4444-555555555555"

        val db1 = Room.databaseBuilder(ctx, DownloadQueueDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
        try {
            val r1 = DownloadQueueRepository(db1.downloadQueueDao())
            val entity = DownloadQueueEntity(
                id = "job-persist-1",
                url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                title = "Persist Track",
                mode = "yt-mp4",
                quality = 720,
                status = PersistentJobStatus.QUEUED,
                message = "Queued"
            )
            r1.upsert(entity)
            r1.updateWorkAssignment(entity.id, PersistentJobStatus.QUEUED, workId, "Scheduled")
            r1.updateState(entity.id, PersistentJobStatus.RUNNING, progress = 57, message = "Downloading")
        } finally {
            db1.close()
        }

        val db2 = Room.databaseBuilder(ctx, DownloadQueueDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
        try {
            val r2 = DownloadQueueRepository(db2.downloadQueueDao())
            val reloadedByWork = r2.getByWorkRequestId(workId)
            assertNotNull(reloadedByWork)
            assertEquals("job-persist-1", reloadedByWork?.id)
            assertEquals(57, reloadedByWork?.progress)
            assertEquals(PersistentJobStatus.RUNNING, reloadedByWork?.status)

            // Process restart recovery marks orphaned RUNNING job as PAUSED without losing progress
            assertEquals(1, r2.markOrphanedRunningAsPaused())
            val recovered = r2.getById("job-persist-1")
            assertEquals(PersistentJobStatus.PAUSED, recovered?.status)
            assertEquals(57, recovered?.progress)
            assertNull(r2.getByWorkRequestId("nonexistent-work-id"))
        } finally {
            db2.close()
            dbFile.delete()
            File(dbFile.absolutePath + "-wal").delete()
            File(dbFile.absolutePath + "-shm").delete()
        }
    }

    @Test
    fun `transient network auto-retry skips ffmpeg failures bot checks and retry cap`() {
        val queued = DownloadQueueEntity(
            id = "job-retry-1",
            url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            title = "Retry Track",
            mode = "yt-mp3",
            quality = 320,
            status = PersistentJobStatus.RUNNING,
            retryCount = 0
        )

        // Eligible transient network failures
        assertTrue(PersistentDownloadQueue.isTransientNetworkError("java.net.SocketTimeoutException: timeout"))
        assertTrue(PersistentDownloadQueue.isTransientNetworkError("Connection reset by peer"))
        assertTrue(PersistentDownloadQueue.isTransientNetworkError("HTTP 503 Service Unavailable"))
        assertTrue(PersistentDownloadQueue.shouldAutoRetry(queued, "Connection reset by peer", isBotCheckError = false))

        // FFmpeg non-zero exit must fail loudly without auto-retry
        val ffmpegFail = ConversionService.formatFfmpegFailureMessage("mp3", "exit=1\nInvalid data found")
        assertFalse(PersistentDownloadQueue.isTransientNetworkError(ffmpegFail))
        assertFalse(PersistentDownloadQueue.shouldAutoRetry(queued, ffmpegFail, isBotCheckError = false))

        // Bot check, paused, cancelled, and retry-capped jobs must not auto-retry
        assertFalse(PersistentDownloadQueue.shouldAutoRetry(queued, "timeout", isBotCheckError = true))
        assertFalse(PersistentDownloadQueue.shouldAutoRetry(queued.copy(status = PersistentJobStatus.PAUSED), "timeout", false))
        assertFalse(PersistentDownloadQueue.shouldAutoRetry(queued.copy(status = PersistentJobStatus.CANCELLED), "timeout", false))
        assertFalse(
            PersistentDownloadQueue.shouldAutoRetry(
                queued.copy(retryCount = PersistentDownloadQueue.MAX_AUTO_NETWORK_RETRIES),
                "timeout",
                false
            )
        )
    }
}
