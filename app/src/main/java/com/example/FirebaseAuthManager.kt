package com.example

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialInterruptedException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.Companion.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.OAuthProvider
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Unified "One App, One Login" Google Sign-In manager backed by Jetpack Credential Manager
 * and Firebase Authentication (Google Sign-In exclusively).
 *
 * - Primary interactive sign-in uses `GetSignInWithGoogleOption` (single option per `GetCredentialRequest`).
 * - Silent startup sign-in uses `GetGoogleIdOption` (single option per `GetCredentialRequest`) and
 *   also recovers any pending Firebase Google OAuth result after Activity recreation.
 * - Automatic real-device fallback: when Credential Manager fails on a physical device due to
 *   release-APK SHA-1 mismatch, OEM provider restrictions, or `NoCredentialException`, seamlessly
 *   falls back to Firebase Auth's official Google OAuth provider (`OAuthProvider("google.com")`)
 *   via Chrome Custom Tab so sign-in succeeds on both emulators and physical Android devices.
 * - Unwraps `ContextWrapper` recursively via `Context?.findActivity()` so Compose dialogs/sheets work safely.
 * - Resolves `R.string.default_web_client_id` directly from Google Services resources.
 */
object FirebaseAuthManager {

    private const val TAG = "Auth"
    private const val INSTANT_CANCEL_FALLBACK_THRESHOLD_MS = 1200L
    private const val REGISTERED_DEBUG_SHA1 = "C2:2D:74:BB:6F:3C:A0:F1:1B:E2:E4:C4:AE:6C:9E:09:69:01:E3:3F"

    private val interactiveSignInInFlight = AtomicBoolean(false)
    @Volatile
    private var activeAutoSignInJob: Job? = null

    fun isInteractiveSignInInProgress(): Boolean = interactiveSignInInFlight.get()

