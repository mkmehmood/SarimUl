package com.example

import com.example.data.local.CalculatorSettlementEntity
import com.example.data.local.ProductionEntryEntity
import com.example.data.local.SaleTransactionEntity
import com.example.data.local.StockTransferEntity
import com.example.data.repository.SarimStoreSummary
import com.example.data.repository.SarimStoreSummary.Period
import org.junit.Assert.*
import org.junit.Test
import java.util.Calendar

class SarimStoreSummaryTest {
  private fun ep(day: Int) = Calendar.getInstance().apply { set(2026, Calendar.NOVEMBER, day, 12, 0, 0) }.timeInMillis

  private fun prod(store: String, net: Double, day: Int, isReturn: Boolean = false, value: Double = 0.0, profit: Double = 0.0) =
    ProductionEntryEntity(
      dateEpoch = ep(day), storeKey = store, storeName = store.uppercase(), formulaId = "f", formulaName = "F",
      grossWeightKg = net, containerWeightKg = 0.0, netWeightKg = net, formulaUnitsUsed = 1.0, formulaUnitCost = 0.0,
      totalFormulaCost = 0.0, costPerKg = 0.0, salePricePerKg = 0.0, profitPerKg = 0.0, totalValue = value, totalProfit = profit,
      isReturn = isReturn,
    )

  private fun sale(store: String, who: String, id: String, qty: Double, day: Int, rep: Boolean = false) =
    SaleTransactionEntity(
      dateEpoch = ep(day), mode = "SALE", customerId = id, customerName = who, storeKey = store, quantityKg = qty, isRepSale = rep,
    )

  private val stores = listOf("a" to "A", "b" to "B")

  @Test fun perStoreRemainingAndSoldByCustomer() {
    val o = SarimStoreSummary.summarize(
      stores,
      listOf(prod("a", 100.0, 29), prod("a", 20.0, 29, isReturn = true), prod("b", 30.0, 29)),
      listOf(sale("a", "Ali", "c1", 40.0, 29), sale("a", "Bashir", "c2", 10.0, 29), sale("b", "Ali", "c1", 5.0, 29), sale("a", "Rep", "c3", 77.0, 29, rep = true)),
      listOf(StockTransferEntity(dateEpoch = ep(29), fromStoreKey = "a", fromStoreName = "A", toStoreKey = "b", toStoreName = "B", quantityKg = 10.0)),
      Period.DAY, ep(29),
    )
    val a = o.stores[0]
    assertEquals(90.0, a.production, 1e-9); assertEquals(20.0, a.returns, 1e-9); assertEquals(50.0, a.sold, 1e-9)
    assertEquals(60.0, a.remaining, 1e-9); assertEquals(55, a.percentLeft)
    assertEquals(listOf("Ali", "Bashir"), a.soldByCustomer.map { it.name })
    assertEquals("c1", a.soldByCustomer[0].customerId)
    assertEquals(40.0, o.stores[1].production, 1e-9)
    val top = o.combined.soldByCustomer.first()
    assertEquals("Ali", top.name); assertEquals(45.0, top.kg, 1e-9)
    assertTrue(o.combined.soldByCustomer.none { it.name == "Rep" })
  }

  @Test fun periodsAndStoreDayHistory() {
    assertTrue(SarimStoreSummary.inPeriod(ep(23), Period.WEEK, ep(29)))
    assertFalse(SarimStoreSummary.inPeriod(ep(22), Period.WEEK, ep(29)))
    val rows = listOf(prod("a", 100.0, 29, profit = 400.0), prod("a", 50.0, 20), prod("b", 30.0, 29))
    val st = SarimStoreSummary.periodStats(rows.filter { it.storeKey == "a" }, ep(29))
    assertEquals(100.0, st[Period.DAY]!!.qty, 1e-9); assertEquals(150.0, st[Period.MONTH]!!.qty, 1e-9)
    assertEquals(1, SarimStoreSummary.storeDayHistory(rows, "a", ep(29)).size)
  }

