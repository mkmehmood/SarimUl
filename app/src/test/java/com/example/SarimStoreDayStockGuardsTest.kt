package com.example

import com.example.data.local.ProductionEntryEntity
import com.example.data.local.SaleTransactionEntity
import com.example.data.local.StockTransferEntity
import com.example.data.repository.SarimLinkEngine
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Delete guards use the same per-store, per-day stock rule as the Sales tab (no carry-over between days). */
class SarimStoreDayStockGuardsTest {
  private fun prod(id: String, store: String, day: String, net: Double) = ProductionEntryEntity(
    id = id, dateEpoch = 0L, dateStr = day, storeKey = store, storeName = store.uppercase(), formulaId = "f", formulaName = "F",
    grossWeightKg = net, containerWeightKg = 0.0, netWeightKg = net, formulaUnitsUsed = 1.0, formulaUnitCost = 1.0,
    totalFormulaCost = 1.0, costPerKg = 1.0, salePricePerKg = 2.0, profitPerKg = 1.0, totalValue = net * 2, totalProfit = net,
  )

  private fun sale(id: String, store: String, day: String, kg: Double) = SaleTransactionEntity(
    id = id, dateEpoch = 0L, dateStr = day, supplyDate = day, mode = "SALE", customerId = "c", customerName = "C",
    storeKey = store, quantityKg = kg, pricePerKg = 2.0, totalValue = kg * 2,
  )

  private fun transfer(id: String, from: String, to: String, day: String, kg: Double) = StockTransferEntity(
    id = id, dateEpoch = 0L, dateStr = day, fromStoreKey = from, fromStoreName = from.uppercase(),
    toStoreKey = to, toStoreName = to.uppercase(), quantityKg = kg, outDocId = "o$id", inDocId = "i$id",
  )

  @Test
  fun productionDeleteIsBlockedWhenThatDayWasAlreadySoldEvenIfOtherDaysHaveStock() {
    val d0 = prod("p0", "s1", "2026-11-08", 100.0)
    val d1 = prod("p1", "s1", "2026-11-09", 100.0)
    val sales = listOf(sale("a", "s1", "2026-11-08", 80.0))
    val msg = SarimLinkEngine.getProductionDeleteBlockReason(d0, listOf(d0, d1), emptyList(), emptyList(), sales)
    assertNotNull(msg)
    assertTrue(msg!!.contains("2026-11-08") && msg.contains("per store per day"))
    // The other day has no sales, so it can go.
    assertNull(SarimLinkEngine.getProductionDeleteBlockReason(d1, listOf(d0, d1), emptyList(), emptyList(), sales))
  }

  @Test
  fun transferDeleteIsBlockedWhenTheDestinationDayAlreadySoldTheTransferredStock() {
    val p = prod("p", "s2", "2026-11-09", 100.0) // other-day stock must not cover the transfer day
    val t = transfer("t", "s1", "s2", "2026-11-08", 50.0)
    val sales = listOf(sale("a", "s2", "2026-11-08", 40.0))
    assertNotNull(SarimLinkEngine.getStockTransferDeleteBlockReason(t, listOf(p), sales, listOf(t), emptyList()))
    assertNull(SarimLinkEngine.getStockTransferDeleteBlockReason(t, listOf(p), emptyList(), listOf(t), emptyList()))
  }
}
