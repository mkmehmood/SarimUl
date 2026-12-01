package com.example

import com.example.data.local.PaymentTransactionEntity
import com.example.data.local.ProductionEntryEntity
import com.example.data.local.SaleTransactionEntity
import com.example.data.repository.SarimLinkEngine
import org.junit.Assert.assertEquals
import org.junit.Test

/** Payments tab parity with the web app's Cash In Hand Tracker (date window + outstanding credits). */
class SarimPaymentsParityTest {

  private val day = 24L * 60 * 60 * 1000
  private val base = 1_700_000_000_000L

  private fun sale(at: Long, mode: String, paymentType: String, value: Double, partial: Double = 0.0) =
    SaleTransactionEntity(
      dateEpoch = at,
      mode = mode,
      customerId = "c1",
      customerName = "Ali",
      totalValue = value,
      paymentType = paymentType,
      partialPaymentReceived = partial,
    )

  @Test
  fun cashBreakdown_respectsEndOfWindow() {
    val payments = listOf(
      PaymentTransactionEntity(dateEpoch = base, type = "PAYMENT_IN", entityOrExpenseName = "A", amount = 100.0),
      PaymentTransactionEntity(dateEpoch = base + 3 * day, type = "PAYMENT_IN", entityOrExpenseName = "A", amount = 50.0),
    )
    val windowed = SarimLinkEngine.computeCashInHandBreakdown(emptyList(), emptyList(), payments, cutoffEpoch = base - day, endEpoch = base + day)
    assertEquals(100.0, windowed.paymentInCash, 0.001)
    val open = SarimLinkEngine.computeCashInHandBreakdown(emptyList(), emptyList(), payments)
    assertEquals(150.0, open.paymentInCash, 0.001)
  }

  @Test
  fun outstandingCredits_followWebCashTracker() {
    val sales = listOf(
      sale(base, "SALE", "CREDIT", 1000.0, partial = 200.0), // +800
      sale(base, "SALE", "CASH", 500.0), // no credit
      sale(base, "COLLECTION", "COLLECTION", 300.0), // -300
      sale(base, "MONEY_OUT", "MONEY_OUT", 50.0), // +50
      sale(base + 10 * day, "SALE", "CREDIT", 999.0), // outside window
    )
    val credits = SarimLinkEngine.computeOutstandingCredits(sales, emptyList(), cutoffEpoch = base - day, endEpoch = base + day)
    assertEquals(550.0, credits.salesTabCredits, 0.001)
    assertEquals(0.0, credits.calculatorCredits, 0.001)
    assertEquals(550.0, credits.total, 0.001)
  }

  @Test
  fun collections_countOnlyLeftoverCash_andCredits_followWeb() {
    val allocs = com.example.data.local.JsonCodecs.encodeCollectionAllocs(
      listOf(com.example.data.local.JsonCodecs.CollectionAllocItem("c1", 400.0, false)),
    )
    val sales = listOf(
      sale(base, "SALE", "CREDIT", 1000.0, partial = 400.0).copy(collectionAllocsJson = allocs),
      // 500 collected: 400 applied to the credit sale above, 100 left over (stored as the row's totalValue)
      sale(base, "COLLECTION", "COLLECTION", 100.0).copy(collectedAmount = 500.0),
    )
    val cash = SarimLinkEngine.computeCashInHandBreakdown(sales, emptyList(), emptyList())
    assertEquals(500.0, cash.salesCash + cash.collectionsCash - cash.moneyOutCash, 0.001)
    val credits = SarimLinkEngine.computeOutstandingCredits(sales, emptyList())
    assertEquals(500.0, credits.salesTabCredits, 0.001)
  }

  @Test
  fun mergedSales_useMergedSummaryLikeWeb() {
    val merged = sale(base, "SALE", "CREDIT", 550.0).copy(
      isMerged = true,
      mergedSummaryJson = """{"cashSales":300,"unpaidCredit":200,"oldDebt":50}""",
    )
    val cash = SarimLinkEngine.computeCashInHandBreakdown(listOf(merged), emptyList(), emptyList(), productions = emptyList())
    assertEquals(300.0, cash.salesCash, 0.001)
    assertEquals(500.0, cash.soldStockValue, 0.001)
    val credits = SarimLinkEngine.computeOutstandingCredits(listOf(merged), emptyList())
    assertEquals(200.0, credits.salesTabCredits, 0.001)
  }

