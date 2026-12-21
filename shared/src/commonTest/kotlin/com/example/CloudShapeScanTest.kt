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

  @Test
  fun find_returnsTheExactDocumentsToFix() {
    val f = CloudShapeScan.find(
      transactions = listOf(
        doc("o1", "type" to "OUT", "isTransfer" to true, "transferPairId" to "t1"),
        doc("i1", "type" to "IN", "isTransfer" to true, "transferPairId" to "t1"),
        doc("inv", "type" to "PAYMENT_IN", "isPayable" to true, "description" to "Material purchase: Wheat"),
        doc("p1", "type" to "PAYMENT_OUT", "expenseId" to "e1"),
      ),
      production = listOf(doc("si", "isTransfer" to true, "transferDirection" to "in", "transferPairId" to "s1")),
      expenses = listOf(doc("e1", "name" to "Fuel"), doc("e2", "name" to "Rent")),
      returns = listOf(doc("r1"), doc("r2", "isDeleted" to true), doc("ph", "_placeholder" to true)),
      ledgerRows = listOf(
        mapOf("id" to "a", "sourceType" to "SALE"),
        mapOf("id" to "m1", "sourceType" to "MANUAL"),
        mapOf("id" to "m2"),
      ),
    )
    assertEquals(listOf("i1" to "t1"), f.paymentInDocs)
    assertEquals(listOf("si" to "s1"), f.stockInDocs)
    assertEquals(listOf("a"), f.tabLedgerRowIds)
    assertEquals(listOf("m1", "m2"), f.manualLedgerRowIds)
    assertEquals(listOf("r1", "r2"), f.allReturnDocIds)
    assertEquals(listOf("inv"), f.syntheticInvoiceIds)
    assertEquals(listOf("e1"), f.duplicateExpenseIds)
  }
}
