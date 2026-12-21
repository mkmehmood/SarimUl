package com.example

import com.example.data.local.*
import com.example.data.remote.*
import com.example.data.repository.SarimLegacyCloudMigration
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class SarimLegacyCloudMigrationTest {
  private val now = 1_700_000_000_000L

  private lateinit var dao: InMemorySarimDao
  private lateinit var cloud: InMemorySyncRemote
  private lateinit var safeReader: SafeSqliteCacheReader
  private lateinit var uuidRegistry: UuidSyncRegistry
  private lateinit var migration: SarimLegacyCloudMigration

  @BeforeTest
  fun setUp() {
    dao = InMemorySarimDao()
    cloud = InMemorySyncRemote()
    safeReader = SafeSqliteCacheReader(dao)
    uuidRegistry = UuidSyncRegistry(InMemoryKvStorePersistence())
    migration = SarimLegacyCloudMigration(dao, cloud, safeReader, uuidRegistry)
  }

  private fun seedAllLegacyAndPreservedData() = runBlocking {
    // 1. Legacy split stock transfer (pair id = trf_stock_1)
    cloud.putDoc(
      SarimFirestoreSchema.COL_PRODUCTION, "trf_s_out",
      mapOf(
        "id" to "trf_s_out", "date" to "2023-11-14", "store" to "s1",
        "transferPeerStore" to "s2", "net" to 12.5, "isTransfer" to true,
        "transferDirection" to "out", "transferPairId" to "trf_stock_1",
        "transferNote" to "move stock", "timestamp" to now, "createdAt" to now, "updatedAt" to now,
      ),
    )
    cloud.putDoc(
      SarimFirestoreSchema.COL_PRODUCTION, "trf_s_in",
      mapOf(
        "id" to "trf_s_in", "date" to "2023-11-14", "store" to "s2",
        "transferPeerStore" to "s1", "net" to 12.5, "isTransfer" to true,
        "transferDirection" to "in", "transferPairId" to "trf_stock_1",
        "transferNote" to "move stock", "timestamp" to now, "createdAt" to now, "updatedAt" to now,
      ),
    )
    // Already-migrated single stock transfer (MUST stay untouched)
    cloud.putDoc(
      SarimFirestoreSchema.COL_PRODUCTION, "trf_stock_clean",
      mapOf(
        "id" to "trf_stock_clean", "date" to "2023-11-14", "store" to "s1",
        "fromStoreKey" to "s1", "fromStoreName" to "S1",
        "toStoreKey" to "s2", "toStoreName" to "S2",
        "transferPeerStore" to "s2", "net" to 5.0, "quantityKg" to 5.0,
        "isTransfer" to true, "transferDirection" to "pair", "transferPairId" to "trf_stock_clean",
        "timestamp" to now, "createdAt" to now, "updatedAt" to now,
      ),
    )

    // 2. Legacy split payment transfer (no transferDirection field, uses type OUT/IN)
    cloud.putDoc(
      SarimFirestoreSchema.COL_TRANSACTIONS, "trf_p_out",
      mapOf(
        "id" to "trf_p_out", "entityId" to "e1", "entityName" to "Cash",
        "type" to "OUT", "amount" to 2500.0, "date" to "2023-11-14",
        "description" to "Transfer to Bank — refill", "isPayable" to false, "isExpense" to false,
        "isTransfer" to true, "transferPairId" to "trf_pay_1",
        "transferPeerEntityId" to "e2", "transferPeerEntityName" to "Bank",
        "timestamp" to now, "createdAt" to now, "updatedAt" to now,
      ),
    )
    cloud.putDoc(
      SarimFirestoreSchema.COL_TRANSACTIONS, "trf_p_in",
      mapOf(
        "id" to "trf_p_in", "entityId" to "e2", "entityName" to "Bank",
        "type" to "IN", "amount" to 2500.0, "date" to "2023-11-14",
        "description" to "Transfer from Cash — refill", "isPayable" to false, "isExpense" to false,
        "isTransfer" to true, "transferPairId" to "trf_pay_1",
        "transferPeerEntityId" to "e1", "transferPeerEntityName" to "Cash",
        "timestamp" to now, "createdAt" to now, "updatedAt" to now,
      ),
    )
    // Receipt photo attached to legacy OUT leg of payment transfer
    dao.upsertPhoto(
      PhotoRecordEntity(
        photoKey = "expense:trf_p_out",
        docId = SarimFirestoreSchema.photoDocId("expense:trf_p_out"),
        data = "data:image/jpeg;base64,TRF_PHOTO",
        deleted = false,
        updatedAt = now,
        syncPending = false,
      )
    )

    // 3. Purchase lot + pure lot-backed synthetic payable PAYMENT_IN + preserved standalone/mixed invoices
    cloud.putDoc(
      SarimFirestoreSchema.COL_INVENTORY, "lot_1",
      mapOf(
        "id" to "lot_1", "isPurchaseLot" to true, "materialRefId" to "mat_1",
        "materialName" to "Leaf", "purchaseKg" to 100.0, "totalValue" to 5000.0,
        "supplierId" to "sup_1", "supplierName" to "Sup A", "totalPayable" to 5000.0,
        "purchaseDate" to "2023-11-14", "timestamp" to now, "createdAt" to now, "updatedAt" to now,
      ),
    )
    cloud.putDoc(
      SarimFirestoreSchema.COL_TRANSACTIONS, "tx_synth_inv",
      mapOf(
        "id" to "tx_synth_inv", "entityId" to "sup_1", "entityName" to "Sup A",
        "type" to "IN", "isPayable" to true, "amount" to 5000.0,
        "materialIds" to listOf("lot_1"), "date" to "2023-11-14",
        "timestamp" to now, "createdAt" to now, "updatedAt" to now,
      ),
    )
    cloud.putDoc(
      SarimFirestoreSchema.COL_TRANSACTIONS, "tx_standalone_credit",
      mapOf(
        "id" to "tx_standalone_credit", "entityId" to "sup_1", "entityName" to "Sup A",
        "type" to "IN", "isPayable" to true, "amount" to 1200.0,
        "date" to "2023-11-14", "description" to "Opening credit",
        "timestamp" to now, "createdAt" to now, "updatedAt" to now,
      ),
    )
    cloud.putDoc(
      SarimFirestoreSchema.COL_TRANSACTIONS, "tx_mixed_invoice",
      mapOf(
        "id" to "tx_mixed_invoice", "entityId" to "sup_1", "entityName" to "Sup A",
        "type" to "IN", "isPayable" to true, "amount" to 3000.0,
        "materialIds" to listOf("lot_1", "legacy_non_lot"), "date" to "2023-11-14",
        "timestamp" to now, "createdAt" to now, "updatedAt" to now,
      ),
    )
    dao.upsertPaymentTransaction(
      PaymentTransactionEntity(
        id = "tx_synth_inv", entityId = "sup_1", entityOrExpenseName = "Sup A",
        type = "PAYMENT_IN", isPayable = true, amount = 5000.0,
        materialIdsJson = JsonCodecs.encodeStrings(listOf("lot_1")),
        dateEpoch = now, dateStr = "2023-11-14", syncPending = true,
      )
    )

    // 4. Mirror expense linked by live tx + standalone expense (MUST stay untouched)
    cloud.putDoc(
      SarimFirestoreSchema.COL_EXPENSES, "exp_mirror",
      mapOf(
        "id" to "exp_mirror", "name" to "Fuel", "amount" to 400.0,
        "date" to "2023-11-14", "timestamp" to now, "createdAt" to now, "updatedAt" to now,
      ),
    )
    cloud.putDoc(
      SarimFirestoreSchema.COL_EXPENSES, "exp_standalone",
      mapOf(
        "id" to "exp_standalone", "name" to "Rent", "amount" to 10000.0,
        "date" to "2023-11-14", "timestamp" to now, "createdAt" to now, "updatedAt" to now,
      ),
    )
    cloud.putDoc(
      SarimFirestoreSchema.COL_TRANSACTIONS, "tx_exp_parent",
      mapOf(
        "id" to "tx_exp_parent", "entityId" to "e1", "entityName" to "Cash",
        "type" to "OUT", "isExpense" to true, "isPayable" to false,
        "amount" to 400.0, "expenseId" to "exp_mirror", "category" to "Fuel",
        "date" to "2023-11-14", "timestamp" to now, "createdAt" to now, "updatedAt" to now,
      ),
    )
    dao.upsertExpense(
      ExpenseRecordEntity(
        id = "exp_mirror", name = "Fuel", amount = 400.0, dateEpoch = now,
        date = "2023-11-14", syncPending = false,
      )
    )
    dao.upsertPaymentTransaction(
      PaymentTransactionEntity(
        id = "tx_exp_parent", entityId = "e1", entityOrExpenseName = "Cash",
        type = "PAYMENT_OUT", isExpense = true, amount = 400.0, expenseId = "exp_mirror",
        dateEpoch = now, dateStr = "2023-11-14", syncPending = false,
      )
    )
    dao.upsertPhoto(
      PhotoRecordEntity(
        photoKey = "expense:exp_mirror",
        docId = SarimFirestoreSchema.photoDocId("expense:exp_mirror"),
        data = "data:image/jpeg;base64,EXP_PHOTO",
        deleted = false,
        updatedAt = now,
        syncPending = false,
      )
    )

    // 5. Vendor distribution + synthetic buyer row in cloud COL_TRANSACTIONS
    cloud.putDoc(
      SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS, "dist_1",
      mapOf(
        "id" to "dist_1", "materialId" to "mat_1", "materialName" to "Leaf",
        "unitsSold" to 2.0, "weightPerUnitKg" to 10.0, "totalKg" to 20.0,
        "pricePerUnit" to 800.0, "totalAmount" to 1600.0, "buyerMode" to "EXISTING",
        "buyerId" to "buyer_1", "buyerName" to "Buyer A",
        "date" to "2023-11-14", "timestamp" to now, "createdAt" to now, "updatedAt" to now,
      ),
    )
    cloud.putDoc(
      SarimFirestoreSchema.COL_TRANSACTIONS, "ms_dist_1",
      mapOf(
        "id" to "ms_dist_1", "entityId" to "buyer_1", "entityName" to "Buyer A",
        "type" to "OUT", "isPayable" to false, "category" to MATERIAL_SALE_CATEGORY,
        "materialId" to "dist_1", "amount" to 1600.0,
        "date" to "2023-11-14", "timestamp" to now, "createdAt" to now, "updatedAt" to now,
      ),
    )
    dao.upsertDistribution(
      RawMaterialDistributionEntity(
        id = "dist_1", materialId = "mat_1", materialName = "Leaf",
        dateEpoch = now, dateStr = "2023-11-14", unitName = "bag",
        unitsSold = 2.0, weightPerUnitKg = 10.0, pricePerUnit = 800.0,
        totalKg = 20.0, totalAmount = 1600.0, buyerMode = "EXISTING",
        buyerId = "buyer_1", buyerName = "Buyer A", syncPending = false,
        createdAt = now, updatedAt = now,
      )
    )
    dao.upsertPaymentTransaction(
      PaymentTransactionEntity(
        id = "ms_dist_1", entityId = "buyer_1", entityOrExpenseName = "Buyer A",
        type = "PAYMENT_OUT", isPayable = false, category = MATERIAL_SALE_CATEGORY,
        materialId = "dist_1", amount = 1600.0, dateEpoch = now, dateStr = "2023-11-14", syncPending = true,
      )
    )

    // 6. Duplicate return log referenced by calculator settlement
    cloud.putDoc(
      SarimFirestoreSchema.COL_RETURNS, "ret_dup",
      mapOf(
        "id" to "ret_dup", "date" to "2023-11-14", "store" to "s1",
        "quantity" to 3.0, "seller" to "Rep A", "timestamp" to now, "createdAt" to now, "updatedAt" to now,
      ),
    )
    cloud.putDoc(
      SarimFirestoreSchema.COL_CALCULATOR, "calc_1",
      mapOf(
        "id" to "calc_1", "date" to "2023-11-14", "seller" to "Rep A",
        "returned" to 3.0, "returnStore" to "s1", "returnLogId" to "ret_dup",
        "totalSold" to 10.0, "timestamp" to now, "createdAt" to now, "updatedAt" to now,
      ),
    )
    dao.upsertReturnLog(
      ReturnLogEntity(
        id = "ret_dup", date = "2023-11-14", store = "s1", quantity = 3.0,
        seller = "Rep A", dateEpoch = now, syncPending = false,
      )
    )
    dao.upsertSettlement(
      CalculatorSettlementEntity(
        id = "calc_1",
        repName = "Rep A",
        fromDateEpoch = now,
        toDateEpoch = now,
        dateEpoch = now,
        totalSoldKg = 10.0,
        returnedKg = 3.0,
        expiredKg = 0.0,
        sharedDeductionKg = 0.0,
        netSoldKg = 7.0,
        returnStoreKey = "s1",
        creditSalesQty = 0.0,
        commissionPerUnit = 0.0,
        commissionPaid = 0.0,
        recoveredCredit = 0.0,
        fieldExpenses = 0.0,
        receivedCash = 0.0,
        expectedCash = 0.0,
        status = "OK",
        statusDiff = 0.0,
        grossCommission = 0.0,
        commissionPayable = 0.0,
        totalCost = 0.0,
        grossRevenue = 0.0,
        netProfit = 0.0,
        creditIssuedValue = 0.0,
        returnLogId = "ret_dup",
        syncPending = false,
      )
    )

    // 7. Daily ledger singleton doc mixing manual + tab-owned rows
    cloud.putSingleton(
      SarimFirestoreSchema.COL_DAILY_LEDGER, "entries",
      mapOf(
        "daily_ledger" to listOf(
          mapOf("id" to "led_manual", "type" to "IN", "amount" to 500.0, "sourceType" to "MANUAL", "date" to "2023-11-14"),
          mapOf("id" to "led_sale", "type" to "IN", "amount" to 900.0, "sourceType" to "SALE", "sourceId" to "s_1", "date" to "2023-11-14"),
          mapOf("id" to "led_pay", "type" to "OUT", "amount" to 400.0, "sourceType" to "PAYMENT", "sourceId" to "tx_exp_parent", "date" to "2023-11-14"),
        ),
        "daily_ledger_timestamp" to now,
      ),
    )
    dao.upsertLedgerEntry(
      DailyLedgerEntity(
        id = "led_sale", dateEpoch = now, type = "IN", amount = 900.0,
        sourceType = "SALE", sourceId = "s_1", dateStr = "2023-11-14", syncPending = true,
      )
    )
  }

  @Test
  fun dryRunReportsExactCountsWithoutMutatingCloudOrLocalDb() = runBlocking {
    seedAllLegacyAndPreservedData()

    val report = migration.run(dryRun = true, now = now + 1000).getOrThrow()
    assertTrue(report.dryRun)
    assertFalse(report.alreadyMigrated)
    assertEquals(1, report.splitStockTransfers)
    assertEquals(1, report.splitPaymentTransfers)
    assertEquals(1, report.syntheticPurchaseInvoices)
    assertEquals(1, report.mirrorExpenses)
    assertEquals(1, report.syntheticDistributionRows)
    assertEquals(1, report.duplicateReturnLogs)
    assertEquals(2, report.tabOwnedLedgerRows)
    assertEquals(2, report.photosMigrated)
    assertTrue(cloud.opsLog.isEmpty(), "Dry run must not write or delete any cloud docs")
    assertFalse(migration.isDone())
  }

  @Test
  fun liveMigrationConvertsLegacyDataSafelyAndRunsOnlyOnce() = runBlocking {
    seedAllLegacyAndPreservedData()

    val report = migration.run(dryRun = false, now = now + 2000).getOrThrow()
    assertFalse(report.dryRun)
    assertFalse(report.alreadyMigrated)
    assertEquals(1, report.splitStockTransfers)
    assertEquals(1, report.splitPaymentTransfers)
    assertEquals(1, report.syntheticPurchaseInvoices)
    assertEquals(1, report.mirrorExpenses)
    assertEquals(1, report.syntheticDistributionRows)
    assertEquals(1, report.duplicateReturnLogs)
    assertEquals(2, report.tabOwnedLedgerRows)
    assertEquals(2, report.photosMigrated)

    // Crash-safe ordering: writes happened strictly BEFORE deletes
    val writeProdIdx = cloud.opsLog.indexOfFirst { it.startsWith("WRITE:production") }
    val delProdIdx = cloud.opsLog.indexOfFirst { it.startsWith("DELETE:production") }
    assertTrue(writeProdIdx in 0 until delProdIdx, "Single stock transfer must be written before deleting split pair")

    val writeTxIdx = cloud.opsLog.indexOfFirst { it.startsWith("WRITE:transactions") }
    val delTxIdx = cloud.opsLog.indexOfFirst { it.startsWith("DELETE:transactions") }
    val delExpIdx = cloud.opsLog.indexOfFirst { it.startsWith("DELETE:expenses") }
    assertTrue(writeTxIdx in 0 until delTxIdx)
    assertTrue(writeTxIdx in 0 until delExpIdx)

    val writeCalcIdx = cloud.opsLog.indexOfFirst { it.startsWith("WRITE:calculator") }
    val delRetIdx = cloud.opsLog.indexOfFirst { it.startsWith("DELETE:returns") }
    assertTrue(writeCalcIdx in 0 until delRetIdx)

    // Verify cloud state after migration
    val prodIds = cloud.collectionIds(SarimFirestoreSchema.COL_PRODUCTION)
    assertTrue("trf_stock_1" in prodIds)
    assertTrue("trf_stock_clean" in prodIds)
    assertFalse("trf_s_out" in prodIds)
    assertFalse("trf_s_in" in prodIds)

    val txIds = cloud.collectionIds(SarimFirestoreSchema.COL_TRANSACTIONS)
    assertTrue("trf_pay_1" in txIds)
    assertFalse("trf_p_out" in txIds)
    assertFalse("trf_p_in" in txIds)
    assertFalse("tx_synth_inv" in txIds)
    assertFalse("ms_dist_1" in txIds)
    assertTrue("tx_standalone_credit" in txIds, "Standalone supplier credit must survive")
    assertTrue("tx_mixed_invoice" in txIds, "Mixed supplier invoice must survive")
    val expParentAfter = cloud.getDoc(SarimFirestoreSchema.COL_TRANSACTIONS, "tx_exp_parent")
    assertNotNull(expParentAfter)
    assertNull(expParentAfter["expenseId"], "Parent tx expenseId must be cleared")

    val expIds = cloud.collectionIds(SarimFirestoreSchema.COL_EXPENSES)
    assertFalse("exp_mirror" in expIds)
    assertTrue("exp_standalone" in expIds, "Standalone expense must survive")

    val retIds = cloud.collectionIds(SarimFirestoreSchema.COL_RETURNS)
    assertFalse("ret_dup" in retIds)
    val calcAfter = cloud.getDoc(SarimFirestoreSchema.COL_CALCULATOR, "calc_1")
    assertNotNull(calcAfter)
    assertNull(calcAfter["returnLogId"], "Settlement returnLogId must be cleared")

    val ledgerDoc = cloud.fetchSingletonDoc(SarimFirestoreSchema.COL_DAILY_LEDGER, "entries").getOrThrow()!!
    val ledgerRows = ledgerDoc["daily_ledger"] as List<*>
    assertEquals(1, ledgerRows.size)
    assertEquals("led_manual", (ledgerRows.single() as Map<*, *>)["id"])

    // Verify receipt photos copied to canonical keys
    val photoKeys = dao.getAllActivePhotos().map { it.photoKey }.toSet()
    assertTrue("expense:trf_pay_1" in photoKeys)
    assertTrue("expense:tx_exp_parent" in photoKeys)

    // Verify local DB sync flags cleaned
    assertFalse(dao.getAllDailyLedger().single { it.id == "led_sale" }.syncPending)
    assertFalse(dao.getAllPaymentTransactions().single { it.id == "ms_dist_1" }.syncPending)
    assertTrue(dao.getAllPaymentTransactions().single { it.id == "tx_synth_inv" }.isDeleted)
    assertTrue(dao.getAllExpenses().single { it.id == "exp_mirror" }.isDeleted)
    assertTrue(dao.getAllReturns().single { it.id == "ret_dup" }.isDeleted)

    // Marker persisted locally & in cloud
    assertTrue(migration.isDone())
    val markerDoc = cloud.fetchSingletonDoc(SarimFirestoreSchema.COL_SETTINGS, SarimLegacyCloudMigration.MIGRATION_DOC_ID).getOrThrow()
    assertNotNull(markerDoc?.get(SarimLegacyCloudMigration.MIGRATION_KV_KEY))

    // Second run without force -> skipped cleanly with zero writes
    cloud.opsLog.clear()
    val second = migration.run(dryRun = false, now = now + 3000).getOrThrow()
    assertTrue(second.alreadyMigrated)
    assertTrue(cloud.opsLog.isEmpty())

    // Forced re-run on migrated cloud -> idempotent, zero legacy items
    val forced = migration.run(dryRun = true, force = true, now = now + 4000).getOrThrow()
    assertTrue(forced.isClean)
  }

  @Test
  fun remoteCompletionMarkerPreventsSecondDeviceFromRerunning() = runBlocking {
    cloud.putSingleton(
      SarimFirestoreSchema.COL_SETTINGS, SarimLegacyCloudMigration.MIGRATION_DOC_ID,
      mapOf(
        SarimLegacyCloudMigration.MIGRATION_KV_KEY to mapOf(
          "done" to true,
          "completedAt" to now,
          "summary" to "Already done on another device",
        ),
      ),
    )

    val report = migration.run(dryRun = false, now = now + 5000).getOrThrow()
    assertTrue(report.alreadyMigrated)
    assertEquals(now, report.completedAt)
    assertTrue(migration.isDone(), "Remote marker must be cached locally")
    assertTrue(cloud.opsLog.isEmpty())
  }

  @Test
  fun failedWritePhaseAbortsWithoutDeletingLegacyDocs() = runBlocking {
    seedAllLegacyAndPreservedData()
    cloud.failNextCommitWrite = true

    val result = migration.run(dryRun = false, now = now + 6000)
    assertTrue(result.isFailure)
    assertTrue(cloud.opsLog.none { it.startsWith("DELETE:") }, "No legacy docs may be deleted if writes fail")
    assertTrue("trf_s_out" in cloud.collectionIds(SarimFirestoreSchema.COL_PRODUCTION))
    assertTrue("exp_mirror" in cloud.collectionIds(SarimFirestoreSchema.COL_EXPENSES))
    assertFalse(migration.isDone())
  }

  private class InMemorySyncRemote : SyncRemote {
    private val collections = linkedMapOf<String, LinkedHashMap<String, Map<String, Any>>>()
    private val singletons = linkedMapOf<String, Map<String, Any>>()
    val opsLog = mutableListOf<String>()
    var failNextCommitWrite = false

    fun putDoc(collection: String, id: String, data: Map<String, Any?>) {
      val map = collections.getOrPut(collection) { linkedMapOf() }
      map[id] = data.entries.mapNotNull { (k, v) -> v?.let { k to it } }.toMap()
    }

    fun putSingleton(collection: String, docId: String, data: Map<String, Any?>) {
      singletons["$collection/$docId"] = data.entries.mapNotNull { (k, v) -> v?.let { k to it } }.toMap()
    }

    fun collectionIds(collection: String): Set<String> = collections[collection]?.keys.orEmpty()
    fun getDoc(collection: String, id: String): Map<String, Any>? = collections[collection]?.get(id)

    private val syncUser = object : SyncUser {
      override val uid: String = "admin_1"
      override val displayName: String = "Admin"
      override val email: String = "admin@sarim.test"
    }

    override fun currentSyncUser(): SyncUser = syncUser
    override suspend fun resolveWorkspaceRootUid(): String = syncUser.uid
    override suspend fun pushCollectionBatch(collectionName: String, docs: List<Pair<String, Map<String, Any?>>>): Result<Int> {
      docs.forEach { (id, d) -> putDoc(collectionName, id, d) }
      opsLog += "BATCH:$collectionName:${docs.size}"
      return Result.success(docs.size)
    }

    override suspend fun pushSingletonDoc(collectionName: String, docId: String, data: Map<String, Any?>): Result<Unit> {
      val existing = singletons["$collectionName/$docId"].orEmpty().toMutableMap()
      data.forEach { (k, v) -> if (v == null) existing.remove(k) else existing[k] = v }
      singletons["$collectionName/$docId"] = existing
      opsLog += "SINGLETON:$collectionName/$docId"
      return Result.success(Unit)
    }

    override suspend fun fetchSingletonDoc(collectionName: String, docId: String): Result<Map<String, Any>?> =
      Result.success(singletons["$collectionName/$docId"])

    override suspend fun fetchCollectionDocs(collectionName: String): Result<List<Pair<String, Map<String, Any>>>> =
      Result.success(collections[collectionName]?.entries?.map { it.key to it.value }.orEmpty())

    override suspend fun fetchSingleCloudDoc(collection: String, docId: String): Result<Map<String, Any>?> =
      Result.success(collections[collection]?.get(docId))

    override suspend fun commitCollectionChanges(
      collection: String,
      deleteIds: List<String>,
      writes: List<Map<String, Any?>>,
    ): Result<Int> {
      if (writes.isNotEmpty()) {
        if (failNextCommitWrite) {
          failNextCommitWrite = false
          return Result.failure(IllegalStateException("Simulated write failure"))
        }
        writes.forEach { w ->
          val id = w["id"]?.toString().orEmpty()
          if (id.isNotBlank()) putDoc(collection, id, w)
        }
        opsLog += "WRITE:$collection:${writes.size}"
      }
      if (deleteIds.isNotEmpty()) {
        val map = collections[collection]
        deleteIds.forEach { map?.remove(it) }
        opsLog += "DELETE:$collection:${deleteIds.size}"
      }
      return Result.success(deleteIds.size + writes.size)
    }

    override suspend fun pushDeletionTombstones(tombstones: List<DeletionTombstoneEntity>) = Result.success(tombstones.size)
    override suspend fun purgeDeletionTombstones() = Result.success(0)
    override suspend fun emitSyncUpdate(collections: Collection<String>) {}
    override suspend fun submitPendingBatch(items: List<PendingSubmitItem>, whoUid: String, whoName: String, whoEmail: String) = Result.success(items.size)
    override suspend fun loadWorkspaceAccounts(wsUid: String) = Result.success<List<AppAccountEntity>>(emptyList())
    override suspend fun fetchOwnPendingDocs(selfUid: String) = Result.success<List<Pair<String, Map<String, Any>>>>(emptyList())
    override suspend fun drainOutboxOp(op: NdappOutboxEntity, isGated: Boolean, whoUid: String, whoName: String, whoEmail: String, isEdit: Boolean) = Result.success(Unit)
    override suspend fun discardApprovalsBatch(items: List<ApprovalRequestEntity>, deciderUid: String, deciderName: String) = Result.success(items.size)
    override suspend fun commitApprovalsBatch(items: List<ApprovalRequestEntity>, deciderUid: String, deciderName: String) = Result.success(items.size)
    override suspend fun deleteOwnPendingDoc(pendingId: String) {}
  }
}
