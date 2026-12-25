package com.example

import com.example.data.local.*
import com.example.data.model.FormulaIngredient
import com.example.data.remote.*
import com.example.data.repository.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.example.data.repository.recycle.*
import com.example.data.repository.summary.*
import com.example.data.local.codec.*
import com.example.data.local.prefs.*
import com.example.data.remote.firestore.*
import com.example.data.remote.sync.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SarimRecycleBinLifecycleTest {

  private lateinit var dao: InMemorySarimDao
  private lateinit var safeReader: SafeSqliteCacheReader
  private lateinit var uuidReg: UuidSyncRegistry
  private lateinit var repo: SarimRepository
  private lateinit var remote: FakeSyncRemote
  private lateinit var syncRepo: SarimSyncAndBackupRepository

  @Before
  fun setUp() {
    dao = InMemorySarimDao()
    safeReader = SafeSqliteCacheReader(dao)
    uuidReg = UuidSyncRegistry(InMemoryKvStorePersistence())
    repo = SarimRepository(dao, safeReader, uuidReg)
    remote = FakeSyncRemote()
    val lastSync = object : LastSyncStore {
      override suspend fun setLastSync(millis: Long) {}
    }
    syncRepo = SarimSyncAndBackupRepository(dao, remote, lastSync, safeReader, uuidReg)
  }

  private fun assertThrowsIllegalState(block: suspend () -> Unit) {
    var threw = false
    try {
      runBlocking { block() }
    } catch (_: IllegalStateException) {
      threw = true
    }
    assertTrue("Expected IllegalStateException", threw)
  }

  private suspend fun readHardDeletedGuardsSet(): Set<String> {
    val raw = safeReader.getKvOnce(RecycleBinStateHelper.HARD_DELETED_IDS_KEY)?.value ?: return emptySet()
    val obj = JSONObject(raw)
    return obj.keys().asSequence().toSet()
  }

  @Test
  fun hardDeleteAndRestore_strictlyRejectActiveRecordsAndRequireRecycleBinFirst() = runBlocking {
    val now = System.currentTimeMillis()
    dao.upsertStore(StoreEntity(storeKey = "st_active", name = "Active Store", formulaId = "f_active", salePricePerKg = 500.0, updatedAt = now))
    dao.upsertStore(StoreEntity(storeKey = "st_other", name = "Other Store", formulaId = "f_active", salePricePerKg = 500.0, updatedAt = now))
    dao.upsertFormula(FormulaEntity(id = "f_active", name = "Active Formula", additionalCostPerUnit = 10.0, costAdjustmentFactor = 1.0, createdAt = now, updatedAt = now))
    dao.upsertProductionEntry(
      ProductionEntryEntity(
        id = "prod_active_stock",
        dateEpoch = now - 1000,
        storeKey = "st_other",
        storeName = "Other Store",
        formulaId = "f_active",
        formulaName = "Active Formula",
        grossWeightKg = 20.0,
        containerWeightKg = 0.0,
        netWeightKg = 20.0,
        formulaUnitsUsed = 1.0,
        formulaUnitCost = 100.0,
        totalFormulaCost = 100.0,
        costPerKg = 5.0,
        salePricePerKg = 500.0,
        profitPerKg = 495.0,
        totalValue = 10000.0,
        totalProfit = 9900.0,
        createdAt = now - 1000,
        updatedAt = now - 1000,
      )
    )
    dao.upsertCustomer(CustomerEntity(id = "c_active", name = "Active Cust", phone = "0300", createdAt = now, updatedAt = now))
    dao.upsertSale(
      SaleTransactionEntity(
        id = "s_active",
        dateEpoch = now,
        mode = "SALE",
        customerId = "c_active",
        customerName = "Active Cust",
        storeKey = "st_other",
        storeName = "Other Store",
        quantityKg = 5.0,
        pricePerKg = 500.0,
        totalValue = 2500.0,
        paymentType = "CASH",
        createdAt = now,
        updatedAt = now,
      )
    )
    dao.upsertPaymentTransaction(
      PaymentTransactionEntity(
        id = "p_active",
        dateEpoch = now,
        dateStr = "2026-12-01",
        type = "INFLOW",
        entityOrExpenseName = "Supplier A",
        amount = 1000.0,
        createdAt = now,
        updatedAt = now,
      )
    )

    val activeItems = listOf(
      RecycleBinRecord("st_active", "Settings / Stores", "Store: Active Store", "st_active", "500.0", now, "STORE"),
      RecycleBinRecord("f_active", "Formula Store", "Formula: Active Formula", "", "10.0", now, "FORMULA"),
      RecycleBinRecord("c_active", "Sales Tab", "Customer: Active Cust", "0300", "0.0", now, "CUSTOMER"),
      RecycleBinRecord("s_active", "Sales Tab", "Sale: Active Cust", "5.0 kg", "2500.0", now, "SALE"),
      RecycleBinRecord("p_active", "Payments Tab", "INFLOW: Supplier A", "", "1000.0", now, "PAYMENT"),
    )

    // Both forever-delete and restore must reject every active record before Recycle Bin move (preview returns blockedReason)
    activeItems.forEach { rec ->
      assertThrowsIllegalState { syncRepo.deleteForeverRecycleItem(rec) }
      assertNotNull(syncRepo.previewRecycleRestore(rec).blockedReason)
      assertThrowsIllegalState { syncRepo.restoreRecycleItem(rec) }
    }
    // Missing non-deleted/non-tombstoned ID must also be rejected
    assertThrowsIllegalState {
      syncRepo.deleteForeverRecycleItem(RecycleBinRecord("does_not_exist", "Sales Tab", "Missing", "", "0", now, "SALE"))
    }

    // Move store & sale into the Recycle Bin via repository soft-delete methods
    repo.deleteStore("st_active")
    repo.deleteSale("s_active")
    val recycleIds = syncRepo.getRecycleBinItems().map { it.id }.toSet()
    assertTrue("st_active" in recycleIds)
    assertTrue("s_active" in recycleIds)

    // Restore works once in Recycle Bin; forever-delete fails again once restored to active
    val saleRec = syncRepo.getRecycleBinItems().first { it.id == "s_active" }
    val preview = syncRepo.previewRecycleRestore(saleRec)
    assertNull(preview.blockedReason)
    syncRepo.restoreRecycleItem(saleRec)
    assertFalse(dao.getAllSales().first { it.id == "s_active" }.isDeleted)
    assertThrowsIllegalState { syncRepo.deleteForeverRecycleItem(saleRec) }

    // Forever-delete works when item is still in the Recycle Bin
    val storeRec = syncRepo.getRecycleBinItems().first { it.id == "st_active" }
    syncRepo.deleteForeverRecycleItem(storeRec)
    assertTrue(dao.getAllStores().none { it.storeKey == "st_active" })
    assertTrue("${SarimFirestoreSchema.COL_STORES}:st_active" in readHardDeletedGuardsSet())
  }

  @Test
  fun databaseWritesAndBackupRestore_clearStaleTombstonesAndHardDeletedGuards() = runBlocking {
    val now = System.currentTimeMillis()
    dao.upsertRawMaterial(RawMaterialEntity(id = "mat_1", name = "Wheat", stockKg = 100.0, avgCostPerKg = 50.0, createdAt = now, updatedAt = now))

    // Seed stale tombstones + hard_deleted_ids guards as if these IDs were previously recycled/purged
    val idsToSeed = listOf(
      SarimFirestoreSchema.COL_STORES to "st_reuse",
      SarimFirestoreSchema.COL_FORMULAS to "f_reuse",
      SarimFirestoreSchema.COL_FORMULAS to "mc_reuse",
      SarimFirestoreSchema.COL_CUSTOMERS to "cust_reuse",
      SarimFirestoreSchema.COL_PHOTOS to SarimFirestoreSchema.photoDocId("cust:reused cust"),
      SarimFirestoreSchema.COL_EXPENSES to "exp_bak_reuse",
    )
    val hardObj = JSONObject()
    idsToSeed.forEach { (col, docId) ->
      hardObj.put("$col:$docId", now)
      dao.upsertDeletion(
        DeletionTombstoneEntity(
          id = docId,
          recordId = docId,
          collection = col,
          recordType = col,
          deletedAt = now,
          expiresAt = now + SarimFirestoreSchema.TOMBSTONE_EXPIRY_MS,
          syncedToCloud = true,
        )
      )
    }
    dao.upsertKv(
      KvStoreEntity(
        fullKey = RecycleBinStateHelper.HARD_DELETED_IDS_KEY,
        userKey = RecycleBinStateHelper.HARD_DELETED_IDS_KEY,
        collection = "meta",
        rowType = "meta",
        value = hardObj.toString(),
        ts = now,
        createdAt = now,
      )
    )

    // 1. Writing Store clears its Recycle Bin state & queues deletion removal
    dao.upsertFormula(FormulaEntity(id = "f_reuse", name = "REUSED FORMULA", additionalCostPerUnit = 10.0, costAdjustmentFactor = 1.0, createdAt = now, updatedAt = now))
    repo.saveStore(name = "Reused Store", formulaId = "f_reuse", salePrice = 420.0, editingKey = "st_reuse")
    assertNull(dao.getAllDeletions().firstOrNull { it.id == "st_reuse" })
    assertFalse("${SarimFirestoreSchema.COL_STORES}:st_reuse" in readHardDeletedGuardsSet())
    assertTrue(dao.getOutboxAll().any { it.collection == SarimFirestoreSchema.COL_DELETIONS && it.docId == "st_reuse" && it.action == "delete" })

    // 2. Writing Formula clears its Recycle Bin state & queues deletion removal
    repo.saveFormula(
      editingId = "f_reuse",
      name = "REUSED FORMULA",
      additionalCost = 12.0,
      costFactor = 1.0,
      ingredients = listOf(FormulaIngredient("MATERIAL", "mat_1", "Wheat", 5.0)),
    )
    assertNull(dao.getAllDeletions().firstOrNull { it.id == "f_reuse" })
    assertFalse("${SarimFirestoreSchema.COL_FORMULAS}:f_reuse" in readHardDeletedGuardsSet())
    assertTrue(dao.getOutboxAll().any { it.collection == SarimFirestoreSchema.COL_DELETIONS && it.docId == "f_reuse" && it.action == "delete" })

    // 3. Writing MixCalc clears its Recycle Bin state & queues deletion removal
    repo.saveMixCalc(
      SavedMixCalcEntity(
        id = "mc_reuse",
        kind = SarimMixCalcRecords.KIND_BATCH,
        name = "Reused Batch",
        formulaId = "f_reuse",
        formulaName = "REUSED FORMULA",
        unit = "kg",
        mode = "WEIGHT",
        inputValue = 25.0,
        summaryText = "25kg",
        createdAt = now,
        updatedAt = now,
      )
    )
    assertNull(dao.getAllDeletions().firstOrNull { it.id == "mc_reuse" })
    assertFalse("${SarimFirestoreSchema.COL_FORMULAS}:mc_reuse" in readHardDeletedGuardsSet())
    assertTrue(dao.getOutboxAll().any { it.collection == SarimFirestoreSchema.COL_DELETIONS && it.docId == "mc_reuse" && it.action == "delete" })

    // 4. Saving Customer + Photo clears customer & photo Recycle Bin state
    val createdCust = repo.saveCustomer(
      editingId = null,
      name = "Reused Cust",
      phone = "0311",
      address = "",
      oldDebit = 0.0,
      customSalePrice = null,
      ledgerPage = "",
      photoUri = "data:image/png;base64,ABC",
      isRepCustomer = false,
      repName = "",
    )
    val custPhotoDocId = SarimFirestoreSchema.photoDocId("cust:reused cust")
    assertNotNull(createdCust.id)
    assertNull(dao.getAllDeletions().firstOrNull { it.id == custPhotoDocId })
    assertFalse("${SarimFirestoreSchema.COL_PHOTOS}:$custPhotoDocId" in readHardDeletedGuardsSet())

    // 5. Full backup restore (respectTombstones = false) reconciles Recycle Bin for restored records
    val backup = JSONObject().apply {
      put(
        SarimFirestoreSchema.COL_EXPENSES,
        JSONArray().apply {
          put(
            JSONObject().apply {
              put("id", "exp_bak_reuse")
              put("name", "Restored Exp")
              put("category", "Restored Exp")
              put("amount", 150.0)
              put("date", "2026-12-01")
              put("timestamp", now)
              put("updatedAt", now)
            }
          )
        }
      )
    }
    syncRepo.restoreBackupJson(backup.toString(), markPending = true, respectTombstones = false).getOrThrow()
    assertNull(dao.getAllDeletions().firstOrNull { it.id == "exp_bak_reuse" })
    assertFalse("${SarimFirestoreSchema.COL_EXPENSES}:exp_bak_reuse" in readHardDeletedGuardsSet())
    assertTrue(dao.getOutboxAll().any { it.collection == SarimFirestoreSchema.COL_DELETIONS && it.docId == "exp_bak_reuse" && it.action == "delete" })
  }

  @Test
  fun restoringSaleAndPayment_reconcilesLinkedDailyLedgerTombstonesAndGuards() = runBlocking {
    val now = System.currentTimeMillis()
    val store = StoreEntity(storeKey = "st1", name = "Store 1", formulaId = "f1", salePricePerKg = 250.0, updatedAt = now)
    dao.upsertStore(store)
    dao.upsertFormula(FormulaEntity(id = "f1", name = "Formula 1", additionalCostPerUnit = 10.0, costAdjustmentFactor = 1.0, createdAt = now, updatedAt = now))
    dao.upsertProductionEntry(
      ProductionEntryEntity(
        id = "prod_st1",
        dateEpoch = now - 1000,
        storeKey = "st1",
        storeName = "Store 1",
        formulaId = "f1",
        formulaName = "Formula 1",
        grossWeightKg = 20.0,
        containerWeightKg = 0.0,
        netWeightKg = 20.0,
        formulaUnitsUsed = 1.0,
        formulaUnitCost = 100.0,
        totalFormulaCost = 100.0,
        costPerKg = 5.0,
        salePricePerKg = 250.0,
        profitPerKg = 245.0,
        totalValue = 5000.0,
        totalProfit = 4900.0,
        createdAt = now - 1000,
        updatedAt = now - 1000,
      )
    )
    dao.upsertCustomer(CustomerEntity(id = "c_link", name = "Linked Cust", phone = "0300", createdAt = now, updatedAt = now))
    val sale = repo.saveSaleOrCollection(
      editingId = null,
      dateEpoch = now,
      mode = "SALE",
      customerName = "Linked Cust",
      newCustomerPhone = "",
      repName = "",
      store = store,
      quantityKg = 4.0,
      costPerKg = 150.0,
      paymentType = "CASH",
      amountReceived = 1000.0,
      expiredQtyKg = 0.0,
      returnedQtyKg = 0.0,
      addToLedger = true,
      isRepSale = false,
      customerId = "c_link",
    )
    val linkedSaleLedger = dao.getAllDailyLedger().first { !it.isDeleted && it.sourceType == "SALE" && it.sourceId == sale.id }

    // Soft-delete sale -> moves both sale & linked ledger to Recycle Bin + tombstones
    repo.deleteSale(sale.id)
    assertTrue(dao.getAllSales().first { it.id == sale.id }.isDeleted)
    assertTrue(dao.getAllDailyLedger().first { it.id == linkedSaleLedger.id }.isDeleted)
    assertNotNull(dao.getAllDeletions().firstOrNull { it.id == sale.id })
    assertNotNull(dao.getAllDeletions().firstOrNull { it.id == linkedSaleLedger.id })

    // Inject stale hard_deleted_ids guard on linked ledger to verify restore cleans secondary IDs too
    val hardObj = JSONObject().put("${SarimFirestoreSchema.COL_DAILY_LEDGER}:${linkedSaleLedger.id}", now)
    dao.upsertKv(
      KvStoreEntity(
        fullKey = RecycleBinStateHelper.HARD_DELETED_IDS_KEY,
        userKey = RecycleBinStateHelper.HARD_DELETED_IDS_KEY,
        collection = "meta",
        rowType = "meta",
        value = hardObj.toString(),
        ts = now,
        createdAt = now,
      )
    )

    val saleRec = syncRepo.getRecycleBinItems().first { it.id == sale.id }
    syncRepo.restoreRecycleItem(saleRec)
    assertFalse(dao.getAllSales().first { it.id == sale.id }.isDeleted)
    assertFalse(dao.getAllDailyLedger().first { it.id == linkedSaleLedger.id }.isDeleted)
    assertNull(dao.getAllDeletions().firstOrNull { it.id == sale.id })
    assertNull(dao.getAllDeletions().firstOrNull { it.id == linkedSaleLedger.id })
    assertFalse("${SarimFirestoreSchema.COL_DAILY_LEDGER}:${linkedSaleLedger.id}" in readHardDeletedGuardsSet())
  }

  @Test
  fun adminApprovalDelete_routesToRecycleBinBeforeHardDeleteOrRestore() = runBlocking {
    val now = System.currentTimeMillis()
    dao.upsertCustomer(CustomerEntity(id = "c_app", name = "Approval Customer", phone = "0321", createdAt = now, updatedAt = now))
    val req = ApprovalRequestEntity(
      id = "app_del_1",
      submittedBy = "Member",
      submittedRole = "MEMBER",
      category = "Customers",
      actionKind = "Delete",
      targetSummary = "Approval Customer",
      targetCollection = SarimFirestoreSchema.COL_CUSTOMERS,
      docId = "c_app",
      action = "delete",
      submittedByUid = "member_1",
      createdAt = now,
      updatedAt = now,
    )
    dao.upsertApproval(req)

    syncRepo.resolveApprovals(listOf(req), approved = true, deciderUid = "admin_1", deciderName = "Admin").getOrThrow()

    // Must be soft-deleted in Recycle Bin (not immediately hard-deleted)
    val stored = dao.getAllCustomers().firstOrNull { it.id == "c_app" }
    assertNotNull("Approved delete must keep record in Recycle Bin", stored)
    assertTrue(stored!!.isDeleted)
    val tombstone = dao.getAllDeletions().firstOrNull { it.id == "c_app" }
    assertNotNull("Approved delete must create Recycle Bin tombstone", tombstone)
    assertTrue(syncRepo.getRecycleBinItems().any { it.id == "c_app" && it.entityType == "CUSTOMER" })

    // Admin can then restore or forever-delete from Recycle Bin
    val rec = syncRepo.getRecycleBinItems().first { it.id == "c_app" }
    syncRepo.restoreRecycleItem(rec)
    assertFalse(dao.getAllCustomers().first { it.id == "c_app" }.isDeleted)
    assertNull(dao.getAllDeletions().firstOrNull { it.id == "c_app" })
  }

  @Test
  fun formulaDedupAndCalculatorEdit_softDeletesCreateRecycleBinTombstones() = runBlocking {
    val now = System.currentTimeMillis()
    // Duplicate formulas -> dedup soft-deletes losing duplicate with a Recycle Bin tombstone
    dao.upsertFormula(
      FormulaEntity(
        id = "f_win",
        name = "STARTER",
        ingredientsJson = JsonCodecs.encodeIngredients(listOf(FormulaIngredient("MATERIAL", "m1", "Corn", 10.0))),
        createdAt = now,
        updatedAt = now,
      )
    )
    dao.upsertFormula(
      FormulaEntity(
        id = "f_dup",
        name = "Starter ",
        ingredientsJson = "[]",
        createdAt = now - 1000,
        updatedAt = now - 1000,
      )
    )
    val removedCount = syncRepo.deduplicateAllData()
    assertEquals(1, removedCount)
    assertTrue(dao.getAllFormulas().first { it.id == "f_dup" }.isDeleted)
    assertNotNull("Formula dedup must write Recycle Bin tombstone", dao.getAllDeletions().firstOrNull { it.id == "f_dup" })
    assertTrue(syncRepo.getRecycleBinItems().any { it.id == "f_dup" && it.entityType == "FORMULA" })

    // Calculator full-edit soft-deletes old linked return log / production return / CALCULATOR ledger with tombstones
    dao.upsertReturnLog(
      ReturnLogEntity(
        id = "ret_log_old",
        date = "2026-12-01",
        store = "st1",
        quantity = 3.0,
        seller = "Rep Ali",
        dateEpoch = now - 5000,
        createdAt = now - 5000,
        updatedAt = now - 5000,
      )
    )
    dao.upsertProductionEntry(
      ProductionEntryEntity(
        id = "ret_prod_old",
        dateEpoch = now - 5000,
        storeKey = "st1",
        storeName = "Store 1",
        formulaId = "f_win",
        formulaName = "STARTER",
        grossWeightKg = 3.0,
        containerWeightKg = 0.0,
        netWeightKg = 3.0,
        formulaUnitsUsed = 0.0,
        formulaUnitCost = 0.0,
        totalFormulaCost = 0.0,
        costPerKg = 0.0,
        salePricePerKg = 0.0,
        profitPerKg = 0.0,
        totalValue = 0.0,
        totalProfit = 0.0,
        dateStr = "2026-12-01",
        isReturn = true,
        returnedBy = "Rep Ali",
        createdAt = now - 5000,
        updatedAt = now - 5000,
      )
    )
    dao.upsertLedgerEntry(
      DailyLedgerEntity(
        id = "led_calc_old",
        dateEpoch = now - 5000,
        dateStr = "2026-12-01",
        type = "INFLOW",
        amount = 500.0,
        mode = "Cash",
        party = "Rep Ali",
        sourceType = "CALCULATOR",
        sourceId = "calc_edit_1",
        createdAt = now - 5000,
        updatedAt = now - 5000,
      )
    )
    val existingSettlement = CalculatorSettlementEntity(
      id = "calc_edit_1",
      repName = "Rep Ali",
      fromDateEpoch = now - 5000,
      toDateEpoch = now - 5000,
      dateEpoch = now - 5000,
      totalSoldKg = 10.0,
      returnedKg = 3.0,
      expiredKg = 0.0,
      sharedDeductionKg = 0.0,
      netSoldKg = 7.0,
      returnStoreKey = "st1",
      creditSalesQty = 0.0,
      commissionPerUnit = 0.0,
      commissionPaid = 0.0,
      recoveredCredit = 0.0,
      fieldExpenses = 0.0,
      receivedCash = 500.0,
      expectedCash = 500.0,
      status = "OK",
      statusDiff = 0.0,
      grossCommission = 0.0,
      commissionPayable = 0.0,
      totalCost = 0.0,
      grossRevenue = 500.0,
      netProfit = 500.0,
      creditIssuedValue = 0.0,
      dateStr = "2026-12-01",
      returnLogId = "ret_log_old",
      returnEntryId = "ret_prod_old",
      createdAt = now - 5000,
      updatedAt = now - 5000,
    )
    dao.upsertSettlement(existingSettlement)

    // Full edit (change totalSoldKg and zero out returnedKg) triggers revertSettlementLinks with groupId = null
    repo.saveCalculatorSettlement(
      existingSettlement.copy(
        totalSoldKg = 12.0,
        returnedKg = 0.0,
        returnLogId = null,
        returnEntryId = null,
        receivedCash = 0.0,
        updatedAt = now,
      )
    )
    assertTrue(dao.getAllReturns().first { it.id == "ret_log_old" }.isDeleted)
    assertTrue(dao.getAllProductionEntries().first { it.id == "ret_prod_old" }.isDeleted)
    assertTrue(dao.getAllDailyLedger().first { it.id == "led_calc_old" }.isDeleted)
    assertNotNull(dao.getAllDeletions().firstOrNull { it.id == "ret_log_old" })
    assertNotNull(dao.getAllDeletions().firstOrNull { it.id == "ret_prod_old" })
    assertNotNull(dao.getAllDeletions().firstOrNull { it.id == "led_calc_old" })
  }

  private class FakeSyncRemote : SyncRemote {
    private val syncUser = object : SyncUser {
      override val uid: String = "admin_1"
      override val displayName: String = "Admin"
      override val email: String = "admin@sarim.test"
    }

    override fun currentSyncUser(): SyncUser = syncUser
    override suspend fun resolveWorkspaceRootUid(): String = syncUser.uid
    override suspend fun pushCollectionBatch(collectionName: String, docs: List<Pair<String, Map<String, Any?>>>) = Result.success(docs.size)
    override suspend fun pushSingletonDoc(collectionName: String, docId: String, data: Map<String, Any?>) = Result.success(Unit)
    override suspend fun fetchSingletonDoc(collectionName: String, docId: String) = Result.success<Map<String, Any>?>(null)
    override suspend fun fetchCollectionDocs(collectionName: String) = Result.success<List<Pair<String, Map<String, Any>>>>(emptyList())
    override suspend fun fetchSingleCloudDoc(collection: String, docId: String) = Result.success<Map<String, Any>?>(null)
    override suspend fun commitCollectionChanges(collection: String, deleteIds: List<String>, writes: List<Map<String, Any?>>) = Result.success(0)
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
