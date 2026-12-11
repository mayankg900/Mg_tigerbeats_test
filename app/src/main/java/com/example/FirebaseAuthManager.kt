package com.example

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.Companion.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

/**
 * Firebase Authentication via Jetpack Credential Manager (Google Sign-In exclusively).
 * - Interactive sign-in uses GetSignInWithGoogleOption (single option per GetCredentialRequest).
 * - Silent startup sign-in uses GetGoogleIdOption (single option per GetCredentialRequest).
 * - Sign-out tears down listeners & credential state inside NonCancellable before Firebase.auth.signOut().
 * - Resolves `default_web_client_id` dynamically so CI builds without `google-services.json` still compile cleanly.
 */
object FirebaseAuthManager {

    private const val TAG = "Auth"

    fun isFirebaseReady(context: Context): Boolean = try {
        val appCtx = context.applicationContext
        FirebaseApp.getApps(appCtx).isNotEmpty() || FirebaseApp.initializeApp(appCtx) != null
    } catch (_: Exception) {
        false
    }

    @SuppressLint("DiscouragedApi")
    internal fun resolveDefaultWebClientId(context: Context): String {
        val appCtx = context.applicationContext
        return try {
            val resId = appCtx.resources.getIdentifier(
                "default_web_client_id",
                "string",
                appCtx.packageName
            )
            if (resId != 0) appCtx.getString(resId).trim() else ""
        } catch (_: Exception) {
            ""
        }
    }

    fun currentUser(): FirebaseUser? = try {
        Firebase.auth.currentUser
    } catch (_: Exception) {
        null
    }

    /**
     * Silent auto sign-in for already-authorized Google accounts on app startup.
     */
    fun attemptAutoSignIn(
        activity: Activity,
        scope: CoroutineScope,
        onAuthSuccess: (FirebaseUser) -> Unit,
        onUnauthenticated: () -> Unit
    ) {
        if (!isFirebaseReady(activity)) {
            onUnauthenticated()
            return
        }
        val existing = currentUser()
        if (existing != null) {
            onAuthSuccess(existing)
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
     * Interactive "Sign in with Google" button flow using GetSignInWithGoogleOption.
     */
    fun onGoogleSignInClicked(
        activity: Activity,
        scope: CoroutineScope,
        onAuthSuccess: (FirebaseUser) -> Unit,
        onAuthError: (String) -> Unit,
        onAuthCancelled: () -> Unit = {}
    ) {
        if (!isFirebaseReady(activity)) {
            onAuthError("Firebase is not configured in this build (google-services.json missing).")
            return
        }
        val clientId = resolveDefaultWebClientId(activity)
        if (clientId.isBlank()) {
            onAuthError("Google Sign-In configuration missing: default_web_client_id not found.")
            return
        }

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
                        onAuthSuccess(user)
                    } else {
                        onAuthError("Google sign-in completed without a Firebase user session.")
                    }
                } else {
                    onAuthError("Unexpected credential type returned by Google Sign-In.")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: GetCredentialCancellationException) {
                Log.w(TAG, "Google Sign-In flow cancelled or dismissed: ${e.message}", e)
                onAuthCancelled()
            } catch (e: Exception) {
                Log.e(TAG, "Google Sign-In failed", e)
                onAuthError(e.localizedMessage ?: "Google Sign-In failed.")
            }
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
        val appCtx = context.applicationContext
        val credentialManager = CredentialManager.create(appCtx)
        scope.launch {
            withContext(NonCancellable) {
                try {
                    onBeforeSignOut()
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
