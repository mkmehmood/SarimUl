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
}
