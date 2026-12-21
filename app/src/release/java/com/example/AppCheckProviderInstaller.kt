package com.example

import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.recaptcha.RecaptchaAppCheckProviderFactory

private const val TAG = "AppCheckInit"

internal fun installAppCheckProvider(context: Context, @Suppress("UNUSED_PARAMETER") intent: Intent?) {
    val siteKey = try {
        context.getString(R.string.recaptcha_site_key).trim()
    } catch (_: Exception) {
        ""
    }
    if (siteKey.isNotBlank()) {
        FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
            RecaptchaAppCheckProviderFactory.getInstance(siteKey)
        )
        Log.d(TAG, "RecaptchaAppCheckProviderFactory installed.")
    } else {
        Log.e(TAG, "recaptcha_site_key resource string is blank.")
    }
}
