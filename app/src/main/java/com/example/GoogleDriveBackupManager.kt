package com.example

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

/**
 * Unified "One App, One Login, One Backup in Google Drive" manager.
 *
 * Security & privacy invariants:
 * - Short-lived OAuth 2.0 access tokens stay strictly in memory (never written to disk/localStorage).
 * - Uses least-privilege Google Drive scope (`drive.file`) so the app can access ONLY its own
 *   single backup file (`TigerBeats_Studio_Backup.json`), never other user Drive files.
 * - Upserts a single backup file in Google Drive (PATCH existing file ID or POST once) to prevent duplicates.
 */
object GoogleDriveBackupManager {
    private const val PREFS_NAME = "tb_google_account_v1"
    private const val KEY_SIGNED_IN = "signed_in"
    private const val KEY_NAME = "name"
    private const val KEY_EMAIL = "email"
    private const val KEY_PHOTO_URL = "photo_url"
    private const val KEY_LAST_BACKUP_MS = "last_backup_ms"
    private const val KEY_LAST_FILE_ID = "last_file_id"
    private const val KEY_LAST_SIZE_BYTES = "last_size_bytes"

    const val BACKUP_FILE_NAME = "TigerBeats_Studio_Backup.json"
    private const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
    private const val USERINFO_ENDPOINT = "https://www.googleapis.com/oauth2/v3/userinfo"
    private const val DRIVE_FILES_ENDPOINT = "https://www.googleapis.com/drive/v3/files"
    private const val DRIVE_UPLOAD_ENDPOINT = "https://www.googleapis.com/upload/drive/v3/files"
    private const val MAX_BACKUP_BYTES = 2 * 1024 * 1024
    private const val TOKEN_MEMORY_TTL_MS = 50L * 60L * 1000L // refresh silently before 60m expiry

    @Volatile
    private var memoryAccessToken: String? = null

    @Volatile
    private var memoryHasDriveScope: Boolean = false

    @Volatile
    private var memoryTokenObtainedAtMs: Long = 0L

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    data class AccountSnapshot(
        val signedIn: Boolean,
        val name: String = "",
        val email: String = "",
        val photoUrl: String = "",
        val lastDriveBackupMs: Long = 0L,
        val lastDriveFileId: String = "",
        val lastDriveSizeBytes: Long = 0L
    ) {
        fun toJson(): String = JSONObject()
            .put("signedIn", signedIn)
            .put("name", name)
            .put("email", email)
            .put("photoUrl", photoUrl)
            .put("lastDriveBackupMs", lastDriveBackupMs)
            .put("hasDriveBackup", lastDriveFileId.isNotBlank() || lastDriveBackupMs > 0L)
            .put("lastDriveSizeBytes", lastDriveSizeBytes)
            .put("backupFileName", BACKUP_FILE_NAME)
            .toString()
    }

    data class DriveBackupResult(
        val ok: Boolean,
        val message: String,
        val fileId: String = "",
        val modifiedTime: String = "",
        val sizeBytes: Long = 0L,
        val updatedExisting: Boolean = false
    )

    data class DriveRestoreResult(
        val ok: Boolean,
        val message: String,
        val payloadJson: String = "",
        val modifiedTime: String = ""
    )

    private fun requestedScopes(includeDrive: Boolean): List<Scope> = buildList {
        add(Scope("openid"))
        add(Scope("email"))
        add(Scope("profile"))
        if (includeDrive) add(Scope(DRIVE_FILE_SCOPE))
    }

    fun getCachedAccount(context: Context): AccountSnapshot {
        val p = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val signedIn = p.getBoolean(KEY_SIGNED_IN, false)
        if (!signedIn) return AccountSnapshot(signedIn = false)
        return AccountSnapshot(
            signedIn = true,
            name = p.getString(KEY_NAME, "").orEmpty(),
            email = p.getString(KEY_EMAIL, "").orEmpty(),
            photoUrl = p.getString(KEY_PHOTO_URL, "").orEmpty(),
            lastDriveBackupMs = p.getLong(KEY_LAST_BACKUP_MS, 0L),
            lastDriveFileId = p.getString(KEY_LAST_FILE_ID, "").orEmpty(),
            lastDriveSizeBytes = p.getLong(KEY_LAST_SIZE_BYTES, 0L)
        )
    }

