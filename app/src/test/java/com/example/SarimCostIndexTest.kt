package com.example

import com.example.data.local.ProductionEntryEntity
import com.example.util.CostIndex
import org.junit.Assert.assertEquals
import org.junit.Test

/** Cost per kg follows the web profit-cost.js rules: same-day production cost first, else the costed store average. */
class SarimCostIndexTest {
  private fun prod(store: String, date: String, net: Double, cost: Double, ret: Boolean = false, merged: Boolean = false) =
    ProductionEntryEntity(
      dateEpoch = 0L, storeKey = store, storeName = store, formulaId = "f", formulaName = "F",
      grossWeightKg = net, containerWeightKg = 0.0, netWeightKg = net, formulaUnitsUsed = 1.0, formulaUnitCost = cost,
      totalFormulaCost = cost, costPerKg = if (net > 0) cost / net else 0.0, salePricePerKg = 0.0, profitPerKg = 0.0,
      totalValue = 0.0, totalProfit = 0.0, dateStr = date, isReturn = ret, isMerged = merged,
    )

  @Test
  fun sameDayCostWins_otherwiseStoreAverage() {
    val idx = CostIndex.build(listOf(prod("z", "2026-01-01", 100.0, 10_000.0), prod("z", "2026-01-02", 100.0, 20_000.0)))
    assertEquals(100.0, idx.costPerKg("z", "2026-01-01"), 0.001)
    assertEquals(200.0, idx.costPerKg("z", "2026-01-02"), 0.001)
    assertEquals(150.0, idx.costPerKg("z", "2026-01-09"), 0.001) // no production that day -> average
  }

  @Test
  fun returnsAndZeroCostRecordsAreIgnored() {
    val idx = CostIndex.build(listOf(prod("z", "d", 100.0, 10_000.0), prod("z", "d", 50.0, 0.0), prod("z", "d", 40.0, 9_999.0, ret = true)))
    assertEquals(100.0, idx.costPerKg("z", ""), 0.001)
  }

  @Test
  fun mergedRecordsCountInAverageButNotSameDay() {
    val idx = CostIndex.build(listOf(prod("z", "2026-01-05", 100.0, 30_000.0, merged = true), prod("z", "2026-01-06", 100.0, 10_000.0)))
    assertEquals(200.0, idx.costPerKg("z", "2026-01-05"), 0.001) // merged skipped for the day -> store average
  }
}
