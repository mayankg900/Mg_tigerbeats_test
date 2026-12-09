package com.example

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream

/**
 * Persists an optional user-selected SAF directory tree URI for exports and downloads,
 * falling back cleanly to MediaStore Downloads/TigerBeatsStudio when unset or revoked.
 */
object DownloadFolderStore {
    private const val PREFS = "tigerbeats_download_folder"
    private const val KEY_TREE_URI = "tree_uri"
    private const val KEY_LABEL = "folder_label"
    const val DEFAULT_LABEL = "Downloads/TigerBeatsStudio"

    fun getTreeUri(context: Context): Uri? {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_TREE_URI, null)
            ?.takeIf { it.isNotBlank() } ?: return null
        val uri = Uri.parse(raw)
        val hasPerm = context.contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isWritePermission
        }
        return if (hasPerm) uri else null
    }

    fun getLabel(context: Context): String {
        if (getTreeUri(context) == null) return DEFAULT_LABEL
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_LABEL, DEFAULT_LABEL)
            ?.takeIf { it.isNotBlank() } ?: DEFAULT_LABEL
    }

    fun saveTreeUri(context: Context, treeUri: Uri): String {
        val label = deriveLabel(treeUri)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_TREE_URI, treeUri.toString())
            .putString(KEY_LABEL, label)
            .apply()
        return label
    }

    fun reset(context: Context): Boolean {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_TREE_URI)
            .remove(KEY_LABEL)
            .apply()
        return true
    }

    @SuppressLint("Recycle")
    fun createDocumentOutput(context: Context, displayName: String, mime: String): Pair<Uri, OutputStream>? {
        val treeUri = getTreeUri(context) ?: return null
        return try {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            val created = DocumentsContract.createDocument(context.contentResolver, parentDocUri, mime, displayName)
                ?: return null
            val out = context.contentResolver.openOutputStream(created, "w") ?: run {
                try { DocumentsContract.deleteDocument(context.contentResolver, created) } catch (_: Exception) {}
                return null
            }
            created to out
        } catch (_: Exception) {
            null
        }
    }

    fun copyFileToCustomFolder(context: Context, sourceFile: File, displayName: String, mime: String): Uri? {
        val pair = createDocumentOutput(context, displayName, mime) ?: return null
        val (docUri, out) = pair
        var ok = false
        try {
            FileInputStream(sourceFile).use { input ->
                out.use { stream ->
                    val buf = ByteArray(65536)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        stream.write(buf, 0, n)
                    }
                    stream.flush()
                }
            }
            ok = true
            return docUri
        } catch (_: Exception) {
            return null
        } finally {
            if (!ok) {
                try { DocumentsContract.deleteDocument(context.contentResolver, docUri) } catch (_: Exception) {}
            }
        }
    }

    fun deriveLabel(treeUri: Uri): String {
        return try {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val clean = docId.substringAfter(':', docId).trim('/')
            if (clean.isBlank()) "Custom Folder" else clean
        } catch (_: Exception) {
            treeUri.lastPathSegment?.substringAfter(':')?.ifBlank { "Custom Folder" } ?: "Custom Folder"
        }
    }
}
