package com.example

import android.Manifest
import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.example.util.CallDirection
import com.example.util.CallSummaryStatus
import com.example.util.IncomingCallReceiver
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CallSummaryHardeningTest {

  @Test
  fun lookupFailsClosedWhenSignedOut() = runBlocking {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    val result = IncomingCallReceiver.lookup(ctx, "03001234567", CallDirection.INCOMING)
    assertTrue("Signed-out lookup must return empty list instead of defaulting to admin", result.isEmpty())
  }

  @Test
  fun api29PlusDoesNotRequireDeprecatedProcessOutgoingCalls() {
    assertTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
    val perms = IncomingCallReceiver.PERMISSIONS.toSet()
    assertTrue(Manifest.permission.READ_PHONE_STATE in perms)
    assertTrue(Manifest.permission.READ_CALL_LOG in perms)
    assertFalse(Manifest.permission.PROCESS_OUTGOING_CALLS in perms)
  }

  @Test
  fun callSummaryStatusReportsAccurateSummaryText() {
    val ready = CallSummaryStatus(
      hasPhoneAndCallLog = true,
      hasOverlay = true,
      hasScreeningRole = true,
      screeningRoleAvailable = true,
      hasNotifications = true,
      hasUnrestrictedBattery = true,
    )
    assertTrue(ready.coreReady)
    assertTrue(ready.allReady)
    assertEquals("Ready · All checks enabled", ready.summaryText())

    val missingOneOptional = ready.copy(hasUnrestrictedBattery = false)
    assertTrue(missingOneOptional.coreReady)
    assertFalse(missingOneOptional.allReady)
    assertEquals("Working · 1 recommended item left", missingOneOptional.summaryText())

    val missingCore = ready.copy(hasOverlay = false)
    assertFalse(missingCore.coreReady)
    assertEquals("1 required permission needed", missingCore.summaryText())
  }
}
