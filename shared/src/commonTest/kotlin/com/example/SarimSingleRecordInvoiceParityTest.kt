package com.example

import com.example.data.local.*
import com.example.data.remote.*
import com.example.data.repository.SarimLinkEngine
import com.example.data.repository.SarimLocalReconciler
import com.example.data.repository.SarimRepository
import com.example.data.repository.SarimSyncAndBackupRepository
import com.example.util.format.SarimFormat
import com.example.util.pdf.StatementData
import kotlinx.coroutines.runBlocking
import kotlin.test.*
import com.example.data.local.codec.*
import com.example.data.local.prefs.*
import com.example.data.remote.firestore.*
import com.example.data.remote.sync.*

class SarimSingleRecordInvoiceParityTest {
  private lateinit var dao: InMemorySarimDao
  private lateinit var repo: SarimRepository
  private val day = 1_700_000_000_000L
  private val dayKey = SarimFormat.dateInput(day)

  @BeforeTest
  fun setUp() {
    dao = InMemorySarimDao()
    repo = SarimRepository(dao, SafeSqliteCacheReader(dao), UuidSyncRegistry(InMemoryKvStorePersistence()))
  }

  private fun castNonNull(m: Map<String, Any?>): Map<String, Any> =
    m.entries.mapNotNull { (k, v) -> v?.let { k to it } }.toMap()

