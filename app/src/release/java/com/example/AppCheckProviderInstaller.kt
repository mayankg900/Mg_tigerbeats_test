package com.example

import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.recaptcha.RecaptchaAppCheckProviderFactory

private const val TAG = "AppCheckInit"
private const val PENDING_PLACEHOLDER = "recaptcha-site-key-pending-publish"

internal fun installAppCheckProvider(context: Context, @Suppress("UNUSED_PARAMETER") intent: Intent?) {
    val siteKey = readRecaptchaSiteKey(context)
    if (siteKey.isNotBlank() && siteKey != PENDING_PLACEHOLDER) {
        FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
            RecaptchaAppCheckProviderFactory.getInstance(siteKey)
        )
        Log.d(TAG, "RecaptchaAppCheckProviderFactory installed.")
    } else if (siteKey == PENDING_PLACEHOLDER) {
        Log.w(TAG, "recaptcha_site_key is pending publish placeholder.")
    } else {
        Log.e(TAG, "recaptcha_site_key resource string is blank.")
    }
}

internal fun inspectAppCheckProviderHint(context: Context, @Suppress("UNUSED_PARAMETER") persistenceKey: String): AppCheckProviderHint {
    val siteKey = readRecaptchaSiteKey(context)
    return AppCheckProviderHint(
        modeLabel = "reCAPTCHA Enterprise",
        isPendingRecaptchaKey = siteKey == PENDING_PLACEHOLDER || siteKey.isBlank()
    )
}

private fun readRecaptchaSiteKey(context: Context): String {
    val fromBuildConfig = BuildConfig.RECAPTCHA_SITE_KEY.trim()
    if (fromBuildConfig.isNotEmpty()) return fromBuildConfig
    return try {
        val resId = context.resources.getIdentifier("recaptcha_site_key", "string", context.packageName)
        if (resId != 0) context.getString(resId).trim() else ""
    } catch (_: Exception) {
        ""
    }
}
