package com.example

import com.example.data.local.ApprovalRequestEntity
import com.example.data.model.ApprovalGrouping
import com.example.data.model.RecycleBinScope
import com.example.data.model.UserRole
import com.example.data.remote.firestore.SarimFirestoreSchema
import com.example.util.pdf.StatementKind
import com.example.util.pdf.StatementLayout
import com.example.util.pdf.StatementLine
import com.example.util.pdf.StatementSpec
import com.example.util.format.toInternationalDigits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecycleBinAndApprovalGroupingTest {
  @Test
  fun recycleBinScopeFiltersTabsByRoleAndRedactsMoney() {
    assertEquals(RecycleBinScope.ALL_FILTER_OPTIONS, RecycleBinScope.allowedFilterOptions(setOf(UserRole.ADMIN)))

    val salesOnly = RecycleBinScope.allowedFilterOptions(setOf(UserRole.SALES))
    assertTrue("Sales Tab" in salesOnly)
    assertFalse("Payments Tab" in salesOnly)
    assertTrue(RecycleBinScope.isCategoryAllowed("Sales Tab", setOf(UserRole.SALES)))
    assertFalse(RecycleBinScope.isCategoryAllowed("Payments Tab", setOf(UserRole.SALES)))

    assertEquals("42.5 kg", RecycleBinScope.redactRecycleAmount("42.5 kg", hideMoneyFigures = true))
    assertEquals("120 units", RecycleBinScope.redactRecycleAmount("120 units", hideMoneyFigures = true))
    assertEquals("••••", RecycleBinScope.redactRecycleAmount("Rs 12,500", hideMoneyFigures = true))
    assertEquals("Rs 12,500", RecycleBinScope.redactRecycleAmount("Rs 12,500", hideMoneyFigures = false))
  }

  @Test
  fun approvalGroupingBundlesFactoryWithInventoryAndFormatsSheet() {
    val factoryReq = ApprovalRequestEntity(
      id = "req_factory",
      targetCollection = SarimFirestoreSchema.COL_FACTORY,
      docId = "f1",
      category = "Factory",
      actionKind = "New",
      targetSummary = "Batch A",
      submittedBy = "Hamza",
      submittedRole = "Factory",
      createdAt = 1_732_000_000_000L,
      payloadJson = """
        {
          "date": "2026-11-28",
          "units": 200,
          "formulaName": "Special Green",
          "store": "s_main",
          "totalCost": 45000,
          "materialsUsed": [
            {"id": "inv1", "name": "Tobacco", "quantity": 25.0},
            {"id": "inv2", "name": "Lime", "quantity": 4.0}
          ]
        }
      """.trimIndent(),
    )
    val childInv1 = ApprovalRequestEntity(
      id = "req_inv1",
      targetCollection = SarimFirestoreSchema.COL_INVENTORY,
      docId = "inv1",
      category = "Inventory",
      actionKind = "Change",
      targetSummary = "Tobacco update",
      submittedBy = "Hamza",
      submittedRole = "Factory",
      createdAt = 1_732_000_000_000L,
      payloadJson = """{"name": "Tobacco", "quantity": 75.0}""",
    )
    val standaloneSale = ApprovalRequestEntity(
      id = "req_sale",
      targetCollection = SarimFirestoreSchema.COL_REP,
      docId = "sale1",
      category = "Rep Sales",
      actionKind = "New",
      targetSummary = "Bilal",
      submittedBy = "Usman",
      submittedRole = "Rep",
      createdAt = 1_732_000_500_000L,
      payloadJson = """
        {
          "date": "2026-11-28",
          "customerName": "Khan Traders",
          "paymentType": "COLLECTION",
          "collectedAmount": 12000,
          "salesRep": "Usman",
          "notes": "Morning pickup"
        }
      """.trimIndent(),
    )

    val groups = ApprovalGrouping.groupPending(listOf(factoryReq, childInv1, standaloneSale))
    assertEquals(2, groups.size)
    assertEquals(listOf("req_factory", "req_inv1"), groups[0].members.map { it.id })

    val row0 = ApprovalGrouping.toRowDisplay(groups[0], mapOf("s_main" to "Main Godown"), hideMoney = false)
    assertTrue(row0.subtitle.contains("1 materials"))
    val row1 = ApprovalGrouping.toRowDisplay(groups[1], emptyMap(), hideMoney = false)
    assertTrue(row1.isMoneyIn)
    assertEquals("Khan Traders", row1.title)

    val buckets = ApprovalGrouping.bucketByDay(listOf(row0, row1))
    assertEquals(1, buckets.size)
    assertEquals("2026-11-28", buckets[0].dayKey)

    val sheet = ApprovalGrouping.buildSheetModel(groups[0], mapOf("s_main" to "Main Godown"), hideMoney = false)
    assertEquals("Raw materials used (2)", sheet.sectionTitle)
    assertEquals(2, sheet.sectionLines.size)
    assertTrue(sheet.note.contains("stock update"))

    val bulk = ApprovalGrouping.buildBulkPrompt(approve = true, groups = groups)
    assertEquals("Approve all (2)?", bulk.title)
    assertEquals(3, bulk.members.size)
  }

  @Test
  fun sharedPhoneFormatAndStatementLayoutWorkAcrossPlatforms() {
    assertEquals("923001234567", toInternationalDigits("0300-1234567"))
    assertEquals("923001234567", toInternationalDigits("3001234567"))
    assertEquals("", toInternationalDigits("123"))

    val entitySpec = StatementSpec(
      kind = StatementKind.ENTITY,
      name = "Supplier A",
      phone = "03001234567",
      rangeLabel = "NOV 2026",
      lines = listOf(
        StatementLine("01 Nov", "OPENING", "Prior balance", "", "", "Rs 5,000 OWE"),
        StatementLine("02 Nov", "PAYMENT_IN", "Cash", "", "Rs 2,000", "Rs 3,000 OWE"),
      ),
      summary = listOf("Total" to "Rs 2,000"),
      closingLabel = "Closing",
      closingValue = "Rs 3,000 OWE",
      closingForText = "Rs 3,000 OWE",
    )
    assertEquals(6, StatementLayout.columnsFor(StatementKind.ENTITY).size)
    val rows = StatementLayout.rowsFor(entitySpec)
    assertEquals("\u2014", rows[0][2])
    assertEquals("IN", rows[1][2])
    assertEquals(0x007AC8, StatementLayout.accentRgb(StatementKind.ENTITY) and 0xFFFFFF)
  }
}
