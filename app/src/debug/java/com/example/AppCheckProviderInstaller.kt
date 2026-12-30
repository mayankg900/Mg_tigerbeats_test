package com.example

import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory

private const val TAG = "AppCheckInit"
private const val DEBUG_TOKEN_EXTRA = "FIREBASE_APPCHECK_DEBUG_TOKEN"
private const val DEBUG_STORE_PREFIX = "com.google.firebase.appcheck.debug.store."
private const val DEBUG_SECRET_KEY = "com.google.firebase.appcheck.debug.DEBUG_SECRET"

@Volatile
private var debugTokenConfigured: Boolean = false

internal fun resolveAppCheckDebugToken(
    intentToken: String?,
    buildConfigToken: String?,
    persistedToken: String?
): String =
    when {
        !intentToken.isNullOrBlank() -> intentToken.trim()
        !buildConfigToken.isNullOrBlank() -> buildConfigToken.trim()
        !persistedToken.isNullOrBlank() -> persistedToken.trim()
        else -> ""
    }

internal fun installAppCheckProvider(context: Context, intent: Intent?) {
    val persistenceKey = FirebaseApp.getInstance().persistenceKey
    val prefs = context.getSharedPreferences(
        "$DEBUG_STORE_PREFIX$persistenceKey",
        Context.MODE_PRIVATE
    )
    val intentToken = intent?.getStringExtra(DEBUG_TOKEN_EXTRA)?.trim().orEmpty()
    val buildConfigToken = BuildConfig.FIREBASE_APPCHECK_DEBUG_TOKEN.trim()
    val persistedToken = prefs.getString(DEBUG_SECRET_KEY, null)?.trim().orEmpty()
    val resolvedToken = resolveAppCheckDebugToken(
        intentToken = intentToken,
        buildConfigToken = buildConfigToken,
        persistedToken = persistedToken
    )
    if (resolvedToken.isNotEmpty()) {
        // Synchronous commit() avoids a race before DebugAppCheckProviderFactory reads the secret.
        @Suppress("ApplySharedPref")
        prefs.edit()
            .putString(DEBUG_SECRET_KEY, resolvedToken)
            .commit()
        debugTokenConfigured = true
        val source = when {
            intentToken.isNotEmpty() -> "Intent extra"
            buildConfigToken.isNotEmpty() -> "BuildConfig"
            else -> "persisted prefs"
        }
        Log.d(TAG, "App Check debug secret configured from $source.")
    } else {
        Log.w(TAG, "No registered App Check debug token in Intent extra, BuildConfig, or prefs.")
    }

    FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
        DebugAppCheckProviderFactory.getInstance()
    )
    Log.d(TAG, "DebugAppCheckProviderFactory installed.")
}

internal fun inspectAppCheckProviderHint(context: Context, persistenceKey: String): AppCheckProviderHint {
    val prefs = context.getSharedPreferences("$DEBUG_STORE_PREFIX$persistenceKey", Context.MODE_PRIVATE)
    val hasSecret = !prefs.getString(DEBUG_SECRET_KEY, null).isNullOrEmpty() ||
        BuildConfig.FIREBASE_APPCHECK_DEBUG_TOKEN.isNotBlank()
    return AppCheckProviderHint(
        modeLabel = "Debug App Check",
        isDebugMissingIntentToken = !debugTokenConfigured && !hasSecret
    )
}
