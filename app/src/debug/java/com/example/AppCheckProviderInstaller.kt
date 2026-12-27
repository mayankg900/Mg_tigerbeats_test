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
private var debugTokenFromIntentSeen: Boolean = false

internal fun installAppCheckProvider(context: Context, intent: Intent?) {
    val persistenceKey = FirebaseApp.getInstance().persistenceKey
    val prefs = context.getSharedPreferences(
        "$DEBUG_STORE_PREFIX$persistenceKey",
        Context.MODE_PRIVATE
    )
    val debugToken = intent?.getStringExtra(DEBUG_TOKEN_EXTRA)
    if (!debugToken.isNullOrEmpty()) {
        // Synchronous commit() avoids a race before DebugAppCheckProviderFactory reads the secret.
        @Suppress("ApplySharedPref")
        prefs.edit()
            .putString(DEBUG_SECRET_KEY, debugToken)
            .commit()
        debugTokenFromIntentSeen = true
        Log.d(TAG, "App Check debug secret configured successfully.")
    } else if (prefs.getString(DEBUG_SECRET_KEY, null).isNullOrEmpty()) {
        Log.w(TAG, "No registered App Check debug token in Intent extra or prefs.")
    } else {
        Log.d(TAG, "Using persisted App Check debug secret.")
    }

    FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
        DebugAppCheckProviderFactory.getInstance()
    )
    Log.d(TAG, "DebugAppCheckProviderFactory installed.")
}

internal fun inspectAppCheckProviderHint(context: Context, persistenceKey: String): AppCheckProviderHint {
    val prefs = context.getSharedPreferences("$DEBUG_STORE_PREFIX$persistenceKey", Context.MODE_PRIVATE)
    val hasSecret = !prefs.getString(DEBUG_SECRET_KEY, null).isNullOrEmpty()
    return AppCheckProviderHint(
        modeLabel = "Debug App Check",
        isDebugMissingIntentToken = !debugTokenFromIntentSeen && !hasSecret
    )
}