    fun getValidMemoryToken(requireDriveScope: Boolean = false): String? {
        val tok = memoryAccessToken
        if (tok.isNullOrBlank()) return null
        if (requireDriveScope && !memoryHasDriveScope) return null
        return if (System.currentTimeMillis() - memoryTokenObtainedAtMs < TOKEN_MEMORY_TTL_MS) tok else null
    }

    private fun storeMemoryToken(token: String, hasDriveScope: Boolean) {
        memoryAccessToken = token
        memoryHasDriveScope = hasDriveScope
        memoryTokenObtainedAtMs = System.currentTimeMillis()
    }

    private fun saveAccountMetadata(
        context: Context,
        name: String,
        email: String,
        photoUrl: String,
        fileId: String? = null,
        backupMs: Long? = null,
        sizeBytes: Long? = null
    ): AccountSnapshot {
        val p = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val safePhoto = photoUrl.trim().takeIf { it.startsWith("https://", ignoreCase = true) }.orEmpty()
        val editor = p.edit()
            .putBoolean(KEY_SIGNED_IN, true)
            .putString(KEY_NAME, name.trim().take(80))
            .putString(KEY_EMAIL, email.trim().take(120))
            .putString(KEY_PHOTO_URL, safePhoto)
        if (fileId != null) editor.putString(KEY_LAST_FILE_ID, fileId)
        if (backupMs != null) editor.putLong(KEY_LAST_BACKUP_MS, backupMs)
        if (sizeBytes != null) editor.putLong(KEY_LAST_SIZE_BYTES, sizeBytes)
        editor.apply()
        return getCachedAccount(context)
    }

    fun syncFromFirebaseUser(
        context: Context,
        user: com.google.firebase.auth.FirebaseUser?
    ): AccountSnapshot {
        if (user == null) {
            signOut(context)
            return AccountSnapshot(signedIn = false)
        }
        val current = getCachedAccount(context)
        val sameAccount = current.email.equals(user.email.orEmpty(), ignoreCase = true)
        return saveAccountMetadata(
            context = context,
            name = user.displayName?.takeIf { it.isNotBlank() } ?: current.name.ifBlank { "Studio Producer" },
            email = user.email.orEmpty(),
            photoUrl = user.photoUrl?.toString().orEmpty(),
            fileId = if (sameAccount) current.lastDriveFileId else "",
            backupMs = if (sameAccount) current.lastDriveBackupMs else 0L,
            sizeBytes = if (sameAccount) current.lastDriveSizeBytes else 0L
        )
    }

    fun signOut(context: Context) {
        memoryAccessToken = null
        memoryHasDriveScope = false
        memoryTokenObtainedAtMs = 0L
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
    }

    /**
     * Initiates Google Sign-In (profile-only when [includeDriveScope] is false, or Drive-enabled when true).
     */
    fun requestAuthorization(
        activity: Activity,
        includeDriveScope: Boolean = true,
        onAuthorized: (accessToken: String) -> Unit,
        onNeedsResolution: (pendingIntent: PendingIntent) -> Unit,
        onError: (message: String) -> Unit
    ) {
        val cachedToken = getValidMemoryToken(requireDriveScope = includeDriveScope)
        if (cachedToken != null && getCachedAccount(activity).signedIn) {
            onAuthorized(cachedToken)
            return
        }
        try {
            val request = AuthorizationRequest.builder()
                .setRequestedScopes(requestedScopes(includeDriveScope))
                .build()
            Identity.getAuthorizationClient(activity)
                .authorize(request)
                .addOnSuccessListener { result ->
                    if (result.hasResolution()) {
                        val pi = result.pendingIntent
                        if (pi != null) {
                            onNeedsResolution(pi)
                        } else {
                            onError("Google authorization needs interactive consent, but no prompt was returned.")
                        }
                    } else {
                        val token = result.accessToken
                        if (!token.isNullOrBlank()) {
                            storeMemoryToken(token, includeDriveScope)
                            onAuthorized(token)
                        } else {
                            onError("Google sign-in did not return an access token.")
                        }
                    }
                }
                .addOnFailureListener { e ->
                    onError(friendlyAuthError(e))
                }
        } catch (e: Exception) {
            onError(friendlyAuthError(e))
        }
    }

