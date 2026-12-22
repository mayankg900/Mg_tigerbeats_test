package com.example

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.util.Locale

data class IndexedTrack(
    val id: Long,
    val contentUri: Uri,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val albumArtUri: Uri,
    val durationMs: Long,
    val sizeBytes: Long,
    val dateAddedSec: Long,
    val mimeType: String,
    val displayPath: String
) {
    val isLossless: Boolean
        get() = mimeType.contains("flac", true) ||
            mimeType.contains("wav", true) ||
            mimeType.contains("alac", true) ||
            title.endsWith(".flac", true) ||
            displayPath.endsWith(".flac", true) ||
            displayPath.endsWith(".wav", true)

    val isTigerBeatsDownload: Boolean
        get() = displayPath.contains("TigerBeats", true)

    val formattedDuration: String
        get() {
            val totalSec = (durationMs / 1000L).coerceAtLeast(0L)
            val m = totalSec / 60L
            val s = totalSec % 60L
            return String.format(Locale.US, "%d:%02d", m, s)
        }
}

enum class SmartPlaylistFilter(val label: String) {
    ALL("All"),
    RECENT("Recent"),
    LOSSLESS("Lossless"),
    DOWNLOADS("Downloads"),
    LONG_MIXES("6m+ Mixes")
}

/**
 * Fast offline MediaStore audio indexer with album-cover art loading & smart playlists.
 */
object LibraryIndexManager {
    private val ALBUM_ART_BASE = Uri.parse("content://media/external/audio/albumart")

    fun scanDeviceTracks(context: Context, limit: Int = 600): List<IndexedTrack> {
        val out = ArrayList<IndexedTrack>()
        val projection = buildList {
            add(MediaStore.Audio.Media._ID)
            add(MediaStore.Audio.Media.TITLE)
            add(MediaStore.Audio.Media.ARTIST)
            add(MediaStore.Audio.Media.ALBUM)
            add(MediaStore.Audio.Media.ALBUM_ID)
            add(MediaStore.Audio.Media.DURATION)
            add(MediaStore.Audio.Media.SIZE)
            add(MediaStore.Audio.Media.DATE_ADDED)
            add(MediaStore.Audio.Media.MIME_TYPE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Audio.Media.RELATIVE_PATH)
            } else {
                @Suppress("DEPRECATION")
                add(MediaStore.Audio.Media.DATA)
            }
        }.toTypedArray()

        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 OR ${MediaStore.Audio.Media.MIME_TYPE} LIKE 'audio/%'"
        val sort = "${MediaStore.Audio.Media.DATE_ADDED} DESC"

        runCatching {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                null,
                sort
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val albumIdIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                val durIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val sizeIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
                val dateIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                val mimeIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
                val pathIdx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
                } else {
                    @Suppress("DEPRECATION")
                    cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                }

                while (cursor.moveToNext() && out.size < limit) {
                    val id = cursor.getLong(idIdx)
                    val dur = cursor.getLong(durIdx)
                    if (dur < 10_000L) continue // Skip tiny notification chimes
                    val albumId = cursor.getLong(albumIdIdx)
                    out.add(
                        IndexedTrack(
                            id = id,
                            contentUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id),
                            title = cursor.getString(titleIdx).orEmpty().ifBlank { "Track #$id" },
                            artist = cursor.getString(artistIdx).orEmpty().ifBlank { "Unknown Artist" },
                            album = cursor.getString(albumIdx).orEmpty().ifBlank { "Single" },
                            albumId = albumId,
                            albumArtUri = ContentUris.withAppendedId(ALBUM_ART_BASE, albumId),
                            durationMs = dur,
                            sizeBytes = cursor.getLong(sizeIdx),
                            dateAddedSec = cursor.getLong(dateIdx),
                            mimeType = cursor.getString(mimeIdx).orEmpty(),
                            displayPath = if (pathIdx >= 0) cursor.getString(pathIdx).orEmpty() else ""
                        )
                    )
                }
            }
        }
        return out
    }

    fun filterTracks(
        tracks: List<IndexedTrack>,
        playlist: SmartPlaylistFilter,
        query: String
    ): List<IndexedTrack> {
        val byPlaylist = when (playlist) {
            SmartPlaylistFilter.ALL -> tracks
            SmartPlaylistFilter.RECENT -> tracks.sortedByDescending { it.dateAddedSec }.take(40)
            SmartPlaylistFilter.LOSSLESS -> tracks.filter { it.isLossless }
            SmartPlaylistFilter.DOWNLOADS -> tracks.filter { it.isTigerBeatsDownload }
            SmartPlaylistFilter.LONG_MIXES -> tracks.filter { it.durationMs >= 6 * 60_000L }
        }
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return byPlaylist
        return byPlaylist.filter {
            it.title.lowercase(Locale.ROOT).contains(q) ||
                it.artist.lowercase(Locale.ROOT).contains(q) ||
                it.album.lowercase(Locale.ROOT).contains(q) ||
                it.mimeType.lowercase(Locale.ROOT).contains(q)
        }
    }

    /** Loads album cover art via MediaStore thumbnail, falling back to embedded ID3 artwork. */
    fun loadAlbumArt(context: Context, track: IndexedTrack, maxSizePx: Int = 180): Bitmap? {
        // 1) MediaStore Album Art URI
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                return context.contentResolver.loadThumbnail(
                    track.contentUri,
                    android.util.Size(maxSizePx, maxSizePx),
                    null
                )
            }
        }
        runCatching {
            context.contentResolver.openInputStream(track.albumArtUri)?.use { stream ->
                val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                return BitmapFactory.decodeStream(stream, null, opts)
            }
        }
        // 2) Embedded picture via MediaMetadataRetriever
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(context, track.contentUri)
            val bytes = mmr.embeddedPicture ?: return null
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { mmr.release() }
        }
    }
}
