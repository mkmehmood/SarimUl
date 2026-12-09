package com.example

import com.example.data.local.*
import com.example.data.remote.InMemoryKvStorePersistence
import com.example.data.remote.UuidSyncRegistry
import com.example.data.repository.SarimLinkEngine
import com.example.data.repository.SarimRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SalesCollectionLinkMigrationTest {
  private val t0 = 1_700_000_000_000L

  private fun creditSale(id: String, total: Double, paid: Double, full: Boolean, cid: String, rep: Boolean = false, calcId: String? = null) =
    SaleTransactionEntity(
      id = id, dateEpoch = t0, mode = "SALE", paymentType = "CREDIT", customerId = "c1", customerName = "Zed",
      quantityKg = 1.0, pricePerKg = total, totalValue = total, isRepSale = rep, usedInCalcId = calcId,
      creditReceived = full || calcId != null, creditReceivedManually = full,
      partialPaymentReceived = paid,
      collectionAllocsJson = JsonCodecs.encodeCollectionAllocs(listOf(JsonCodecs.CollectionAllocItem(cid, paid, full))),
    )

  private fun collection(id: String, cash: Double, left: Double, vararg allocs: JsonCodecs.AllocationItem, rep: Boolean = false) =
    SaleTransactionEntity(
      id = id, dateEpoch = t0 + 1000, mode = "COLLECTION", paymentType = "COLLECTION", isCollection = true,
      customerId = "c1", customerName = "Zed", totalValue = left, profit = left, collectedAmount = cash,
      isRepSale = rep, allocationsJson = JsonCodecs.encodeAllocations(allocs.toList()),
    )

  @Test
  fun removesCollectionLinkAndKeepsCustomerBalance() {
    val sale = creditSale("s1", 1000.0, 1000.0, true, "col1")
    val col = collection("col1", 1000.0, 0.0, JsonCodecs.AllocationItem("s1", 1000.0, true))
    val before = SarimLinkEngine.partyOutstanding("Zed", listOf(sale, col))
    val plan = SarimLinkEngine.planSalesCollectionLinkRemoval(listOf(sale, col), emptyList(), t0 + 5000)
    val byId = plan.updatedSales.associateBy { it.id }
    val s = byId.getValue("s1")
    val c = byId.getValue("col1")
    assertEquals("[]", s.collectionAllocsJson)
    assertFalse(s.creditReceived)
    assertEquals(0.0, s.partialPaymentReceived, 0.001)
    assertEquals("[]", c.allocationsJson)
    assertEquals(1000.0, c.totalValue, 0.001)
    assertEquals(1, plan.parentsFixed)
    assertEquals(1, plan.collectionsFixed)
    val after = SarimLinkEngine.partyOutstanding("Zed", listOf(s, c))
    assertEquals(before, after, 0.01)
  }

  @Test
  fun partialLinkIsRemovedAndRemainingPartialKept() {
    val sale = creditSale("s1", 1000.0, 300.0, false, "col1").copy(partialPaymentReceived = 500.0)
    val col = collection("col1", 300.0, 0.0, JsonCodecs.AllocationItem("s1", 300.0, false))
    val plan = SarimLinkEngine.planSalesCollectionLinkRemoval(listOf(sale, col), emptyList(), t0)
    val s = plan.updatedSales.first { it.id == "s1" }
    assertEquals(200.0, s.partialPaymentReceived, 0.001)
    assertFalse(s.creditReceived)
  }

  @Test
  fun calculatorRepLinkedSaleStaysPaid() {
    val viaCalcId = creditSale("s1", 500.0, 500.0, true, "col1", calcId = "calc1")
    val viaSettlement = creditSale("s2", 700.0, 700.0, true, "col1")
    val col = collection("col1", 1200.0, 0.0, JsonCodecs.AllocationItem("s1", 500.0, true), JsonCodecs.AllocationItem("s2", 700.0, true))
    val settlement = CalculatorSettlementEntity(
      id = "calc2", repName = "RepA", fromDateEpoch = t0, toDateEpoch = t0, dateEpoch = t0, totalSoldKg = 0.0, returnedKg = 0.0,
      expiredKg = 0.0, sharedDeductionKg = 0.0, netSoldKg = 0.0, creditSalesQty = 0.0, commissionPerUnit = 0.0, commissionPaid = 0.0,
      recoveredCredit = 0.0, fieldExpenses = 0.0, receivedCash = 0.0, expectedCash = 0.0, status = "OK", statusDiff = 0.0,
      grossCommission = 0.0, commissionPayable = 0.0, totalCost = 0.0, grossRevenue = 0.0, netProfit = 0.0, creditIssuedValue = 0.0,
      linkedSalesIdsJson = JsonCodecs.encodeStrings(listOf("s2")),
    )
    val plan = SarimLinkEngine.planSalesCollectionLinkRemoval(listOf(viaCalcId, viaSettlement, col), listOf(settlement), t0)
    val byId = plan.updatedSales.associateBy { it.id }
    listOf("s1", "s2").forEach { id ->
      assertEquals("[]", byId.getValue(id).collectionAllocsJson)
      assertTrue("$id keeps credit received", byId.getValue(id).creditReceived)
    }
    assertEquals("calc1", byId.getValue("s1").usedInCalcId)
  }

  @Test
  fun repTabRecordsAreNotTouched() {
    val repSale = creditSale("r1", 400.0, 400.0, true, "rc1", rep = true)
    val repCol = collection("rc1", 400.0, 0.0, JsonCodecs.AllocationItem("r1", 400.0, true), rep = true)
    val plan = SarimLinkEngine.planSalesCollectionLinkRemoval(listOf(repSale, repCol), emptyList(), t0)
    assertTrue(plan.updatedSales.isEmpty())
  }

  @Test
  fun planIsIdempotent() {
    val sale = creditSale("s1", 1000.0, 1000.0, true, "col1")
    val col = collection("col1", 1000.0, 0.0, JsonCodecs.AllocationItem("s1", 1000.0, true))
    val first = SarimLinkEngine.planSalesCollectionLinkRemoval(listOf(sale, col), emptyList(), t0).updatedSales
    val second = SarimLinkEngine.planSalesCollectionLinkRemoval(first, emptyList(), t0)
    assertTrue(second.updatedSales.isEmpty())
  }

  @Test
  fun repositoryRunsMigrationOnlyOnce() = runBlocking {
    val dao = InMemorySarimDao()
    val repo = SarimRepository(dao, SafeSqliteCacheReader(dao), UuidSyncRegistry(InMemoryKvStorePersistence()))
    assertEquals(0, repo.migrateSalesCollectionLinksOnce())
    assertNull("empty database must not set the flag", dao.getKvByUserKey("migration_sales_collection_links_v1"))
    dao.upsertSale(creditSale("s1", 1000.0, 1000.0, true, "col1"))
    dao.upsertSale(collection("col1", 1000.0, 0.0, JsonCodecs.AllocationItem("s1", 1000.0, true)))
    assertEquals(1, repo.migrateSalesCollectionLinksOnce())
    assertEquals("[]", dao.getAllSales().first { it.id == "s1" }.collectionAllocsJson)
    assertEquals(0, repo.migrateSalesCollectionLinksOnce())
    assertEquals("done", dao.getKvByUserKey("migration_sales_collection_links_v1")?.value)
  }
}
