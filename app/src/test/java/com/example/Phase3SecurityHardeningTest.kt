package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase3SecurityHardeningTest {

    private fun newTestAesKey(): SecretKey =
        KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test
    fun `private vault aes gcm round trip uses random iv and detects tampering`() {
        val key = newTestAesKey()
        val plaintext = "vault_token_sample_value_12345"

        val enc1 = PrivateVaultManager.encryptWithSecretKey(key, plaintext)
        val enc2 = PrivateVaultManager.encryptWithSecretKey(key, plaintext)

        assertTrue(PrivateVaultManager.isEncryptedEnvelope(enc1))
        assertTrue(PrivateVaultManager.isEncryptedEnvelope(enc2))
        assertNotEquals("Each AES-GCM encryption must use a fresh random IV", enc1, enc2)
        assertEquals(plaintext, PrivateVaultManager.decryptWithSecretKey(key, enc1))
        assertEquals(plaintext, PrivateVaultManager.decryptWithSecretKey(key, enc2))

        // Flip a character in the encoded payload to simulate tampering
        val chars = enc1.toCharArray()
        val idx = chars.lastIndex - 1
        chars[idx] = if (chars[idx] == 'A') 'B' else 'A'
        val tampered = String(chars)
        assertNull("Tampered ciphertext must fail authentication", PrivateVaultManager.decryptWithSecretKey(key, tampered))

        // Wrong key must also fail decryption
        val wrongKey = newTestAesKey()
        assertNull(PrivateVaultManager.decryptWithSecretKey(wrongKey, enc1))

        // Plaintext legacy strings are not recognized as encrypted envelopes
        assertFalse(PrivateVaultManager.isEncryptedEnvelope(plaintext))
        assertNull(PrivateVaultManager.decryptWithSecretKey(key, plaintext))
    }

    @Test
    fun `trusted studio origin and page checks reject spoofed urls`() {
        assertTrue(MainActivity.isTrustedStudioOrigin("https://appassets.androidplatform.net/"))
        assertTrue(MainActivity.isTrustedStudioOrigin("https://appassets.androidplatform.net:443/assets/index.html"))
        assertTrue(MainActivity.trustedPage("https://appassets.androidplatform.net/assets/index.html"))
        assertTrue(MainActivity.trustedPage("https://appassets.androidplatform.net/assets/index.html?v=1#main"))

        val untrustedOrigins = listOf(
            null,
            "",
            "http://appassets.androidplatform.net/assets/index.html",
            "https://appassets.androidplatform.net.evil.com/assets/index.html",
            "https://evil.com/assets/index.html",
            "https://appassets.androidplatform.net:8443/assets/index.html",
            "https://user:pass@appassets.androidplatform.net/assets/index.html",
            "javascript:alert(1)",
            "data:text/html,<script>alert(1)</script>",
            "file:///android_asset/index.html"
        )
        for (url in untrustedOrigins) {
            assertFalse("Expected untrusted origin for: $url", MainActivity.isTrustedStudioOrigin(url))
            assertFalse("Expected untrusted page for: $url", MainActivity.trustedPage(url))
        }

        // Same origin but different path must fail trustedPage
        assertTrue(MainActivity.isTrustedStudioOrigin("https://appassets.androidplatform.net/assets/other.html"))
        assertFalse(MainActivity.trustedPage("https://appassets.androidplatform.net/assets/other.html"))
    }

    @Test
    fun `firestore database id resolves cleanly from build config or fallback`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbId = FirebaseCloudRepository.resolveFirestoreDatabaseId(context)
        assertNotNull(dbId)
        assertTrue("Database ID must not be blank", dbId.isNotBlank())
    }

    @Test
    fun `centralized bridge origin guard accepts only studio index page on appassets origin`() {
        assertTrue(MainActivity.isTrustedBridgeUrl("https://appassets.androidplatform.net/assets/index.html"))
        assertTrue(MainActivity.isTrustedBridgeUrl("https://appassets.androidplatform.net/assets/index.html?tab=player#top"))
        assertTrue(MainActivity.isTrustedBridgeUrl("https://appassets.androidplatform.net:443/assets/index.html"))

        val rejected = listOf(
            null,
            "",
            "   ",
            "https://evil.example/assets/index.html",
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            "https://appassets.androidplatform.net/",
            "https://appassets.androidplatform.net/assets/other.html",
            "http://appassets.androidplatform.net/assets/index.html",
            "https://appassets.androidplatform.net.attacker.test/assets/index.html",
            "https://appassets.androidplatform.net:8080/assets/index.html",
            "https://user@appassets.androidplatform.net/assets/index.html",
            "javascript:window.AndroidBridge.clearAppCache()",
            "data:text/html,<script>window.AndroidBridge.clearAppCache()</script>",
            "file:///android_asset/index.html"
        )
        for (url in rejected) {
            assertFalse("Bridge guard must reject: $url", MainActivity.isTrustedBridgeUrl(url))
        }
    }

    @Test
    fun `waa api key prefers explicit override and preserves public fallback when blank`() {
        val custom = "custom_waa_override_value"
        assertEquals(custom, BotGuardPoTokenEngine.resolveWaaApiKey("  $custom  "))
        val fallback = BotGuardPoTokenEngine.resolveWaaApiKey("")
        assertTrue("Public WAA client fallback must remain non-blank", fallback.isNotBlank())
        assertEquals(fallback, BotGuardPoTokenEngine.resolveWaaApiKey("   "))
    }
}
