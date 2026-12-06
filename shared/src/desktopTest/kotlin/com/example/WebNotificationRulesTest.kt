package com.example

import com.example.util.SarimActionItem
import com.example.util.SarimOwnActionBatcher
import com.example.util.SarimToastNotes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Web `notify.js` parity: which messages become device notifications, and how they read. */
class WebNotificationRulesTest {

  @Test
  fun actionToast_classification_matchesWeb() {
    assertTrue(SarimToastNotes.isActionToast("Transaction Saved Successfully"))
    assertTrue(SarimToastNotes.isActionToast("Entity updated successfully"))
    assertTrue(SarimToastNotes.isActionToast("Sale deleted"))
    assertFalse(SarimToastNotes.isActionToast("Copied to clipboard"))
    assertFalse(SarimToastNotes.isActionToast("Saved to Downloads/file.pdf"))
    assertFalse(SarimToastNotes.isActionToast("Transaction failed to save"))
    assertFalse(SarimToastNotes.isActionToast("Please select a customer"))
  }

  @Test
  fun genericNotes_useWebTitles() {
    assertEquals("Updated", SarimToastNotes.describe("Entity updated successfully")!!.title)
    assertEquals("Entity updated successfully.", SarimToastNotes.describe("Entity updated successfully")!!.body)
    assertEquals("Deleted", SarimToastNotes.describe("Sale deleted")!!.title)
    assertEquals("Record recovered", SarimToastNotes.describe("Sale restored from the bin")!!.title)
    assertEquals("Saved", SarimToastNotes.describe("Sale saved!")!!.title)
    assertNull(SarimToastNotes.describe("Copied to clipboard"))
  }

  @Test
  fun explanationTable_rewritesKnownMessages() {
    val one = SarimToastNotes.describe("Transaction saved! 1 sales entries reconciled")
    assertNotNull(one)
    assertEquals("Payment saved", one!!.title)
    assertTrue(one.body.contains("1 related sales entry was marked as settled"))
    assertEquals("Raw material saved", SarimToastNotes.describe("Material saved successfully")!!.title)
    // "unlinked" is not an action word in the web rules, so it stays an in-app toast; the table row still exists.
    assertNull(SarimToastNotes.describe("Flour unlinked from Ali Traders"))
    assertEquals("Supplier unlinked", SarimToastNotes.explain("Flour unlinked from Ali Traders")!!.title)
    assertEquals("New entry added", SarimToastNotes.describe("Zubair added")!!.title)
  }

  @Test
  fun tryNotifyStatus_deliversActionsOnly_andFallsBackInApp() {
    var now = 0L
    val batches = mutableListOf<com.example.util.SarimBatchedActionNotification>()
    val batcher = SarimOwnActionBatcher(
      clockMs = { now },
      scheduleFlush = { _, _ -> AutoCloseable {} },
      onFlush = { batches += it },
    )
    // startup quiet window -> caller shows the in-app snackbar instead
    now = 2_000L
    assertFalse(batcher.tryNotifyStatus("Sale saved"))
    now = 10_000L
    // not an action toast -> in-app only
    assertFalse(batcher.tryNotifyStatus("Please select a customer"))
    // action toast -> one device notification with the web wording
    assertTrue(batcher.tryNotifyStatus("Entity updated successfully"))
    batcher.flush()
    assertEquals("Updated", batches.single().title)
    // identical message just shown -> still counts as delivered, nothing extra queued
    assertTrue(batcher.tryNotifyStatus("Entity updated successfully"))
    // burst limit: after four notifications in the window the caller must fall back in-app
    for (i in 1..3) {
      now += 1_000L
      assertTrue(batcher.tryNotifyStatus("Expense #$i saved"))
      batcher.flush()
    }
    now += 1_000L
    assertFalse(batcher.tryNotifyStatus("Expense #9 saved"))
  }
}
