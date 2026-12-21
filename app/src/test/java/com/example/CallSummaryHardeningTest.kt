package com.example

import android.Manifest
import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CustomerEntity
import com.example.data.model.UserRole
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
  fun lookupWithNoSessionAndNoSavedContactsReturnsNothing() = runBlocking {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    val result = IncomingCallReceiver.lookup(ctx, "03001234567", CallDirection.INCOMING)
    assertTrue("No saved contacts means no card (no session is treated as Admin)", result.isEmpty())
  }

  private val direct = CustomerEntity(name = "Direct One", phone = "03001111111")
  private val aliRep = CustomerEntity(name = "Ali Shop", phone = "03002222222", isRepCustomer = true, repName = "Ali")
  private val bilalRep = CustomerEntity(name = "Bilal Shop", phone = "03003333333", isRepCustomer = true, repName = "Bilal")
  private val all = listOf(direct, aliRep, bilalRep)

  @Test
  fun adminSeesEveryCustomer() {
    assertEquals(all, IncomingCallReceiver.scopeCustomers(setOf(UserRole.ADMIN), "", all))
  }

  @Test
  fun repSeesOnlyOwnRepCustomers() {
    val r = IncomingCallReceiver.scopeCustomers(setOf(UserRole.REP), " ali ", all)
    assertEquals(listOf(aliRep), r)
  }

  @Test
  fun repWithoutAccountNameSeesNothing() {
    assertTrue(IncomingCallReceiver.scopeCustomers(setOf(UserRole.REP), "", all).isEmpty())
  }

  @Test
  fun salesRoleGetsNoCards() {
    assertTrue(IncomingCallReceiver.scopeCustomers(setOf(UserRole.SALES), "Ali", all).isEmpty())
  }

  @Test
  fun repWithSalesRoleStillSeesOnlyOwnRepCustomers() {
    val r = IncomingCallReceiver.scopeCustomers(setOf(UserRole.REP, UserRole.SALES), "Ali", all)
    assertEquals(listOf(aliRep), r)
  }

  @Test
  fun otherRolesGetNoCallCard() {
    assertFalse(IncomingCallReceiver.canSeeCallerCard(setOf(UserRole.PRODUCTION)))
    assertFalse(IncomingCallReceiver.canSeeCallerCard(setOf(UserRole.PAYMENTS)))
    assertTrue(IncomingCallReceiver.canSeeCallerCard(setOf(UserRole.REP)))
    assertFalse(IncomingCallReceiver.canSeeCallerCard(setOf(UserRole.SALES)))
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
  fun setupRequestsOutgoingCallPermissionEvenOnApi29Plus() {
    val requested = IncomingCallReceiver.PERMISSIONS_TO_REQUEST.toSet()
    assertTrue(Manifest.permission.PROCESS_OUTGOING_CALLS in requested)
    assertTrue(IncomingCallReceiver.PERMISSIONS.toSet().all { it in requested })
  }

  @Test
  fun missingOutgoingPermissionIsOnlyARecommendedItem() {
    val s = CallSummaryStatus(
      hasPhoneAndCallLog = true, hasOverlay = true, hasScreeningRole = true, screeningRoleAvailable = true,
      hasNotifications = true, hasUnrestrictedBattery = true, hasOutgoingCalls = false,
    )
    assertTrue(s.coreReady)
    assertFalse(s.allReady)
    assertEquals(1, s.missingOptionalCount)
  }

  @Test
  fun lockScreenCardWaitsForTheAnswerOnlyForRingingIncomingCallsOnALockedPhone() {
    fun defer(locked: Boolean, direction: CallDirection, answered: Boolean) =
      IncomingCallReceiver.shouldDeferLockScreenCard(locked, direction, answered)
    // Locked + ringing incoming call: never put an activity above the dialer's answer screen.
    assertTrue(defer(true, CallDirection.INCOMING, false))
    // Once answered the card may go on the lock screen.
    assertFalse(defer(true, CallDirection.INCOMING, true))
    // Unlocked uses the normal overlay; outgoing calls have nothing to answer.
    assertFalse(defer(false, CallDirection.INCOMING, false))
    assertFalse(defer(true, CallDirection.OUTGOING, false))
    assertFalse(defer(true, CallDirection.UNKNOWN, false))
  }

  @Test
  fun contactsPermissionIsRequestedAndCountsAsRecommended() {
    assertTrue(Manifest.permission.READ_CONTACTS in IncomingCallReceiver.PERMISSIONS_TO_REQUEST.toSet())
    val s = CallSummaryStatus(
      hasPhoneAndCallLog = true, hasOverlay = true, hasScreeningRole = true, screeningRoleAvailable = true,
      hasNotifications = true, hasUnrestrictedBattery = true, hasContacts = false,
    )
    assertTrue(s.coreReady)
    assertFalse(s.allReady)
    assertEquals(1, s.missingOptionalCount)
  }

  @Test
  fun redirectionRoleCountsOnlyWhenTheDeviceOffersIt() {
    val base = CallSummaryStatus(
      hasPhoneAndCallLog = true, hasOverlay = true, hasScreeningRole = true, screeningRoleAvailable = true,
      hasNotifications = true, hasUnrestrictedBattery = true, hasOutgoingCalls = true,
    )
    assertTrue(base.allReady)
    val offered = base.copy(redirectionRoleAvailable = true, hasRedirectionRole = false)
    assertFalse(offered.allReady)
    assertEquals(1, offered.missingOptionalCount)
    assertTrue(offered.copy(hasRedirectionRole = true).allReady)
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
