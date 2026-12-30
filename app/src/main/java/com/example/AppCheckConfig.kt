package com.example

import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong

private const val TAG = "AppCheckInit"
internal const val APP_CHECK_MANUAL_REFRESH_COOLDOWN_MS = 30_000L
private val lastForcedRefreshAtMs = AtomicLong(0L)

internal fun remainingAppCheckRefreshCooldownMs(
    nowMs: Long = System.currentTimeMillis(),
    cooldownMs: Long = APP_CHECK_MANUAL_REFRESH_COOLDOWN_MS
): Long {
    val prev = lastForcedRefreshAtMs.get()
    if (prev <= 0L || nowMs < prev) return 0L
    return (cooldownMs - (nowMs - prev)).coerceAtLeast(0L)
}

internal fun tryAcquireManualAppCheckRefresh(
    nowMs: Long = System.currentTimeMillis(),
    cooldownMs: Long = APP_CHECK_MANUAL_REFRESH_COOLDOWN_MS
): Boolean {
    while (true) {
        val prev = lastForcedRefreshAtMs.get()
        if (prev > 0L && nowMs >= prev && nowMs - prev < cooldownMs) {
            return false
        }
        if (lastForcedRefreshAtMs.compareAndSet(prev, nowMs)) {
            return true
        }
    }
}

internal fun resetAppCheckRefreshCooldownForTests() {
    lastForcedRefreshAtMs.set(0L)
}

/**
 * Live diagnostic result for Firebase initialization, App Check provider setup,
 * and Gemini AI Logic token attestation.
 */
data class AppCheckDiagResult(
    val ok: Boolean,
    val isWarningOnly: Boolean,
    val modeLabel: String,
    val detail: String,
    val expiresInMinutes: Long? = null
)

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

/**
 * Actively verifies whether Firebase App Check can mint/return a valid attestation token
 * within a strict 5-second timeout so diagnostics never hang.
 */
fun diagnoseAppCheckToken(context: Context, forceRefresh: Boolean = false): AppCheckDiagResult {
    val appCtx = context.applicationContext
    val app = try {
        FirebaseApp.getApps(appCtx).firstOrNull() ?: FirebaseApp.initializeApp(appCtx)
    } catch (e: Exception) {
        return AppCheckDiagResult(
            ok = false,
            isWarningOnly = false,
            modeLabel = "Unavailable",
            detail = "Firebase init failed: ${e.message ?: e.javaClass.simpleName}"
        )
    } ?: return AppCheckDiagResult(
        ok = false,
        isWarningOnly = false,
        modeLabel = "Missing Config",
        detail = "google-services.json not configured for this build."
    )

    val providerHint = inspectAppCheckProviderHint(appCtx, app.persistenceKey)
    return try {
        val tokenTask = FirebaseAppCheck.getInstance(app).getAppCheckToken(forceRefresh)
        val tokenResult = Tasks.await(tokenTask, 5L, TimeUnit.SECONDS)
        val tokenStr = tokenResult.token
        val remainingMin = ((tokenResult.expireTimeMillis - System.currentTimeMillis()) / 60_000L).coerceAtLeast(0L)
        if (tokenStr.isNotBlank()) {
            AppCheckDiagResult(
                ok = true,
                isWarningOnly = false,
                modeLabel = providerHint.modeLabel,
                detail = "${providerHint.modeLabel} token valid · expires in ~${remainingMin}m (${app.options.projectId})",
                expiresInMinutes = remainingMin
            )
        } else {
            AppCheckDiagResult(
                ok = false,
                isWarningOnly = true,
                modeLabel = providerHint.modeLabel,
                detail = "${providerHint.modeLabel} returned an empty token — tap Test Token to retry."
            )
        }
    } catch (_: TimeoutException) {
        AppCheckDiagResult(
            ok = false,
            isWarningOnly = true,
            modeLabel = providerHint.modeLabel,
            detail = "${providerHint.modeLabel} token check timed out after 5s — check network connection."
        )
    } catch (e: Exception) {
        val rawMsg = (e.cause?.message ?: e.message ?: e.javaClass.simpleName).trim()
        val lower = rawMsg.lowercase()
        val friendly = when {
            "403" in lower || "attestation" in lower || "permission" in lower ->
                if (providerHint.isDebugMissingIntentToken) {
                    "HTTP 403 · Debug token not registered. Launch from AI Studio preview or register the debug secret in Firebase App Check."
                } else if (providerHint.isPendingRecaptchaKey) {
                    "reCAPTCHA site key pending publish — publish build to activate release App Check."
                } else {
                    "HTTP 403 · App Check attestation rejected: ${rawMsg.take(120)}"
                }
            "too many attempts" in lower || "429" in lower || "quota" in lower ->
                "Rate-limited (429) while refreshing App Check token — wait a moment and tap Test Token."
            "network" in lower || "unable to resolve" in lower || "timeout" in lower ->
                "Network error reaching Firebase App Check — check internet and retry."
            else ->
                "${providerHint.modeLabel}: ${rawMsg.take(140)}"
        }
        AppCheckDiagResult(
            ok = false,
            isWarningOnly = providerHint.isPendingRecaptchaKey || "network" in lower || "429" in lower,
            modeLabel = providerHint.modeLabel,
            detail = friendly
        )
    }
}

internal data class AppCheckProviderHint(
    val modeLabel: String,
    val isDebugMissingIntentToken: Boolean = false,
    val isPendingRecaptchaKey: Boolean = false
)
