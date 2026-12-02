package com.example

import com.example.data.local.*
import com.example.data.remote.*
import com.example.data.repository.RecycleBinRecord
import com.example.data.repository.SarimMixCalcRecords
import com.example.data.repository.SarimRepository
import com.example.data.repository.SarimSyncAndBackupRepository
import com.example.viewmodel.SarimMetricsEngine
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SarimCompleteKeyDeletionAuditTest {

  private lateinit var dao: InMemorySarimDao
  private lateinit var safeReader: SafeSqliteCacheReader
  private lateinit var uuidReg: UuidSyncRegistry
  private lateinit var repo: SarimRepository
  private lateinit var remote: RecordingFakeSyncRemote
  private lateinit var syncRepo: SarimSyncAndBackupRepository

  @Before
  fun setUp() {
    dao = InMemorySarimDao()
    safeReader = SafeSqliteCacheReader(dao)
    uuidReg = UuidSyncRegistry(InMemoryKvStorePersistence())
    repo = SarimRepository(dao, safeReader, uuidReg)
    remote = RecordingFakeSyncRemote()
    val lastSync = object : LastSyncStore {
      override suspend fun setLastSync(millis: Long) {}
    }
    syncRepo = SarimSyncAndBackupRepository(dao, remote, lastSync, safeReader, uuidReg)
  }

  @Test
  fun softDeleteIsolation_hidesDeletedEntitiesPhotosCategoriesAndMixCalcsFromActiveAreasAndExport() = runBlocking {
    val now = System.currentTimeMillis()

    // Seed active + to-be-deleted records across every entity table and key type
    dao.upsertStore(StoreEntity(storeKey = "st_keep", name = "KEEP STORE", formulaId = "f_keep", salePricePerKg = 400.0, updatedAt = now))
    dao.upsertStore(StoreEntity(storeKey = "st_del", name = "DEL STORE", formulaId = "f_del", salePricePerKg = 350.0, updatedAt = now))

    dao.upsertRawMaterial(RawMaterialEntity(id = "mat_del", name = "Deleted Flour", stockKg = 50.0, avgCostPerKg = 100.0, createdAt = now, updatedAt = now))
    dao.upsertPurchase(
      RawMaterialPurchaseEntity(
        id = "lot_del",
        materialId = "mat_del",
        materialName = "Deleted Flour",
        dateEpoch = now,
        unitName = "bag",
        unitsBought = 10.0,
        weightPerUnitKg = 5.0,
        costPerUnit = 500.0,
        totalKg = 50.0,
        totalAmount = 5000.0,
        createdAt = now,
        updatedAt = now,
      )
    )

    dao.upsertFormula(FormulaEntity(id = "f_keep", name = "KEEP FORMULA", additionalCostPerUnit = 20.0, costAdjustmentFactor = 1.0, unitsAvailable = 1.0, createdAt = now, updatedAt = now))
    dao.upsertFormula(FormulaEntity(id = "f_del", name = "DEL FORMULA", additionalCostPerUnit = 30.0, costAdjustmentFactor = 1.0, unitsAvailable = 0.0, createdAt = now, updatedAt = now))
    dao.upsertMixCalc(
      SavedMixCalcEntity(
        id = "mc_cascade",
        kind = SarimMixCalcRecords.KIND_BATCH,
        name = "Cascade Batch",
        formulaId = "f_del",
        formulaName = "DEL FORMULA",
        unit = "kg",
        mode = "WEIGHT",
        inputValue = 10.0,
        summaryText = "Cascade batch 10kg",
        createdAt = now,
        updatedAt = now,
      )
    )
    dao.upsertMixCalc(
      SavedMixCalcEntity(
        id = "mc_single",
        kind = SarimMixCalcRecords.KIND_FIX,
        name = "Single Fix",
        formulaId = "f_keep",
        formulaName = "KEEP FORMULA",
        unit = "g",
        mode = "CORRECTION",
        inputValue = 5.0,
        summaryText = "Fix 5g",
        createdAt = now,
        updatedAt = now,
      )
    )

    dao.upsertFactoryBatch(
      FactoryBatchEntity(
        id = "fb_del",
        dateEpoch = now,
        formulaId = "f_keep",
        formulaName = "KEEP FORMULA",
        unitsProduced = 2.0,
        rawUsedKg = 20.0,
        outputKg = 20.0,
        materialsCost = 360.0,
        additionalCost = 40.0,
        totalCost = 400.0,
        costPerUnit = 200.0,
        store = "st_keep",
        dateStr = "2026-10-01",
        createdAt = now,
        updatedAt = now,
      )
    )
    dao.upsertProductionEntry(
      ProductionEntryEntity(
        id = "prod_del",
        dateEpoch = now,
        dateStr = "2026-10-01",
        storeKey = "st_keep",
        storeName = "KEEP STORE",
        formulaId = "f_keep",
        formulaName = "KEEP FORMULA",
        grossWeightKg = 25.0,
        containerWeightKg = 5.0,
        netWeightKg = 20.0,
        formulaUnitsUsed = 1.0,
        formulaUnitCost = 2000.0,
        totalFormulaCost = 2000.0,
        costPerKg = 100.0,
        salePricePerKg = 400.0,
        profitPerKg = 300.0,
        totalValue = 8000.0,
        totalProfit = 6000.0,
        photoUrisJson = JsonCodecs.encodeStrings(listOf("prod:prod_del:0")),
        createdAt = now,
        updatedAt = now,
      )
    )
    dao.upsertPhoto(PhotoRecordEntity(photoKey = "prod:prod_del:0", docId = SarimWebSchema.photoDocId("prod:prod_del:0"), data = "data:image/jpeg;base64,PROD_DATA", deleted = false, updatedAt = now, syncPending = true))

    dao.upsertStockTransfer(StockTransferEntity(id = "str_del", outDocId = "str_out", inDocId = "str_in", dateEpoch = now, dateStr = "2026-10-01", fromStoreKey = "st_keep", fromStoreName = "KEEP STORE", toStoreKey = "st_del", toStoreName = "DEL STORE", quantityKg = 5.0, createdAt = now, updatedAt = now))

    dao.upsertCustomer(CustomerEntity(id = "cust_del", name = "Ali Khan", phone = "0300", currentCredit = 1500.0, photoUri = "cust:ali khan", createdAt = now, updatedAt = now))
    dao.upsertPhoto(PhotoRecordEntity(photoKey = "cust:ali khan", docId = SarimWebSchema.photoDocId("cust:ali khan"), data = "data:image/jpeg;base64,CUST_DATA", deleted = false, updatedAt = now, syncPending = true))

    dao.upsertSale(SaleTransactionEntity(id = "sale_del", dateEpoch = now, dateStr = "2026-10-01", mode = "SALE", customerId = "cust_del", customerName = "Ali Khan", storeKey = "st_keep", storeName = "KEEP STORE", quantityKg = 10.0, pricePerKg = 400.0, totalValue = 4000.0, totalCost = 1000.0, profit = 3000.0, paymentType = "CASH", creditReceived = true, createdAt = now, updatedAt = now))

    dao.upsertPaymentEntity(PaymentEntityRecord(id = "ent_del", name = "Ghost Bank", currentBalance = 2500.0, type = "payee", isExpenseEntity = true, photoUri = "entity:ent_del", createdAt = now, updatedAt = now))
    dao.upsertPhoto(PhotoRecordEntity(photoKey = "entity:ent_del", docId = SarimWebSchema.photoDocId("entity:ent_del"), data = "data:image/jpeg;base64,ENT_DATA", deleted = false, updatedAt = now, syncPending = true))

    dao.upsertExpense(ExpenseRecordEntity(id = "exp_standalone", date = "2026-10-01", dateEpoch = now, name = "Fuel Special", category = "Diesel Van", amount = 900.0, createdAt = now, updatedAt = now))
    dao.upsertPhoto(PhotoRecordEntity(photoKey = "expense:exp_standalone", docId = SarimWebSchema.photoDocId("expense:exp_standalone"), data = "data:image/jpeg;base64,EXP_DATA", deleted = false, updatedAt = now, syncPending = true))
    repo.saveCategoryIfNew(SarimWebSchema.COL_CATEGORIES, "Diesel Van")
    repo.saveCategoryIfNew(SarimWebSchema.COL_CATEGORIES, "Ghost Bank")

    dao.upsertLedgerEntry(DailyLedgerEntity(id = "led_del", dateEpoch = now, dateStr = "2026-10-01", type = "IN", amount = 1234.0, mode = "Cash", party = "Ali Khan", sourceType = "MANUAL", createdAt = now, updatedAt = now))
    dao.upsertReturnLog(ReturnLogEntity(id = "ret_del", seller = "Rep A", store = "st_keep", quantity = 3.0, date = "2026-10-01", dateEpoch = now, createdAt = now, updatedAt = now))
    dao.upsertSettlement(
      CalculatorSettlementEntity(
        id = "calc_del",
        repName = "Rep A",
        fromDateEpoch = now,
        toDateEpoch = now,
        dateEpoch = now,
        totalSoldKg = 10.0,
        returnedKg = 0.0,
        expiredKg = 0.0,
        sharedDeductionKg = 0.0,
        netSoldKg = 10.0,
        returnStoreKey = "st_keep",
        creditSalesQty = 0.0,
        commissionPerUnit = 10.0,
        commissionPaid = 100.0,
        recoveredCredit = 0.0,
        fieldExpenses = 0.0,
        receivedCash = 3000.0,
        expectedCash = 3000.0,
        status = "OK",
        statusDiff = 0.0,
        grossCommission = 100.0,
        commissionPayable = 100.0,
        totalCost = 1000.0,
        grossRevenue = 4000.0,
        netProfit = 2900.0,
        creditIssuedValue = 0.0,
        dateStr = "2026-10-01",
        createdAt = now,
        updatedAt = now,
      )
    )

    // Perform soft deletes via SarimRepository (respecting dependency order)
    repo.deleteStockTransfer("str_del")
    repo.deleteStore("st_del")
    repo.deleteMixCalc("mc_single")
    repo.deleteFormula("f_del")
    repo.deleteSale("sale_del")
    repo.deleteCustomer("cust_del")
    repo.deleteProductionEntry("prod_del")
    repo.deleteFactoryBatch("fb_del")
    repo.deletePurchaseLot("lot_del")
    repo.deleteRawMaterial("mat_del")
    repo.deletePaymentEntity("ent_del")
    assertTrue(repo.deleteAuditRecord("EXPENSE", "exp_standalone"))
    repo.deleteDailyLedgerEntry("led_del")
    repo.deleteSettlement("calc_del")

    // Verify all photos are hidden from active photo queries yet retain bytes for 90-day restore
    assertNull(dao.getPhotoData("prod:prod_del:0"))
    assertNull(dao.getPhotoData("cust:ali khan"))
    assertNull(dao.getPhotoData("entity:ent_del"))
    assertNull(dao.getPhotoData("expense:exp_standalone"))
    assertTrue(dao.getAllActivePhotos().isEmpty())
    val softDeletedPhotos = safeReader.getAllPhotosOnce()
    assertTrue(softDeletedPhotos.all { it.deleted && !it.data.isNullOrBlank() })

    // Verify deleted STORE & MIX_CALC rows appear in Recycle Bin & singleton dirty flags are set
    val bin = syncRepo.getRecycleBinItems()
    assertTrue(bin.any { it.entityType == "STORE" && it.id == "st_del" })
    assertTrue(bin.any { it.entityType == "FORMULA" && it.id == "f_del" })
    assertTrue(bin.any { it.entityType == "MIX_CALC" && it.id == "mc_single" })
    assertTrue(bin.any { it.entityType == "MIX_CALC" && it.id == "mc_cascade" })
    assertNotNull(dao.getKvMetaByUserKey("${SarimWebSchema.COL_STORES}_dirty"))
    assertNotNull(dao.getKvMetaByUserKey("${SarimWebSchema.COL_FORMULAS}_dirty"))
    assertNotNull(dao.getKvMetaByUserKey("${SarimWebSchema.COL_DAILY_LEDGER}_dirty"))

    // Verify pruned category no longer contains "Diesel Van" or "Ghost Bank"
    val cats = JsonCodecs.decodeNamedStrings(safeReader.getKvByUserKeyOnce(SarimWebSchema.COL_CATEGORIES)?.value ?: "[]")
    assertFalse(cats.any { it.equals("Diesel Van", ignoreCase = true) })
    assertFalse(cats.any { it.equals("Ghost Bank", ignoreCase = true) })

    // Verify Metrics Engine produces clean zeroes (nothing from deleted stores/formulas/sales/ledger/materials/batches)
    val snap = SarimMetricsEngine.compute(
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
      factoryBatches = dao.getAllFactoryBatches(),
      expenses = dao.getAllExpenses(),
    )
    assertEquals(1, snap.storeMetrics.size)
    assertFalse("st_del" in snap.storeMetrics)
    assertEquals(1, snap.formulaSummaries.size)
    assertFalse("f_del" in snap.formulaSummaries)
    assertEquals(0.0, snap.salesTotal, 0.001)
    assertEquals(0.0, snap.producedKg, 0.001)
    assertEquals(0.0, snap.expensesTotal, 0.001)
    assertEquals(0.0, snap.totalStockValue, 0.001)
    assertEquals(0.0, snap.cashInHandBalance, 0.001)
    assertEquals(0.0, snap.formulaUnitsInventoryValue, 0.001)
    assertEquals(0, snap.auditFindings.size)

    // Verify exportBackupJson contains ONLY st_keep and f_keep, ZERO deleted records or photos
    val exported = JSONObject(syncRepo.exportBackupJson())
    assertEquals(1, exported.getJSONArray(SarimWebSchema.COL_STORES).length())
    assertEquals(1, exported.getJSONArray(SarimWebSchema.COL_FORMULAS).length())
    assertEquals(0, exported.getJSONArray(SarimWebSchema.COL_FORMULAS).getJSONObject(0).getJSONArray("savedCalcs").length())
    assertEquals(0, exported.getJSONArray(SarimWebSchema.COL_PRODUCTION).length())
    assertEquals(0, exported.getJSONArray(SarimWebSchema.COL_SALES).length())
    assertEquals(0, exported.getJSONArray(SarimWebSchema.COL_CUSTOMERS).length())
    assertEquals(0, exported.getJSONArray(SarimWebSchema.COL_ENTITIES).length())
    assertEquals(0, exported.getJSONArray(SarimWebSchema.COL_EXPENSES).length())
    assertEquals(0, exported.getJSONArray(SarimWebSchema.COL_DAILY_LEDGER).length())
    assertEquals(0, exported.getJSONObject("photos").length())
  }

  @Test
  fun recycleBinRestore_recoversEntitiesPhotosCategoriesMixCalcsAndBlocksExpiredPast90Days() = runBlocking {
    val now = System.currentTimeMillis()

    dao.upsertStore(StoreEntity(storeKey = "st_rest", name = "REST STORE", formulaId = "f_rest", salePricePerKg = 410.0, updatedAt = now))
    dao.upsertFormula(FormulaEntity(id = "f_rest", name = "REST FORMULA", additionalCostPerUnit = 15.0, costAdjustmentFactor = 1.0, unitsAvailable = 0.0, createdAt = now, updatedAt = now))
    dao.upsertMixCalc(
      SavedMixCalcEntity(
        id = "mc_rest",
        kind = SarimMixCalcRecords.KIND_BATCH,
        name = "Rest Calc",
        formulaId = "f_rest",
        formulaName = "REST FORMULA",
        unit = "kg",
        mode = "WEIGHT",
        inputValue = 20.0,
        summaryText = "Rest batch 20kg",
        createdAt = now,
        updatedAt = now,
      )
    )
    dao.upsertExpense(ExpenseRecordEntity(id = "exp_rest", date = "2026-10-01", dateEpoch = now, name = "OfficeTea", category = "Refreshments", amount = 500.0, createdAt = now, updatedAt = now))
    dao.upsertPhoto(PhotoRecordEntity(photoKey = "expense:exp_rest", docId = SarimWebSchema.photoDocId("expense:exp_rest"), data = "data:image/jpeg;base64,EXP_RESTORE_BYTES", deleted = false, updatedAt = now, syncPending = true))
    repo.saveCategoryIfNew(SarimWebSchema.COL_CATEGORIES, "Refreshments")

    repo.deleteStore("st_rest")
    repo.deleteFormula("f_rest") // cascades to mc_rest in same groupId
    assertTrue(repo.deleteAuditRecord("EXPENSE", "exp_rest"))

    // Verify hidden while deleted
    assertTrue(dao.getAllStores().first { it.storeKey == "st_rest" }.isDeleted)
    assertTrue(dao.getAllMixCalcs().first { it.id == "mc_rest" }.isDeleted)
    assertNull(dao.getPhotoData("expense:exp_rest"))

    // Restore Formula -> also restores cascaded MIX_CALC!
    val formulaItem = syncRepo.getRecycleBinItems().first { it.entityType == "FORMULA" && it.id == "f_rest" }
    val preview = syncRepo.previewRecycleRestore(formulaItem)
    assertNull(preview.blockedReason)
    assertTrue(preview.groupSize >= 2)
    syncRepo.restoreRecycleItem(formulaItem)
    assertFalse(dao.getAllFormulas().first { it.id == "f_rest" }.isDeleted)
    assertFalse(dao.getAllMixCalcs().first { it.id == "mc_rest" }.isDeleted)

    // Restore Store
    val storeItem = syncRepo.getRecycleBinItems().first { it.entityType == "STORE" && it.id == "st_rest" }
    syncRepo.restoreRecycleItem(storeItem)
    assertFalse(dao.getAllStores().first { it.storeKey == "st_rest" }.isDeleted)

    // Restore Expense -> restores photo bytes AND re-appends "Refreshments" category
    val expItem = syncRepo.getRecycleBinItems().first { it.entityType == "EXPENSE" && it.id == "exp_rest" }
    syncRepo.restoreRecycleItem(expItem)
    assertFalse(dao.getAllExpenses().first { it.id == "exp_rest" }.isDeleted)
    assertEquals("data:image/jpeg;base64,EXP_RESTORE_BYTES", dao.getPhotoData("expense:exp_rest"))
    val cats = JsonCodecs.decodeNamedStrings(safeReader.getKvByUserKeyOnce(SarimWebSchema.COL_CATEGORIES)?.value ?: "[]")
    assertTrue(cats.any { it.equals("Refreshments", ignoreCase = true) })

    // Verify >90 day expired deleted item is blocked in both preview and restore
    val expiredAt = now - SarimWebSchema.TOMBSTONE_EXPIRY_MS - 60_000L
    dao.upsertExpense(ExpenseRecordEntity(id = "exp_expired", date = "2026-01-01", dateEpoch = expiredAt, name = "Old Bill", category = "Old", amount = 100.0, isDeleted = true, deletedAt = expiredAt, updatedAt = expiredAt, createdAt = expiredAt))
    dao.upsertDeletion(DeletionTombstoneEntity(id = "exp_expired", recordId = "exp_expired", collection = SarimWebSchema.COL_EXPENSES, recordType = SarimWebSchema.COL_EXPENSES, deletedAt = expiredAt, expiresAt = expiredAt + SarimWebSchema.TOMBSTONE_EXPIRY_MS, syncedToCloud = true))
    val expiredRec = RecycleBinRecord(id = "exp_expired", tabCategory = "Payments Tab", title = "Expense: Old Bill", subtitle = "Old", amountText = "Rs 100", deletedAt = expiredAt, entityType = "EXPENSE")
    assertNotNull(syncRepo.previewRecycleRestore(expiredRec).blockedReason)
    var threw = false
    try {
      syncRepo.restoreRecycleItem(expiredRec)
    } catch (_: IllegalStateException) {
      threw = true
    }
    assertTrue("Restoring an expired (>90 days) item must fail", threw)
    assertTrue(dao.getAllExpenses().first { it.id == "exp_expired" }.isDeleted)
  }

  @Test
  fun foreverDeleteAndEmptyBin_purgeEveryKeyRowPhotoOutboxDlqUuidRegistryApprovalAndBlockResurrection() = runBlocking {
    val now = System.currentTimeMillis()

    // Create records with photos, pending outbox "set" ops, DLQ entries, UUID registry IDs, and pending approvals
    dao.upsertStore(StoreEntity(storeKey = "st_perm", name = "PERM STORE", formulaId = "f_perm", salePricePerKg = 500.0, updatedAt = now))
    dao.upsertFormula(FormulaEntity(id = "f_perm", name = "PERM FORMULA", createdAt = now, updatedAt = now))
    dao.upsertMixCalc(
      SavedMixCalcEntity(
        id = "mc_perm",
        kind = SarimMixCalcRecords.KIND_BATCH,
        name = "Perm Calc",
        formulaId = "f_perm",
        formulaName = "PERM FORMULA",
        unit = "kg",
        mode = "WEIGHT",
        inputValue = 12.0,
        summaryText = "Perm batch 12kg",
        createdAt = now,
        updatedAt = now,
      )
    )
    dao.upsertProductionEntry(
      ProductionEntryEntity(
        id = "prod_perm",
        dateEpoch = now,
        dateStr = "2026-10-01",
        storeKey = "st_perm",
        storeName = "PERM STORE",
        formulaId = "f_perm",
        formulaName = "PERM FORMULA",
        grossWeightKg = 10.0,
        containerWeightKg = 0.0,
        netWeightKg = 10.0,
        formulaUnitsUsed = 0.0,
        formulaUnitCost = 1000.0,
        totalFormulaCost = 1000.0,
        costPerKg = 100.0,
        salePricePerKg = 500.0,
        profitPerKg = 400.0,
        totalValue = 5000.0,
        totalProfit = 4000.0,
        createdAt = now,
        updatedAt = now,
      )
    )
    val prodPhotoKey = "prod:prod_perm:0"
    val prodPhotoDocId = SarimWebSchema.photoDocId(prodPhotoKey)
    dao.upsertPhoto(PhotoRecordEntity(photoKey = prodPhotoKey, docId = prodPhotoDocId, data = "data:image/jpeg;base64,PERM_PROD", deleted = false, updatedAt = now, syncPending = true))
    dao.upsertExpense(ExpenseRecordEntity(id = "exp_perm", date = "2026-10-01", dateEpoch = now, name = "Perm Expense", category = "PermCat", amount = 250.0, createdAt = now, updatedAt = now))
    val expPhotoKey = "expense:exp_perm"
    val expPhotoDocId = SarimWebSchema.photoDocId(expPhotoKey)
    dao.upsertPhoto(PhotoRecordEntity(photoKey = expPhotoKey, docId = expPhotoDocId, data = "data:image/jpeg;base64,PERM_EXP", deleted = false, updatedAt = now, syncPending = true))
    dao.upsertCustomer(CustomerEntity(id = "cust_perm", name = "Perm Cust", createdAt = now, updatedAt = now))
    val custPhotoKey = "cust:perm cust"
    val custPhotoDocId = SarimWebSchema.photoDocId(custPhotoKey)
    dao.upsertPhoto(PhotoRecordEntity(photoKey = custPhotoKey, docId = custPhotoDocId, data = "data:image/jpeg;base64,PERM_CUST", deleted = false, updatedAt = now, syncPending = true))
    dao.upsertPaymentEntity(PaymentEntityRecord(id = "ent_perm", name = "Perm Ent", createdAt = now, updatedAt = now))
    val entPhotoKey = "entity:ent_perm"
    val entPhotoDocId = SarimWebSchema.photoDocId(entPhotoKey)
    dao.upsertPhoto(PhotoRecordEntity(photoKey = entPhotoKey, docId = entPhotoDocId, data = "data:image/jpeg;base64,PERM_ENT", deleted = false, updatedAt = now, syncPending = true))

    // Seed UuidSyncRegistry, pending approvals, and DLQ entries for these docIds
    uuidReg.markUploadedBatch(SarimWebSchema.COL_PRODUCTION, listOf("prod_perm"), now)
    uuidReg.markDownloadedBatch(SarimWebSchema.COL_EXPENSES, listOf("exp_perm"), now)
    uuidReg.markUploadedBatch(SarimWebSchema.COL_CUSTOMERS, listOf("cust_perm"), now)
    uuidReg.markUploadedBatch(SarimWebSchema.COL_PHOTOS, listOf(prodPhotoDocId, expPhotoDocId, custPhotoDocId, entPhotoDocId), now)
    dao.upsertApproval(ApprovalRequestEntity(id = "req_1", submittedBy = "Staff", submittedRole = "STAFF", category = "Expenses", actionKind = "New", targetSummary = "Perm Expense", action = "set", targetCollection = SarimWebSchema.COL_EXPENSES, docId = "exp_perm", submittedByUid = "u1", createdAt = now))
    dao.upsertApproval(ApprovalRequestEntity(id = "req_2", submittedBy = "Staff", submittedRole = "STAFF", category = "Production", actionKind = "Delete", targetSummary = "Prod", action = "delete", targetCollection = SarimWebSchema.COL_PRODUCTION, docId = "prod_perm", submittedByUid = "u1", createdAt = now))
    syncRepo.failedOps.add(
      NdappOutboxEntity(id = "ob_dlq_1", action = "set", collection = SarimWebSchema.COL_EXPENSES, docId = "exp_perm", payload = "{}", createdAt = now),
      "failed-once",
      now,
    )
    syncRepo.failedOps.add(
      NdappOutboxEntity(id = "ob_dlq_photo", action = "set", collection = SarimWebSchema.COL_PHOTOS, docId = prodPhotoDocId, payload = "{}", createdAt = now),
      "failed-photo",
      now,
    )

    // Soft-delete everything (delete dependent store before formula)
    repo.deleteProductionEntry("prod_perm")
    assertTrue(repo.deleteAuditRecord("EXPENSE", "exp_perm"))
    repo.deleteCustomer("cust_perm")
    repo.deletePaymentEntity("ent_perm")
    repo.deleteStore("st_perm")
    repo.deleteFormula("f_perm")

    // Empty Recycle Bin (delete forever)
    syncRepo.emptyRecycleBin()

    // 1. All rows, mix calcs, photos, tombstones, approvals, DLQ entries are completely gone
    assertTrue(dao.getAllStores().none { it.storeKey == "st_perm" })
    assertTrue(dao.getAllFormulas().none { it.id == "f_perm" })
    assertTrue(dao.getAllMixCalcs().none { it.id == "mc_perm" })
    assertTrue(dao.getAllProductionEntries().none { it.id == "prod_perm" })
    assertTrue(dao.getAllExpenses().none { it.id == "exp_perm" })
    assertTrue(dao.getAllCustomers().none { it.id == "cust_perm" })
    assertTrue(dao.getAllPaymentEntities().none { it.id == "ent_perm" })
    assertTrue(dao.getPhotoMetaAll().isEmpty())
    assertTrue(dao.getAllDeletions().isEmpty())
    assertTrue(dao.getAllApprovals().isEmpty())
    assertTrue(syncRepo.failedOps.list().isEmpty())
    assertTrue(syncRepo.getRecycleBinItems().isEmpty())

    // 2. UuidSyncRegistry no longer holds deleted IDs
    assertFalse(uuidReg.isLocalOrigin("prod_perm"))
    assertFalse(uuidReg.wasDownloaded(SarimWebSchema.COL_EXPENSES, "exp_perm"))
    assertFalse(uuidReg.isLocalOrigin("cust_perm"))
    assertFalse(uuidReg.isLocalOrigin(prodPhotoDocId))
    assertFalse(uuidReg.isLocalOrigin(expPhotoDocId))

    // 3. No "set" outbox ops remain for purged docs, only "delete" ops + hard_deleted_ids + singleton _dirty
    val outbox = dao.getOutboxAll()
    assertTrue(outbox.none { it.action == "set" })
    assertTrue(outbox.any { it.action == "delete" && it.collection == SarimWebSchema.COL_PRODUCTION && it.docId == "prod_perm" })
    assertTrue(outbox.any { it.action == "delete" && it.collection == SarimWebSchema.COL_EXPENSES && it.docId == "exp_perm" })
    assertTrue(outbox.any { it.action == "delete" && it.collection == SarimWebSchema.COL_PHOTOS && it.docId == prodPhotoDocId })
    assertTrue(outbox.any { it.action == "delete" && it.collection == SarimWebSchema.COL_PHOTOS && it.docId == expPhotoDocId })
    assertNotNull(dao.getKvMetaByUserKey("${SarimWebSchema.COL_STORES}_dirty"))
    assertNotNull(dao.getKvMetaByUserKey("${SarimWebSchema.COL_FORMULAS}_dirty"))

    // 4. Stale cloud snapshots / photo pulls / deleted JSON backup entries CANNOT resurrect forever-deleted items
    syncRepo.applyRemoteRecordSnapshot(SarimWebSchema.COL_PRODUCTION, listOf("prod_perm" to mapOf("id" to "prod_perm", "store" to "st_perm", "net" to 10.0, "updatedAt" to now + 100_000L)), emptyList(), isFullPull = true)
    syncRepo.applyRemoteRecordSnapshot(SarimWebSchema.COL_EXPENSES, listOf("exp_perm" to mapOf("id" to "exp_perm", "name" to "Perm Expense", "amount" to 250.0, "updatedAt" to now + 100_000L)), emptyList(), isFullPull = true)
    syncRepo.applyRemotePhotosSnapshot(
      upserts = listOf(
        prodPhotoDocId to mapOf("key" to prodPhotoKey, "data" to "data:image/jpeg;base64,RESURRECTED", "deleted" to false, "updatedAt" to now + 100_000L),
        expPhotoDocId to mapOf("key" to expPhotoKey, "data" to "data:image/jpeg;base64,RESURRECTED", "deleted" to false, "updatedAt" to now + 100_000L),
      )
    )
    syncRepo.applyRemoteStoresDoc(mapOf("stores" to listOf(mapOf("key" to "st_perm", "name" to "PERM STORE")), "stores_timestamp" to now + 100_000L))
    syncRepo.applyRemoteFormulasDoc(
      mapOf(
        "formulas" to listOf(
          mapOf("id" to "f_perm", "name" to "PERM FORMULA", "savedCalcs" to listOf(mapOf("id" to "mc_perm", "name" to "Perm Calc", "kind" to "batch")))
        ),
        "formulas_timestamp" to now + 100_000L,
      )
    )
    assertTrue(dao.getAllProductionEntries().isEmpty())
    assertTrue(dao.getAllExpenses().isEmpty())
    assertTrue(dao.getPhotoMetaAll().isEmpty())
    assertTrue(dao.getAllStores().isEmpty())
    assertTrue(dao.getAllFormulas().isEmpty())
    assertTrue(dao.getAllMixCalcs().isEmpty())

    // 5. Restoring a backup JSON that accidentally still includes isDeleted = true flags ignores them
    val deletedBackupJson = JSONObject().apply {
      put(SarimWebSchema.COL_STORES, JSONArray().put(JSONObject().put("key", "st_back_del").put("name", "GONE").put("isDeleted", true)))
      put(SarimWebSchema.COL_EXPENSES, JSONArray().put(JSONObject().put("id", "exp_back_del").put("name", "GoneExp").put("amount", 10.0).put("isDeleted", true)))
      put(SarimWebSchema.COL_FORMULAS, JSONArray().put(JSONObject().put("id", "f_back_del").put("name", "GoneForm").put("isDeleted", true)))
    }.toString()
    val restoreRes = syncRepo.restoreBackupJson(deletedBackupJson)
    assertTrue(restoreRes.isSuccess)
    assertEquals(0, restoreRes.getOrThrow())
    assertTrue(dao.getAllStores().isEmpty())
    assertTrue(dao.getAllExpenses().isEmpty())
    assertTrue(dao.getAllFormulas().isEmpty())
  }

  @Test
  fun ninetyDayExpiryPurge_permanentlyDeletesExpiredOfflineAndSyncedRecordsPhotosAndTombstonesWhileKeepingRecentOnes() = runBlocking {
    val now = 20_000_000_000L
    val expiredTs = now - SarimWebSchema.TOMBSTONE_EXPIRY_MS - 3_600_000L
    val recentTs = now - (10L * 24L * 60L * 60L * 1000L)

    // Expired soft-deleted items (including offline syncPending = true)
    dao.upsertStore(StoreEntity(storeKey = "st_old", name = "OLD STORE", formulaId = "f_old", salePricePerKg = 300.0, isDeleted = true, deletedAt = expiredTs, updatedAt = expiredTs, syncPending = false))
    dao.upsertFormula(FormulaEntity(id = "f_old", name = "OLD FORM", isDeleted = true, deletedAt = expiredTs, updatedAt = expiredTs, syncPending = true))
    dao.upsertMixCalc(
      SavedMixCalcEntity(
        id = "mc_old",
        kind = SarimMixCalcRecords.KIND_BATCH,
        name = "Old Calc",
        formulaId = "f_old",
        formulaName = "OLD FORM",
        unit = "kg",
        mode = "WEIGHT",
        inputValue = 5.0,
        summaryText = "Old batch 5kg",
        isDeleted = true,
        deletedAt = expiredTs,
        updatedAt = expiredTs,
        syncPending = false,
      )
    )
    dao.upsertExpense(ExpenseRecordEntity(id = "exp_old", date = "2026-01-01", dateEpoch = expiredTs, name = "Old Exp", category = "OldExpCat", amount = 700.0, isDeleted = true, deletedAt = expiredTs, updatedAt = expiredTs, syncPending = true))
    val oldExpPhotoKey = "expense:exp_old"
    val oldExpPhotoDocId = SarimWebSchema.photoDocId(oldExpPhotoKey)
    dao.upsertPhoto(PhotoRecordEntity(photoKey = oldExpPhotoKey, docId = oldExpPhotoDocId, data = "data:image/jpeg;base64,EXPIRED_PHOTO", deleted = true, updatedAt = expiredTs, syncPending = false))
    dao.upsertDeletion(DeletionTombstoneEntity(id = "exp_old", recordId = "exp_old", collection = SarimWebSchema.COL_EXPENSES, recordType = SarimWebSchema.COL_EXPENSES, deletedAt = expiredTs, expiresAt = expiredTs + SarimWebSchema.TOMBSTONE_EXPIRY_MS, syncedToCloud = true))
    dao.upsertDeletion(DeletionTombstoneEntity(id = "orphan_tombstone", recordId = "orphan_tombstone", collection = SarimWebSchema.COL_SALES, recordType = SarimWebSchema.COL_SALES, deletedAt = expiredTs, expiresAt = expiredTs + SarimWebSchema.TOMBSTONE_EXPIRY_MS, syncedToCloud = true))
    repo.saveCategoryIfNew(SarimWebSchema.COL_CATEGORIES, "OldExpCat")

    // Recent (<90d) soft-deleted item + photo (must survive!)
    dao.upsertExpense(ExpenseRecordEntity(id = "exp_recent", date = "2026-09-20", dateEpoch = recentTs, name = "Recent Exp", category = "RecentCat", amount = 200.0, isDeleted = true, deletedAt = recentTs, updatedAt = recentTs, syncPending = false))
    val recentPhotoKey = "expense:exp_recent"
    dao.upsertPhoto(PhotoRecordEntity(photoKey = recentPhotoKey, docId = SarimWebSchema.photoDocId(recentPhotoKey), data = "data:image/jpeg;base64,RECENT_PHOTO", deleted = true, updatedAt = recentTs, syncPending = false))
    dao.upsertDeletion(DeletionTombstoneEntity(id = "exp_recent", recordId = "exp_recent", collection = SarimWebSchema.COL_EXPENSES, recordType = SarimWebSchema.COL_EXPENSES, deletedAt = recentTs, expiresAt = recentTs + SarimWebSchema.TOMBSTONE_EXPIRY_MS, syncedToCloud = true))

    // Run 90-day expiry purge
    syncRepo.purgeExpiredDeletesNow(now)

    // Expired rows + photos + orphan tombstones + dead categories are wiped forever
    assertTrue(dao.getAllStores().none { it.storeKey == "st_old" })
    assertTrue(dao.getAllFormulas().none { it.id == "f_old" })
    assertTrue(dao.getAllMixCalcs().none { it.id == "mc_old" })
    assertTrue(dao.getAllExpenses().none { it.id == "exp_old" })
    assertTrue(dao.getPhotoMetaAll().none { it.photoKey == oldExpPhotoKey })
    assertTrue(dao.getAllDeletions().none { it.id == "exp_old" || it.id == "orphan_tombstone" })
    val cats = JsonCodecs.decodeNamedStrings(safeReader.getKvByUserKeyOnce(SarimWebSchema.COL_CATEGORIES)?.value ?: "[]")
    assertFalse(cats.any { it.equals("OldExpCat", ignoreCase = true) })

    // Cloud deletes were queued for expired records, photos, and expired tombstones, and singletons marked _dirty
    val outbox = dao.getOutboxAll()
    assertTrue(outbox.any { it.action == "delete" && it.collection == SarimWebSchema.COL_EXPENSES && it.docId == "exp_old" })
    assertTrue(outbox.any { it.action == "delete" && it.collection == SarimWebSchema.COL_PHOTOS && it.docId == oldExpPhotoDocId })
    assertTrue(outbox.any { it.action == "delete" && it.collection == SarimWebSchema.COL_DELETIONS && it.docId == "orphan_tombstone" })
    assertNotNull(dao.getKvMetaByUserKey("${SarimWebSchema.COL_STORES}_dirty"))
    assertNotNull(dao.getKvMetaByUserKey("${SarimWebSchema.COL_FORMULAS}_dirty"))

    // Recent (<90d) deleted item + photo bytes + tombstone remain intact for restore
    assertTrue(dao.getAllExpenses().any { it.id == "exp_recent" && it.isDeleted })
    assertEquals("data:image/jpeg;base64,RECENT_PHOTO", safeReader.getAllPhotosOnce().first { it.photoKey == recentPhotoKey }.data)
    assertTrue(dao.getAllDeletions().any { it.id == "exp_recent" })
  }

  private class RecordingFakeSyncRemote : SyncRemote {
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
