package com.example

import com.example.data.local.*
import com.example.data.remote.*
import com.example.data.repository.SarimLinkEngine
import com.example.data.repository.SarimRepository
import com.example.data.repository.SarimSyncAndBackupRepository
import com.example.util.SarimFormat
import com.example.viewmodel.SarimMetricsEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class SarimAuditAndSyncRoundTripTest {

  private lateinit var dao: InMemorySarimDao
  private lateinit var safeReader: SafeSqliteCacheReader
  private lateinit var uuidReg: UuidSyncRegistry
  private lateinit var repo: SarimRepository
  private lateinit var remote: SimulatedFirestoreRemote
  private lateinit var syncRepo: SarimSyncAndBackupRepository

  @Before
  fun setUp() {
    dao = InMemorySarimDao()
    safeReader = SafeSqliteCacheReader(dao)
    uuidReg = UuidSyncRegistry(InMemoryKvStorePersistence())
    repo = SarimRepository(dao, safeReader, uuidReg)
    remote = SimulatedFirestoreRemote()
    val lastSync = object : LastSyncStore {
      var lastSyncMs: Long = 0L
      override suspend fun setLastSync(millis: Long) {
        lastSyncMs = millis
      }
    }
    syncRepo = SarimSyncAndBackupRepository(dao, remote, lastSync, safeReader, uuidReg)
  }

  @Test
  fun salesAuditFixes_repairMissingPriceQtyCostNegativeProfitCashLedgerAndDatesCleanly() = runBlocking {
    val yesterday = SarimFormat.startOfDay(System.currentTimeMillis()) - 86_400_000L
    val ds = SarimFormat.dateInput(yesterday)
    val twoDaysAgo = yesterday - 86_400_000L
    val twoDaysAgoStr = SarimFormat.dateInput(twoDaysAgo)

    dao.upsertStore(
      StoreEntity(
        storeKey = "main",
        name = "Main Store",
        formulaId = "f1",
        salePricePerKg = 400.0,
      )
    )
    dao.upsertProductionEntry(
      ProductionEntryEntity(
        id = "prod_cost_1",
        dateEpoch = yesterday,
        storeKey = "main",
        storeName = "Main Store",
        formulaId = "f1",
        formulaName = "Std",
        grossWeightKg = 52.0,
        containerWeightKg = 2.0,
        netWeightKg = 50.0,
        formulaUnitsUsed = 1.0,
        formulaUnitCost = 10_000.0,
        totalFormulaCost = 10_000.0,
        costPerKg = 200.0,
        salePricePerKg = 400.0,
        profitPerKg = 200.0,
        totalValue = 20_000.0,
        totalProfit = 10_000.0,
        dateStr = ds,
      )
    )
    dao.upsertCustomer(
      CustomerEntity(id = "cust_1", name = "Khan Traders", phone = "03001112233")
    )

    // 1. Sale with pricePerKg = 0 & totalValue > 0, no cost, unreceived CASH, and future date
    val futureEpoch = yesterday + 7 * 86_400_000L
    val futureStr = SarimFormat.dateInput(futureEpoch)
    val badCashSale = SaleTransactionEntity(
      id = "sale_bad_1",
      dateEpoch = futureEpoch,
      supplyDate = futureStr,
      mode = "SALE",
      customerId = "cust_1",
      customerName = "Khan Traders",
      storeKey = "main",
      storeName = "Main Store",
      quantityKg = 10.0,
      pricePerKg = 0.0,
      totalValue = 4000.0,
      totalCost = 0.0,
      profit = 4000.0,
      paymentType = "CASH",
      amountReceived = 0.0,
      creditReceived = false,
      addToLedger = true,
      ledgerId = "led_sale_bad_1",
      dateStr = futureStr,
      createdAt = yesterday,
      updatedAt = yesterday,
    )
    dao.upsertSale(badCashSale)
    // Outdated ledger row on wrong date/amount
    dao.upsertLedgerEntry(
      DailyLedgerEntity(
        id = "led_sale_bad_1",
        dateEpoch = futureEpoch,
        type = "IN",
        amount = 100.0,
        mode = "Cash",
        party = "Khan Traders",
        sourceType = "SALE",
        sourceId = "sale_bad_1",
        dateStr = futureStr,
      )
    )

    // 2. Loss sale where negative profit fix must be accepted
    val lossSale = SaleTransactionEntity(
      id = "sale_loss_1",
      dateEpoch = yesterday,
      mode = "SALE",
      customerId = "cust_1",
      customerName = "Khan Traders",
      storeKey = "main",
      storeName = "Main Store",
      quantityKg = 10.0,
      pricePerKg = 150.0,
      totalValue = 1500.0,
      totalCost = 2000.0,
      profit = 1500.0, // mismatched profit (should be -500.0)
      paymentType = "CASH",
      amountReceived = 1500.0,
      creditReceived = true,
      dateStr = ds,
      createdAt = yesterday,
      updatedAt = yesterday,
    )
    dao.upsertSale(lossSale)

    val beforeSnap = computeAuditSnapshot()
    val priceFinding = beforeSnap.auditFindings.firstOrNull { it.code == "sale_total_mismatch" && it.recordId == "sale_bad_1" }
    assertNotNull("Expected sale_total_mismatch for pricePerKg == 0 sale", priceFinding)
    assertEquals("400.0", priceFinding!!.currentFieldValue)

    val noCostFinding = beforeSnap.auditFindings.firstOrNull { it.code == "sale_no_cost" && it.recordId == "sale_bad_1" }
    assertNotNull("Expected sale_no_cost", noCostFinding)
    assertTrue("Expected suggested cost > 0", (noCostFinding!!.currentFieldValue.toDoubleOrNull() ?: 0.0) > 0.0)

    assertTrue(beforeSnap.auditFindings.any { it.code == "future_date" && it.recordId == "sale_bad_1" })
    assertTrue(beforeSnap.auditFindings.any { it.code == "sale_cash_unreceived" && it.recordId == "sale_bad_1" })
    assertTrue(beforeSnap.auditFindings.any { it.code == "sale_profit_mismatch" && it.recordId == "sale_loss_1" })

    // Fix dateEpoch -> yesterday
    assertTrue(repo.applyAuditFix("SALE", "sale_bad_1", "dateEpoch", twoDaysAgo.toString()))
    // Fix pricePerKg -> 400.0
    assertTrue(repo.applyAuditFix("SALE", "sale_bad_1", "pricePerKg", "400.0"))
    // Fix totalCost -> 2000.0
    assertTrue(repo.applyAuditFix("SALE", "sale_bad_1", "totalCost", "2000.0"))
    // Fix creditReceived -> true
    assertTrue(repo.applyAuditFix("SALE", "sale_bad_1", "creditReceived", "true"))
    // Fix negative profit on loss sale (-500.0) and bump price above cost (250.0)
    assertTrue(repo.applyAuditFix("SALE", "sale_loss_1", "profit", "-500.0"))
    assertTrue(repo.applyAuditFix("SALE", "sale_loss_1", "pricePerKg", "250.0"))

    val fixedSale = dao.getAllSales().first { it.id == "sale_bad_1" }
    assertEquals(twoDaysAgo, fixedSale.dateEpoch)
    assertEquals(twoDaysAgoStr, fixedSale.dateStr)
    assertEquals(twoDaysAgoStr, fixedSale.supplyDate)
    assertEquals(400.0, fixedSale.pricePerKg, 0.01)
    assertEquals(4000.0, fixedSale.totalValue, 0.01)
    assertEquals(2000.0, fixedSale.totalCost, 0.01)
    assertEquals(2000.0, fixedSale.profit, 0.01)
    assertTrue(fixedSale.creditReceived)
    assertEquals(4000.0, fixedSale.amountReceived, 0.01)

    val fixedLedger = dao.getAllDailyLedger().first { it.id == "led_sale_bad_1" }
    assertEquals(4000.0, fixedLedger.amount, 0.01)
    assertEquals(twoDaysAgo, fixedLedger.dateEpoch)
    assertEquals(twoDaysAgoStr, fixedLedger.dateStr)

    val afterSnap = computeAuditSnapshot()
    assertTrue(
      "Expected zero remaining audit findings after fixes, found: ${afterSnap.auditFindings.map { it.id }}",
      afterSnap.auditFindings.isEmpty(),
    )
  }

  @Test
  fun auditFix_rejectsZeroCostAndZeroMaterialResetsAndPrefillsEmpty(): Unit = runBlocking {
    val yesterday = SarimFormat.startOfDay(System.currentTimeMillis()) - 86_400_000L
    val ds = SarimFormat.dateInput(yesterday)
    dao.upsertSale(
      SaleTransactionEntity(
        id = "sale_zero_cost",
        dateEpoch = yesterday,
        mode = "SALE",
        customerId = "c1",
        customerName = "Client",
        storeKey = "main",
        storeName = "Main",
        quantityKg = 5.0,
        pricePerKg = 300.0,
        totalValue = 1500.0,
        totalCost = 0.0,
        profit = 1500.0,
        paymentType = "CASH",
        creditReceived = true,
        dateStr = ds,
      )
    )
    dao.upsertRawMaterial(RawMaterialEntity(id = "mat_oos", name = "Cardamom", stockKg = 0.0, avgCostPerKg = 0.0))
    dao.upsertRawMaterial(RawMaterialEntity(id = "mat_nocost", name = "Clove", stockKg = 10.0, avgCostPerKg = 0.0))

    val snap = computeAuditSnapshot()
    assertEquals("", snap.auditFindings.first { it.code == "oos_mat" }.currentFieldValue)
    assertEquals("", snap.auditFindings.first { it.code == "inv_bad_cost" }.currentFieldValue)

    assertThrows(IllegalStateException::class.java) {
      runBlocking { repo.applyAuditFix("SALE", "sale_zero_cost", "totalCost", "0") }
    }
    assertThrows(IllegalStateException::class.java) {
      runBlocking { repo.applyAuditFix("MATERIAL", "mat_oos", "stockKg", "0") }
    }
    assertThrows(IllegalStateException::class.java) {
      runBlocking { repo.applyAuditFix("MATERIAL", "mat_nocost", "avgCostPerKg", "0") }
    }
    return@runBlocking
  }

  @Test
  fun linkAuditAndFirestoreMergeRoundTrip_neverResurrectsClearedAllocsOrRepeatsError() = runBlocking {
    val yesterday = SarimFormat.startOfDay(System.currentTimeMillis()) - 86_400_000L
    val ds = SarimFormat.dateInput(yesterday)

    // Pre-populate Firestore with stale polluted versions of a sale & collection
    val staleRemoteSale = linkedMapOf<String, Any?>(
      "id" to "sale_cr_1",
      "date" to ds,
      "timestamp" to yesterday,
      "mode" to "SALE",
      "customerId" to "cust_a",
      "customerName" to "Customer A",
      "store" to "main",
      "storeName" to "Main Store",
      "quantity" to 10.0,
      "pricePerKg" to 300.0,
      "totalValue" to 3000.0,
      "totalCost" to 2000.0,
      "profit" to 1000.0,
      "paymentType" to "CREDIT",
      "creditReceived" to true,
      "partialPaymentReceived" to 5000.0, // stale over-paid figure
      "collectionAllocs" to listOf(
        mapOf("collectionId" to "col_broken_dup", "amount" to 5000.0)
      ),
      "createdAt" to yesterday,
      "updatedAt" to yesterday,
    )
    remote.collections[SarimWebSchema.COL_SALES] = mutableMapOf("sale_cr_1" to staleRemoteSale)

    // Mirror stale over-allocated + duplicated + mismatched-total state locally
    dao.upsertCustomer(CustomerEntity(id = "cust_a", name = "Customer A"))
    dao.upsertSale(
      SaleTransactionEntity(
        id = "sale_cr_1",
        dateEpoch = yesterday,
        mode = "SALE",
        customerId = "cust_a",
        customerName = "Customer A",
        storeKey = "main",
        storeName = "Main Store",
        quantityKg = 10.0,
        pricePerKg = 300.0,
        totalValue = 3000.0,
        totalCost = 2000.0,
        profit = 1000.0,
        paymentType = "CREDIT",
        creditReceived = true,
        partialPaymentReceived = 5000.0,
        collectionAllocsJson = JsonCodecs.encodeCollectionAllocs(
          listOf(JsonCodecs.CollectionAllocItem(cid = "col_1", amount = 5000.0, full = true))
        ),
        dateStr = ds,
        createdAt = yesterday,
        updatedAt = yesterday,
      )
    )
    // Collection whose allocations list duplicate saleIds and exceed sale's totalValue (2000 + 2000 + 1000)
    // and whose cashLeft/totalValue doesn't match collected - allocs
    dao.upsertSale(
      SaleTransactionEntity(
        id = "col_1",
        dateEpoch = yesterday,
        mode = "COLLECTION",
        isCollection = true,
        customerId = "cust_a",
        customerName = "Customer A",
        totalValue = 999.0, // corrupted cached leftover
        profit = 999.0,
        amountReceived = 5000.0,
        collectedAmount = 5000.0,
        allocationsJson = JsonCodecs.encodeAllocations(
          listOf(
            JsonCodecs.AllocationItem(saleId = "sale_cr_1", amount = 2000.0, full = false),
            JsonCodecs.AllocationItem(saleId = "sale_cr_1", amount = 2000.0, full = false), // duplicate pointing to same sale
            JsonCodecs.AllocationItem(saleId = "missing_sale", amount = 500.0, full = false), // broken link
          )
        ),
        dateStr = ds,
        createdAt = yesterday,
        updatedAt = yesterday,
      )
    )

    val beforeIssues = SarimLinkEngine.auditLinks(dao.getAllSales(), dao.getAllSettlements())
    assertTrue("Expected link issues before repair", beforeIssues.isNotEmpty())

    // Run repairSaleLinks via Overview audit fix
    val repaired = repo.applyAuditFix("LINK_REPAIR", "col_1", "linkRepair", "1")
    assertTrue(repaired)

    // Verify local state after repair: legacy collection->sale links are stripped and 0 link issues remain!
    val afterIssuesLocal = SarimLinkEngine.auditLinks(dao.getAllSales(), dao.getAllSettlements())
    assertTrue("Expected 0 link issues locally, found: $afterIssuesLocal", afterIssuesLocal.isEmpty())

    val repairedSale = dao.getAllSales().first { it.id == "sale_cr_1" }
    val repairedCol = dao.getAllSales().first { it.id == "col_1" }
    assertEquals(0.0, repairedSale.partialPaymentReceived, 0.01)
    assertFalse(repairedSale.creditReceived)
    assertEquals(emptyList<JsonCodecs.CollectionAllocItem>(), JsonCodecs.decodeCollectionAllocs(repairedSale.collectionAllocsJson))
    assertEquals(5000.0, repairedCol.totalValue, 0.01)
    assertEquals(emptyList<JsonCodecs.AllocationItem>(), JsonCodecs.decodeAllocations(repairedCol.allocationsJson))

    // Also delete col_1 and reconcileLinkedData to mirror deletion sync path
    dao.softDeleteSale("col_1", yesterday + 5000L)
    repo.reconcileLinkedData(yesterday + 5000L)

    val clearedSale = dao.getAllSales().first { it.id == "sale_cr_1" }
    assertEquals(0.0, clearedSale.partialPaymentReceived, 0.01)
    assertFalse(clearedSale.creditReceived)
    assertEquals(emptyList<JsonCodecs.CollectionAllocItem>(), JsonCodecs.decodeCollectionAllocs(clearedSale.collectionAllocsJson))

    // Verify outbox JSON explicitly carries "collectionAllocs": null instead of dropping the key!
    val outboxRows = safeReader.getOutboxAllOnce()
    val saleOutbox = outboxRows.firstOrNull { it.collection == SarimWebSchema.COL_SALES && it.docId == "sale_cr_1" }
    assertNotNull("Expected sale_cr_1 in outbox", saleOutbox)
    val parsedOutboxMap = JsonCodecs.decodeObjectPreservingNulls(saleOutbox!!.payload.orEmpty())
    assertTrue("Outbox payload must explicitly retain null key for collectionAllocs", parsedOutboxMap.containsKey("collectionAllocs"))
    assertNull(parsedOutboxMap["collectionAllocs"])

    // Sync twice (push + pull round-trip through simulated SetOptions.merge() with FieldValue.delete())
    val firstSync = syncRepo.syncWithFirestore(isGated = false, session = null)
    assertTrue("First sync failed: ${firstSync.exceptionOrNull()}", firstSync.isSuccess)
    // Simulate a second pull cycle right away
    val secondSync = syncRepo.syncWithFirestore(isGated = false, session = null)
    assertTrue("Second sync failed: ${secondSync.exceptionOrNull()}", secondSync.isSuccess)

    // Ensure Firestore doc no longer has stale collectionAllocs!
    val remoteDocAfter = remote.collections[SarimWebSchema.COL_SALES]?.get("sale_cr_1")
    assertNotNull(remoteDocAfter)
    assertFalse(
      "Firestore SetOptions.merge() must delete null keys via FieldValue.delete()",
      remoteDocAfter!!.containsKey("collectionAllocs"),
    )

    // Ensure post-sync local state didn't revert and Overview Audit stays completely clean!
    val finalSale = dao.getAllSales().first { it.id == "sale_cr_1" }
    assertFalse(finalSale.creditReceived)
    assertEquals(0.0, finalSale.partialPaymentReceived, 0.01)
    assertEquals(emptyList<JsonCodecs.CollectionAllocItem>(), JsonCodecs.decodeCollectionAllocs(finalSale.collectionAllocsJson))

    val postSyncAudit = SarimLinkEngine.auditLinks(dao.getAllSales(), dao.getAllSettlements())
    assertTrue("Post-sync link audit must stay clean: $postSyncAudit", postSyncAudit.isEmpty())
    val postSyncSnap = computeAuditSnapshot()
    assertTrue("Post-sync sales audit findings must be empty: ${postSyncSnap.auditFindings}", postSyncSnap.auditFindings.isEmpty())
  }

  @Test
  fun auditDeleteAndSameMillisecondPushTie_neverRevertsRepairedRecord() = runBlocking {
    val yesterday = SarimFormat.startOfDay(System.currentTimeMillis()) - 86_400_000L
    val ds = SarimFormat.dateInput(yesterday)

    // Duplicate identical sales -> one will be deleted via deleteAuditRecord
    val orig = SaleTransactionEntity(
      id = "sale_dup_1",
      dateEpoch = yesterday,
      mode = "SALE",
      customerId = "c1",
      customerName = "Babar",
      storeKey = "main",
      storeName = "Main Store",
      quantityKg = 10.0,
      pricePerKg = 300.0,
      totalValue = 3000.0,
      totalCost = 2000.0,
      profit = 1000.0,
      paymentType = "CASH",
      amountReceived = 3000.0,
      creditReceived = true,
      dateStr = ds,
      createdAt = yesterday,
      updatedAt = yesterday,
    )
    val dup = orig.copy(id = "sale_dup_2")
    dao.upsertSale(orig)
    dao.upsertSale(dup)

    val dupSnap = computeAuditSnapshot()
    assertTrue(dupSnap.auditFindings.any { it.code == "duplicate_record" && it.recordId == "sale_dup_2" })
    repo.deleteAuditRecord("SALE", "sale_dup_2")
    assertTrue(dao.getAllSales().first { it.id == "sale_dup_2" }.isDeleted)

    // Seed a distinct uncosted sale -> fix cost -> push to Firestore -> overwrite Firestore doc with SAME updatedAt but stale totalCost=0
    val tieSale = orig.copy(id = "sale_tie_1", customerName = "Zain", timeStr = "14:30", totalCost = 0.0, profit = 3000.0)
    dao.upsertSale(tieSale)
    assertTrue(repo.applyAuditFix("SALE", "sale_tie_1", "totalCost", "1800.0"))
    val fixedLocal = dao.getAllSales().first { it.id == "sale_tie_1" }

    // First sync pushes fixedLocal and records recentLocalPushTs("sales:sale_tie_1", fixedLocal.updatedAt)
    val sync1 = syncRepo.syncWithFirestore(isGated = false, session = null)
    assertTrue("sync1 failed: ${sync1.exceptionOrNull()}", sync1.isSuccess)

    // Simulate Firestore returning stale cached snapshot with SAME millisecond updatedAt (tie!)
    val staleSameMsMap = SarimWebSchema.saleToMap(fixedLocal.copy(totalCost = 0.0, profit = 3000.0)).toMutableMap()
    staleSameMsMap["updatedAt"] = fixedLocal.updatedAt
    remote.collections[SarimWebSchema.COL_SALES]?.put("sale_tie_1", staleSameMsMap)

    val sync2 = syncRepo.syncWithFirestore(isGated = false, session = null)
    assertTrue("sync2 failed: ${sync2.exceptionOrNull()}", sync2.isSuccess)

    val localAfterPull = dao.getAllSales().first { it.id == "sale_tie_1" }
    assertEquals("Same-ms tie must NOT overwrite newly pushed fix", 1800.0, localAfterPull.totalCost, 0.01)
    assertEquals(1200.0, localAfterPull.profit, 0.01)

    val finalSnap = computeAuditSnapshot()
    assertTrue("No audit findings expected after delete + tie sync: ${finalSnap.auditFindings}", finalSnap.auditFindings.isEmpty())
  }

  @Test
  fun standaloneExpenseAuditFixes_repairAmountDateAndNewIdCleanly() = runBlocking {
    val yesterday = SarimFormat.startOfDay(System.currentTimeMillis()) - 86_400_000L
    val futureEpoch = yesterday + 10L * 86_400_000L
    val badExp = ExpenseRecordEntity(
      id = "exp_bad_standalone",
      name = "Generator Repair",
      amount = 0.0,
      date = SarimFormat.dateInput(futureEpoch),
      dateEpoch = futureEpoch,
      category = "Maintenance",
    )
    dao.upsertExpense(badExp)

    val beforeSnap = computeAuditSnapshot()
    assertTrue(beforeSnap.auditFindings.any { it.recordType == "EXPENSE" && it.recordId == "exp_bad_standalone" && it.code == "exp_bad_amount" })
    assertTrue(beforeSnap.auditFindings.any { it.recordType == "EXPENSE" && it.recordId == "exp_bad_standalone" && it.code == "future_date" })

    assertTrue(repo.applyAuditFix("EXPENSE", "exp_bad_standalone", "amount", "750.0"))
    assertTrue(repo.applyAuditFix("EXPENSE", "exp_bad_standalone", "dateEpoch", yesterday.toString()))

    val fixed = dao.getAllExpenses().first { it.id == "exp_bad_standalone" && !it.isDeleted }
    assertEquals(750.0, fixed.amount, 0.01)
    assertEquals(SarimFormat.dateInput(yesterday), fixed.date)
    assertEquals(yesterday, fixed.dateEpoch)

    assertTrue(repo.applyAuditFix("EXPENSE", "exp_bad_standalone", "newId", ""))
    assertTrue(dao.getAllExpenses().first { it.id == "exp_bad_standalone" }.isDeleted)
    val reId = dao.getAllExpenses().first { !it.isDeleted && it.name == "Generator Repair" }
    assertTrue(reId.id != "exp_bad_standalone")
    assertEquals(750.0, reId.amount, 0.01)

    val afterSnap = computeAuditSnapshot()
    assertTrue("Expected no remaining audit findings: ${afterSnap.auditFindings}", afterSnap.auditFindings.isEmpty())
  }

  private suspend fun computeAuditSnapshot() = SarimMetricsEngine.compute(
    stores = dao.getAllStores(),
    materials = dao.getAllRawMaterials(),
    formulas = dao.getAllFormulas(),
    production = dao.getAllProductionEntries(),
    sales = dao.getAllSales(),
    customers = dao.getAllCustomers(),
    entities = dao.getAllPaymentEntities(),
    payments = dao.getAllPaymentTransactions(),
    ledger = dao.getAllDailyLedger(),
    settlements = dao.getAllSettlements(),
    stockTransfers = dao.getAllStockTransfers(),
    accounts = dao.getAllAccounts(),
    expenses = dao.getAllExpenses(),
  )

  /**
   * In-memory Firestore simulation implementing exact `SetOptions.merge()` + `FieldValue.delete()`
   * semantics for null map entries, matching [com.example.data.remote.FirebaseSyncManager].
   */
  private class SimulatedFirestoreRemote : SyncRemote {
    val collections = linkedMapOf<String, MutableMap<String, MutableMap<String, Any?>>>()
    val singletons = linkedMapOf<String, MutableMap<String, Any?>>()
    private val syncUser = object : SyncUser {
      override val uid: String = "admin_1"
      override val displayName: String = "Admin"
      override val email: String = "admin@sarim.test"
    }

    private fun mergeDoc(col: String, docId: String, patch: Map<String, Any?>) {
      val colMap = collections.getOrPut(col) { linkedMapOf() }
      val target = colMap.getOrPut(docId) { linkedMapOf() }
      patch.forEach { (k, v) ->
        if (v == null) {
          target.remove(k) // FieldValue.delete()
        } else {
          target[k] = v
        }
      }
    }

    override fun currentSyncUser(): SyncUser = syncUser
    override suspend fun resolveWorkspaceRootUid(): String = syncUser.uid

    override suspend fun pushCollectionBatch(
      collectionName: String,
      docs: List<Pair<String, Map<String, Any?>>>,
    ): Result<Int> {
      docs.forEach { (id, map) -> mergeDoc(collectionName, id, map) }
      return Result.success(docs.size)
    }

    override suspend fun pushSingletonDoc(collectionName: String, docId: String, data: Map<String, Any?>): Result<Unit> {
      val target = singletons.getOrPut("$collectionName/$docId") { linkedMapOf() }
      data.forEach { (k, v) -> if (v == null) target.remove(k) else target[k] = v }
      return Result.success(Unit)
    }

    @Suppress("UNCHECKED_CAST")
    override suspend fun fetchSingletonDoc(collectionName: String, docId: String): Result<Map<String, Any>?> =
      Result.success(singletons["$collectionName/$docId"]?.filterValues { it != null } as? Map<String, Any>)

    @Suppress("UNCHECKED_CAST")
    override suspend fun fetchCollectionDocs(collectionName: String): Result<List<Pair<String, Map<String, Any>>>> {
      val list = collections[collectionName].orEmpty().map { (id, data) ->
        id to (data.filterValues { it != null } as Map<String, Any>)
      }
      return Result.success(list)
    }

    @Suppress("UNCHECKED_CAST")
    override suspend fun fetchSingleCloudDoc(collection: String, docId: String): Result<Map<String, Any>?> =
      Result.success(collections[collection]?.get(docId)?.filterValues { it != null } as? Map<String, Any>)

    override suspend fun commitCollectionChanges(
      collection: String,
      deleteIds: List<String>,
      writes: List<Map<String, Any?>>,
    ): Result<Int> {
      val colMap = collections.getOrPut(collection) { linkedMapOf() }
      deleteIds.forEach { colMap.remove(it) }
      writes.forEach { w ->
        val id = w["id"]?.toString()?.takeIf { it.isNotBlank() } ?: return@forEach
        mergeDoc(collection, id, w)
      }
      return Result.success(deleteIds.size + writes.size)
    }

    override suspend fun pushDeletionTombstones(tombstones: List<DeletionTombstoneEntity>): Result<Int> {
      tombstones.forEach { t ->
        mergeDoc(t.collection, t.recordId, emptyMap())
        collections[t.collection]?.remove(t.recordId)
      }
      return Result.success(tombstones.size)
    }

    override suspend fun purgeDeletionTombstones(): Result<Int> = Result.success(0)
    override suspend fun emitSyncUpdate(collections: Collection<String>) {}
    override suspend fun submitPendingBatch(
      items: List<PendingSubmitItem>,
      whoUid: String,
      whoName: String,
      whoEmail: String,
    ): Result<Int> = Result.success(items.size)

    override suspend fun loadWorkspaceAccounts(wsUid: String): Result<List<AppAccountEntity>> =
      Result.success(emptyList())

    override suspend fun fetchOwnPendingDocs(selfUid: String): Result<List<Pair<String, Map<String, Any>>>> =
      Result.success(emptyList())

    override suspend fun drainOutboxOp(
      op: NdappOutboxEntity,
      isGated: Boolean,
      whoUid: String,
      whoName: String,
      whoEmail: String,
      isEdit: Boolean,
    ): Result<Unit> {
      if (op.action == "delete") {
        collections[op.collection]?.remove(op.docId)
      } else {
        val raw = JsonCodecs.decodeObjectPreservingNulls(op.payload.orEmpty())
        mergeDoc(op.collection, op.docId, raw)
      }
      return Result.success(Unit)
    }

    override suspend fun discardApprovalsBatch(
      items: List<ApprovalRequestEntity>,
      deciderUid: String,
      deciderName: String,
    ): Result<Int> = Result.success(items.size)

    override suspend fun commitApprovalsBatch(
      items: List<ApprovalRequestEntity>,
      deciderUid: String,
      deciderName: String,
    ): Result<Int> = Result.success(items.size)

    override suspend fun deleteOwnPendingDoc(pendingId: String) {}
  }
}
