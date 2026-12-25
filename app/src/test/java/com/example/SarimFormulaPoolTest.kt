package com.example

import com.example.data.local.FactoryBatchEntity
import com.example.data.local.ProductionEntryEntity
import com.example.data.repository.summary.FormulaPool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SarimFormulaPoolTest {
  private val day = 24L * 60 * 60 * 1000
  private val d0 = 1_700_000_000_000L - (1_700_000_000_000L % day) + day

  private fun batch(id: String, dayOffset: Int, units: Double, totalCost: Double, createdAt: Long = 0L) = FactoryBatchEntity(
    id = id, dateEpoch = d0 + dayOffset * day, formulaId = "F", formulaName = "F", unitsProduced = units, rawUsedKg = 0.0,
    outputKg = 0.0, materialsCost = totalCost, additionalCost = 0.0, totalCost = totalCost, costPerUnit = totalCost / units,
    createdAt = createdAt,
  )

  private fun entry(id: String, dayOffset: Int, units: Double, recordedCost: Double, createdAt: Long = 0L) = ProductionEntryEntity(
    id = id, dateEpoch = d0 + dayOffset * day, storeKey = "S", storeName = "S", formulaId = "F", formulaName = "F",
    grossWeightKg = 0.0, containerWeightKg = 0.0, netWeightKg = 0.0, formulaUnitsUsed = units, formulaUnitCost = recordedCost / units,
    totalFormulaCost = recordedCost, costPerKg = 0.0, salePricePerKg = 0.0, profitPerKg = 0.0, totalValue = 0.0, totalProfit = 0.0,
    createdAt = createdAt,
  )

  @Test
  fun noEntriesMeansThePlainAverageOfEveryBatch() {
    val b = listOf(batch("b1", 0, 2.0, 2000.0), batch("b2", 1, 2.0, 3111.12))
    assertEquals(1277.78, FormulaPool.averageUnitCost("F", b, emptyList())!!, 0.01)
  }

  @Test
  fun oldEntriesRecordedAtADifferentCostDoNotDistortTheAverageOfTheUnitsLeft() {
    // 100 units made at 1,000. 90 are used, but that entry was recorded at 900/unit (the old, live-price method).
    // Then 10 more units are made at 1,100. Replaying: after the take the pool holds 10 units at 1,000; then 20 units
    // worth 21,000 -> 1,050. Subtracting the recorded 81,000 from the 111,000 made would leave 30,000 / 20 = 1,500.
    val b = listOf(batch("b1", 0, 100.0, 100_000.0), batch("b2", 2, 10.0, 11_000.0))
    val e = listOf(entry("e1", 1, 90.0, 81_000.0))
    assertEquals(1050.0, FormulaPool.averageUnitCost("F", b, e)!!, 0.001)
  }

  @Test
  fun aBatchMadeTheSameDayIsAvailableToAnEntryOfThatDay() {
    val b = listOf(batch("b1", 0, 10.0, 10_000.0), batch("b2", 1, 10.0, 12_000.0))
    // Day 1: b2 is added first (1,100 average over 20 units), then 5 are used at 1,100 -> 15 units at 1,100.
    val e = listOf(entry("e1", 1, 5.0, 0.0))
    assertEquals(1100.0, FormulaPool.averageUnitCost("F", b, e)!!, 0.001)
  }

  @Test
  fun excludingAnEntryPutsItsUnitsBackForEditing() {
    val b = listOf(batch("b1", 0, 10.0, 10_000.0))
    val e = listOf(entry("e1", 1, 10.0, 10_000.0))
    assertNull(FormulaPool.averageUnitCost("F", b, e)) // nothing left
    assertEquals(1000.0, FormulaPool.averageUnitCost("F", b, e, excludeEntryId = "e1")!!, 0.001)
  }

  @Test
  fun noBatchesOrAnEmptyPoolCannotTellSoCallersFallBack() {
    assertNull(FormulaPool.averageUnitCost("F", emptyList(), emptyList()))
    assertNull(FormulaPool.averageUnitCost("F", listOf(batch("b1", 0, 5.0, 5000.0)), listOf(entry("e1", 1, 5.0, 5000.0))))
    assertNotNull(FormulaPool.averageUnitCost("F", listOf(batch("b1", 0, 5.0, 5000.0)), listOf(entry("e1", 1, 4.0, 4000.0))))
  }

  @Test
  fun deletedRowsAndReturnsAreIgnored() {
    val b = listOf(batch("b1", 0, 10.0, 10_000.0), batch("b2", 0, 10.0, 99_999.0).copy(isDeleted = true))
    val e = listOf(entry("e1", 1, 4.0, 4000.0).copy(isDeleted = true), entry("e2", 1, 4.0, 4000.0).copy(isReturn = true))
    assertEquals(1000.0, FormulaPool.averageUnitCost("F", b, e)!!, 0.001)
  }
}
