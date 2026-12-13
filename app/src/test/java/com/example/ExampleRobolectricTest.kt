package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("TigerBeats Studio", appName)
  }

  @Test
  fun `firebase dynamic resource resolvers never throw in ci builds`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val clientId = FirebaseAuthManager.resolveDefaultWebClientId(context)
    assertNotNull(clientId)
    val dbId = FirebaseCloudRepository.resolveFirestoreDatabaseId(context)
    assertTrue("Expected non-blank Firestore database ID", dbId.isNotBlank())
    // Must not throw even when Firebase is uninitialized in JVM tests or CI APKs without google-services.json
    FirebaseAuthManager.isFirebaseReady(context)
    FirebaseAuthManager.currentUser()
  }
}