  @Test
  fun supplierPurchase_distribution_andPaymentTransfer_appearInStatementsAndInvoices() = runBlocking {
    val sup = repo.savePaymentEntity(
      editingId = null, name = "Sup One", phone = "100", wallet = "", ledgerPage = "",
      openingType = "NONE", openingAmount = 0.0, photoUri = "",
    ).copy(isSupplier = true)
    dao.upsertPaymentEntity(sup)
    val buyer = repo.savePaymentEntity(
      editingId = null, name = "Buyer One", phone = "200", wallet = "", ledgerPage = "",
      openingType = "NONE", openingAmount = 0.0, photoUri = "",
    )
    val receiver = repo.savePaymentEntity(
      editingId = null, name = "Receiver One", phone = "300", wallet = "", ledgerPage = "",
      openingType = "NONE", openingAmount = 0.0, photoUri = "",
    )

    // 1. Purchase on credit (single COL_INVENTORY lot doc, NO synthetic PAYMENT_IN row)
    repo.saveRawMaterialPurchase("Sugar", day, "bag", 10.0, 50.0, 500.0, "EXISTING", sup, "", "")
    val sugar = dao.getAllRawMaterials().first { it.name == "Sugar" }
    assertTrue(dao.getAllPaymentTransactions().none { it.isPayable && it.type == "PAYMENT_IN" })

    // Pay supplier Rs 2,000 (out of 5,000)
    repo.savePaymentTransaction(
      editingId = null, dateEpoch = day, type = "PAYMENT_OUT", name = sup.name, entityId = sup.id,
      amount = 2_000.0, description = "Partial supplier payment", photoUri = "", addToLedger = false,
    )

    // 2. Distribution on credit to buyer (single COL_VENDOR_DISTRIBUTIONS doc)
    repo.saveRawMaterialDistribution(
      editingId = null, materialId = sugar.id, dateEpoch = day, dateStr = dayKey,
      unitName = "bag", unitsSold = 2.0, weightPerUnitKg = 50.0, pricePerUnit = 750.0,
      buyerMode = "EXISTING", existingBuyerId = buyer.id, newBuyerName = "", newBuyerPhone = "",
    )

    // 3. Payment transfer from Sup One (3,000 payable balance) -> Receiver One (1,000)
    val liveBeforeTransfer = SarimLinkEngine.withLiveEntityBalances(
      entities = dao.getAllPaymentEntities(),
      materials = dao.getAllRawMaterials(),
      lots = dao.getAllPurchases(),
      payments = dao.getAllPaymentTransactions(),
      distributions = dao.getAllDistributions(),
      paymentTransfers = dao.getAllPaymentTransfers(),
    )
    val supBeforeTrf = liveBeforeTransfer.first { it.id == sup.id }
    val recBeforeTrf = liveBeforeTransfer.first { it.id == receiver.id }
    assertEquals(3_000.0, supBeforeTrf.currentBalance, 0.01)
    repo.savePaymentTransfer(supBeforeTrf, recBeforeTrf, day, 1_000.0, "Shift payable", "")

    // Recompute live balances via app algorithm
    SarimLocalReconciler.reconcileAllLocal(dao, day)
    val liveEntities = SarimLinkEngine.withLiveEntityBalances(
      entities = dao.getAllPaymentEntities(),
      materials = dao.getAllRawMaterials(),
      lots = dao.getAllPurchases(),
      payments = dao.getAllPaymentTransactions(),
      distributions = dao.getAllDistributions(),
      paymentTransfers = dao.getAllPaymentTransfers(),
    )
    val supLive = liveEntities.first { it.id == sup.id }
    val buyerLive = liveEntities.first { it.id == buyer.id }
    val recLive = liveEntities.first { it.id == receiver.id }
    assertEquals(2_000.0, supLive.currentBalance, 0.01)
    assertEquals(-1_500.0, buyerLive.currentBalance, 0.01)
    assertEquals(1_000.0, recLive.currentBalance, 0.01)

    // Supplier statement & day invoice MUST show CREDIT PURCHASE, SUPPLIER PMT, and TRANSFER OUT
    val supLedger = SarimLinkEngine.entityLedgerTransactions(
      payments = dao.getAllPaymentTransactions(),
      lots = dao.getAllPurchases(),
      paymentTransfers = dao.getAllPaymentTransfers(),
      distributions = dao.getAllDistributions(),
      entity = supLive,
    )
    val supStmt = StatementData.entityStatement(supLive, supLedger, 0L, Long.MAX_VALUE, hide = false)
    // Same-day rows are ordered by save time (wall clock), so compare the set of lines, not their order.
    assertEquals(listOf("CREDIT PURCHASE", "SUPPLIER PMT", "TRANSFER OUT"), supStmt.lines.map { it.type }.sorted())
    val supInv = StatementData.entityDayInvoice(supLive, supLedger, dayKey, hide = false)
    assertNotNull(supInv)
    assertEquals(listOf("Credit purchase", "Supplier payment", "Transfer out"), supInv.lines.map { it.title }.sorted())
    assertEquals("2,000", supInv.dueText)

    // Buyer statement & day invoice MUST show CREDIT SALE even when paymentTransactions is empty (fresh pull before reconcile)
    val buyerLedgerFresh = SarimLinkEngine.entityLedgerTransactions(
      payments = emptyList(),
      lots = dao.getAllPurchases(),
      paymentTransfers = dao.getAllPaymentTransfers(),
      distributions = dao.getAllDistributions(),
      entity = buyerLive,
    )
    val buyerStmt = StatementData.entityStatement(buyerLive, buyerLedgerFresh, 0L, Long.MAX_VALUE, hide = false)
    assertEquals(listOf("CREDIT SALE"), buyerStmt.lines.map { it.type })
    val buyerInv = StatementData.entityDayInvoice(buyerLive, buyerLedgerFresh, dayKey, hide = false)
    assertNotNull(buyerInv)
    assertEquals(listOf("Credit sale"), buyerInv.lines.map { it.title })
    assertEquals("1,500 REC", buyerInv.dueText)

    // Receiver statement & day invoice MUST show TRANSFER IN
    val recLedger = SarimLinkEngine.entityLedgerTransactions(
      payments = dao.getAllPaymentTransactions(),
      lots = dao.getAllPurchases(),
      paymentTransfers = dao.getAllPaymentTransfers(),
      distributions = dao.getAllDistributions(),
      entity = recLive,
    )
    val recStmt = StatementData.entityStatement(recLive, recLedger, 0L, Long.MAX_VALUE, hide = false)
    assertEquals(listOf("TRANSFER IN"), recStmt.lines.map { it.type })
    val recInv = StatementData.entityDayInvoice(recLive, recLedger, dayKey, hide = false)
    assertNotNull(recInv)
    assertEquals(listOf("Transfer in"), recInv.lines.map { it.title })
    assertEquals("1,000", recInv.dueText)
  }

