package com.example.cinema

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.example.DownloadFolderStore
import com.example.VideoIntegrityVerifier
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Local persistence for Cinema Player watch history, resume positions, user preferences,
 * and zero-permission discovery of app-downloaded videos (`Downloads/TigerBeatsStudio` + SAF folder).
 */
object CinemaLibraryStore {
    private const val PREFS = "tigerbeats_cinema_library"
    private const val KEY_HISTORY = "watch_history_json"
    private const val KEY_SPEED = "pref_speed"
    private const val KEY_ASPECT = "pref_aspect"
    private const val KEY_SUB_SCALE = "pref_sub_scale"
    private const val KEY_SUB_BG = "pref_sub_bg"
    private const val MAX_HISTORY = 30

    private val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "webm", "mov", "m4v", "ts", "3gp", "avi")

    fun loadHistory(context: Context): List<CinemaVideoItem> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_HISTORY, null).orEmpty()
        return parseHistoryJson(raw)
    }

    fun saveWatchProgress(context: Context, item: CinemaVideoItem): List<CinemaVideoItem> {
        if (item.uri.isBlank()) return loadHistory(context)
        val current = loadHistory(context).toMutableList()
        current.removeAll { it.uri == item.uri }
        val updated = item.copy(lastPlayedMs = System.currentTimeMillis())
        current.add(0, updated)
        val trimmed = current.take(MAX_HISTORY)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_HISTORY, serializeHistoryJson(trimmed))
            .apply()
        return trimmed
    }

    fun getSavedPosition(context: Context, uri: String): Long {
        val match = loadHistory(context).firstOrNull { it.uri == uri } ?: return 0L
        // If user finished >95% of video, restart from beginning cleanly
        if (match.durationMs > 5_000L && match.positionMs >= (match.durationMs * 0.95).toLong()) {
            return 0L
        }
        return match.positionMs.coerceAtLeast(0L)
    }

    fun removeFromHistory(context: Context, uri: String): List<CinemaVideoItem> {
        val filtered = loadHistory(context).filterNot { it.uri == uri }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_HISTORY, serializeHistoryJson(filtered))
            .apply()
        return filtered
    }

    fun loadPreferredAspect(context: Context): CinemaAspectMode {
        val name = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_ASPECT, null)
        return CinemaAspectMode.entries.firstOrNull { it.name == name } ?: CinemaAspectMode.FIT
    }

    fun savePreferredAspect(context: Context, mode: CinemaAspectMode) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_ASPECT, mode.name)
            .apply()
    }

    fun loadSubtitleScale(context: Context): Float =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getFloat(KEY_SUB_SCALE, 1.0f).coerceIn(0.75f, 1.75f)

    fun saveSubtitleScale(context: Context, scale: Float) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putFloat(KEY_SUB_SCALE, scale.coerceIn(0.75f, 1.75f))
            .apply()
    }

    fun loadSubtitleBgOpacity(context: Context): Float =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getFloat(KEY_SUB_BG, 0.62f).coerceIn(0f, 0.95f)

    fun saveSubtitleBgOpacity(context: Context, opacity: Float) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putFloat(KEY_SUB_BG, opacity.coerceIn(0f, 0.95f))
            .apply()
    }

    fun loadPreferredSpeed(context: Context): Float =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getFloat(KEY_SPEED, 1.0f).coerceIn(0.25f, 4.0f)

    fun savePreferredSpeed(context: Context, speed: Float) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putFloat(KEY_SPEED, speed.coerceIn(0.25f, 4.0f))
            .apply()
    }

    internal fun serializeHistoryJson(items: List<CinemaVideoItem>): String {
        val arr = JSONArray()
        for (item in items) {
            arr.put(
                JSONObject()
                    .put("uri", item.uri)
                    .put("title", item.title)
                    .put("durationMs", item.durationMs)
                    .put("positionMs", item.positionMs)
                    .put("sizeBytes", item.sizeBytes)
                    .put("resolutionLabel", item.resolutionLabel)
                    .put("sourceTag", item.sourceTag)
                    .put("lastPlayedMs", item.lastPlayedMs)
            )
        }
        return arr.toString()
    }

    internal fun parseHistoryJson(raw: String): List<CinemaVideoItem> {
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<CinemaVideoItem>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val uri = obj.optString("uri").trim()
                if (uri.isEmpty()) continue
                list.add(
                    CinemaVideoItem(
                        uri = uri,
                        title = obj.optString("title").ifBlank { "Video" },
                        durationMs = obj.optLong("durationMs", 0L),
                        positionMs = obj.optLong("positionMs", 0L),
                        sizeBytes = obj.optLong("sizeBytes", 0L),
                        resolutionLabel = obj.optString("resolutionLabel"),
                        sourceTag = obj.optString("sourceTag").ifBlank { "Local" },
                        lastPlayedMs = obj.optLong("lastPlayedMs", 0L)
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** Resolves raw filename preserving extension (critical for SAF subtitle MIME detection). */
    fun resolveRawFileName(context: Context, uri: Uri, fallback: String = "video.mp4"): String {
        if (uri.scheme == "content") {
            try {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val name = c.getString(0)?.trim().orEmpty()
                        if (name.isNotEmpty()) return name
                    }
                }
            } catch (_: Exception) {}
        }
        val segment = uri.lastPathSegment?.substringAfterLast('/')?.trim().orEmpty()
        return segment.ifBlank { fallback }
    }

    /** Resolves a human-friendly display name for any content://, file://, or https:// URI. */
    fun resolveDisplayName(context: Context, uri: Uri, fallback: String = "Cinema Video"): String {
        val raw = resolveRawFileName(context, uri, "")
        val stripped = raw.substringBeforeLast('.').trim()
        return stripped.ifBlank { raw.ifBlank { fallback } }
    }

    /**
     * Zero-permission scan of videos exported by this app:
     * 1. User-persisted SAF download folder (if configured via [DownloadFolderStore])
     * 2. App-owned MediaStore entries in `Downloads/TigerBeatsStudio` & `MediaStore.Video` (zero permissions on Android 10+!)
     * 3. Legacy `Downloads/TigerBeatsStudio` folder on older APIs.
     */
    fun scanAppDownloadedVideos(context: Context): List<CinemaVideoItem> {
        val found = LinkedHashMap<String, CinemaVideoItem>()
        val historyByUri = loadHistory(context).associateBy { it.uri }

        // 1. Persisted SAF download tree (zero permissions beyond user's granted tree URI)
        DownloadFolderStore.getTreeUri(context)?.let { treeUri ->
            try {
                val docId = DocumentsContract.getTreeDocumentId(treeUri)
                val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
                val proj = arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED
                )
                context.contentResolver.query(childrenUri, proj, null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getString(0) ?: continue
                        val name = c.getString(1).orEmpty()
                        val mime = c.getString(2).orEmpty().lowercase(Locale.ROOT)
                        val size = c.getLong(3)
                        val modified = c.getLong(4)
                        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                        if (mime.startsWith("video/") || ext in VIDEO_EXTENSIONS) {
                            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id).toString()
                            val prev = historyByUri[docUri]
                            found[docUri] = CinemaVideoItem(
                                uri = docUri,
                                title = name.substringBeforeLast('.').ifBlank { name },
                                durationMs = prev?.durationMs ?: 0L,
                                positionMs = prev?.positionMs ?: 0L,
                                sizeBytes = size,
                                resolutionLabel = prev?.resolutionLabel.orEmpty(),
                                sourceTag = "Download",
                                lastPlayedMs = modified
                            )
                        }
                    }
                }
            } catch (_: Exception) {}
        }

        // 2. App-owned MediaStore Downloads/TigerBeatsStudio entries (Android 10+ requires zero storage permissions for app-created rows)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
                val proj = arrayOf(
                    MediaStore.Downloads._ID,
                    MediaStore.Downloads.DISPLAY_NAME,
                    MediaStore.Downloads.MIME_TYPE,
                    MediaStore.Downloads.SIZE,
                    MediaStore.Downloads.DATE_MODIFIED
                )
                val sel = "${MediaStore.Downloads.RELATIVE_PATH} LIKE ?"
                val args = arrayOf("%TigerBeats%")
                context.contentResolver.query(
                    collection,
                    proj,
                    sel,
                    args,
                    "${MediaStore.Downloads.DATE_MODIFIED} DESC"
                )?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        val name = c.getString(1).orEmpty()
                        val mime = c.getString(2).orEmpty().lowercase(Locale.ROOT)
                        val size = c.getLong(3)
                        val modifiedMs = c.getLong(4) * 1000L
                        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                        if (mime.startsWith("video/") || ext in VIDEO_EXTENSIONS) {
                            val itemUri = ContentUris.withAppendedId(collection, id).toString()
                            if (!found.containsKey(itemUri)) {
                                val prev = historyByUri[itemUri]
                                found[itemUri] = CinemaVideoItem(
                                    uri = itemUri,
                                    title = name.substringBeforeLast('.').ifBlank { name },
                                    durationMs = prev?.durationMs ?: 0L,
                                    positionMs = prev?.positionMs ?: 0L,
                                    sizeBytes = size,
                                    resolutionLabel = prev?.resolutionLabel.orEmpty(),
                                    sourceTag = "Download",
                                    lastPlayedMs = modifiedMs
                                )
                            }
                        }
                    }
                }
            } catch (_: Exception) {}

            // 2b. App-owned MediaStore.Video entries (zero permissions for files created by this package)
            try {
                val vidCollection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                val vProj = arrayOf(
                    MediaStore.Video.Media._ID,
                    MediaStore.Video.Media.DISPLAY_NAME,
                    MediaStore.Video.Media.DURATION,
                    MediaStore.Video.Media.SIZE,
                    MediaStore.Video.Media.HEIGHT,
                    MediaStore.Video.Media.DATE_MODIFIED
                )
                val vSel = "${MediaStore.Video.Media.OWNER_PACKAGE_NAME} = ?"
                val vArgs = arrayOf(context.packageName)
                context.contentResolver.query(
                    vidCollection,
                    vProj,
                    vSel,
                    vArgs,
                    "${MediaStore.Video.Media.DATE_MODIFIED} DESC"
                )?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        val name = c.getString(1).orEmpty()
                        val dur = c.getLong(2)
                        val size = c.getLong(3)
                        val height = c.getInt(4)
                        val modifiedMs = c.getLong(5) * 1000L
                        val itemUri = ContentUris.withAppendedId(vidCollection, id).toString()
                        if (!found.containsKey(itemUri)) {
                            val prev = historyByUri[itemUri]
                            found[itemUri] = CinemaVideoItem(
                                uri = itemUri,
                                title = name.substringBeforeLast('.').ifBlank { name },
                                durationMs = prev?.durationMs?.takeIf { it > 0L } ?: dur,
                                positionMs = prev?.positionMs ?: 0L,
                                sizeBytes = size,
                                resolutionLabel = prev?.resolutionLabel?.ifBlank { if (height > 0) "${height}p" else "" }
                                    ?: if (height > 0) "${height}p" else "",
                                sourceTag = "Download",
                                lastPlayedMs = modifiedMs
                            )
                        }
                    }
                }
            } catch (_: Exception) {}
        } else {
            // Legacy Downloads/TigerBeatsStudio scan
            try {
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "TigerBeatsStudio"
                )
                dir.listFiles()?.forEach { f ->
                    if (f.isFile && f.extension.lowercase(Locale.ROOT) in VIDEO_EXTENSIONS && f.length() > 8_192L) {
                        val itemUri = Uri.fromFile(f).toString()
                        val prev = historyByUri[itemUri]
                        val probe = if (prev == null) VideoIntegrityVerifier.probeMediaProfile(f) else null
                        found[itemUri] = CinemaVideoItem(
                            uri = itemUri,
                            title = f.nameWithoutExtension,
                            durationMs = prev?.durationMs ?: (probe?.durationMs ?: 0L),
                            positionMs = prev?.positionMs ?: 0L,
                            sizeBytes = f.length(),
                            resolutionLabel = prev?.resolutionLabel?.ifBlank {
                                if ((probe?.height ?: 0) > 0) "${probe!!.height}p" else ""
                            } ?: if ((probe?.height ?: 0) > 0) "${probe!!.height}p" else "",
                            sourceTag = "Download",
                            lastPlayedMs = f.lastModified()
                        )
                    }
                }
            } catch (_: Exception) {}
        }

        return found.values.sortedByDescending { it.lastPlayedMs }
    }
}