    fun parseAuthorizationResult(
        context: Context,
        data: Intent?,
        includeDriveScope: Boolean = true,
        resultCode: Int = Activity.RESULT_OK
    ): Result<String> {
        if (resultCode == Activity.RESULT_CANCELED && data == null) {
            return Result.failure(IllegalStateException("Google Drive authorization was cancelled."))
        }
        return try {
            val authResult = Identity.getAuthorizationClient(context)
                .getAuthorizationResultFromIntent(data)
            val token = authResult.accessToken
            if (token.isNullOrBlank()) {
                Result.failure(IllegalStateException("Google Drive authorization was cancelled or blocked (add your Google email as a Test User in Google Cloud Console OAuth Consent Screen, or use Firebase Cloud Sync / Local Backup)."))
            } else {
                storeMemoryToken(token, includeDriveScope)
                Result.success(token)
            }
        } catch (e: ApiException) {
            Result.failure(IllegalStateException(friendlyAuthError(e)))
        } catch (e: Exception) {
            Result.failure(IllegalStateException(friendlyAuthError(e)))
        }
    }

    /**
     * Fetches the authenticated Google user's profile and checks existing single Drive backup metadata.
     * Must be called on a background thread.
     */
    fun fetchUserInfoAndSyncStatus(context: Context, accessToken: String): AccountSnapshot {
        val req = Request.Builder()
            .url(USERINFO_ENDPOINT)
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()
        var name = "Google User"
        var email = ""
        var photo = ""
        httpClient.newCall(req).execute().use { resp ->
            if (resp.code == 401) {
                memoryAccessToken = null
                throw IOException("Google session expired. Please tap Sign In again.")
            }
            if (!resp.isSuccessful) {
                throw IOException("Unable to load Google profile (HTTP ${resp.code}).")
            }
            val body = resp.body?.string().orEmpty()
            val json = JSONObject(body)
            name = json.optString("name", "").ifBlank {
                json.optString("given_name", "").ifBlank { "Google User" }
            }
            email = json.optString("email", "")
            photo = json.optString("picture", "")
        }

        // Also check whether the single Drive backup file already exists (best-effort)
        var existingFileId: String? = null
        var existingSize: Long? = null
        try {
            val meta = findSingleBackupFile(accessToken)
            if (meta != null) {
                existingFileId = meta.id
                existingSize = meta.sizeBytes
            }
        } catch (_: Exception) {}

        return saveAccountMetadata(
            context = context,
            name = name,
            email = email,
            photoUrl = photo,
            fileId = existingFileId,
            sizeBytes = existingSize
        )
    }

    private data class DriveFileMeta(
        val id: String,
        val name: String,
        val modifiedTime: String,
        val sizeBytes: Long
    )