  @Test
  fun fullPull_preservesSingleDocTransfersAndLocalOnlyProjections() = runBlocking {
    val kv = InMemoryKvStorePersistence()
    val registry = UuidSyncRegistry(kv)
    val syncRepo = SarimSyncAndBackupRepository(
      dao = dao,
      syncManager = NoOpSyncRemote(),
      prefs = object : LastSyncStore {
        override suspend fun setLastSync(millis: Long) {}
      },
      safeReader = SafeSqliteCacheReader(dao),
      uuidRegistry = registry,
    )

    val st = StockTransferEntity(
      id = "strf_single_1", dateEpoch = day, fromStoreKey = "s1", fromStoreName = "MAIN",
      toStoreKey = "s2", toStoreName = "BRANCH", quantityKg = 10.0, note = "Move", dateStr = dayKey,
      outDocId = "trf_old_out", inDocId = "trf_old_in", syncPending = false, createdAt = day, updatedAt = day,
    )
    val pt = PaymentTransferEntity(
      id = "ptr_single_1", dateEpoch = day, fromEntityId = "e1", fromEntityName = "A",
      toEntityId = "e2", toEntityName = "B", amount = 500.0, note = "Pay move", dateStr = dayKey,
      outDocId = "pay_old_out", inDocId = "pay_old_in", syncPending = false, createdAt = day, updatedAt = day,
    )
    val localMsTx = PaymentTransactionEntity(
      id = "ms_dist_1", dateEpoch = day, type = "PAYMENT_OUT", entityOrExpenseName = "Buyer",
      entityId = "e2", amount = 750.0, description = "Material sale", dateStr = dayKey,
      materialId = "dist_1", category = MATERIAL_SALE_CATEGORY, syncPending = false, createdAt = day, updatedAt = day,
    )
    val settlement = CalculatorSettlementEntity(
      id = "calc_1", repName = "Rep", fromDateEpoch = day, toDateEpoch = day, dateEpoch = day,
      totalSoldKg = 10.0, returnedKg = 5.0, expiredKg = 0.0, sharedDeductionKg = 0.0, netSoldKg = 5.0,
      returnStoreKey = "s1", creditSalesQty = 0.0, commissionPerUnit = 0.0, commissionPaid = 0.0,
      recoveredCredit = 0.0, fieldExpenses = 0.0, receivedCash = 0.0, expectedCash = 0.0,
      status = "OK", statusDiff = 0.0, grossCommission = 0.0, commissionPayable = 0.0,
      totalCost = 0.0, grossRevenue = 0.0, netProfit = 0.0, creditIssuedValue = 0.0,
      dateStr = dayKey, returnEntryId = "prod_ret_1", returnType = "STORE",
      syncPending = false, createdAt = day, updatedAt = day,
    )
    val localReturnProd = ProductionEntryEntity(
      id = "prod_ret_1", dateEpoch = day, storeKey = "s1", storeName = "MAIN",
      formulaId = "", formulaName = "Return",
      grossWeightKg = 5.0, containerWeightKg = 0.0, netWeightKg = 5.0,
      formulaUnitsUsed = 0.0, formulaUnitCost = 0.0, totalFormulaCost = 0.0,
      costPerKg = 0.0, salePricePerKg = 0.0, profitPerKg = 0.0, totalValue = 0.0, totalProfit = 0.0,
      dateStr = dayKey, isReturn = true, syncPending = false, createdAt = day, updatedAt = day,
    )
    val transferSettlement = CalculatorSettlementEntity(
      id = "calc_2", repName = "Rep", fromDateEpoch = day, toDateEpoch = day, dateEpoch = day,
      totalSoldKg = 10.0, returnedKg = 3.0, expiredKg = 0.0, sharedDeductionKg = 0.0, netSoldKg = 7.0,
      creditSalesQty = 0.0, commissionPerUnit = 0.0, commissionPaid = 0.0,
      recoveredCredit = 0.0, fieldExpenses = 0.0, receivedCash = 0.0, expectedCash = 0.0,
      status = "OK", statusDiff = 0.0, grossCommission = 0.0, commissionPayable = 0.0,
      totalCost = 0.0, grossRevenue = 0.0, netProfit = 0.0, creditIssuedValue = 0.0,
      dateStr = dayKey, returnRep = "Rep 2", returnType = "TRANSFER", transferSaleId = "sale_trf_1",
      syncPending = false, createdAt = day, updatedAt = day,
    )
    val localTransferSale = SaleTransactionEntity(
      id = "sale_trf_1", dateEpoch = day, mode = "SALE", customerId = "", customerName = "Rep 2", repName = "Rep 2",
      quantityKg = 3.0, isRepTransfer = true, syncPending = false, createdAt = day, updatedAt = day,
    )
    dao.upsertStockTransfer(st)
    dao.upsertPaymentTransfer(pt)
    dao.upsertPaymentTransaction(localMsTx)
    dao.upsertSettlement(settlement)
    dao.upsertProductionEntry(localReturnProd)
    dao.upsertSettlement(transferSettlement)
    dao.upsertSale(localTransferSale)

    // Full pull containing ONLY single-doc transfer entries
    val (stDocId, stMap) = SarimFirestoreSchema.stockTransferToSingleMap(st)
    syncRepo.applyRemoteRecordSnapshot(
      collection = SarimFirestoreSchema.COL_PRODUCTION,
      docs = listOf(stDocId to castNonNull(stMap)),
      removedIds = emptyList(),
      isFullPull = true,
    )
    assertTrue(dao.getAllStockTransfers().any { it.id == "strf_single_1" && !it.isDeleted }, "Single-doc stock transfer was wiped on full pull!")
    assertTrue(dao.getAllProductionEntries().any { it.id == "prod_ret_1" && !it.isDeleted }, "Local-only return projection was wiped on full pull!")

    val (ptDocId, ptMap) = SarimFirestoreSchema.paymentTransferToSingleMap(pt)
    syncRepo.applyRemoteRecordSnapshot(
      collection = SarimFirestoreSchema.COL_TRANSACTIONS,
      docs = listOf(ptDocId to castNonNull(ptMap)),
      removedIds = emptyList(),
      isFullPull = true,
    )
    assertTrue(dao.getAllPaymentTransfers().any { it.id == "ptr_single_1" && !it.isDeleted }, "Single-doc payment transfer was wiped on full pull!")
    assertTrue(dao.getAllPaymentTransactions().any { it.id == "ms_dist_1" && !it.isDeleted }, "Local-only ms_ distribution row was wiped on full pull!")

    syncRepo.applyRemoteRecordSnapshot(
      collection = SarimFirestoreSchema.COL_SALES,
      docs = emptyList(),
      removedIds = emptyList(),
      isFullPull = true,
    )
    assertTrue(dao.getAllSales().any { it.id == "sale_trf_1" && !it.isDeleted }, "Local-only rep transfer projection was wiped on full pull!")
  }