  @Test fun soldFollowsTheSupplyDateAndFallsBackToTheSaleDay() {
    fun supplied(day: Int, supply: String) = SaleTransactionEntity(
      dateEpoch = ep(day), mode = "SALE", customerId = "c1", customerName = "Ali", storeKey = "a", quantityKg = 30.0, supplyDate = supply,
    )
    val prod = listOf(prod("a", 100.0, 8))
    val sales = listOf(
      supplied(7, "2026-11-08"), // entered on the 7th, supplied from the 8th's stock
      supplied(8, "2026-11-09"), // entered on the 8th, supplied on the 9th
      supplied(8, ""),           // no supply date: counts on the day it was entered
    )
    val day8 = SarimStoreSummary.summarize(stores, prod, sales, emptyList(), Period.DAY, ep(8)).stores[0]
    assertEquals(60.0, day8.sold, 1e-9) // supplied on the 8th + no supply date on the 8th
    val day9 = SarimStoreSummary.summarize(stores, prod, sales, emptyList(), Period.DAY, ep(9)).stores[0]
    assertEquals(30.0, day9.sold, 1e-9)
    val day7 = SarimStoreSummary.summarize(stores, prod, sales, emptyList(), Period.DAY, ep(7)).stores[0]
    assertEquals(0.0, day7.sold, 1e-9)
  }

  @Test fun noSupplyDateUsesTheEntryDateShownOnTheSalesTab() {
    val s = SaleTransactionEntity(
      dateEpoch = ep(9), dateStr = "2026-11-08", mode = "SALE", customerId = "c1", customerName = "Ali", storeKey = "a", quantityKg = 10.0,
    )
    assertEquals(10.0, SarimStoreSummary.summarize(stores, emptyList(), listOf(s), emptyList(), Period.DAY, ep(8)).stores[0].sold, 1e-9)
    assertEquals(0.0, SarimStoreSummary.summarize(stores, emptyList(), listOf(s), emptyList(), Period.DAY, ep(9)).stores[0].sold, 1e-9)
  }

  @Test fun calculatorReturnsOverrideTheReturnEntriesLikeWeb() {
    fun calc(returned: Double, merged: Boolean = false, store: String = "") = CalculatorSettlementEntity(
      repName = "r1", fromDateEpoch = ep(29), toDateEpoch = ep(29), dateEpoch = ep(29), totalSoldKg = 0.0, returnedKg = returned,
      expiredKg = 0.0, sharedDeductionKg = 0.0, netSoldKg = 0.0, returnStoreKey = store, creditSalesQty = 0.0, commissionPerUnit = 0.0,
      commissionPaid = 0.0, recoveredCredit = 0.0, fieldExpenses = 0.0, receivedCash = 0.0, expectedCash = 0.0, status = "OK", statusDiff = 0.0,
      grossCommission = 0.0, commissionPayable = 0.0, totalCost = 0.0, grossRevenue = 0.0, netProfit = 0.0, creditIssuedValue = 0.0,
      isMerged = merged,
    )
    val ret = prod("a", 20.0, 29, isReturn = true).copy(returnedBy = "r1")
    val other = prod("a", 5.0, 29, isReturn = true).copy(returnedBy = "someone-else")
    // Entries total 25 kg, but the settlement's own return entry for rep r1 is 20 kg: Calculator figure wins.
    val a = SarimStoreSummary.summarize(stores, listOf(ret, other), emptyList(), emptyList(), Period.DAY, ep(29), listOf(calc(20.0))).stores[0]
    assertEquals(20.0, a.returns, 1e-9)
    // No settlement: plain sum of return entries.
    assertEquals(25.0, SarimStoreSummary.summarize(stores, listOf(ret, other), emptyList(), emptyList(), Period.DAY, ep(29)).stores[0].returns, 1e-9)
    // Merged settlement counts for its recorded return store only.
    val m = SarimStoreSummary.summarize(stores, listOf(ret), emptyList(), emptyList(), Period.DAY, ep(29), listOf(calc(12.0, merged = true, store = "b")))
    assertEquals(20.0, m.stores[0].returns, 1e-9)
    assertEquals(12.0, m.stores[1].returns, 1e-9)
  }
}
