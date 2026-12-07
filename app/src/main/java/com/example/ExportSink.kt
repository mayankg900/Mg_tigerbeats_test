package com.example

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Base64
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.UUID

/** Owns one chunked export at a time. Honors custom SAF folder if selected, else Downloads/TigerBeatsStudio. */
class ExportSink(private val context: Context) {
    private var out: OutputStream? = null
    private var file: File? = null
    private var uri: Uri? = null
    private var isCustomSafDoc = false
    private var remaining: Long = 0L
    private var token: String? = null

    private val safeNameRegex = Regex("[A-Za-z0-9_. -]{1,180}")

    @Synchronized
    fun begin(name: String?, mime: String?, bytes: Long): String {
        if (out != null || name == null || !safeNameRegex.matches(name) || name.startsWith(".") ||
            bytes <= 0 || bytes > 0xffffffffL || mime == null || mime.length > 100
        ) {
            return ""
        }
        return try {
            val customPair = DownloadFolderStore.createDocumentOutput(context, name, mime)
            if (customPair != null) {
                uri = customPair.first
                out = customPair.second
                isCustomSafDoc = true
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/TigerBeatsStudio")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val inserted = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IOException("Insert failed")
                uri = inserted
                isCustomSafDoc = false
                out = context.contentResolver.openOutputStream(inserted)
            } else {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    != PackageManager.PERMISSION_GRANTED
                ) {
                    throw SecurityException("WRITE_EXTERNAL_STORAGE permission required on API 24-28")
                }
                @Suppress("DEPRECATION")
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "TigerBeatsStudio"
                )
                if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Mkdirs failed")
                val dest = File(dir, name)
                if (!dest.createNewFile()) throw IOException("File exists")
                file = dest
                isCustomSafDoc = false
                out = FileOutputStream(dest)
            }
            if (out == null) throw IOException("No output stream")
            remaining = bytes
            UUID.randomUUID().toString().also { token = it }
        } catch (_: Exception) {
            discard()
            ""
        }
    }

    @Synchronized
    fun append(id: String?, data: String?): Boolean {
        if (token == null || token != id) return false
        return try {
            if (data == null || data.length > 262144) throw IOException("Chunk too large")
            val block = Base64.decode(data, Base64.NO_WRAP)
            if (block.size > remaining) throw IOException("Overflow")
            out?.write(block)
            remaining -= block.size
            true
        } catch (_: Exception) {
            discard()
            false
        }
    }

    @Synchronized
    fun finish(id: String?, commit: Boolean): Boolean {
        if (token == null || token != id) return false
        return try {
            if (!commit || remaining != 0L) throw IOException("Incomplete")
            out?.flush()
            out?.close()
            out = null
            if (!isCustomSafDoc) {
                uri?.let { target ->
                    val ready = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                    if (context.contentResolver.update(target, ready, null, null) != 1) {
                        throw IOException("Commit failed")
                    }
                }
            }
            uri = null
            file = null
            isCustomSafDoc = false
            token = null
            true
        } catch (_: Exception) {
            discard()
            false
        }
    }

    @Synchronized
    fun discard() {
        try { out?.close() } catch (_: IOException) {}
        uri?.let { target ->
            try {
                if (isCustomSafDoc) {
                    DocumentsContract.deleteDocument(context.contentResolver, target)
                } else {
                    context.contentResolver.delete(target, null, null)
                }
            } catch (_: Exception) {}
        }
        file?.delete()
        uri = null
        file = null
        isCustomSafDoc = false
        token = null
        out = null
    }
}

@Throws(IOException::class, SecurityException::class)
fun openDownloadSink(ctx: Context, name: String, mime: String): OutputStream {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/TigerBeatsStudio")
        }
        val inserted = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Insert failed")
        return ctx.contentResolver.openOutputStream(inserted)
            ?: throw IOException("No output stream")
    }
    if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_EXTERNAL_STORAGE)
        != PackageManager.PERMISSION_GRANTED
    ) {
        throw SecurityException("WRITE_EXTERNAL_STORAGE permission required on API 24-28")
    }
    @Suppress("DEPRECATION")
    val dir = File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
        "TigerBeatsStudio"
    )
    if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Mkdirs failed")
    val dest = File(dir, name)
    if (!dest.createNewFile()) throw IOException("File exists")
    return FileOutputStream(dest)
}