  private class NoOpSyncRemote : SyncRemote {
    override fun currentSyncUser(): SyncUser? = null
    override suspend fun resolveWorkspaceRootUid(): String = "admin"
    override suspend fun fetchWorkspaceRootMeta(): Result<Map<String, Any>?> = Result.success(null)
    override suspend fun pushCollectionBatch(collectionName: String, docs: List<Pair<String, Map<String, Any?>>>): Result<Int> = Result.success(0)
    override suspend fun pushSingletonDoc(collectionName: String, docId: String, data: Map<String, Any?>): Result<Unit> = Result.success(Unit)
    override suspend fun fetchSingletonDoc(collectionName: String, docId: String): Result<Map<String, Any>?> = Result.success(null)
    override suspend fun fetchCollectionDocs(collectionName: String): Result<List<Pair<String, Map<String, Any>>>> = Result.success(emptyList())
    override suspend fun fetchCollectionDocsSince(collectionName: String, sinceEpochMs: Long, updatedField: String): Result<List<Pair<String, Map<String, Any>>>> = Result.success(emptyList())
    override suspend fun fetchSingleCloudDoc(collection: String, docId: String): Result<Map<String, Any>?> = Result.success(null)
    override suspend fun commitCollectionChanges(collection: String, deleteIds: List<String>, writes: List<Map<String, Any?>>): Result<Int> = Result.success(0)
    override suspend fun pushDeletionTombstones(tombstones: List<DeletionTombstoneEntity>): Result<Int> = Result.success(0)
    override suspend fun purgeDeletionTombstones(): Result<Int> = Result.success(0)
    override suspend fun emitSyncUpdate(collections: Collection<String>) {}
    override suspend fun submitPendingBatch(items: List<PendingSubmitItem>, whoUid: String, whoName: String, whoEmail: String): Result<Int> = Result.success(0)
    override suspend fun loadWorkspaceAccounts(wsUid: String): Result<List<AppAccountEntity>> = Result.success(emptyList())
    override suspend fun fetchOwnPendingDocs(selfUid: String): Result<List<Pair<String, Map<String, Any>>>> = Result.success(emptyList())
    override suspend fun drainOutboxOp(op: NdappOutboxEntity, isGated: Boolean, whoUid: String, whoName: String, whoEmail: String, isEdit: Boolean): Result<Unit> = Result.success(Unit)
    override suspend fun discardApprovalsBatch(items: List<ApprovalRequestEntity>, deciderUid: String, deciderName: String): Result<Int> = Result.success(0)
    override suspend fun commitApprovalsBatch(items: List<ApprovalRequestEntity>, deciderUid: String, deciderName: String): Result<Int> = Result.success(0)
    override suspend fun deleteOwnPendingDoc(pendingId: String) {}
  }
}