  private fun prod(at: Long, value: Double, isReturn: Boolean = false) =
    ProductionEntryEntity(
      dateEpoch = at, storeKey = "s1", storeName = "S1", formulaId = "f1", formulaName = "F",
      grossWeightKg = 1.0, containerWeightKg = 0.0, netWeightKg = 1.0, formulaUnitsUsed = 0.0,
      formulaUnitCost = 0.0, totalFormulaCost = 0.0, costPerKg = 0.0, salePricePerKg = 0.0,
      profitPerKg = 0.0, totalValue = value, totalProfit = 0.0, isReturn = isReturn,
    )

  @Test
  fun cashBreakdown_includesProductionStockLikeWeb() {
    val sales = listOf(
      sale(base, "SALE", "CASH", 300.0),
      sale(base, "SALE", "CREDIT", 200.0),
      sale(base, "COLLECTION", "COLLECTION", 50.0),
    )
    val productions = listOf(prod(base, 1000.0), prod(base, 40.0, isReturn = true))
    val legacy = SarimLinkEngine.computeCashInHandBreakdown(sales, emptyList(), emptyList())
    val web = SarimLinkEngine.computeCashInHandBreakdown(sales, emptyList(), emptyList(), productions = productions)
    assertEquals(1000.0, web.productionValue, 0.001)
    assertEquals(40.0, web.returnedStockValue, 0.001)
    assertEquals(500.0, web.soldStockValue, 0.001)
    // production − sold + returned = 540 on top of the cash flows
    assertEquals(legacy.netCash + 540.0, web.netCash, 0.001)
  }

  @Test
  fun runningBalances_followWebLedgerOrderAndCredit() {
    val sales = listOf(
      // newest first in the list, like the UI; the engine must walk oldest → newest
      sale(base + 2 * day, "COLLECTION", "COLLECTION", 1500.0).copy(id = "c2", createdAt = 3), // -1500 → -200 (CR)
      sale(base, "SALE", "CREDIT", 1000.0, partial = 200.0).copy(id = "s1", createdAt = 1), // +800
      sale(base + day, "SALE", "CREDIT", 500.0).copy(id = "s2", createdAt = 2), // +500 → 1300
      sale(base, "SALE", "CASH", 999.0).copy(id = "cash", createdAt = 0), // 0
      sale(base, "SALE", "CREDIT", 50.0).copy(id = "bob", customerName = "Bob"), // other party
      sale(base, "SALE", "CREDIT", 70.0).copy(id = "rep", isRepSale = true), // rep profile kept apart
      sale(base, "SALE", "CREDIT", 9999.0).copy(id = "gone", isDeleted = true),
    )
    val bal = SarimLinkEngine.runningBalances(sales)
    assertEquals(0.0, bal.getValue("cash"), 0.001)
    assertEquals(800.0, bal.getValue("s1"), 0.001)
    assertEquals(1300.0, bal.getValue("s2"), 0.001)
    assertEquals(-200.0, bal.getValue("c2"), 0.001)
    assertEquals(50.0, bal.getValue("bob"), 0.001)
    assertEquals(70.0, bal.getValue("rep"), 0.001)
    assertEquals(false, bal.containsKey("gone"))
    // The last running balance equals partyOutstanding before its ≥ 0 clamp.
    assertEquals(0.0, SarimLinkEngine.partyOutstanding("Ali", sales), 0.001)
  }

  @Test
  fun runningBalances_putOldDebtFirst() {
    val sales = listOf(
      sale(base, "COLLECTION", "COLLECTION", 100.0).copy(id = "col"),
      sale(base + 5 * day, "OLD_DEBT", "CREDIT", 400.0).copy(id = "old", transactionType = "OLD_DEBT"),
    )
    val bal = SarimLinkEngine.runningBalances(sales)
    assertEquals(400.0, bal.getValue("old"), 0.001)
    assertEquals(300.0, bal.getValue("col"), 0.001)
  }
}