    private fun findSingleBackupFile(accessToken: String): DriveFileMeta? {
        val query = "name='$BACKUP_FILE_NAME' and trashed=false"
        val encodedQ = URLEncoder.encode(query, "UTF-8")
        val url = "$DRIVE_FILES_ENDPOINT?q=$encodedQ&spaces=drive&orderBy=modifiedTime+desc&pageSize=1&fields=files(id,name,modifiedTime,size)"
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (resp.code == 401) {
                memoryAccessToken = null
                throw IOException("Google Drive authorization expired. Please sign in again.")
            }
            if (!resp.isSuccessful) {
                throw IOException("Google Drive query failed (HTTP ${resp.code}).")
            }
            val json = JSONObject(resp.body?.string().orEmpty())
            val files = json.optJSONArray("files") ?: return null
            if (files.length() == 0) return null
            val first = files.optJSONObject(0) ?: return null
            val id = first.optString("id", "")
            if (id.isBlank()) return null
            return DriveFileMeta(
                id = id,
                name = first.optString("name", BACKUP_FILE_NAME),
                modifiedTime = first.optString("modifiedTime", ""),
                sizeBytes = first.optString("size", "0").toLongOrNull() ?: 0L
            )
        }
    }

    /**
     * Uploads or overwrites the ONE single backup file (`TigerBeats_Studio_Backup.json`) in Google Drive.
     * Must be called on a background thread.
     */
    fun uploadSingleBackup(
        context: Context,
        accessToken: String,
        payloadJson: String
    ): DriveBackupResult {
        val trimmed = payloadJson.trim()
        if (trimmed.isEmpty()) {
            return DriveBackupResult(false, "Backup data is empty.")
        }
        val bytes = trimmed.toByteArray(StandardCharsets.UTF_8)
        if (bytes.size > MAX_BACKUP_BYTES) {
            return DriveBackupResult(false, "Backup exceeds 2 MB limit.")
        }
        try {
            JSONObject(trimmed)
        } catch (_: Exception) {
            return DriveBackupResult(false, "Backup payload is not valid JSON.")
        }

        val existing = findSingleBackupFile(accessToken)
        val jsonMediaType = "application/json; charset=utf-8".toMediaType()

        val request = if (existing != null) {
            // Update the existing single backup file in place (no duplicates!)
            val safeId = URLEncoder.encode(existing.id, "UTF-8")
            Request.Builder()
                .url("$DRIVE_UPLOAD_ENDPOINT/$safeId?uploadType=media&fields=id,name,modifiedTime,size")
                .header("Authorization", "Bearer $accessToken")
                .patch(bytes.toRequestBody(jsonMediaType))
                .build()
        } else {
            // Create ONE backup file in Google Drive using multipart/related upload
            val boundary = "tb_drive_${java.util.UUID.randomUUID().toString().replace("-", "")}"
            val metadataJson = JSONObject()
                .put("name", BACKUP_FILE_NAME)
                .put("mimeType", "application/json")
                .put("description", "TigerBeats Studio unified profile, playlists, favorites & DSP backup")
                .toString()
            val bodyString = buildString {
                append("--").append(boundary).append("\r\n")
                append("Content-Type: application/json; charset=UTF-8\r\n\r\n")
                append(metadataJson).append("\r\n")
                append("--").append(boundary).append("\r\n")
                append("Content-Type: application/json; charset=UTF-8\r\n\r\n")
                append(trimmed).append("\r\n")
                append("--").append(boundary).append("--")
            }
            val multipartMediaType = "multipart/related; boundary=$boundary".toMediaType()
            Request.Builder()
                .url("$DRIVE_UPLOAD_ENDPOINT?uploadType=multipart&fields=id,name,modifiedTime,size")
                .header("Authorization", "Bearer $accessToken")
                .post(bodyString.toByteArray(StandardCharsets.UTF_8).toRequestBody(multipartMediaType))
                .build()
        }

        httpClient.newCall(request).execute().use { resp ->
            if (resp.code == 401) {
                memoryAccessToken = null
                return DriveBackupResult(false, "Google Drive session expired. Tap Back Up again to refresh.")
            }
            if (!resp.isSuccessful) {
                return DriveBackupResult(false, "Google Drive backup failed (HTTP ${resp.code}).")
            }
            val resJson = JSONObject(resp.body?.string().orEmpty())
            val fileId = resJson.optString("id", existing?.id.orEmpty())
            val modifiedTime = resJson.optString("modifiedTime", "")
            val sizeBytes = resJson.optString("size", bytes.size.toString()).toLongOrNull() ?: bytes.size.toLong()
            val nowMs = System.currentTimeMillis()
            val current = getCachedAccount(context)
            saveAccountMetadata(
                context = context,
                name = current.name.ifBlank { "Google User" },
                email = current.email,
                photoUrl = current.photoUrl,
                fileId = fileId,
                backupMs = nowMs,
                sizeBytes = sizeBytes
            )
            val msg = if (existing != null) {
                "Updated your single Google Drive backup ($BACKUP_FILE_NAME)."
            } else {
                "Created your Google Drive backup ($BACKUP_FILE_NAME)."
            }
            return DriveBackupResult(
                ok = true,
                message = msg,
                fileId = fileId,
                modifiedTime = modifiedTime,
                sizeBytes = sizeBytes,
                updatedExisting = existing != null
            )
        }
    }

    /**
     * Downloads and returns the single backup file (`TigerBeats_Studio_Backup.json`) from Google Drive.
     * Must be called on a background thread.
     */
    fun restoreSingleBackup(
        context: Context,
        accessToken: String
    ): DriveRestoreResult {
        val existing = findSingleBackupFile(accessToken)
            ?: return DriveRestoreResult(false, "No $BACKUP_FILE_NAME backup found in your Google Drive yet.")
        val safeId = URLEncoder.encode(existing.id, "UTF-8")
        val req = Request.Builder()
            .url("$DRIVE_FILES_ENDPOINT/$safeId?alt=media")
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (resp.code == 401) {
                memoryAccessToken = null
                return DriveRestoreResult(false, "Google Drive session expired. Tap Restore again to refresh.")
            }
            if (!resp.isSuccessful) {
                return DriveRestoreResult(false, "Failed to download backup from Google Drive (HTTP ${resp.code}).")
            }
            val payloadBytes = readBoundedBytes(resp.body?.byteStream(), MAX_BACKUP_BYTES)
                ?: return DriveRestoreResult(false, "Google Drive backup file is empty or exceeds 2 MB.")
            val payload = String(payloadBytes, StandardCharsets.UTF_8)
            if (payload.isBlank()) {
                return DriveRestoreResult(false, "Google Drive backup file is empty.")
            }
            try {
                JSONObject(payload)
            } catch (_: Exception) {
                return DriveRestoreResult(false, "Google Drive backup file is corrupted (invalid JSON).")
            }
            val current = getCachedAccount(context)
            saveAccountMetadata(
                context = context,
                name = current.name.ifBlank { "Google User" },
                email = current.email,
                photoUrl = current.photoUrl,
                fileId = existing.id,
                sizeBytes = existing.sizeBytes
            )
            return DriveRestoreResult(
                ok = true,
                message = "Restored your studio & library backup from Google Drive.",
                payloadJson = payload,
                modifiedTime = existing.modifiedTime
            )
        }
    }

    private fun readBoundedBytes(stream: java.io.InputStream?, maxBytes: Int): ByteArray? {
        if (stream == null) return null
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) return null
            out.write(buf, 0, n)
        }
        return if (total == 0) null else out.toByteArray()
    }

    private fun friendlyAuthError(e: Throwable): String {
        val msg = e.message.orEmpty()
        return when {
            msg.contains("16:") || msg.contains("CANCELED", ignoreCase = true) ->
                "Google sign-in was cancelled."
            msg.contains("10:") || msg.contains("DEVELOPER_ERROR", ignoreCase = true) ->
                "Google OAuth needs Play Services sign-in configured on this device."
            msg.contains("7:") || msg.contains("NETWORK_ERROR", ignoreCase = true) ->
                "Network error while connecting to Google. Check your internet connection."
            else -> "Google sign-in failed: ${msg.ifBlank { "please try again." }}"
        }
    }
}
