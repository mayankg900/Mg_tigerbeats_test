package com.example

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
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
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Unified "One App, One Login" Google Sign-In manager backed by Jetpack Credential Manager
 * and Firebase Authentication (Google Sign-In exclusively).
 *
 * - Interactive sign-in uses `GetSignInWithGoogleOption` (single option per `GetCredentialRequest`).
 * - Silent startup sign-in uses `GetGoogleIdOption` (single option per `GetCredentialRequest`).
 * - Unwraps `ContextWrapper` recursively via `Context?.findActivity()` so Compose dialogs/sheets work safely.
 * - Resolves `R.string.default_web_client_id` directly from Google Services resources.
 * - Serializes interactive sign-in against silent auto sign-in and duplicate taps so Play Services
 *   never cancels an overlapping Credential Manager request.
 * - Syncs the single authenticated Google user into `GoogleDriveBackupManager` and clears everything
 *   inside `withContext(NonCancellable)` on sign-out.
 */
object FirebaseAuthManager {

    private const val TAG = "Auth"

    private val interactiveSignInInFlight = AtomicBoolean(false)
    @Volatile
    private var activeAutoSignInJob: Job? = null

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
     * Interactive "Sign in with Google" button flow using `GetSignInWithGoogleOption`.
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
                        onAuthError("Google sign-in completed without a Firebase user session.")
                    }
                } else {
                    onAuthError("Unexpected credential type returned by Google Sign-In.")
                }
            } catch (e: GetCredentialCancellationException) {
                Log.w(TAG, "Google Sign-In cancelled or dismissed: ${e.message}", e)
                onAuthCancelled()
            } catch (e: CancellationException) {
                throw e
            } catch (e: NoCredentialException) {
                Log.w(TAG, "No Google credentials available on device: ${e.message}", e)
                onAuthError("No Google account found on this device. Add a Google account in Android Settings and try again.")
            } catch (e: GetCredentialProviderConfigurationException) {
                Log.e(TAG, "Credential Manager provider unavailable: ${e.message}", e)
                onAuthError("Google Play Services Sign-In is unavailable on this device. Update Google Play Services and try again.")
            } catch (e: GetCredentialUnsupportedException) {
                Log.e(TAG, "Credential Manager unsupported on device: ${e.message}", e)
                onAuthError("Google Sign-In via Credential Manager is not supported on this device.")
            } catch (e: GetCredentialInterruptedException) {
                Log.w(TAG, "Google Sign-In interrupted: ${e.message}", e)
                onAuthError("Google Sign-In was interrupted. Please try again.")
            } catch (e: GetCredentialException) {
                Log.e(TAG, "Google Sign-In credential error (${e.type}): ${e.message}", e)
                onAuthError(friendlyCredentialError(e))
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

    private fun friendlyCredentialError(e: GetCredentialException): String {
        val msg = e.message.orEmpty()
        return when {
            msg.contains("NETWORK_ERROR", ignoreCase = true) || msg.contains("[7]") ->
                "Network error during Google Sign-In. Check your internet connection and try again."
            msg.contains("DEVELOPER_ERROR", ignoreCase = true) || msg.contains("[10]") || msg.contains("28436") ->
                "Google Sign-In app signature mismatch. Reinstall the debug build or register this APK's SHA-1 in Firebase."
            msg.contains("reauth", ignoreCase = true) || msg.contains("[16]") ->
                "Google account verification was interrupted. Please tap Sign in with Google again."
            msg.isNotBlank() -> "Google Sign-In failed: $msg"
            else -> "Google Sign-In failed. Please try again."
        }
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
