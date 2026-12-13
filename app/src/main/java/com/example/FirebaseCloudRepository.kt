package com.example

import android.annotation.SuppressLint
import android.content.Context
import androidx.annotation.Keep
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

@Keep
@IgnoreExtraProperties
data class UserStudioProfile(
    @DocumentId val id: String = "",
    val userId: String = "",
    val displayName: String = "",
    val email: String? = null,
    val photoUrl: String? = null,
    val activeTheme: String = "obsidian-fury",
    val listeningProfile: String = "dolby_cinema",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class StudioCloudBackup(
    @DocumentId val id: String = "",
    val userId: String = "",
    val title: String = "Primary Studio Backup",
    val activeTheme: String = "obsidian-fury",
    val listeningProfile: String = "dolby_cinema",
    val favoriteCount: Long = 0L,
    val playlistCount: Long = 0L,
    val payload: String = "{}",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class StudioPreset(
    @DocumentId val id: String = "",
    val userId: String = "",
    val name: String = "",
    val profileId: String = "dolby_cinema",
    val bass: Long = 0L,
    val treble: Long = 0L,
    val spatial: Long = 800L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

/**
 * Authenticated Cloud Firestore repository scoped strictly to the provisioned enterprise
 * database ID (`firestore_database_id`) and the signed-in Google user's UID.
 */
class FirebaseCloudRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(resolveFirestoreDatabaseId(context))
    )

    private val backupSyncInFlight = AtomicBoolean(false)
    @Volatile private var knownBackupDocExistsUid: String? = null
    @Volatile private var knownProfileDocExistsUid: String? = null

    private fun requireUserId(): String {
        val uid = auth.currentUser?.uid
        if (uid.isNullOrBlank()) {
            throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
        }
        return uid
    }

    private fun sanitizeId(raw: String): String {
        val cleaned = raw.trim().replace(Regex("[^a-zA-Z0-9_\\-]"), "_").take(128)
        return cleaned.ifBlank { DEFAULT_BACKUP_DOC_ID }
    }

    /**
     * Creates or updates `/users/{uid}` while preserving immutable `userId` and `createdAt`.
     */
    suspend fun upsertUserProfile(
        displayName: String,
        email: String?,
        photoUrl: String?,
        activeTheme: String,
        listeningProfile: String
    ): Result<Unit> {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, "users/unauthenticated")
            return Result.failure(e)
        }
        val path = "users/$uid"
        return try {
            val safeName = displayName.trim().ifBlank { "Studio Producer" }.take(80)
            val safeEmail = email?.trim()?.takeIf { it.isNotBlank() }?.take(120)
            val safePhoto = photoUrl?.trim()?.takeIf { it.startsWith("https://", ignoreCase = true) }?.take(500)
            val safeTheme = activeTheme.trim().ifBlank { "obsidian-fury" }.take(40)
            val safeProfile = listeningProfile.trim().ifBlank { "dolby_cinema" }.take(40)

            val docRef = db.collection("users").document(uid)
            val updates = mapOf<String, Any?>(
                "displayName" to safeName,
                "email" to safeEmail,
                "photoUrl" to safePhoto,
                "activeTheme" to safeTheme,
                "listeningProfile" to safeProfile,
                "updatedAt" to FieldValue.serverTimestamp()
            ).filterValues { it != null }
            val createPayload = mapOf<String, Any?>(
                "userId" to uid,
                "displayName" to safeName,
                "email" to safeEmail,
                "photoUrl" to safePhoto,
                "activeTheme" to safeTheme,
                "listeningProfile" to safeProfile,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            ).filterValues { it != null }

            if (knownProfileDocExistsUid == uid) {
                try {
                    @Suppress("UNCHECKED_CAST")
                    docRef.update(updates as Map<String, Any>).await()
                } catch (e: FirebaseFirestoreException) {
                    if (e.code == FirebaseFirestoreException.Code.NOT_FOUND) {
                        @Suppress("UNCHECKED_CAST")
                        docRef.set(createPayload as Map<String, Any>).await()
                    } else throw e
                }
            } else {
                val existingSnap = docRef.get().await()
                if (existingSnap.exists()) {
                    @Suppress("UNCHECKED_CAST")
                    docRef.update(updates as Map<String, Any>).await()
                } else {
                    @Suppress("UNCHECKED_CAST")
                    docRef.set(createPayload as Map<String, Any>).await()
                }
                knownProfileDocExistsUid = uid
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    /**
     * Creates or updates `/users/{uid}/backups/primary` with bounded fields and immutable `createdAt`.
     */
    suspend fun saveCloudBackup(
        payloadJson: String,
        activeTheme: String,
        listeningProfile: String,
        favoriteCount: Int,
        playlistCount: Int,
        title: String = "TigerBeats Cloud Sync"
    ): Result<StudioCloudBackup> {
        if (!backupSyncInFlight.compareAndSet(false, true)) {
            return Result.failure(IllegalStateException("A Firebase Cloud sync is already in progress."))
        }
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            backupSyncInFlight.set(false)
            handleFirestoreError(e, OperationType.WRITE, "users/unauthenticated/backups/$DEFAULT_BACKUP_DOC_ID")
            return Result.failure(e)
        }
        val path = "users/$uid/backups/$DEFAULT_BACKUP_DOC_ID"
        return try {
            val compactedPayload = compactBackupPayload(payloadJson, MAX_BACKUP_CHARS)
            require(compactedPayload.length in 2..MAX_BACKUP_CHARS) {
                "Backup payload must be between 2 and $MAX_BACKUP_CHARS characters."
            }
            val safeTitle = title.trim().ifBlank { "TigerBeats Cloud Sync" }.take(100)
            val safeTheme = activeTheme.trim().ifBlank { "obsidian-fury" }.take(40)
            val safeProfile = listeningProfile.trim().ifBlank { "armaco_reference" }.take(40)
            val safeFavs = favoriteCount.coerceIn(0, 5000).toLong()
            val safePlaylists = playlistCount.coerceIn(0, 500).toLong()

            val docRef = db.collection("users").document(uid)
                .collection("backups").document(DEFAULT_BACKUP_DOC_ID)
            val updates = mapOf<String, Any>(
                "title" to safeTitle,
                "activeTheme" to safeTheme,
                "listeningProfile" to safeProfile,
                "favoriteCount" to safeFavs,
                "playlistCount" to safePlaylists,
                "payload" to compactedPayload,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            val createPayload = mapOf<String, Any>(
                "userId" to uid,
                "title" to safeTitle,
                "activeTheme" to safeTheme,
                "listeningProfile" to safeProfile,
                "favoriteCount" to safeFavs,
                "playlistCount" to safePlaylists,
                "payload" to compactedPayload,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )

            if (knownBackupDocExistsUid == uid) {
                try {
                    docRef.update(updates).await()
                } catch (e: FirebaseFirestoreException) {
                    if (e.code == FirebaseFirestoreException.Code.NOT_FOUND) {
                        docRef.set(createPayload).await()
                    } else throw e
                }
            } else {
                val existingSnap = docRef.get().await()
                if (existingSnap.exists()) {
                    docRef.update(updates).await()
                } else {
                    docRef.set(createPayload).await()
                }
                knownBackupDocExistsUid = uid
            }
            val nowTs = Timestamp.now()
            val saved = StudioCloudBackup(
                id = DEFAULT_BACKUP_DOC_ID,
                userId = uid,
                title = safeTitle,
                activeTheme = safeTheme,
                listeningProfile = safeProfile,
                favoriteCount = safeFavs,
                playlistCount = safePlaylists,
                payload = compactedPayload,
                createdAt = nowTs,
                updatedAt = nowTs
            )
            Result.success(saved)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        } finally {
            backupSyncInFlight.set(false)
        }
    }

    /**
     * Reads `/users/{uid}/backups/primary` for the signed-in user.
     */
    suspend fun loadCloudBackup(): Result<StudioCloudBackup?> {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, "users/unauthenticated/backups/$DEFAULT_BACKUP_DOC_ID")
            return Result.failure(e)
        }
        val path = "users/$uid/backups/$DEFAULT_BACKUP_DOC_ID"
        return try {
            val snap = db.collection("users").document(uid)
                .collection("backups").document(DEFAULT_BACKUP_DOC_ID)
                .get()
                .await()
            if (!snap.exists()) {
                Result.success(null)
            } else {
                val backup = snap.toObject(
                    StudioCloudBackup::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                )
                Result.success(backup)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            Result.failure(e)
        }
    }

    /**
     * Real-time observer for `/users/{userId}/backups/primary` using first-party snapshots() Flow.
     */
    fun observePrimaryBackup(userId: String): Flow<StudioCloudBackup?> = flow {
        val uid = requireUserId()
        check(uid == userId) { "Signed-in user changed; refusing cross-user observation." }
        val path = "users/$uid/backups/$DEFAULT_BACKUP_DOC_ID"
        emitAll(
            db.collection("users").document(uid)
                .collection("backups").document(DEFAULT_BACKUP_DOC_ID)
                .snapshots()
                .map { snap ->
                    if (!snap.exists()) null
                    else snap.toObject(
                        StudioCloudBackup::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val toLog = firestoreError ?: (error as? Exception)
                    if (toLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(toLog, OperationType.GET, path)
                    }
                    throw error
                }
        )
    }

    /**
     * Saves or updates a custom DSP preset under `/users/{uid}/presets/{presetId}`.
     */
    suspend fun savePreset(
        presetId: String,
        name: String,
        profileId: String,
        bass: Int,
        treble: Int,
        spatial: Int
    ): Result<Unit> {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, "users/unauthenticated/presets")
            return Result.failure(e)
        }
        val safeId = sanitizeId(presetId)
        val path = "users/$uid/presets/$safeId"
        return try {
            val safeName = name.trim().ifBlank { "Custom Preset" }.take(80)
            val safeProfile = profileId.trim().ifBlank { "dolby_cinema" }.take(40)
            val safeBass = bass.coerceIn(-1000, 1000).toLong()
            val safeTreble = treble.coerceIn(-1000, 1000).toLong()
            val safeSpatial = spatial.coerceIn(0, 1000).toLong()

            val docRef = db.collection("users").document(uid)
                .collection("presets").document(safeId)
            val existingSnap = docRef.get().await()
            if (existingSnap.exists()) {
                docRef.update(
                    mapOf(
                        "name" to safeName,
                        "profileId" to safeProfile,
                        "bass" to safeBass,
                        "treble" to safeTreble,
                        "spatial" to safeSpatial,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            } else {
                docRef.set(
                    mapOf(
                        "userId" to uid,
                        "name" to safeName,
                        "profileId" to safeProfile,
                        "bass" to safeBass,
                        "treble" to safeTreble,
                        "spatial" to safeSpatial,
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    /**
     * Lists `/users/{uid}/presets` sorted newest-first using ServerTimestampBehavior.ESTIMATE.
     */
    suspend fun listPresets(): Result<List<StudioPreset>> {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, "users/unauthenticated/presets")
            return Result.failure(e)
        }
        val path = "users/$uid/presets"
        return try {
            val snap = db.collection("users").document(uid)
                .collection("presets")
                .get()
                .await()
            val items = snap.toObjects(
                StudioPreset::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            ).sortedByDescending { it.updatedAt ?: it.createdAt ?: Timestamp(0, 0) }
            Result.success(items)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, path)
            Result.failure(e)
        }
    }

    suspend fun deletePreset(presetId: String): Result<Unit> {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, "users/unauthenticated/presets/$presetId")
            return Result.failure(e)
        }
        val safeId = sanitizeId(presetId)
        val path = "users/$uid/presets/$safeId"
        return try {
            db.collection("users").document(uid)
                .collection("presets").document(safeId)
                .delete()
                .await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    companion object {
        const val DEFAULT_BACKUP_DOC_ID = "primary"
        const val MAX_BACKUP_CHARS = 400_000

        @SuppressLint("DiscouragedApi")
        internal fun resolveFirestoreDatabaseId(context: Context): String = try {
            val appCtx = context.applicationContext
            val resId = appCtx.resources.getIdentifier(
                "firestore_database_id",
                "string",
                appCtx.packageName
            )
            if (resId != 0) {
                appCtx.getString(resId).trim().ifBlank { "(default)" }
            } else {
                "(default)"
            }
        } catch (_: Exception) {
            "(default)"
        }

        fun presetsToJson(presets: List<StudioPreset>): String {
            val arr = JSONArray()
            for (p in presets) {
                arr.put(
                    JSONObject()
                        .put("id", p.id)
                        .put("name", p.name)
                        .put("profileId", p.profileId)
                        .put("bass", p.bass)
                        .put("treble", p.treble)
                        .put("spatial", p.spatial)
                        .put("updatedAtMs", (p.updatedAt ?: p.createdAt)?.toDate()?.time ?: 0L)
                )
            }
            return arr.toString()
        }

        /**
         * Deterministically compacts an oversized backup JSON payload so it always fits within
         * the Firestore security rule limit (`maxChars`, default 400,000 chars) while preserving
         * valid JSON and user-critical data (profile, theme, favorites, playlists).
         */
        fun compactBackupPayload(rawJson: String, maxChars: Int = MAX_BACKUP_CHARS): String {
            val trimmed = rawJson.trim()
            if (trimmed.length <= maxChars) return trimmed
            val root = try {
                JSONObject(trimmed)
            } catch (_: Exception) {
                return trimmed.take(maxChars)
            }

            fun trimArray(obj: JSONObject?, key: String, keepCount: Int) {
                val arr = obj?.optJSONArray(key) ?: return
                if (arr.length() <= keepCount) return
                val compact = JSONArray()
                for (i in 0 until keepCount) {
                    compact.put(arr.get(i))
                }
                obj.put(key, compact)
            }

            val lib = root.optJSONObject("library")
            if (lib != null) {
                // Step 1: Drop bulky transient caches & trim recent history
                lib.remove("deviceSongsCache")
                lib.remove("waveformCache")
                lib.remove("cachedArtwork")
                trimArray(lib, "recent", 60)
                trimArray(lib, "history", 40)
                trimArray(lib, "queue", 50)
                if (root.toString().length <= maxChars) return root.toString()

                // Step 2: Strip inline base64 artwork thumbnails inside track items if present
                for (listKey in listOf("recent", "favorites", "history", "queue")) {
                    val arr = lib.optJSONArray(listKey) ?: continue
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i) ?: continue
                        val art = item.optString("artwork", "")
                        if (art.startsWith("data:") && art.length > 512) item.remove("artwork")
                        val thumb = item.optString("thumb", "")
                        if (thumb.startsWith("data:") && thumb.length > 512) item.remove("thumb")
                    }
                }
                if (root.toString().length <= maxChars) return root.toString()

                // Step 3: Progressively trim recent/history/queue further
                trimArray(lib, "recent", 15)
                trimArray(lib, "history", 10)
                trimArray(lib, "queue", 15)
                if (root.toString().length <= maxChars) return root.toString()

                lib.remove("recent")
                lib.remove("history")
                lib.remove("queue")
                if (root.toString().length <= maxChars) return root.toString()

                // Step 4: Bound favorites & playlist tracks as last resort while keeping JSON valid
                for (cap in listOf(400, 150, 50)) {
                    trimArray(lib, "favorites", cap)
                    val playlists = lib.optJSONArray("playlists")
                    if (playlists != null) {
                        for (i in 0 until playlists.length()) {
                            val pl = playlists.optJSONObject(i) ?: continue
                            trimArray(pl, "tracks", cap / 2)
                        }
                    }
                    val candidate = root.toString()
                    if (candidate.length <= maxChars) return candidate
                }
            }

            // Final minimal valid JSON fallback keeping essential metadata
            val minimal = JSONObject()
                .put("version", root.optInt("version", 1))
                .put("compacted", true)
                .put("theme", root.optString("theme", "obsidian-fury-armaco"))
            root.optJSONObject("profile")?.let { minimal.put("profile", it) }
            val result = minimal.toString()
            return if (result.length <= maxChars) result else "{\"compacted\":true}"
        }
    }
}
