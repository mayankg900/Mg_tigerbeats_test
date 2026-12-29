package com.example

import android.content.Context
import android.content.Intent
import android.os.Build
import com.example.queue.PersistentDownloadQueue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class QueueItemStatus {
    QUEUED, RUNNING, PAUSED, COMPLETED, FAILED
}

data class DownloadQueueItem(
    val id: String = UUID.randomUUID().toString(),
    val url: String,
    val title: String,
    val mode: String = "yt-mp3",
    val quality: Int = 320,
    val status: QueueItemStatus = QueueItemStatus.QUEUED,
    val progress: Int = 0,
    val message: String = "Queued",
    val savedUri: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
    val isBotCheckError: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("url", url)
        .put("title", title)
        .put("mode", mode)
        .put("quality", quality)
        .put("status", status.name)
        .put("progress", progress)
        .put("message", message)
        .put("savedUri", savedUri)
        .put("createdAtMs", createdAtMs)
        .put("isBotCheckError", isBotCheckError)

    companion object {
        fun fromJson(obj: JSONObject): DownloadQueueItem = DownloadQueueItem(
            id = obj.optString("id", UUID.randomUUID().toString()),
            url = obj.optString("url"),
            title = obj.optString("title", "Media Item"),
            mode = obj.optString("mode", "yt-mp3"),
            quality = obj.optInt("quality", 320),
            status = runCatching { QueueItemStatus.valueOf(obj.optString("status")) }
                .getOrDefault(QueueItemStatus.QUEUED),
            progress = obj.optInt("progress", 0),
            message = obj.optString("message", "Queued"),
            savedUri = obj.optString("savedUri", ""),
            createdAtMs = obj.optLong("createdAtMs", System.currentTimeMillis()),
            isBotCheckError = obj.optBoolean("isBotCheckError", false)
        )
    }
}

/**
 * Persistent multi-item download queue & history backed by SharedPreferences.
 * Dispatches real jobs into [ConversionService] one at a time and tracks live state.
 */
object DownloadQueueManager {
    private const val PREFS = "tigerbeats_download_queue_v1"
    private const val KEY_ITEMS = "queue_items_json"
    private const val KEY_ACTIVE_ID = "active_item_id"

    private val _items = MutableStateFlow<List<DownloadQueueItem>>(emptyList())
    val items: StateFlow<List<DownloadQueueItem>> = _items.asStateFlow()

    @Volatile
    private var loaded = false

    @Volatile
    private var activeItemId: String? = null

    fun ensureLoaded(context: Context): List<DownloadQueueItem> {
        if (!loaded) {
            synchronized(this) {
                if (!loaded) {
                    val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    val raw = prefs.getString(KEY_ITEMS, "[]") ?: "[]"
                    val list = mutableListOf<DownloadQueueItem>()
                    runCatching {
                        val arr = JSONArray(raw)
                        for (i in 0 until arr.length()) {
                            val item = DownloadQueueItem.fromJson(arr.getJSONObject(i))
                            // Reset orphaned RUNNING jobs from killed process to PAUSED
                            list.add(
                                if (item.status == QueueItemStatus.RUNNING) {
                                    item.copy(status = QueueItemStatus.PAUSED, message = "Paused (app restarted)")
                                } else {
                                    item
                                }
                            )
                        }
                    }
                    activeItemId = prefs.getString(KEY_ACTIVE_ID, null)?.takeIf { it.isNotBlank() }
                    _items.value = list
                    loaded = true
                }
            }
        }
        return _items.value
    }

