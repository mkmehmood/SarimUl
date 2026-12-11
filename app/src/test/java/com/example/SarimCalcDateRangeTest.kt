package com.example

import com.example.data.local.SaleTransactionEntity
import com.example.data.repository.SarimLinkEngine
import com.example.util.SarimFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SarimCalcDateRangeTest {
  private val day = 24L * 60 * 60 * 1000
  private val today = SarimFormat.startOfDay(System.currentTimeMillis()) + 12 * 60 * 60 * 1000

  private fun delivery(id: String, daysAgo: Int, kg: Double) = SaleTransactionEntity(
    id = id, dateEpoch = today - daysAgo * day, mode = "SALE", customerId = "", customerName = "RepX",
    repName = "RepX", quantityKg = kg, pricePerKg = 400.0, totalValue = kg * 400.0, paymentType = "CREDIT",
  )

  private fun repReturn(id: String, daysAgo: Int, kg: Double) = SaleTransactionEntity(
    id = id, dateEpoch = today - daysAgo * day, mode = "SALE", customerId = "", customerName = "RepX",
    repName = "RepX", paymentType = "REP_RETURN", isRepReturn = true, returnedQtyKg = kg,
  )

  private val sales = listOf(
    delivery("d1", 10, 10.0),
    delivery("d2", 5, 20.0),
    delivery("d3", 1, 30.0),
    repReturn("r0", 12, 2.0), // older than the earliest unsettled delivery
    repReturn("r1", 5, 3.0),
  )

  @Test
  fun withoutAManualFromTheCycleIsOnlyTheMonthOfTheToDate() {
    val c = SarimLinkEngine.getCalcCycleSelection("RepX", sales, emptyList(), null, today)
    val monthStart = SarimFormat.startOfDay(today).let { java.util.Calendar.getInstance().apply { timeInMillis = it; set(java.util.Calendar.DAY_OF_MONTH, 1) }.timeInMillis }
    assertTrue(c.selectedDeliveries.all { it.dateEpoch >= monthStart })
    assertTrue(c.pendingReturns.all { it.dateEpoch >= monthStart })
    assertEquals(SarimFormat.dateInput(monthStart), SarimFormat.dateInput(c.effectiveFromEpoch))
  }

  @Test
  fun unpaidCreditSalesWithAStaleSettlementLinkStillJoinTheWindow() {
    val stale = delivery("s1", 3, 35.0).copy(usedInCalcId = "old-calc")
    val c = SarimLinkEngine.getCalcCycleSelection("RepX", listOf(stale), emptyList(), today - 5 * day, today)
    assertEquals(listOf("s1"), c.selectedDeliveries.map { it.id })
  }

  @Test
  fun manualFromDateBoundsDeliveriesAndReturnsToTheWindow() {
    val from = today - 5 * day
    val to = today - 2 * day
    val c = SarimLinkEngine.getCalcCycleSelection("RepX", sales, emptyList(), from, to)
    assertEquals(listOf("d2"), c.selectedDeliveries.map { it.id })
    assertEquals(listOf("r1"), c.pendingReturns.map { it.id })
    assertEquals(20.0, c.totalSoldKg, 0.001)
  }

  @Test
  fun toDateIsInclusiveOfThatWholeDay() {
    val c = SarimLinkEngine.getCalcCycleSelection("RepX", sales, emptyList(), today - 10 * day, today - 5 * day)
    assertEquals(listOf("d1", "d2"), c.selectedDeliveries.map { it.id })
  }

  @Test
  fun deliveriesSavedUnderAnOldOrMessyNameStillJoinTheCycleViaCustomerId() {
    fun sale(id: String, name: String, daysAgo: Int, kg: Double) = SaleTransactionEntity(
      id = id, dateEpoch = today - daysAgo * day, mode = "SALE", customerId = "cust-1", customerName = name,
      repName = "Noman Shah", quantityKg = kg, pricePerKg = 400.0, totalValue = kg * 400.0, paymentType = "CREDIT",
    )
    val rows = listOf(
      sale("a", "NOMAN  SHAH ", 20, 40.0), // stray spaces
      sale("b", "Noman", 10, 35.0), // saved before a rename
      sale("c", "Noman Shah", 1, 42.0),
    )
    val c = SarimLinkEngine.getCalcCycleSelection("Noman Shah", rows, emptyList(), today - 30 * day, today)
    assertEquals(listOf("a", "b", "c"), c.selectedDeliveries.map { it.id })
    assertEquals(117.0, c.totalSoldKg, 0.001)
  }

  @Test
  fun repCreditSalesInsideTheWindowAreSelectedAndConvertedCashRowsStayCountedOnEdit() {
    fun repSale(id: String, daysAgo: Int, pay: String, calc: String? = null) = SaleTransactionEntity(
      id = id, dateEpoch = today - daysAgo * day, mode = "SALE", customerId = "c1", customerName = "Shop",
      repName = "RepX", isRepSale = true, quantityKg = 10.0, pricePerKg = 400.0, totalValue = 4000.0,
      paymentType = pay, usedInCalcId = calc,
    )
    val rows = listOf(
      delivery("d2", 5, 20.0),
      repSale("in", 4, "CREDIT"),
      repSale("out", 1, "CREDIT"), // after the To date, must stay credit
    )
    val c = SarimLinkEngine.getCalcCycleSelection("RepX", rows, emptyList(), today - 5 * day, today - 3 * day)
    assertEquals(listOf("in"), c.pendingRepSales.map { it.id })

    val converted = repSale("in", 4, "CASH", "calc1")
    assertTrue(SarimLinkEngine.isRepReconciledCashSale(converted))
    assertTrue(!SarimLinkEngine.isRepReconciledCashSale(repSale("plain", 4, "CASH")))
  }
}