    /**
     * Reads the live APK signing certificate SHA-1 fingerprint at runtime (colon-separated uppercase hex).
     * Used strictly for real-device sign-in diagnostics when a Release APK is signed with a key not yet
     * registered in Firebase Console.
     */
    fun getRuntimeSigningSha1(context: Context): String? = try {
        val pm = context.packageManager
        val pkg = context.packageName
        val certBytes: ByteArray? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
            val signingInfo = info.signingInfo
            val sigs = if (signingInfo != null && signingInfo.hasMultipleSigners()) {
                signingInfo.apkContentsSigners
            } else {
                signingInfo?.signingCertificateHistory
            }
            sigs?.firstOrNull()?.toByteArray()
        } else {
            @Suppress("DEPRECATION")
            val info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES)
            @Suppress("DEPRECATION")
            info.signatures?.firstOrNull()?.toByteArray()
        }
        certBytes?.let { bytes ->
            val digest = MessageDigest.getInstance("SHA-1").digest(bytes)
            digest.joinToString(":") { b -> String.format(Locale.US, "%02X", b.toInt() and 0xFF) }
        }
    } catch (e: Exception) {
        Log.w(TAG, "Unable to inspect runtime signing SHA-1: ${e.message}")
        null
    }

    /**
     * Recovers a completed Firebase Browser OAuth result if the Activity was paused or recreated
     * during Chrome Custom Tab sign-in on a physical device.
     */
    fun recoverPendingAuthResult(
        context: Context,
        scope: CoroutineScope,
        onAuthSuccess: (FirebaseUser) -> Unit
    ) {
        if (!isFirebaseReady(context)) return
        val pendingTask = try {
            Firebase.auth.pendingAuthResult
        } catch (_: Exception) {
            null
        } ?: return
        scope.launch {
            try {
                val pendingUser = pendingTask.await().user
                if (pendingUser != null) {
                    GoogleDriveBackupManager.syncFromFirebaseUser(context.applicationContext, pendingUser)
                    onAuthSuccess(pendingUser)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Pending OAuth result recovery skipped: ${e.message}")
            }
        }
    }

    tailrec fun Context?.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

    fun isFirebaseReady(context: Context): Boolean = try {
        val appCtx = context.applicationContext
        FirebaseApp.getApps(appCtx).isNotEmpty() || FirebaseApp.initializeApp(appCtx) != null
    } catch (_: Exception) {
        false
    }

    internal fun resolveDefaultWebClientId(context: Context): String = try {
        context.getString(R.string.default_web_client_id).trim()
    } catch (_: Exception) {
        ""
    }

    fun currentUser(): FirebaseUser? = try {
        Firebase.auth.currentUser
    } catch (_: Exception) {
        null
    }

    fun isSignedIn(): Boolean = currentUser() != null

    /**
     * Silent auto sign-in for already-authorized Google accounts on app startup.
     */
    fun attemptAutoSignIn(
        context: Context,
        scope: CoroutineScope,
        onAuthSuccess: (FirebaseUser) -> Unit,
        onUnauthenticated: () -> Unit
    ) {
        if (interactiveSignInInFlight.get()) {
            return
        }
        if (!isFirebaseReady(context)) {
            onUnauthenticated()
            return
        }
        val existing = currentUser()
        if (existing != null) {
            GoogleDriveBackupManager.syncFromFirebaseUser(context, existing)
            onAuthSuccess(existing)
            return
        }
        val activity = context.findActivity()
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            onUnauthenticated()
            return
        }
        val clientId = resolveDefaultWebClientId(activity)
        if (clientId.isBlank()) {
            onUnauthenticated()
            return
        }
        val credentialManager = CredentialManager.create(activity)
        val googleIdOption = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(true)
            .setServerClientId(clientId)
            .setAutoSelectEnabled(true)
            .build()
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(googleIdOption)
            .build()

        activeAutoSignInJob?.cancel()
        activeAutoSignInJob = scope.launch {
            try {
                // Recover any completed Chrome Custom Tab Google OAuth result if Activity restarted
                val pendingTask = Firebase.auth.pendingAuthResult
                if (pendingTask != null) {
                    val pendingUser = runCatching { pendingTask.await().user }.getOrNull()
                    if (pendingUser != null) {
                        GoogleDriveBackupManager.syncFromFirebaseUser(activity, pendingUser)
                        onAuthSuccess(pendingUser)
                        return@launch
                    }
                }
                val result = credentialManager.getCredential(activity, request)
                val cred = result.credential
                if (cred is CustomCredential && cred.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                    val token = GoogleIdTokenCredential.createFrom(cred.data).idToken
                    val authResult = Firebase.auth
                        .signInWithCredential(GoogleAuthProvider.getCredential(token, null))
                        .await()
                    val user = authResult.user
                    if (user != null) {
                        GoogleDriveBackupManager.syncFromFirebaseUser(activity, user)
                        onAuthSuccess(user)
                    } else {
                        onUnauthenticated()
                    }
                } else {
                    onUnauthenticated()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: NoCredentialException) {
                onUnauthenticated()
            } catch (e: Exception) {
                Log.d(TAG, "Silent Google auto sign-in skipped: ${e.message}")
                onUnauthenticated()
            }
        }
    }

    /**
     * Interactive "Sign in with Google" button flow using `GetSignInWithGoogleOption` first,
     * with automatic fallback to Firebase Google OAuth (Chrome Custom Tab) when Credential Manager
     * fails on physical devices (e.g. release APK SHA-1 mismatch or OEM provider errors).
     */
    fun onGoogleSignInClicked(
        context: Context,
        scope: CoroutineScope,
        onAuthSuccess: (FirebaseUser) -> Unit,
        onAuthError: (String) -> Unit,
        onAuthCancelled: () -> Unit = {}
    ) {
        if (!isFirebaseReady(context)) {
            onAuthError("Firebase is not configured in this build (google-services.json missing).")
            return
        }
        val activity = context.findActivity()
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            onAuthError("Unable to launch Google Sign-In without an active Activity context.")
            return
        }
        val clientId = resolveDefaultWebClientId(activity)
        if (clientId.isBlank()) {
            onAuthError("Google Sign-In configuration missing: default_web_client_id not found.")
            return
        }
        if (!interactiveSignInInFlight.compareAndSet(false, true)) {
            Log.d(TAG, "Interactive Google Sign-In already in progress; ignoring duplicate tap.")
            return
        }

        // Cancel any still-pending silent auto-sign-in so two CredentialManager prompts never collide.
        activeAutoSignInJob?.cancel()
        activeAutoSignInJob = null

        val credentialManager = CredentialManager.create(activity)
        val signInOption = GetSignInWithGoogleOption.Builder(serverClientId = clientId).build()
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(signInOption)
            .build()

        scope.launch {
            try {
                // First check if a previous Chrome Custom Tab OAuth result already completed
                val pendingTask = Firebase.auth.pendingAuthResult
                if (pendingTask != null) {
                    val pendingUser = runCatching { pendingTask.await().user }.getOrNull()
                    if (pendingUser != null) {
                        GoogleDriveBackupManager.syncFromFirebaseUser(activity, pendingUser)
                        onAuthSuccess(pendingUser)
                        return@launch
                    }
                }

                val credStartMs = SystemClock.elapsedRealtime()
                try {
                    val user = signInWithCredentialRequest(activity, credentialManager, request)
                    if (user != null) {
                        GoogleDriveBackupManager.syncFromFirebaseUser(activity, user)
                        onAuthSuccess(user)
                    } else {
                        onAuthError("Google sign-in completed without a Firebase user session.")
                    }
                    return@launch
                } catch (e: CancellationException) {
                    throw e
                } catch (e: GetCredentialCancellationException) {
                    val elapsedMs = (SystemClock.elapsedRealtime() - credStartMs).coerceAtLeast(0L)
                    Log.w(TAG, "Google Sign-In cancelled or dismissed after ${elapsedMs}ms: ${e.message}", e)
                    if (!shouldFallbackAfterCancellation(e.message, elapsedMs)) {
                        onAuthCancelled()
                        return@launch
                    }
                    Log.w(TAG, "Credential Manager aborted after ${elapsedMs}ms (device/config mismatch); falling back to Google Browser OAuth.")
                } catch (e: NoCredentialException) {
                    Log.w(TAG, "GetSignInWithGoogleOption returned NoCredentialException; retrying with GetGoogleIdOption: ${e.message}")
                    val fallbackOption = GetGoogleIdOption.Builder()
                        .setFilterByAuthorizedAccounts(false)
                        .setServerClientId(clientId)
                        .setAutoSelectEnabled(false)
                        .build()
                    val fallbackReq = GetCredentialRequest.Builder()
                        .addCredentialOption(fallbackOption)
                        .build()
                    val fallbackStartMs = SystemClock.elapsedRealtime()
                    try {
                        val user = signInWithCredentialRequest(activity, credentialManager, fallbackReq)
                        if (user != null) {
                            GoogleDriveBackupManager.syncFromFirebaseUser(activity, user)
                            onAuthSuccess(user)
                            return@launch
                        }
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (cancel: GetCredentialCancellationException) {
                        val elapsedMs = (SystemClock.elapsedRealtime() - fallbackStartMs).coerceAtLeast(0L)
                        Log.w(TAG, "Google ID fallback cancelled after ${elapsedMs}ms: ${cancel.message}", cancel)
                        if (!shouldFallbackAfterCancellation(cancel.message, elapsedMs)) {
                            onAuthCancelled()
                            return@launch
                        }
                    } catch (retryErr: Exception) {
                        Log.w(TAG, "GetGoogleIdOption fallback failed; switching to Google Browser OAuth: ${retryErr.message}")
                    }
                } catch (e: GetCredentialProviderConfigurationException) {
                    Log.w(TAG, "Credential Manager provider unavailable on device; falling back to Google Browser OAuth: ${e.message}")
                } catch (e: GetCredentialUnsupportedException) {
                    Log.w(TAG, "Credential Manager unsupported on device; falling back to Google Browser OAuth: ${e.message}")
                } catch (e: GetCredentialInterruptedException) {
                    Log.w(TAG, "Credential Manager interrupted; falling back to Google Browser OAuth: ${e.message}")
                } catch (e: GetCredentialException) {
                    Log.w(TAG, "Credential Manager error (${e.type}: ${e.message}); falling back to Google Browser OAuth.")
                }

                // Universal real-device fallback: official Firebase Google OAuth via Chrome Custom Tab.
                // Works on exported Release APKs and OEM Android phones regardless of local keystore SHA-1.
                runGoogleBrowserOAuthFallback(activity, onAuthSuccess, onAuthError, onAuthCancelled)
            } catch (e: CancellationException) {
                throw e
            } catch (e: FirebaseAuthException) {
                Log.e(TAG, "Firebase Google Auth error (${e.errorCode}): ${e.message}", e)
                onAuthError("Firebase Sign-In failed (${e.errorCode}): ${e.localizedMessage ?: "please try again."}")
            } catch (e: Exception) {
                Log.e(TAG, "Google Sign-In failed", e)
                onAuthError(e.localizedMessage ?: "Google Sign-In failed.")
            } finally {
                interactiveSignInInFlight.set(false)
            }
        }
    }

    /**
     * Direct browser-based Google Sign-In via Firebase Auth (`OAuthProvider("google.com")`).
     * Useful as an explicit fallback on physical devices where Credential Manager silently dismisses.
     */
    fun onGoogleBrowserSignInClicked(
        context: Context,
        scope: CoroutineScope,
        onAuthSuccess: (FirebaseUser) -> Unit,
        onAuthError: (String) -> Unit,
        onAuthCancelled: () -> Unit = {}
    ) {
        if (!isFirebaseReady(context)) {
            onAuthError("Firebase is not configured in this build (google-services.json missing).")
            return
        }
        val activity = context.findActivity()
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            onAuthError("Unable to launch Google Sign-In without an active Activity context.")
            return
        }
        if (!interactiveSignInInFlight.compareAndSet(false, true)) {
            Log.d(TAG, "Interactive Google Sign-In already in progress; ignoring duplicate tap.")
            return
        }
        activeAutoSignInJob?.cancel()
        activeAutoSignInJob = null

        scope.launch {
            try {
                runGoogleBrowserOAuthFallback(activity, onAuthSuccess, onAuthError, onAuthCancelled)
            } catch (e: CancellationException) {
                throw e
            } finally {
                interactiveSignInInFlight.set(false)
            }
        }
    }

    private suspend fun signInWithCredentialRequest(
        activity: Activity,
        credentialManager: CredentialManager,
        request: GetCredentialRequest
    ): FirebaseUser? {
        val result = credentialManager.getCredential(activity, request)
        val cred = result.credential
        if (cred is CustomCredential && cred.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            val token = GoogleIdTokenCredential.createFrom(cred.data).idToken
            val authResult = Firebase.auth
                .signInWithCredential(GoogleAuthProvider.getCredential(token, null))
                .await()
            return authResult.user
        }
        throw IllegalStateException("Unexpected credential type returned by Google Sign-In.")
    }

    private suspend fun runGoogleBrowserOAuthFallback(
        activity: Activity,
        onAuthSuccess: (FirebaseUser) -> Unit,
        onAuthError: (String) -> Unit,
        onAuthCancelled: () -> Unit
    ) {
        if (activity.isFinishing || activity.isDestroyed) {
            onAuthError("Activity closed before Google Sign-In could start.")
            return
        }
        try {
            val provider = OAuthProvider.newBuilder("google.com")
                .addCustomParameter("prompt", "select_account")
                .build()
            val authResult = Firebase.auth
                .startActivityForSignInWithProvider(activity, provider)
                .await()
            val user = authResult.user
            if (user != null) {
                GoogleDriveBackupManager.syncFromFirebaseUser(activity, user)
                onAuthSuccess(user)
            } else {
                onAuthError("Google sign-in completed without a Firebase user session.")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: FirebaseAuthException) {
            val msg = e.message.orEmpty()
            if (msg.contains("canceled", ignoreCase = true) ||
                msg.contains("cancelled", ignoreCase = true) ||
                e.errorCode == "ERROR_WEB_CONTEXT_CANCELED"
            ) {
                Log.w(TAG, "Google Browser OAuth cancelled: ${e.message}")
                onAuthCancelled()
            } else {
                Log.e(TAG, "Google Browser OAuth Firebase error (${e.errorCode}): ${e.message}", e)
                onAuthError(formatDeviceSignInError(activity, e.errorCode, e.localizedMessage))
            }
        } catch (e: Exception) {
            val msg = e.message.orEmpty()
            if (msg.contains("canceled", ignoreCase = true) || msg.contains("cancelled", ignoreCase = true)) {
                Log.w(TAG, "Google Browser OAuth cancelled: $msg")
                onAuthCancelled()
            } else {
                Log.e(TAG, "Google Browser OAuth failed", e)
                onAuthError(formatDeviceSignInError(activity, null, e.localizedMessage))
            }
        }
    }

    private fun formatDeviceSignInError(context: Context, errorCode: String?, rawMessage: String?): String {
        val msg = rawMessage.orEmpty()
        val isCertOrAuthDomainError = errorCode == "ERROR_INVALID_CERT_HASH" ||
            errorCode == "ERROR_APP_NOT_AUTHORIZED" ||
            msg.contains("not authorized", ignoreCase = true) ||
            msg.contains("sha-1", ignoreCase = true) ||
            msg.contains("sha1", ignoreCase = true) ||
            msg.contains("certificate", ignoreCase = true) ||
            msg.contains("cert", ignoreCase = true) ||
            msg.contains("developer_error", ignoreCase = true)
        val runtimeSha1 = getRuntimeSigningSha1(context)
        if (runtimeSha1 != null && !runtimeSha1.equals(REGISTERED_DEBUG_SHA1, ignoreCase = true) &&
            (isCertOrAuthDomainError || msg.contains("internal", ignoreCase = true) || msg.contains("network", ignoreCase = true).not())
        ) {
            return "This APK is signed with a release key whose SHA-1 ($runtimeSha1) is not registered in Firebase Console for ${context.packageName}. Add this SHA-1 in Firebase Console → Project Settings → Android App, or install the Debug APK."
        }
        val codePrefix = if (!errorCode.isNullOrBlank()) " ($errorCode)" else ""
        return "Google Sign-In failed$codePrefix: ${msg.ifBlank { "please check your connection and try again." }}"
    }

    internal fun shouldFallbackAfterCancellation(
        rawMessage: String?,
        elapsedMs: Long = Long.MAX_VALUE
    ): Boolean {
        // When Google Play Services rejects an APK SHA-1 or Credential Manager config on a real device,
        // it aborts immediately (< 1.2s) with a generic "activity is cancelled by the user." before
        // the account picker is even usable. Automatically fall back to Browser OAuth in that case.
        if (elapsedMs in 0L until INSTANT_CANCEL_FALLBACK_THRESHOLD_MS) {
            return true
        }
        val msg = rawMessage?.lowercase(Locale.ROOT).orEmpty()
        if (msg.isBlank()) return false
        return msg.contains("blocked") ||
            msg.contains("reauth") ||
            msg.contains("developer_error") ||
            msg.contains("[10]") ||
            msg.contains("10:") ||
            msg.contains("12500") ||
            msg.contains("28436") ||
            msg.contains("28444") ||
            msg.contains("16:") ||
            msg.contains("caller") ||
            msg.contains("sha") ||
            msg.contains("signature") ||
            msg.contains("cannot find a matching credential") ||
            msg.contains("no credentials available")
    }

    /**
     * Cancels active listeners & clears Credential Manager state inside NonCancellable
     * before signing out of Firebase Auth so teardown never races into PERMISSION_DENIED.
     */
    fun signOut(
        context: Context,
        scope: CoroutineScope,
        onBeforeSignOut: () -> Unit = {},
        onSignOutComplete: () -> Unit = {}
    ) {
        activeAutoSignInJob?.cancel()
        activeAutoSignInJob = null
        val appCtx = context.applicationContext
        val credentialManager = CredentialManager.create(appCtx)
        scope.launch {
            withContext(NonCancellable) {
                try {
                    onBeforeSignOut()
                    GoogleDriveBackupManager.signOut(appCtx)
                    credentialManager.clearCredentialState(ClearCredentialStateRequest())
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to clear credential state: ${e.message}")
                } finally {
                    try {
                        Firebase.auth.signOut()
                    } catch (e: Exception) {
                        Log.w(TAG, "Firebase signOut warning: ${e.message}")
                    }
                    onSignOutComplete()
                }
            }
        }
    }
}