    private fun persist(context: Context, list: List<DownloadQueueItem>) {
        _items.value = list
        runCatching {
            val arr = JSONArray()
            list.take(120).forEach { arr.put(it.toJson()) }
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_ITEMS, arr.toString())
                .putString(KEY_ACTIVE_ID, activeItemId ?: "")
                .apply()
        }
    }

    fun enqueue(
        context: Context,
        rawUrl: String,
        mode: String = "yt-mp3",
        quality: Int = 320,
        customTitle: String? = null,
        autoStart: Boolean = true
    ): DownloadQueueItem? {
        ensureLoaded(context)
        val cleanUrl = MediaLink.canonicalOrDirectMedia(rawUrl) ?: return null
        val title = customTitle?.trim()?.takeIf { it.isNotEmpty() }
            ?: MediaLink.extractVideoId(cleanUrl)?.let { "YouTube · $it" }
            ?: cleanUrl.removePrefix("https://").removePrefix("http://").take(42)

        val item = DownloadQueueItem(
            url = cleanUrl,
            title = title,
            mode = mode,
            quality = quality,
            status = QueueItemStatus.QUEUED,
            progress = 0,
            message = "Waiting in queue…"
        )
        val updated = listOf(item) + _items.value
        persist(context, updated)
        PersistentDownloadQueue.mirrorAsync {
            PersistentDownloadQueue.enqueue(
                context = context.applicationContext,
                rawUrl = cleanUrl,
                mode = mode,
                quality = quality,
                customTitle = title,
                existingId = item.id,
                scheduleImmediately = false
            )
        }
        if (autoStart) startNextIfIdle(context)
        return item
    }

    fun enqueueBatch(
        context: Context,
        rawLines: String,
        mode: String = "yt-mp3",
        quality: Int = 320
    ): Int {
        val urls = rawLines.lineSequence()
            .mapNotNull { MediaLink.canonicalOrDirectMedia(it) }
            .distinct()
            .toList()
        var added = 0
        for (u in urls) {
            if (enqueue(context, u, mode, quality, autoStart = false) != null) added++
        }
        if (added > 0) startNextIfIdle(context)
        return added
    }

    fun startNextIfIdle(context: Context) {
        ensureLoaded(context)
        if (ConversionService.active || _items.value.any { it.status == QueueItemStatus.RUNNING }) return
        val next = _items.value.lastOrNull { it.status == QueueItemStatus.QUEUED } ?: return
        dispatchItem(context, next)
    }

    private fun dispatchItem(context: Context, item: DownloadQueueItem) {
        activeItemId = item.id
        val nextList = _items.value.map {
            if (it.id == item.id) {
                it.copy(
                    status = QueueItemStatus.RUNNING,
                    progress = 2,
                    message = "Starting conversion…",
                    isBotCheckError = false
                )
            } else it
        }
        persist(context, nextList)

        val intent = Intent(context.applicationContext, ConversionService::class.java).apply {
            action = ConversionService.ACTION_START
            putExtra(ConversionService.EXTRA_QUEUE_JOB_ID, item.id)
            putExtra("input", item.url)
            putExtra("mode", item.mode)
            putExtra("quality", item.quality)
            putExtra("bitrate", item.quality)
            putExtra("outName", item.title.take(80))
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.applicationContext.startForegroundService(intent)
            } else {
                context.applicationContext.startService(intent)
            }
        }.onFailure { err ->
            val failedList = _items.value.map {
                if (it.id == item.id) {
                    it.copy(status = QueueItemStatus.FAILED, message = err.message ?: "Failed to start service")
                } else it
            }
            activeItemId = null
            persist(context, failedList)
        }
    }

    fun pauseItem(context: Context, itemId: String) {
        ensureLoaded(context)
        val isRunning = activeItemId == itemId || _items.value.firstOrNull { it.id == itemId }?.status == QueueItemStatus.RUNNING
        if (isRunning) {
            runCatching {
                context.applicationContext.startService(
                    Intent(context.applicationContext, ConversionService::class.java)
                        .setAction(ConversionService.ACTION_CANCEL)
                )
            }
            activeItemId = null
        }
        val nextList = _items.value.map {
            if (it.id == itemId) it.copy(status = QueueItemStatus.PAUSED, message = "Paused by user") else it
        }
        persist(context, nextList)
        PersistentDownloadQueue.mirrorAsync {
            PersistentDownloadQueue.pause(context.applicationContext, itemId)
        }
    }

    fun resumeOrRetry(context: Context, itemId: String) {
        ensureLoaded(context)
        val target = _items.value.firstOrNull { it.id == itemId } ?: return
        val nextList = _items.value.map {
            if (it.id == itemId) {
                it.copy(
                    status = QueueItemStatus.QUEUED,
                    progress = 0,
                    message = "Queued for retry…",
                    isBotCheckError = false
                )
            } else it
        }
        persist(context, nextList)
        PersistentDownloadQueue.mirrorAsync {
            if (target.status == QueueItemStatus.PAUSED) {
                PersistentDownloadQueue.resume(context.applicationContext, itemId)
            } else {
                PersistentDownloadQueue.retry(context.applicationContext, itemId)
            }
        }
        startNextIfIdle(context)
    }

    fun retryAllBotCheckItems(context: Context) {
        ensureLoaded(context)
        val toRetry = _items.value.filter { it.status == QueueItemStatus.FAILED && it.isBotCheckError }
        val nextList = _items.value.map {
            if (it.status == QueueItemStatus.FAILED && it.isBotCheckError) {
                it.copy(status = QueueItemStatus.QUEUED, progress = 0, message = "Retrying with YouTube session…", isBotCheckError = false)
            } else it
        }
        persist(context, nextList)
        for (item in toRetry) {
            PersistentDownloadQueue.mirrorAsync {
                PersistentDownloadQueue.retry(context.applicationContext, item.id)
            }
        }
        startNextIfIdle(context)
    }

    fun removeItem(context: Context, itemId: String) {
        ensureLoaded(context)
        if (activeItemId == itemId) {
            pauseItem(context, itemId)
        }
        persist(context, _items.value.filterNot { it.id == itemId })
        PersistentDownloadQueue.mirrorAsync {
            PersistentDownloadQueue.remove(context.applicationContext, itemId)
        }
    }

    fun clearCompleted(context: Context) {
        ensureLoaded(context)
        persist(context, _items.value.filterNot { it.status == QueueItemStatus.COMPLETED })
        PersistentDownloadQueue.mirrorAsync {
            PersistentDownloadQueue.clearCompleted(context.applicationContext)
        }
    }

    fun isBotCheckMessage(msg: String?): Boolean {
        if (msg.isNullOrBlank()) return false
        val l = msg.lowercase()
        return l.contains("not a bot") ||
            l.contains("challenge_required") ||
            l.contains("sign in to confirm") ||
            l.contains("cookies-from-browser") ||
            l.contains("login_required")
    }

    /** Called by ConversionService broadcasts to keep queue & history live. */
    fun onServiceBroadcast(
        context: Context,
        state: String,
        message: String,
        progress: Int,
        savedUri: String
    ) {
        ensureLoaded(context)
        val targetId = activeItemId
            ?: _items.value.firstOrNull { it.status == QueueItemStatus.RUNNING }?.id
            ?: return
        val nextList = _items.value.map { item ->
            if (item.id != targetId) return@map item
            when (state) {
                "running" -> item.copy(
                    status = QueueItemStatus.RUNNING,
                    progress = progress.coerceIn(0, 100),
                    message = message.ifBlank { "Downloading…" }
                )
                "complete" -> item.copy(
                    status = QueueItemStatus.COMPLETED,
                    progress = 100,
                    message = message.ifBlank { "Completed" },
                    savedUri = savedUri,
                    isBotCheckError = false
                )
                "cancelled" -> {
                    if (item.status == QueueItemStatus.PAUSED) item
                    else item.copy(status = QueueItemStatus.PAUSED, message = message.ifBlank { "Paused" })
                }
                "error" -> item.copy(
                    status = QueueItemStatus.FAILED,
                    message = message.ifBlank { "Conversion failed" },
                    isBotCheckError = isBotCheckMessage(message)
                )
                else -> item
            }
        }
        val finished = state == "complete" || state == "error" || state == "cancelled"
        if (finished) activeItemId = null
        persist(context, nextList)
        if (state == "complete") {
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                { startNextIfIdle(context.applicationContext) },
                700L
            )
        }
    }
}
