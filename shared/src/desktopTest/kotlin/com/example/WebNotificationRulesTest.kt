package com.example

import com.example.ui.components.SarimToastMotion
import com.example.util.SarimActionItem
import com.example.util.SarimLocalTxNotes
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

  private val rs: (Double) -> String = { "Rs ${it.toLong()}" }

  @Test
  fun localTx_created_and_edited_followWebWording() {
    val sale = mapOf("id" to "s1", "customerName" to "Ali", "totalValue" to 500.0)
    val created = SarimLocalTxNotes.event("sales", "s1", null, sale, rs)!!
    assertEquals("Sale recorded", created.title)
    assertEquals("Ali — Rs 500", created.body)

    val edited = SarimLocalTxNotes.event("sales", "s1", sale, sale + ("totalValue" to 650.0), rs)!!
    assertEquals("Sale updated", edited.title)
    assertEquals("Details were changed: Ali — Rs 650", edited.body)

    // unchanged edit, merged records and unknown collections are never announced
    assertNull(SarimLocalTxNotes.event("sales", "s1", sale, sale, rs))
    assertNull(SarimLocalTxNotes.event("sales", "s1", null, sale + ("isMerged" to true), rs))
    assertNull(SarimLocalTxNotes.event("factory", "f1", null, sale, rs))
  }

  @Test
  fun localTx_wordingPerCollection() {
    val rep = mapOf("id" to "r1", "customerName" to "Bilal", "totalValue" to 200.0)
    assertEquals("Sold to Bilal — Rs 200", SarimLocalTxNotes.describe("rep", rep, rs)!!.second)
    assertEquals("Collected Rs 200 from Bilal", SarimLocalTxNotes.describe("rep", rep + ("isCollection" to true), rs)!!.second)

    val pay = mapOf("id" to "p1", "entityName" to "Ali Traders", "amount" to 900.0, "type" to "OUT")
    assertEquals("Paid to Ali Traders — Rs 900", SarimLocalTxNotes.describe("transactions", pay, rs)!!.second)
    assertEquals("Received from Ali Traders — Rs 900", SarimLocalTxNotes.describe("transactions", pay + ("type" to "IN"), rs)!!.second)
    assertNull(SarimLocalTxNotes.describe("transactions", pay + ("isExpense" to true), rs))

    val trf = pay + mapOf("isTransfer" to true, "transferPeerEntityName" to "Cash Box")
    assertEquals("Ali Traders → Cash Box — Rs 900", SarimLocalTxNotes.describe("transactions", trf, rs)!!.second)
    assertNull(SarimLocalTxNotes.describe("transactions", trf + ("type" to "IN"), rs))

    val exp = mapOf("id" to "e1", "name" to "Diesel", "amount" to 300.0)
    assertEquals("Expense" to "Diesel — Rs 300", SarimLocalTxNotes.describe("expenses", exp, rs))

    val prod = mapOf("id" to "d1", "net" to -50.0)
    assertEquals("Production" to "50 kg produced", SarimLocalTxNotes.describe("production", prod, rs)!!.let { it.first to it.second.replace(".00", "") })
    assertEquals("Stock return", SarimLocalTxNotes.describe("production", prod + ("isReturn" to true), rs)!!.first)
    assertEquals("Stock transfer", SarimLocalTxNotes.describe("production", prod + mapOf("isTransfer" to true, "transferDirection" to "out"), rs)!!.first)
    assertNull(SarimLocalTxNotes.describe("production", prod + mapOf("isTransfer" to true, "transferDirection" to "in"), rs))
  }

  @Test
  fun explainingEvent_replacesGenericToast_inEitherOrder() {
    var now = 10_000L
    val batches = mutableListOf<com.example.util.SarimBatchedActionNotification>()
    val batcher = SarimOwnActionBatcher(clockMs = { now }, scheduleFlush = { _, _ -> AutoCloseable {} }, onFlush = { batches += it })
    now = 20_000L
    val ev = com.example.util.SarimLocalTxEvent("sales", "s1", "Sale recorded", "Ali — Rs 500", edited = false)

    // toast first, event second: the queued toast is merged away
    assertTrue(batcher.tryNotifyStatus("Sale saved"))
    assertTrue(batcher.notifyEvent(ev))
    batcher.flush()
    assertEquals("Sale recorded", batches.single().title)

    // event first, toast second: the toast adds nothing and counts as delivered (no snackbar)
    now = 40_000L
    val ev2 = com.example.util.SarimLocalTxEvent("sales", "s2", "Sale recorded", "Bob — Rs 70", edited = false)
    assertTrue(batcher.notifyEvent(ev2))
    assertTrue(batcher.tryNotifyStatus("Sale saved"))
    batcher.flush()
    assertEquals(2, batches.size)
    assertEquals("Bob — Rs 70", batches.last().contentText)

    // outside the 6 s window a toast notifies on its own again
    now = 60_000L
    assertTrue(batcher.tryNotifyStatus("Entity updated successfully"))
    batcher.flush()
    assertEquals("Updated", batches.last().title)
  }

  @Test
  fun toastKeyframes_matchWebSlideDownAndSlideUp() {
    val start = SarimToastMotion.enter(0f)
    assertEquals(0f, start.alpha, 0.001f); assertEquals(-22f, start.translateDp, 0.001f); assertEquals(0.88f, start.scale, 0.001f)
    val peak = SarimToastMotion.enter(0.55f)
    assertEquals(1f, peak.alpha, 0.001f); assertEquals(4f, peak.translateDp, 0.001f); assertEquals(1.02f, peak.scale, 0.001f)
    val end = SarimToastMotion.enter(1f)
    assertEquals(1f, end.alpha, 0.001f); assertEquals(0f, end.translateDp, 0.001f); assertEquals(1f, end.scale, 0.001f)

    val shown = SarimToastMotion.exit(0f)
    assertEquals(1f, shown.alpha, 0.001f); assertEquals(0f, shown.translateDp, 0.001f); assertEquals(1f, shown.scale, 0.001f)
    val gone = SarimToastMotion.exit(1f)
    assertEquals(0f, gone.alpha, 0.001f); assertEquals(-14f, gone.translateDp, 0.001f); assertEquals(0.90f, gone.scale, 0.001f)

    // out-of-range progress is clamped, and a toast that finished entering and not yet leaving is the identity frame
    assertEquals(SarimToastMotion.enter(1f), SarimToastMotion.enter(3f))
    assertEquals(SarimToastMotion.exit(0f), SarimToastMotion.exit(-1f))
  }
}
