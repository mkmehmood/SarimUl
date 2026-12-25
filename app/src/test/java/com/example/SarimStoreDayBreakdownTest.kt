package com.example

import com.example.data.local.ProductionEntryEntity
import com.example.data.local.SaleTransactionEntity
import com.example.data.repository.summary.SarimStoreSummary
import com.example.data.repository.summary.SarimStoreSummary.Period
import com.example.util.format.SarimFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SarimStoreDayBreakdownTest {
  @Test
  fun dailyBreakdown_carriesStockForwardAndListsCustomersPerDay() {
    val today = SarimFormat.startOfDay(System.currentTimeMillis()) + 12 * 3_600_000L
    val yesterday = Calendar.getInstance().apply { timeInMillis = today; add(Calendar.DAY_OF_YEAR, -1) }.timeInMillis
    fun prod(id: String, epoch: Long, kg: Double) = ProductionEntryEntity(
      id = id, dateEpoch = epoch, storeKey = "s1", storeName = "S1", formulaId = "f1", formulaName = "F1",
      grossWeightKg = kg, containerWeightKg = 0.0, netWeightKg = kg, formulaUnitsUsed = 1.0,
      formulaUnitCost = 1000.0, totalFormulaCost = 1000.0, costPerKg = 10.0, salePricePerKg = 40.0,
      profitPerKg = 30.0, totalValue = kg * 40.0, totalProfit = kg * 30.0, dateStr = SarimFormat.dateInput(epoch),
    )
    fun sale(id: String, epoch: Long, who: String, kg: Double) = SaleTransactionEntity(
      id = id, dateEpoch = epoch, mode = "SALE", customerId = "c_$who", customerName = who, storeKey = "s1",
      quantityKg = kg, pricePerKg = 40.0, totalValue = kg * 40.0, totalCost = kg * 10.0, profit = kg * 30.0,
      paymentType = "CASH", amountReceived = kg * 40.0, dateStr = SarimFormat.dateInput(epoch), supplyDate = SarimFormat.dateInput(epoch),
    )
    val rows = SarimStoreSummary.dailyBreakdown(
      stores = listOf("s1" to "S1"),
      production = listOf(prod("p1", yesterday, 100.0), prod("p2", today, 50.0)),
      sales = listOf(sale("a", yesterday, "Ali", 40.0), sale("b", today, "Bilal", 30.0), sale("c", today, "Ali", 10.0)),
      transfers = emptyList(),
      period = Period.WEEK,
      anchor = today,
    )
    assertEquals(2, rows.size)
    // newest first
    val t = rows[0]
    assertEquals(60.0, t.opening, 0.01)
    assertEquals(50.0, t.production, 0.01)
    assertEquals(40.0, t.sold, 0.01)
    assertEquals(70.0, t.remaining, 0.01)
    assertEquals(listOf("Bilal", "Ali"), t.customers.map { it.name })
    val y = rows[1]
    assertEquals(0.0, y.opening, 0.01)
    assertEquals(60.0, y.remaining, 0.01)
    assertEquals(listOf("Ali"), y.customers.map { it.name })
    assertTrue(SarimStoreSummary.dailyBreakdown(listOf("s1" to "S1"), emptyList(), emptyList(), emptyList(), Period.DAY, today).isEmpty())
  }
}
