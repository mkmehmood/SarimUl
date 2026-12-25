package com.example

import com.example.data.repository.recycle.RecycleBinGrouping
import com.example.data.repository.RecycleBinRecord
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RecycleBinGroupingTest {
  private fun rec(id: String, type: String, deletedAt: Long, createdAt: Long = 1L) = RecycleBinRecord(
    id = id, tabCategory = "Sales Tab", title = "$type $id", subtitle = "", amountText = "100",
    deletedAt = deletedAt, entityType = type, createdAt = createdAt,
  )

  @Test
  fun saleAndItsLedgerEntryDeletedTogetherShowOnce() {
    val items = listOf(rec("led1", "LEDGER", 10_000), rec("sale1", "SALE", 10_000))
    val merged = RecycleBinGrouping.groupEntries(items, emptyMap(), listOf("sale1" to "led1"))
    assertEquals(1, merged.size)
    assertEquals("sale1", merged[0].id)
    assertEquals(listOf("led1"), merged[0].linked.map { it.id })
  }

  @Test
  fun recordsFromDifferentDeleteActionsStayApart() {
    val items = listOf(rec("led1", "LEDGER", 10_000), rec("sale1", "SALE", 10_000 + 3 * 24 * 3_600_000L))
    val merged = RecycleBinGrouping.groupEntries(items, emptyMap(), listOf("sale1" to "led1"))
    assertEquals(2, merged.size)
    assertTrue(merged.all { it.linked.isEmpty() })
  }

  @Test
  fun sharedDeletionGroupMergesEvenWithoutLinks_andParentLeads() {
    val items = listOf(
      rec("s1", "SALE", 20_000), rec("s2", "SALE", 20_001), rec("l1", "LEDGER", 20_002), rec("c1", "CUSTOMER", 20_003),
      rec("other", "SALE", 99_000),
    )
    val groups = mapOf("s1" to "grp_cust", "s2" to "grp_cust", "l1" to "grp_cust", "c1" to "grp_cust")
    val merged = RecycleBinGrouping.groupEntries(items, groups, emptyList())
    assertEquals(2, merged.size)
    val customer = merged.first { it.id == "c1" }
    assertEquals(setOf("s1", "s2", "l1"), customer.linked.map { it.id }.toSet())
    assertEquals("grp_cust", customer.groupId)
    assertEquals(listOf("SALE", "SALE", "LEDGER"), customer.linked.map { it.entityType })
  }

  @Test
  fun settlementLeadsItsLinkedSalesAndResultIsNewestFirst() {
    val items = listOf(rec("old", "PAYMENT", 1_000), rec("set1", "SETTLEMENT", 50_000), rec("a", "SALE", 50_100), rec("b", "SALE", 50_200))
    val merged = RecycleBinGrouping.groupEntries(items, emptyMap(), listOf("set1" to "a", "set1" to "b"))
    assertEquals(listOf("set1", "old"), merged.map { it.id })
    assertEquals(setOf("a", "b"), merged[0].linked.map { it.id }.toSet())
  }
}
