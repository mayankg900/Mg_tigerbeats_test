package com.example

import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.firebase.FirebaseApp

private const val TAG = "AppCheckInit"

/**
 * Configures Firebase App Check before UI initialization or any Firebase AI Logic calls.
 * Debug builds install DebugAppCheckProviderFactory via src/debug; release builds install
 * RecaptchaAppCheckProviderFactory via src/release (keeping debug App Check out of release APKs).
 */
fun configureAppCheck(context: Context, intent: Intent?) {
    try {
        if (FirebaseApp.getApps(context).isEmpty()) {
            val initialized = FirebaseApp.initializeApp(context)
            if (initialized == null) {
                Log.w(TAG, "Firebase is not configured in this build; skipping App Check setup.")
                return
            }
        }
        installAppCheckProvider(context, intent)
    } catch (e: Exception) {
        Log.e(TAG, "Failed to initialize Firebase App Check", e)
    }
}
