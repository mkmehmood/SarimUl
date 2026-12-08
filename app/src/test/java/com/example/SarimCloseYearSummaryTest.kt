package com.example

import com.example.data.backup.Rec
import com.example.data.backup.YearCloseMerge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Web `generateCloseYearSummary` parity: the preview shown before a financial year is closed. */
class SarimCloseYearSummaryTest {
  private fun module(s: com.example.data.backup.CloseYearSummary, id: String) = s.modules.first { it.id == id }

  @Test fun listsTheEightWebModulesInOrder() {
    val s = YearCloseMerge.summarize(emptyMap(), emptyList())
    assertEquals(listOf("prod", "sales", "calc", "pay", "factory", "repsales", "exp", "ret"), s.modules.map { it.id })
    assertEquals(YearCloseMerge.COLLECTIONS, s.modules.map { it.collection })
    assertTrue(s.modules.none { it.hasData })
    assertEquals(0, s.totalRecords)
  }

  @Test fun salesCountsSettledAndCreditAndIgnoresAlreadyMerged() {
    val sales = listOf<Rec>(
      mapOf("id" to "a", "customerName" to "Ali", "paymentType" to "CASH"),
      mapOf("id" to "b", "customerName" to "Ali", "paymentType" to "CREDIT", "creditReceived" to true),
      mapOf("id" to "c", "customerName" to "Bob", "paymentType" to "CREDIT", "creditReceived" to false),
      mapOf("id" to "sale-merged-1", "customerName" to "Cat", "paymentType" to "CREDIT", "isMerged" to true),
    )
    val m = module(YearCloseMerge.summarize(mapOf("sales" to sales), emptyList()), "sales")
    assertEquals(3, m.recordCount)
    assertEquals("2/1", m.details.first { it.first == "Settled/Credit" }.second)
    assertEquals("3 balances", m.mergeNote) // customers: Ali, Bob, Cat (merged rows still name a customer, as on the web)
    assertTrue(m.hasData)
  }

  @Test fun productionDescribesStoreCardsReturnCardsAndKeptTransfers() {
    val prod = listOf<Rec>(
      mapOf("id" to "p1", "store" to "zubair"),
      mapOf("id" to "p2", "store" to "mahmood"),
      mapOf("id" to "r1", "store" to "zubair", "isReturn" to true, "returnedBy" to "Rep A"),
      mapOf("id" to "t1", "store" to "zubair", "isTransfer" to true),
    )
    val m = module(YearCloseMerge.summarize(mapOf("production" to prod), emptyList()) { it.uppercase() }, "prod")
    assertEquals(4, m.recordCount)
    assertEquals("ZUBAIR, MAHMOOD", m.details.first { it.first == "Stores" }.second)
    assertEquals("1 (Rep A)", m.details.first { it.first == "Returns" }.second)
    assertEquals("1 (kept as-is)", m.details.first { it.first == "Transfers" }.second)
    assertEquals("3 cards (2 store + 1 ret) + 1 transfer kept", m.mergeNote)
  }

  @Test fun paymentsCountsEntitiesAndNonZeroNetBalances() {
    val tx = listOf<Rec>(
      mapOf("id" to "1", "entityId" to "e1", "type" to "IN", "amount" to 500),
      mapOf("id" to "2", "entityId" to "e1", "type" to "OUT", "amount" to 200),
      mapOf("id" to "3", "entityId" to "e2", "type" to "IN", "amount" to 100),
      mapOf("id" to "4", "entityId" to "e2", "type" to "OUT", "amount" to 100),
    )
    val ents = listOf<Rec>(mapOf("id" to "e1", "name" to "One"), mapOf("id" to "e2", "name" to "Two"))
    val m = module(YearCloseMerge.summarize(mapOf("transactions" to tx), ents), "pay")
    assertEquals(4, m.recordCount)
    assertEquals("2", m.details.first { it.first == "Entities" }.second)
    assertEquals("1", m.details.first { it.first == "w/ balance" }.second) // e2 nets to zero and is dropped
    assertEquals("1 opening bal.", m.mergeNote)
  }

  @Test fun repSalesSkipsRowsWithoutARealRep() {
    val rep = listOf<Rec>(
      mapOf("id" to "1", "customerName" to "C1", "salesRep" to "R1", "paymentType" to "CASH"),
      mapOf("id" to "2", "customerName" to "C2", "salesRep" to "ADMIN", "paymentType" to "CASH"),
      mapOf("id" to "3", "customerName" to "C3", "salesRep" to "NONE", "paymentType" to "CASH"),
    )
    val m = module(YearCloseMerge.summarize(mapOf("rep" to rep), emptyList()), "repsales")
    assertEquals(1, m.recordCount)
    assertFalse(m.details.isEmpty())
  }
}
