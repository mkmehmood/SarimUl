package com.example

import com.example.data.remote.CloudShapeScan
import kotlin.test.*

class CloudShapeScanTest {

  private fun doc(id: String, vararg f: Pair<String, Any?>) = id to mapOf(*f)

  @Test
  fun cleanCloud_reportsNothing() {
    val r = CloudShapeScan.analyze(
      transactions = listOf(
        doc("t1", "type" to "PAYMENT_OUT", "amount" to 10.0),
        doc("o1", "type" to "OUT", "isTransfer" to true, "transferPairId" to "x"),
      ),
      production = listOf(doc("s1", "isTransfer" to true, "transferDirection" to "out")),
      expenses = listOf(doc("e1", "name" to "Fuel")),
      returns = emptyList(),
      ledgerRows = listOf(mapOf("id" to "l1", "sourceType" to "MANUAL")),
    )
    assertTrue(r.isClean)
    assertEquals(2, r.transactionDocs)
    assertEquals(1, r.ledgerRows)
  }

  @Test
  fun countsEveryOldShape() {
    val r = CloudShapeScan.analyze(
      transactions = listOf(
        doc("o1", "type" to "OUT", "isTransfer" to true),
        doc("i1", "type" to "IN", "isTransfer" to true),
        doc("inv", "type" to "PAYMENT_IN", "isPayable" to true, "description" to "Material purchase: Wheat"),
        doc("p1", "type" to "PAYMENT_OUT", "expenseId" to "e1"),
      ),
      production = listOf(
        doc("so", "isTransfer" to true, "transferDirection" to "out"),
        doc("si", "isTransfer" to true, "transferDirection" to "in"),
      ),
      expenses = listOf(doc("e1", "name" to "Fuel"), doc("e2", "name" to "Rent")),
      returns = listOf(doc("r1", "isDeleted" to false), doc("r2", "isDeleted" to true)),
      ledgerRows = listOf(
        mapOf("id" to "a", "sourceType" to "SALE"),
        mapOf("id" to "b", "sourceType" to "payment"),
        mapOf("id" to "c", "sourceType" to "CALCULATOR"),
        mapOf("id" to "d", "sourceType" to "MANUAL"),
        mapOf("id" to "e", "sourceType" to "SALE", "isDeleted" to true),
      ),
    )
    assertEquals(2, r.legacyTransferInDocs)
    assertEquals(3, r.tabLedgerRows)
    assertEquals(1, r.returnLogDocs)
    assertEquals(1, r.syntheticInvoices)
    assertEquals(1, r.duplicateExpenseDocs)
    assertEquals(8, r.issueCount)
    assertFalse(r.isClean)
  }

  @Test
  fun deletedAndPlaceholderDocsAreIgnored() {
    val r = CloudShapeScan.analyze(
      transactions = listOf(
        doc("i1", "type" to "IN", "isTransfer" to true, "isDeleted" to true),
        doc("ph", "type" to "IN", "isTransfer" to true, "_placeholder" to true),
      ),
      production = emptyList(),
      expenses = emptyList(),
      returns = emptyList(),
      ledgerRows = emptyList(),
    )
    assertTrue(r.isClean)
  }
}
