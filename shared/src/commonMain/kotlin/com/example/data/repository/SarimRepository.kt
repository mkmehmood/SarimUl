package com.example.data.repository

import com.example.platform.epochMillis

import com.example.data.local.*
import com.example.data.model.EditHistoryChange
import com.example.data.model.EditHistoryEntry
import com.example.data.model.FormulaIngredient
import com.example.data.model.RepRemovalPlan
import com.example.data.model.RolesHelper
import com.example.data.model.SarimUuid
import com.example.data.remote.SarimFirestoreSchema
import com.example.data.remote.UuidSyncRegistry
import com.example.data.repository.SarimLinkEngine.QuadrupleDiff
import com.example.util.SarimFormat
import kotlinx.coroutines.flow.Flow
import com.example.platform.SarimJsonArray
import com.example.platform.SarimJsonObject
class SarimRepository(
  private val dao: SarimDao,
  private val safeReader: SafeSqliteCacheReader = SafeSqliteCacheReader(dao),
  private val uuidRegistry: UuidSyncRegistry? = null,
) {
  val stores: Flow<List<StoreEntity>> = dao.observeStores()
  val rawMaterials: Flow<List<RawMaterialEntity>> = dao.observeRawMaterials()
  val purchases: Flow<List<RawMaterialPurchaseEntity>> = dao.observePurchases()
  val distributions: Flow<List<RawMaterialDistributionEntity>> = dao.observeDistributions()
  val formulas: Flow<List<FormulaEntity>> = dao.observeFormulas()
  val factoryBatches: Flow<List<FactoryBatchEntity>> = dao.observeFactoryBatches()
  val productionEntries: Flow<List<ProductionEntryEntity>> = dao.observeProductionEntries()
  val customers: Flow<List<CustomerEntity>> = dao.observeCustomers()
  val sales: Flow<List<SaleTransactionEntity>> = dao.observeSales()
  val paymentEntities: Flow<List<PaymentEntityRecord>> = dao.observePaymentEntities()
  val paymentTransactions: Flow<List<PaymentTransactionEntity>> = dao.observePaymentTransactions()
  val expenses: Flow<List<ExpenseRecordEntity>> = dao.observeExpenses()
  val returns: Flow<List<ReturnLogEntity>> = dao.observeReturns()
  val dailyLedger: Flow<List<DailyLedgerEntity>> = dao.observeDailyLedger()
  val settlements: Flow<List<CalculatorSettlementEntity>> = dao.observeSettlements()
  val stockTransfers: Flow<List<StockTransferEntity>> = dao.observeStockTransfers()
  val paymentTransfers: Flow<List<PaymentTransferEntity>> = dao.observePaymentTransfers()
  val mixCalcs: Flow<List<SavedMixCalcEntity>> = dao.observeMixCalcs()
  val approvals: Flow<List<ApprovalRequestEntity>> = dao.observeApprovals()
  val accounts: Flow<List<AppAccountEntity>> = dao.observeAccounts()
  val categoryAndRepKv: Flow<List<KvStoreEntity>> = dao.observeCategoryAndRepKv()

  suspend fun initDefaults() {
    SarimSeedHelper.ensureStructuralDefaults(dao)
    val now = epochMillis()
    cleanupOrphanedExpenseArtifacts(now)
    OperatingCategoriesHelper.prune(dao, safeReader, uuidRegistry, now = now, markDirty = true)
    OperatingCategoriesHelper.pruneSettlementCategories(dao, safeReader, uuidRegistry, now = now, markDirty = true)
    OperatingCategoriesHelper.sanitizeAuxLists(dao, safeReader, now = now)
  }

  private suspend fun liveBackedExpenseNamesLower(): Set<String> {
    val allTxs = dao.getAllPaymentTransactions()
    val backed = hashSetOf<String>()
    fun add(raw: String?) {
      val clean = JsonCodecs.extractDisplayLabel(raw).trim()
      if (clean.isNotBlank() && !JsonCodecs.isCashFlowCategoryEntry(null, clean)) {
        backed += clean.lowercase()
      }
    }
    allTxs.forEach { tx ->
      if (!tx.isDeleted && (tx.type == "EXPENSE" || tx.isExpense)) {
        add(tx.entityOrExpenseName)
        add(tx.category)
      }
    }
    OperatingCategoriesHelper.liveExpensesOnly(allTxs, dao.getAllExpenses()).forEach { exp ->
      add(exp.name)
      val cat = JsonCodecs.extractDisplayLabel(exp.category).trim()
      if (cat.isNotBlank() && !cat.equals("operating", ignoreCase = true) && !JsonCodecs.isCashFlowCategoryEntry(null, cat)) {
        backed += cat.lowercase()
      }
    }
    return backed
  }

  private suspend fun cleanupOrphanedExpenseEntitiesForNames(
    names: Collection<String>,
    now: Long,
    groupId: String? = null,
  ) {
    val targetLower = names.mapNotNull { JsonCodecs.extractDisplayLabel(it).trim().takeIf { s -> s.isNotBlank() }?.lowercase() }.toSet()
    if (targetLower.isEmpty()) return
    val backed = liveBackedExpenseNamesLower()
    val activeEntityIdsInTxs = dao.getAllPaymentTransactions()
      .filter { !it.isDeleted && !it.entityId.isNullOrBlank() }
      .mapNotNullTo(hashSetOf()) { it.entityId }
    dao.getAllPaymentEntities().filter { !it.isDeleted && it.isExpenseEntity }.forEach { ent ->
      val nLow = JsonCodecs.extractDisplayLabel(ent.name).trim().lowercase()
      val cLow = JsonCodecs.extractDisplayLabel(ent.category).trim().lowercase()
      if ((nLow in targetLower || cLow in targetLower) &&
        nLow !in backed &&
        (cLow.isBlank() || cLow !in backed) &&
        ent.id !in activeEntityIdsInTxs
      ) {
        dao.softDeletePaymentEntity(ent.id, now)
        markPhotoDeleted("entity:${ent.id}", now)
        enqueueOutboxDelete(
          collection = SarimFirestoreSchema.COL_ENTITIES,
          docId = ent.id,
          title = ent.name,
          subtitle = "Expense Entity",
          amountText = "0",
          snapshotMap = SarimFirestoreSchema.entityToMap(ent),
          groupId = groupId,
        )
      }
    }
  }

  private suspend fun cleanupOrphanedExpenseArtifacts(now: Long) {
    val allTxs = dao.getAllPaymentTransactions()
    val activeTxIds = HashSet<String>(allTxs.size)
    val activeTxExpIds = HashSet<String>(allTxs.size)
    val activeTxLedgerIds = HashSet<String>()
    val deletedTxIds = HashSet<String>()
    val deletedTxExpIds = HashSet<String>()
    val deletedTxLedgerIds = HashSet<String>()
    val activeEntityIdsInTxs = HashSet<String>()
    allTxs.forEach { tx ->
      if (!tx.isDeleted) {
        activeTxIds += tx.id
        tx.expenseId?.takeIf { it.isNotBlank() }?.let { activeTxExpIds += it }
        tx.ledgerId?.takeIf { it.isNotBlank() }?.let { activeTxLedgerIds += it }
        tx.entityId?.takeIf { it.isNotBlank() }?.let { activeEntityIdsInTxs += it }
      } else {
        deletedTxIds += tx.id
        tx.expenseId?.takeIf { it.isNotBlank() }?.let { deletedTxExpIds += it }
        tx.ledgerId?.takeIf { it.isNotBlank() }?.let { deletedTxLedgerIds += it }
      }
    }
    val allLedger = dao.getAllDailyLedger()
    val activeLedgerIds = allLedger.filter { !it.isDeleted }.mapTo(hashSetOf()) { it.id }
    val deletedLedgerIds = allLedger.filter { it.isDeleted }.mapTo(hashSetOf()) { it.id }

    dao.getAllExpenses().filter { !it.isDeleted }.forEach { exp ->
      val orphanedFromTx =
        (exp.id in deletedTxExpIds && exp.id !in activeTxExpIds) ||
          (exp.id in deletedTxIds && exp.id !in activeTxIds) ||
          (!exp.ledgerId.isNullOrBlank() && exp.ledgerId in deletedTxLedgerIds && exp.ledgerId !in activeTxLedgerIds)
      val orphanedFromLedger =
        !exp.ledgerId.isNullOrBlank() &&
          exp.ledgerId in deletedLedgerIds &&
          exp.ledgerId !in activeLedgerIds &&
          exp.id !in activeTxExpIds
      if (orphanedFromTx || orphanedFromLedger) {
        dao.softDeleteExpense(exp.id, now)
        markPhotoDeleted("expense:${exp.id}", now)
        enqueueOutboxDelete(
          collection = SarimFirestoreSchema.COL_EXPENSES,
          docId = exp.id,
          title = exp.name,
          subtitle = "Expense",
          amountText = "${exp.amount}",
          snapshotMap = SarimFirestoreSchema.expenseToMap(exp),
        )
      }
    }

    val backed = liveBackedExpenseNamesLower()
    dao.getAllPaymentEntities().filter { !it.isDeleted && it.isExpenseEntity }.forEach { ent ->
      val nLow = JsonCodecs.extractDisplayLabel(ent.name).trim().lowercase()
      val cLow = JsonCodecs.extractDisplayLabel(ent.category).trim().lowercase()
      if (nLow !in backed && (cLow.isBlank() || cLow !in backed) && ent.id !in activeEntityIdsInTxs) {
        dao.softDeletePaymentEntity(ent.id, now)
        markPhotoDeleted("entity:${ent.id}", now)
        enqueueOutboxDelete(
          collection = SarimFirestoreSchema.COL_ENTITIES,
          docId = ent.id,
          title = ent.name,
          subtitle = "Expense Entity",
          amountText = "0",
          snapshotMap = SarimFirestoreSchema.entityToMap(ent),
        )
      }
    }
  }

  /**
   * Whether removing [name] as a rep would orphan history. Reads every expense and return row
   * (including deleted ones) from Room so the ViewModel never has to touch the DAO.
   */
  suspend fun repRemovalPlan(
    name: String?,
    repsList: List<String>,
    sales: List<SaleTransactionEntity>,
    customers: List<CustomerEntity>,
    transactions: List<PaymentTransactionEntity>,
  ): RepRemovalPlan = RolesHelper.repRemovalPlan(
    name = name,
    repsList = repsList,
    sales = sales,
    customers = customers,
    transactions = transactions,
    expenses = dao.getAllExpenses(),
    returns = dao.getAllReturns(),
  )

  /** Re-derives each formula's available/used units from batches and production. Returns how many changed. */
  suspend fun reconcileFormulaUnits(): Int = FormulaUnitsReconciler.reconcile(dao)

  private fun mapToJsonString(map: Map<String, Any?>): String = JsonCodecs.encodeMap(map)

  private val _localTxEvents = kotlinx.coroutines.flow.MutableSharedFlow<com.example.util.SarimLocalTxEvent>(
    extraBufferCapacity = 16,
    onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST,
  )

  /** One event per transaction saved or edited on this device. */
  val localTxEvents: kotlinx.coroutines.flow.SharedFlow<com.example.util.SarimLocalTxEvent> = _localTxEvents

  private fun announceLocalTx(key: String, id: String, before: Map<String, Any?>?, after: Map<String, Any?>) {
    runCatching { com.example.util.SarimLocalTxNotes.event(key, id, before, after) }
      .getOrNull()?.let { _localTxEvents.tryEmit(it) }
  }

  private suspend fun enqueueOutboxSet(collection: String, docId: String, payloadMap: Map<String, Any?>) {
    val now = epochMillis()
    val json = JsonCodecs.encodeMapPreservingNulls(payloadMap)
    dao.removeOutboxForDoc(collection, docId)
    dao.insertOutbox(
      NdappOutboxEntity(
        id = SarimUuid.generateUUID(SarimUuid.PREFIX_OB, tsMs = now),
        action = "set",
        collection = collection,
        docId = docId,
        payload = json,
        createdAt = now,
      )
    )
    touchRecycleOnUpsert(collection, docId, now)
    uuidRegistry?.markLocalModified(collection, docId, now)
    touchTimestampKey("${collection}_timestamp", collection, now)
  }

  /**
   * Queues a partial field patch into `ndapp_outbox` without overwriting unsent creation or earlier
   * offline partial-edit fields already waiting for `(collection, docId)`.
   */
  private suspend fun enqueueOutboxPatch(
    collection: String,
    docId: String,
    patchMap: Map<String, Any?>,
    /**
     * Supply the FULL document when the local row was already waiting to upload before this edit. If nothing is queued
     * for it (e.g. an earlier upload failed), a patch alone would create a half-empty cloud document, so the whole
     * document is sent instead.
     */
    fullIfNeverSynced: (() -> Map<String, Any?>)? = null,
  ) {
    val existingOp = safeReader.getOutboxAllOnce()
      .lastOrNull { it.collection == collection && it.docId == docId && it.action == "set" && !it.payload.isNullOrBlank() }
    if (existingOp == null && fullIfNeverSynced != null) {
      enqueueOutboxSet(collection, docId, fullIfNeverSynced())
      return
    }
    val mergedPayload = if (existingOp != null) {
      val existingMap = JsonCodecs.decodeObjectPreservingNulls(existingOp.payload.orEmpty())
      if (existingMap.isNotEmpty()) {
        existingMap.toMutableMap().apply { putAll(patchMap) }
      } else {
        patchMap
      }
    } else {
      patchMap
    }
    enqueueOutboxSet(collection, docId, mergedPayload)
  }

  private fun buildSafeSnapshotJson(snapshotMap: Map<String, Any?>?): String? {
    if (snapshotMap == null) return null
    val raw = mapToJsonString(snapshotMap)
    if (raw.length <= SAFE_SNAPSHOT_MAX_CHARS) return raw
    val trimmed = snapshotMap.filterKeys { k ->
      k !in setOf("photoKeys", "photoUris", "data", "editHistory", "allocations", "collectionAllocs")
    }
    val compact = mapToJsonString(trimmed)
    return if (compact.length <= SAFE_SNAPSHOT_MAX_CHARS) compact else compact.take(SAFE_SNAPSHOT_MAX_CHARS)
  }

  private suspend fun enqueueOutboxDelete(
    collection: String,
    docId: String,
    title: String,
    subtitle: String,
    amountText: String,
    snapshotMap: Map<String, Any?>? = null,
    groupId: String? = null,
    recordType: String = collection,
  ) {
    val now = epochMillis()
    dao.removeOutboxForDoc(collection, docId)
    dao.insertOutbox(
      NdappOutboxEntity(
        id = SarimUuid.generateUUID(SarimUuid.PREFIX_OB, tsMs = now),
        action = "delete",
        collection = collection,
        docId = docId,
        payload = null,
        createdAt = now,
      )
    )
    dao.upsertDeletion(
      DeletionTombstoneEntity(
        id = docId,
        recordId = docId,
        collection = collection,
        recordType = recordType,
        deletedAt = now,
        expiresAt = now + SarimFirestoreSchema.TOMBSTONE_EXPIRY_MS,
        syncedToCloud = false,
        displayName = title,
        displayDetail = subtitle,
        displayAmount = amountText,
        snapshotJson = buildSafeSnapshotJson(snapshotMap),
        deletedBy = "Admin",
        deletionVersion = "2.0",
        groupId = groupId,
      )
    )
    uuidRegistry?.markLocalModified(collection, docId, now)
    touchTimestampKey("${collection}_timestamp", collection, now)
  }

  private suspend fun recordSingletonDeletion(
    collection: String,
    docId: String,
    title: String,
    subtitle: String,
    amountText: String,
    snapshotMap: Map<String, Any?>? = null,
    groupId: String? = null,
    recordType: String = collection,
  ) {
    val now = epochMillis()
    dao.upsertDeletion(
      DeletionTombstoneEntity(
        id = docId,
        recordId = docId,
        collection = collection,
        recordType = recordType,
        deletedAt = now,
        expiresAt = now + SarimFirestoreSchema.TOMBSTONE_EXPIRY_MS,
        syncedToCloud = false,
        displayName = title,
        displayDetail = subtitle,
        displayAmount = amountText,
        snapshotJson = buildSafeSnapshotJson(snapshotMap),
        deletedBy = "Admin",
        deletionVersion = "2.0",
        groupId = groupId,
      )
    )
    touchTimestampKey("${collection}_timestamp", collection, now)
  }

  private suspend fun touchRecycleOnUpsert(
    collection: String,
    docId: String,
    now: Long = epochMillis(),
  ) {
    RecycleBinStateHelper.clearRecycleStateForUpsert(
      dao = dao,
      safeReader = safeReader,
      collectionAndDocIds = listOf(collection to docId),
      enqueueCloudDeletionDelete = true,
      now = now,
    )
  }

  private suspend fun softDeleteLedgerWithTombstone(
    ledger: DailyLedgerEntity,
    now: Long,
    groupId: String? = null,
  ): Boolean {
    if (ledger.isDeleted) return false
    dao.softDeleteLedgerEntry(ledger.id, now)
    recordSingletonDeletion(
      collection = SarimFirestoreSchema.COL_DAILY_LEDGER,
      docId = ledger.id,
      title = ledger.party.ifBlank { ledger.mode },
      subtitle = ledger.category.ifBlank { ledger.type },
      amountText = "${ledger.amount}",
      snapshotMap = SarimFirestoreSchema.dailyLedgerEntryToMap(ledger),
      groupId = groupId,
    )
    return true
  }

  private suspend fun softDeleteLedgerByIdWithTombstone(
    ledgerId: String,
    now: Long,
    groupId: String? = null,
  ): Boolean {
    if (ledgerId.isBlank()) return false
    val ledger = dao.getAllDailyLedger().firstOrNull { it.id == ledgerId } ?: return false
    return softDeleteLedgerWithTombstone(ledger, now, groupId)
  }

  private suspend fun touchTimestampKey(userKey: String, collection: String = "", now: Long = epochMillis()) {
    dao.upsertKv(
      KvStoreEntity(
        fullKey = userKey,
        userKey = userKey,
        collection = collection,
        rowType = "meta",
        value = now.toString(),
        ts = now,
        createdAt = now,
      )
    )
    if (collection.isNotBlank()) {
      if (collection in setOf(SarimFirestoreSchema.COL_STORES, SarimFirestoreSchema.COL_FORMULAS, SarimFirestoreSchema.COL_DAILY_LEDGER)) {
        dao.upsertKv(
          KvStoreEntity(
            fullKey = "${collection}_dirty",
            userKey = "${collection}_dirty",
            collection = collection,
            rowType = "meta",
            value = "1",
            ts = now,
            createdAt = now,
          )
        )
      }
      uuidRegistry?.markLocalModified(collection, null, now)
    }
  }

  /** Photo data (data URL / URI) stored under [photoKey], or null when missing or too large to read. */
  suspend fun photoData(photoKey: String): String? =
    runCatching { dao.getPhotoData(photoKey) }.getOrNull()?.takeIf { it.isNotBlank() }
      ?: runCatching { safeReader.getPhotoDataByKey(photoKey) }.getOrNull()?.takeIf { it.isNotBlank() }

  /** `createdBy`: the assigned account's name when working in a multi-role ("userrole") session. */
  private fun creatorName(): String? =
    SarimUuid.assignedManagerName?.takeIf { SarimUuid.currentAppMode == SarimUuid.MODE_USERROLE }

  /** `managedBy` on production entries: set for production-only accounts. */
  private fun productionManagerName(): String? =
    SarimUuid.assignedManagerName?.takeIf { SarimUuid.currentAppMode == SarimUuid.MODE_PRODUCTION }

  private fun editedAtIso(now: Long): String = SarimFirestoreSchema.isoUtc(now)

  private suspend fun upsertPhotoKey(photoKey: String, data: String, now: Long = epochMillis()) {
    val docId = SarimFirestoreSchema.photoDocId(photoKey)
    dao.upsertPhoto(
      PhotoRecordEntity(
        photoKey = photoKey,
        docId = docId,
        data = data,
        deleted = false,
        updatedAt = now,
        syncPending = true,
      )
    )
    touchRecycleOnUpsert(SarimFirestoreSchema.COL_PHOTOS, docId, now)
  }

  private suspend fun markPhotoDeleted(photoKey: String, now: Long = epochMillis()) {
    val preservedData = runCatching { safeReader.getPhotoDataByKey(photoKey) }.getOrNull()
      ?: runCatching {
        safeReader.getPhotoMetaAllCompat(photoKey)
      }.getOrNull()
    dao.upsertPhoto(
      PhotoRecordEntity(
        photoKey = photoKey,
        docId = SarimFirestoreSchema.photoDocId(photoKey),
        data = preservedData,
        deleted = true,
        updatedAt = now,
        syncPending = true,
      )
    )
  }

  private suspend fun appendCategoryToKv(userKey: String, categoryName: String, now: Long = epochMillis()) {
    val excludeCashFlow = userKey == SarimFirestoreSchema.COL_CATEGORIES
    val clean = JsonCodecs.extractNamedStrings(listOf(categoryName), excludeCashFlowTypes = excludeCashFlow).firstOrNull() ?: return
    val existing = safeReader.getKvByUserKeyOnce(userKey)
    val rawStrings = JsonCodecs.decodeStrings(existing?.value ?: "[]")
    val list = JsonCodecs.decodeNamedStrings(existing?.value ?: "[]", excludeCashFlowTypes = excludeCashFlow).toMutableList()
    val added = list.none { it.equals(clean, ignoreCase = true) }
    if (added) {
      list += clean
    }
    if (added || rawStrings != list) {
      dao.upsertKv(
        KvStoreEntity(
          fullKey = userKey,
          userKey = userKey,
          collection = userKey,
          rowType = "settings",
          value = JsonCodecs.encodeStrings(list),
          ts = now,
          createdAt = existing?.createdAt ?: now,
        )
      )
      touchTimestampKey("${userKey}_timestamp", userKey, now)
      dao.upsertKv(
        KvStoreEntity(
          fullKey = "${userKey}_dirty",
          userKey = "${userKey}_dirty",
          collection = userKey,
          rowType = "meta",
          value = "1",
          ts = now,
          createdAt = now,
        )
      )
    }
  }

  suspend fun saveCategoryIfNew(userKey: String, categoryName: String) {
    appendCategoryToKv(userKey, categoryName)
  }

  private fun customerPhotoKey(c: CustomerEntity): String {
    val cleanName = c.name.trim().lowercase()
    return if (c.isRepCustomer) "rep-cust:${c.repName}:$cleanName" else "cust:$cleanName"
  }

  suspend fun saveStore(name: String, formulaId: String, salePrice: Double?, editingKey: String? = null) {
    val cleanName = name.trim().replace(Regex("\\s+"), " ").uppercase()
    if (cleanName.isEmpty()) throw IllegalStateException("Store name is required")
    if (cleanName.length > 80) throw IllegalStateException("Store name is too long (at most 80 characters).")
    if (formulaId.isBlank()) throw IllegalStateException("Select a formula from the Formula Store")
    if (dao.getAllFormulas().none { it.id == formulaId && !it.isDeleted }) {
      throw IllegalStateException("Selected formula no longer exists in the Formula Store")
    }
    val all = dao.getAllStores()
    val live = all.filter { !it.isDeleted }
    if (live.any { it.storeKey != editingKey && it.name == cleanName }) {
      throw IllegalStateException("A store with this name already exists")
    }
    val existing = editingKey?.let { k -> all.firstOrNull { it.storeKey == k } }
    val key = editingKey ?: SarimSeedHelper.makeStoreKey(cleanName, all.map { it.storeKey })
    val price = salePrice?.takeIf { !it.isNaN() && it >= 0.0 } ?: existing?.salePricePerKg?.takeIf { it > 0.0 } ?: 0.0
    val now = epochMillis()
    dao.upsertStore(
      StoreEntity(
        storeKey = key,
        name = cleanName,
        formulaId = formulaId,
        salePricePerKg = price,
        syncPending = true,
        updatedAt = now,
      )
    )
    touchRecycleOnUpsert(SarimFirestoreSchema.COL_STORES, key, now)
    touchTimestampKey("stores_timestamp", SarimFirestoreSchema.COL_STORES, now)
  }

  /** Marks [key] as the default store for Calculator / Rep Sales sale price; pass blank to clear. */
  suspend fun setDefaultStore(key: String) {
    val now = epochMillis()
    dao.upsertKv(
      KvStoreEntity(
        fullKey = "default_store_key",
        userKey = "default_store_key",
        collection = SarimFirestoreSchema.COL_SETTINGS,
        rowType = "settings",
        value = key,
        ts = now,
        createdAt = now,
      )
    )
    touchTimestampKey("default_store_key_timestamp", SarimFirestoreSchema.COL_SETTINGS, now)
    // Dirty flag makes the next sync push the settings/config doc so other devices pick the default up.
    dao.upsertKv(
      KvStoreEntity(
        fullKey = "default_store_dirty",
        userKey = "default_store_dirty",
        collection = SarimFirestoreSchema.COL_SETTINGS,
        rowType = "meta",
        value = "1",
        ts = now,
        createdAt = now,
      )
    )
  }

  suspend fun deleteStore(key: String) {
    val now = epochMillis()
    val s = dao.getAllStores().firstOrNull { it.storeKey == key }
    if (s?.isDeleted == true) return
    if (SarimSeedHelper.isBuiltinStoreKey(key)) {
      throw IllegalStateException("\"${s?.name ?: key}\" is a built-in store and can't be deleted.")
    }
    val usage = SarimLinkEngine.storeUsage(
      storeKey = key,
      production = dao.getAllProductionEntries(),
      factoryBatches = dao.getAllFactoryBatches(),
      sales = dao.getAllSales(),
      returns = dao.getAllReturns(),
      stockTransfers = dao.getAllStockTransfers(),
      settlements = dao.getAllSettlements(),
    )
    usage.blockMessage(s?.name ?: key)?.let { msg ->
      throw IllegalStateException(msg)
    }
    dao.softDeleteStore(key, now)
    val snapshot = s?.let {
      linkedMapOf<String, Any?>(
        "key" to it.storeKey,
        "name" to it.name,
        "formulaId" to it.formulaId,
        "salePrice" to it.salePricePerKg,
      )
    }
    recordSingletonDeletion(
      collection = SarimFirestoreSchema.COL_STORES,
      docId = key,
      title = s?.name ?: key,
      subtitle = "Formula ${s?.formulaId ?: ""}",
      amountText = "${s?.salePricePerKg ?: 0.0}/kg",
      snapshotMap = snapshot,
    )
  }

  private suspend fun assertStoreRemainingNonNegative(
    storeKey: String,
    excludingProdId: String?,
    addedNetKg: Double,
  ) {
    val producedWithout = dao.getAllProductionEntries()
      .filter { !it.isDeleted && !it.isReturn && it.storeKey == storeKey && it.id != excludingProdId }
      .sumOf { it.netWeightKg }
    val tIn = dao.getAllStockTransfers().filter { !it.isDeleted && it.toStoreKey == storeKey }.sumOf { it.quantityKg }
    val tOut = dao.getAllStockTransfers().filter { !it.isDeleted && it.fromStoreKey == storeKey }.sumOf { it.quantityKg }
    val returned = dao.getAllSettlements()
      .filter { !it.isDeleted && !it.returnType.equals("TRANSFER", true) && it.returnStoreKey == storeKey }
      .sumOf { it.returnedKg }
    val sold = dao.getAllSales()
      .filter { !it.isDeleted && !it.isRepSale && !it.isRepReturn && !it.isRepTransfer && it.mode == "SALE" && it.storeKey == storeKey }
      .sumOf { it.quantityKg }
    val projectedRemaining = producedWithout + addedNetKg + tIn + returned - sold - tOut
    if (projectedRemaining < -0.001) {
      throw IllegalStateException("Remaining store stock cannot drop below zero (sold or transferred stock exceeds new remaining).")
    }
  }

  /**
   * Per-day version of [assertStoreRemainingNonNegative]:
   * stock is checked for one store on one day, so deleting / shrinking / moving a production entry can't leave
   * that day oversold just because other days of the same store have plenty.
   * [excludingProdId] is left out of the day's production and [addedNetKg] is counted in its place.
   */
  private suspend fun assertStoreDayRemainingNonNegative(
    storeKey: String,
    dateStr: String,
    excludingProdId: String?,
    addedNetKg: Double,
  ) {
    val day = dateStr.trim()
    if (storeKey.isBlank() || day.isBlank()) return
    val snap = SarimStockCheck.snapshot(
      storeKey = storeKey,
      dateStr = day,
      production = dao.getAllProductionEntries().filter { it.id != excludingProdId },
      sales = dao.getAllSales(),
      settlements = dao.getAllSettlements(),
      transfers = dao.getAllStockTransfers(),
    )
    val shortBy = -(snap.availableKg + addedNetKg)
    if (shortBy > 1e-6) {
      throw IllegalStateException(
        SarimLinkEngine.storeDayShortMessage("Cannot change this entry:", storeKey, day, snap.copy(producedKg = snap.producedKg + addedNetKg)),
      )
    }
  }

  suspend fun repriceSalesForProductionDay(storeKey: String, dateStr: String, now: Long = epochMillis()) {
    val cleanKey = storeKey.trim()
    val cleanDate = dateStr.trim()
    if (cleanKey.isBlank() || cleanDate.isBlank()) return
    val prods = dao.getAllProductionEntries().filter {
      !it.isDeleted && !it.isReturn && it.storeKey.equals(cleanKey, ignoreCase = true) &&
        it.dateStr.ifBlank { SarimFormat.dateInput(it.dateEpoch) } == cleanDate
    }
    val totNet = prods.sumOf { it.netWeightKg }
    val totCost = prods.sumOf { it.totalFormulaCost }
    val unitCostPerKg = if (totNet > 0.0001) {
      totCost / totNet
    } else {
      val store = dao.getAllStores().firstOrNull { !it.isDeleted && it.storeKey.equals(cleanKey, ignoreCase = true) }
        ?: return
      val formulas = dao.getAllFormulas().filter { !it.isDeleted }.associateBy { it.id }
      val materials = dao.getAllRawMaterials().filter { !it.isDeleted }.associateBy { it.id }
      val f = formulas[store.formulaId] ?: return
      FormulaCalculator.computeFormulaSummary(f, formulas, materials).costPerKgAdjusted
    }
    dao.getAllSales().filter { s ->
      val effectiveSupplyDay = s.supplyDate.ifBlank { s.dateStr.ifBlank { SarimFormat.dateInput(s.dateEpoch) } }
      !s.isDeleted && !s.isRepSale && !s.isRepReturn && !s.isRepTransfer &&
        s.mode == "SALE" && s.storeKey.equals(cleanKey, ignoreCase = true) &&
        effectiveSupplyDay == cleanDate &&
        (s.costSource.isNullOrBlank() || s.costSource in setOf("store", "production-day", "store-average", "formula-estimate"))
    }.forEach { sale ->
      val newTotalCost = SarimLinkEngine.round2(sale.quantityKg * unitCostPerKg)
      val newProfit = SarimLinkEngine.round2(sale.totalValue - newTotalCost)
      if (kotlin.math.abs(sale.totalCost - newTotalCost) > 0.01 || kotlin.math.abs(sale.profit - newProfit) > 0.01) {
        val updated = sale.copy(
          totalCost = newTotalCost,
          profit = newProfit,
          syncPending = true,
          updatedAt = now,
        )
        dao.upsertSale(updated)
        enqueueOutboxSet(SarimFirestoreSchema.COL_SALES, updated.id, SarimFirestoreSchema.saleToMap(updated))
      }
    }
  }

  suspend fun saveProductionEntry(
    editingId: String?,
    dateEpoch: Long,
    store: StoreEntity,
    formula: FormulaEntity,
    grossKg: Double,
    containerKg: Double,
    unitsUsed: Double,
    unitCost: Double,
    photoUris: List<String>,
    actor: String = "Admin",
  ) {
    val now = epochMillis()
    // The unit pool is re-read from the database: the screen's copy can be stale after a sync or another save.
    val requestedFormulaId = formula.id
    @Suppress("NAME_SHADOWING")
    val formula = dao.getAllFormulas().firstOrNull { it.id == requestedFormulaId && !it.isDeleted }
      ?: throw IllegalStateException("Selected formula not found.")
    val existing = editingId?.let { id -> dao.getAllProductionEntries().firstOrNull { it.id == id } }
    val netKg = (grossKg - containerKg).coerceAtLeast(0.0)
    if (existing != null && (existing.isMerged || com.example.data.backup.YearCloseMerge.isMergedId(existing.id))) {
      throw IllegalStateException("Merged opening balance records cannot be edited.")
    }
    // Entry validation, enforced here too so no caller can skip it.
    if (SarimFormat.isFutureDate(dateEpoch)) throw IllegalStateException("Date cannot be in the future.")
    if (netKg <= 0.0) throw IllegalStateException("Net production must be greater than zero. Please check weights.")
    if (unitsUsed <= 0.0) throw IllegalStateException("Please enter formula units used.")
    if (store.salePricePerKg <= 0.0) throw IllegalStateException("Please set a sale price in Factory Formulas first.")
    val newDay = SarimFormat.dateInput(dateEpoch)
    if (existing != null && !existing.isReturn) {
      val oldDay = existing.dateStr.ifBlank { SarimFormat.dateInput(existing.dateEpoch) }
      if (existing.storeKey != store.storeKey) assertStoreRemainingNonNegative(existing.storeKey, existing.id, 0.0)
      // The day/store the entry leaves must still cover what was sold from it.
      if (!existing.storeKey.equals(store.storeKey, true) || oldDay != newDay) {
        assertStoreDayRemainingNonNegative(existing.storeKey, oldDay, existing.id, 0.0)
      }
    }
    assertStoreRemainingNonNegative(store.storeKey, existing?.id, netKg)
    assertStoreDayRemainingNonNegative(store.storeKey, newDay, existing?.id, netKg)

    // Guard against drawing more formula units than available
    if (existing == null) {
      if (unitsUsed > formula.unitsAvailable + 1e-6) {
        throw IllegalStateException("Insufficient ${formula.name} units available (${SarimLinkEngine.round2(formula.unitsAvailable)} left, requested ${SarimLinkEngine.round2(unitsUsed)}).")
      }
    } else if (existing.formulaId == formula.id) {
      val deltaUnits = unitsUsed - existing.formulaUnitsUsed
      if (deltaUnits > formula.unitsAvailable + 1e-6) {
        throw IllegalStateException("Insufficient ${formula.name} units available for edit (${SarimLinkEngine.round2(formula.unitsAvailable)} left).")
      }
    } else {
      if (unitsUsed > formula.unitsAvailable + 1e-6) {
        throw IllegalStateException("Insufficient ${formula.name} units available (${SarimLinkEngine.round2(formula.unitsAvailable)} left, requested ${SarimLinkEngine.round2(unitsUsed)}).")
      }
    }

    // Standard costing: take the units out at the pool's moving-average cost (what they cost to make).
    // Keeping the same formula & day freezes existing units' cost, while added units or moved dates re-cost from pool.
    val oldDayForCost = existing?.let { it.dateStr.ifBlank { SarimFormat.dateInput(it.dateEpoch) } }
    val sameFormulaAndDay = existing != null && existing.formulaId == formula.id &&
      existing.formulaUnitCost > 0.0 && oldDayForCost == newDay
    val poolUnitCost = FormulaPool.averageUnitCost(formula.id, dao.getAllFactoryBatches(), dao.getAllProductionEntries(), excludeEntryId = existing?.id)
    val resolvedUnitCost = when {
      sameFormulaAndDay && unitsUsed <= existing!!.formulaUnitsUsed + 1e-4 -> existing.formulaUnitCost
      sameFormulaAndDay && unitsUsed > existing!!.formulaUnitsUsed + 1e-4 -> {
        val addUnits = unitsUsed - existing.formulaUnitsUsed
        val addRate = poolUnitCost ?: unitCost
        (existing.formulaUnitsUsed * existing.formulaUnitCost + addUnits * addRate) / unitsUsed
      }
      poolUnitCost != null -> poolUnitCost
      else -> unitCost
    }
    val totalFormulaCost = unitsUsed * resolvedUnitCost
    val costPerKg = if (netKg > 0.0001) totalFormulaCost / netKg else 0.0
    val salePrice = store.salePricePerKg
    val profitPerKg = salePrice - costPerKg
    val totalValue = netKg * salePrice
    val totalProfit = totalValue - totalFormulaCost

    if (existing == null) {
      if (unitsUsed > 0.0) {
        dao.upsertFormula(
          formula.copy(
            unitsAvailable = (formula.unitsAvailable - unitsUsed).coerceAtLeast(0.0),
            unitsUsed = formula.unitsUsed + unitsUsed,
            syncPending = true,
            updatedAt = now,
          )
        )
        touchTimestampKey("formulas_timestamp", SarimFirestoreSchema.COL_FORMULAS, now)
      }
    } else {
      val prevUnits = existing.formulaUnitsUsed
      if (existing.formulaId == formula.id) {
        val deltaUnits = unitsUsed - prevUnits
        if (kotlin.math.abs(deltaUnits) > 0.0001) {
          dao.upsertFormula(
            formula.copy(
              unitsAvailable = (formula.unitsAvailable - deltaUnits).coerceAtLeast(0.0),
              unitsUsed = (formula.unitsUsed + deltaUnits).coerceAtLeast(0.0),
              syncPending = true,
              updatedAt = now,
            )
          )
          touchTimestampKey("formulas_timestamp", SarimFirestoreSchema.COL_FORMULAS, now)
        }
      } else {
        dao.getAllFormulas().firstOrNull { it.id == existing.formulaId }?.let { prevF ->
          dao.upsertFormula(
            prevF.copy(
              unitsAvailable = prevF.unitsAvailable + prevUnits,
              unitsUsed = (prevF.unitsUsed - prevUnits).coerceAtLeast(0.0),
              syncPending = true,
              updatedAt = now,
            )
          )
        }
        dao.upsertFormula(
          formula.copy(
            unitsAvailable = (formula.unitsAvailable - unitsUsed).coerceAtLeast(0.0),
            unitsUsed = formula.unitsUsed + unitsUsed,
            syncPending = true,
            updatedAt = now,
          )
        )
        touchTimestampKey("formulas_timestamp", SarimFirestoreSchema.COL_FORMULAS, now)
      }
    }

    val allMats = dao.getAllRawMaterials().filter { !it.isDeleted }.associateBy { it.id }
    val allFormulas = dao.getAllFormulas().filter { !it.isDeleted }.associateBy { it.id }
    val flatRaw = FormulaCalculator.flattenRawMaterials(formula, unitsUsed, allFormulas, allMats)
    val rawFlatMats = flatRaw.map { (matId, kg) ->
      val m = allMats[matId]
      JsonCodecs.FormulaMaterialUsed(
        id = matId,
        name = m?.name ?: matId,
        quantity = kg,
        cost = kg * (m?.avgCostPerKg ?: 0.0),
      )
    }
    val rawLiveSum = rawFlatMats.sumOf { it.cost }
    val addCostTotal = (formula.additionalCostPerUnit * formula.costAdjustmentFactor * unitsUsed).coerceAtLeast(0.0)
    val targetMatCost = (totalFormulaCost - addCostTotal).coerceAtLeast(0.0).takeIf { it > 1e-6 } ?: totalFormulaCost
    val formulaMats = if (rawLiveSum > 1e-6 && targetMatCost > 0.0) {
      val scale = targetMatCost / rawLiveSum
      rawFlatMats.map { it.copy(cost = SarimLinkEngine.round2(it.cost * scale)) }
    } else {
      rawFlatMats
    }

    val newDateStr = SarimFormat.dateInput(dateEpoch)
    val history = existing?.let { JsonCodecs.decodeEditHistory(it.editHistoryJson) }?.toMutableList() ?: mutableListOf()
    if (existing != null) {
      val changes = SarimLinkEngine.buildEditDiffs(
        listOf(
          QuadrupleDiff("dateStr", "Date", existing.dateStr, newDateStr),
          QuadrupleDiff("store", "Store", existing.storeName, store.name),
          QuadrupleDiff("formula", "Formula", existing.formulaName, formula.name),
          QuadrupleDiff("gross", "Gross (kg)", SarimFormat.formatKg(existing.grossWeightKg), SarimFormat.formatKg(grossKg)),
          QuadrupleDiff("container", "Container (kg)", SarimFormat.formatKg(existing.containerWeightKg), SarimFormat.formatKg(containerKg)),
          QuadrupleDiff("net", "Net (kg)", SarimFormat.formatKg(existing.netWeightKg), SarimFormat.formatKg(netKg)),
          QuadrupleDiff("units", "Formula Units", SarimLinkEngine.round2(existing.formulaUnitsUsed).toString(), SarimLinkEngine.round2(unitsUsed).toString()),
        )
      )
      history.add(0, EditHistoryEntry(now, "Updated ${store.name}: ${SarimFormat.formatKg(netKg)}", by = actor, changes = changes))
    }

    val entity = (existing ?: ProductionEntryEntity(
      dateEpoch = dateEpoch,
      storeKey = store.storeKey,
      storeName = store.name,
      formulaId = formula.id,
      formulaName = formula.name,
      grossWeightKg = grossKg,
      containerWeightKg = containerKg,
      netWeightKg = netKg,
      formulaUnitsUsed = unitsUsed,
      formulaUnitCost = resolvedUnitCost,
      totalFormulaCost = totalFormulaCost,
      costPerKg = costPerKg,
      salePricePerKg = salePrice,
      profitPerKg = profitPerKg,
      totalValue = totalValue,
      totalProfit = totalProfit,
    )).copy(
      dateEpoch = dateEpoch,
      storeKey = store.storeKey,
      storeName = store.name,
      formulaId = formula.id,
      formulaName = formula.name,
      grossWeightKg = grossKg,
      containerWeightKg = containerKg,
      netWeightKg = netKg,
      formulaUnitsUsed = unitsUsed,
      formulaUnitCost = resolvedUnitCost,
      totalFormulaCost = totalFormulaCost,
      costPerKg = costPerKg,
      salePricePerKg = salePrice,
      profitPerKg = profitPerKg,
      totalValue = totalValue,
      totalProfit = totalProfit,
      photoUrisJson = JsonCodecs.encodeStrings(photoUris),
      dateStr = SarimFormat.dateInput(dateEpoch),
      timeStr = existing?.timeStr?.takeIf { it.isNotBlank() } ?: SarimFormat.formatTime(now),
      formulaMaterialsJson = JsonCodecs.encodeFormulaMaterialsUsed(formulaMats),
      editHistoryJson = JsonCodecs.encodeEditHistory(history.take(100)),
      isEdited = existing != null,
      editedAt = if (existing != null) editedAtIso(now) else null,
      managedBy = existing?.managedBy ?: productionManagerName(),
      createdBy = existing?.createdBy ?: creatorName(),
      isMerged = existing?.isMerged == true,
      syncPending = true,
      updatedAt = now,
    )
    dao.upsertProductionEntry(entity)

    val oldPhotoCount = existing?.let { JsonCodecs.decodeStrings(it.photoUrisJson).size } ?: 0
    photoUris.forEachIndexed { idx, uri ->
      upsertPhotoKey("prod:${entity.id}:$idx", uri, now)
    }
    if (oldPhotoCount > photoUris.size) {
      for (idx in photoUris.size until oldPhotoCount) {
        markPhotoDeleted("prod:${entity.id}:$idx", now)
      }
    }

    enqueueOutboxSet(SarimFirestoreSchema.COL_PRODUCTION, entity.id, SarimFirestoreSchema.productionToMap(entity))
    announceLocalTx(SarimFirestoreSchema.COL_PRODUCTION, entity.id, existing?.let { SarimFirestoreSchema.productionToMap(it) }, SarimFirestoreSchema.productionToMap(entity))
    if (!entity.isReturn) {
      repriceSalesForProductionDay(entity.storeKey, entity.dateStr, now)
      if (existing != null && (!existing.storeKey.equals(entity.storeKey, true) || existing.dateStr != entity.dateStr)) {
        repriceSalesForProductionDay(existing.storeKey, existing.dateStr, now)
      }
    }
  }

  suspend fun deleteProductionEntry(id: String) {
    val now = epochMillis()
    val item = dao.getAllProductionEntries().firstOrNull { it.id == id }
    if (item?.isDeleted == true) return
    if (item != null) {
      if (item.isMerged || com.example.data.backup.YearCloseMerge.isMergedId(item.id)) {
        throw IllegalStateException("Merged opening balance records cannot be deleted.")
      }
      if (item.isReturn) {
        val calcOwner = dao.getAllSettlements().firstOrNull { !it.isDeleted && it.returnEntryId == item.id }
        if (calcOwner != null) {
          throw IllegalStateException("This return belongs to a Calculator settlement for ${calcOwner.repName}. Delete that settlement first.")
        }
      }
      if (!item.isReturn || !item.returnLogId.isNullOrBlank()) {
        assertStoreRemainingNonNegative(item.storeKey, item.id, 0.0)
      }
      if (!item.isReturn) {
        assertStoreDayRemainingNonNegative(item.storeKey, item.dateStr.ifBlank { SarimFormat.dateInput(item.dateEpoch) }, item.id, 0.0)
      }
    }
    val groupId = if (item?.isReturn == true && !item.returnLogId.isNullOrBlank()) {
      SarimUuid.generateUUID("${SarimUuid.PREFIX_GRP}_prod", tsMs = now)
    } else null

    if (item != null) {
      if (!item.isReturn && item.formulaUnitsUsed > 0.0 && item.formulaId.isNotBlank()) {
        dao.getAllFormulas().firstOrNull { it.id == item.formulaId }?.let { f ->
          dao.upsertFormula(
            f.copy(
              unitsAvailable = f.unitsAvailable + item.formulaUnitsUsed,
              unitsUsed = (f.unitsUsed - item.formulaUnitsUsed).coerceAtLeast(0.0),
              syncPending = true,
              updatedAt = now,
            )
          )
          touchTimestampKey("formulas_timestamp", SarimFirestoreSchema.COL_FORMULAS, now)
        }
      }
      if (item.isReturn && !item.returnLogId.isNullOrBlank()) {
        val log = dao.getAllReturns().firstOrNull { it.id == item.returnLogId }
        dao.softDeleteReturnLog(item.returnLogId!!, now)
        enqueueOutboxDelete(
          collection = SarimFirestoreSchema.COL_RETURNS,
          docId = item.returnLogId!!,
          title = "Return: ${log?.seller ?: item.returnedBy.orEmpty()}",
          subtitle = "${item.netWeightKg} kg -> ${item.storeName}",
          amountText = "${item.netWeightKg} kg",
          snapshotMap = log?.let { SarimFirestoreSchema.returnLogToMap(it) },
          groupId = groupId,
        )
      }
      dao.getPhotoMetaAll()
        .filter { !it.deleted && it.photoKey.startsWith("prod:${item.id}:") }
        .forEach { p -> markPhotoDeleted(p.photoKey, now) }
    }

    dao.softDeleteProductionEntry(id, now)
    enqueueOutboxDelete(
      collection = SarimFirestoreSchema.COL_PRODUCTION,
      docId = id,
      title = "Production: ${item?.storeName ?: id}",
      subtitle = "${item?.netWeightKg ?: 0.0} kg",
      amountText = "${item?.totalValue ?: 0.0}",
      snapshotMap = item?.let { SarimFirestoreSchema.productionToMap(it) },
      groupId = groupId,
    )
    if (item != null && !item.isReturn) {
      repriceSalesForProductionDay(item.storeKey, item.dateStr.ifBlank { SarimFormat.dateInput(item.dateEpoch) }, now)
    }
  }

  suspend fun saveRawMaterialPurchase(
    materialName: String,
    dateEpoch: Long,
    unitName: String,
    unitsBought: Double,
    weightPerUnitKg: Double,
    costPerUnit: Double,
    supplierMode: String,
    existingSupplier: PaymentEntityRecord?,
    newSupplierName: String,
    newSupplierPhone: String,
    editingLotId: String? = null,
    adjustSupplierPayable: Boolean = true,
    materialId: String? = null,
  ) {
    val now = epochMillis()
    val cleanMat = materialName.trim()
    // Factory purchase save validation, enforced here so no caller can skip it.
    if (cleanMat.isBlank()) throw IllegalStateException("Enter the material name.")
    if (SarimFormat.isFutureDate(dateEpoch)) throw IllegalStateException("Date cannot be in the future.")
    if (!unitsBought.isFinite() || unitsBought <= 0.0) throw IllegalStateException("Enter a quantity greater than zero.")
    if (!weightPerUnitKg.isFinite() || weightPerUnitKg <= 0.0) throw IllegalStateException("Enter the weight per unit (kg) greater than zero.")
    if (!costPerUnit.isFinite() || costPerUnit < 0.0) throw IllegalStateException("Enter a valid cost per unit.")
    if (supplierMode == "NEW") {
      if (newSupplierName.isBlank()) throw IllegalStateException("Enter the supplier name, or choose No supplier.")
      val wanted = newSupplierName.trim().replace(Regex("\\s+"), " ").lowercase()
      dao.getAllPaymentEntities()
        .firstOrNull { !it.isDeleted && !it.isExpenseEntity && it.name.trim().replace(Regex("\\s+"), " ").lowercase() == wanted }
        ?.let { dup -> throw IllegalStateException("A supplier named \"${dup.name}\" already exists. Choose Existing supplier and pick it from the list.") }
    }
    if (supplierMode == "EXISTING" && existingSupplier == null) {
      throw IllegalStateException("Pick the supplier from the list, or choose No supplier.")
    }
    val existingLot = editingLotId?.let { id -> dao.getAllPurchases().firstOrNull { it.id == id && !it.isDeleted } }
    if (editingLotId != null && existingLot == null) throw IllegalStateException("This purchase no longer exists.")
    // The "update supplier payable?" choice only applies while the lot keeps the
    // same existing supplier. Changing the supplier (or to New / No supplier) always unlinks the old supplier's
    // payable and books the full purchase to the new one, so the lot and the balances can't disagree.
    val supplierUnchanged = existingLot != null && supplierMode == "EXISTING" && existingSupplier != null &&
      !existingLot.supplierId.isNullOrBlank() && existingLot.supplierId == existingSupplier.id
    @Suppress("NAME_SHADOWING")
    val adjustSupplierPayable = adjustSupplierPayable || !supplierUnchanged
    val totalKg = unitsBought * weightPerUnitKg
    val totalAmount = unitsBought * costPerUnit

    var sameMatPostEditStock: Double? = null
    if (existingLot != null) {
      val oldMat = dao.getAllRawMaterials().firstOrNull { it.id == existingLot.materialId && !it.isDeleted }
      if (oldMat != null) {
        val sameMat = (materialId?.takeIf { it.isNotBlank() } == oldMat.id) || oldMat.name.equals(cleanMat, ignoreCase = true)
        val projectedOldMatStock = oldMat.stockKg - existingLot.totalKg + if (sameMat) totalKg else 0.0
        if (projectedOldMatStock < -1e-6) {
          throw IllegalStateException(
            "${SarimLinkEngine.round2(-projectedOldMatStock)} kg more of this purchase was already used in production than the new weight allows."
          )
        }
        val remStock = if (sameMat) 0.0 else (oldMat.stockKg - existingLot.totalKg).coerceAtLeast(0.0)
        if (sameMat) {
          sameMatPostEditStock = projectedOldMatStock.coerceAtLeast(0.0)
        } else {
          val otherLotsOnOldMat = dao.getAllPurchases().filter {
            !it.isDeleted && it.id != existingLot.id && it.materialId == oldMat.id
          }
          val remCollected = (oldMat.collectedKg - existingLot.totalKg).coerceAtLeast(0.0)
          val remAvg = recomputeMaterialAvgCostPerKg(
            materialId = oldMat.id,
            targetRemainingStockKg = remStock,
            lotsOverride = otherLotsOnOldMat,
            fallbackAvgCost = oldMat.avgCostPerKg,
          )
          val remPending = if (adjustSupplierPayable) {
            (oldMat.pendingSupplierAmount - existingLot.totalPayable).coerceAtLeast(0.0)
          } else oldMat.pendingSupplierAmount
          val otherSupLot = otherLotsOnOldMat.firstOrNull { !it.supplierId.isNullOrBlank() }
          val nextOldSupId = when {
            otherSupLot != null -> otherSupLot.supplierId
            !existingLot.supplierId.isNullOrBlank() && oldMat.supplierId == existingLot.supplierId -> null
            else -> oldMat.supplierId
          }
          val nextOldSupName = when {
            otherSupLot != null -> otherSupLot.supplierName
            nextOldSupId == null -> null
            else -> oldMat.supplierName
          }
          val revertedMat = oldMat.copy(
            stockKg = remStock,
            collectedKg = remCollected,
            avgCostPerKg = remAvg,
            pendingSupplierAmount = remPending,
            paymentStatus = if (remPending > 0.001) "pending" else "paid",
            supplierId = nextOldSupId,
            supplierName = nextOldSupName,
            syncPending = true,
            updatedAt = now,
          )
          dao.upsertRawMaterial(revertedMat)
          enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, revertedMat.id, SarimFirestoreSchema.materialToMap(revertedMat))
        }
      }
      if (adjustSupplierPayable && !existingLot.supplierId.isNullOrBlank() && existingLot.totalPayable > 0.0) {
        dao.getAllPaymentEntities().firstOrNull { it.id == existingLot.supplierId && !it.isDeleted }?.let { sup ->
          val revSup = sup.copy(
            currentBalance = sup.currentBalance - existingLot.totalPayable,
            syncPending = true,
            updatedAt = now,
          )
          dao.upsertPaymentEntity(revSup)
          enqueueOutboxSet(SarimFirestoreSchema.COL_ENTITIES, revSup.id, SarimFirestoreSchema.entityToMap(revSup))
        }
      }
    }

    val allMats = dao.getAllRawMaterials().filter { !it.isDeleted }
    val cleanMatId = materialId?.takeIf { it.isNotBlank() }
    val existingMat = (cleanMatId?.let { id -> allMats.firstOrNull { it.id == id } }
      ?: existingLot?.materialId?.takeIf { it.isNotBlank() }?.let { lotMatId ->
        allMats.firstOrNull { it.id == lotMatId && it.name.equals(cleanMat, ignoreCase = true) }
      }
      ?: allMats.firstOrNull { it.name.equals(cleanMat, ignoreCase = true) })
    val sameMatEdit = sameMatPostEditStock != null && existingLot != null && existingMat?.id == existingLot.materialId
    val prevStock = existingMat?.stockKg ?: 0.0
    val prevAvg = existingMat?.avgCostPerKg ?: 0.0
    val newStock = if (sameMatEdit) sameMatPostEditStock!! else (prevStock + totalKg)
    val baseCollected = existingMat?.collectedKg ?: 0.0
    val newCollected = if (sameMatEdit) {
      (baseCollected - existingLot!!.totalKg + totalKg).coerceAtLeast(0.0)
    } else {
      baseCollected + totalKg
    }

    val applyPayableToLot = if (existingLot == null || adjustSupplierPayable) {
      if (supplierMode != "NONE") totalAmount else 0.0
    } else existingLot.totalPayable

    // "No supplier" must not carry a supplier from a leftover selection.
    var supplierId = if (supplierMode == "NONE") null else existingSupplier?.id
    var supplierNameFinal = if (supplierMode == "NONE") null else existingSupplier?.name
    if (supplierMode == "NEW" && newSupplierName.isNotBlank()) {
      val newEnt = PaymentEntityRecord(
        name = newSupplierName.trim(),
        phone = newSupplierPhone.trim(),
        openingType = "CREDIT",
        openingAmount = 0.0,
        currentBalance = applyPayableToLot,
        type = "payee",
        isSupplier = true,
      )
      dao.upsertPaymentEntity(newEnt)
      enqueueOutboxSet(SarimFirestoreSchema.COL_ENTITIES, newEnt.id, SarimFirestoreSchema.entityToMap(newEnt))
      supplierId = newEnt.id
      supplierNameFinal = newEnt.name
    } else if (supplierMode == "EXISTING" && existingSupplier != null) {
      val freshSup = dao.getAllPaymentEntities().firstOrNull { it.id == existingSupplier.id && !it.isDeleted } ?: existingSupplier
      val balanceDelta = if (existingLot == null || adjustSupplierPayable) applyPayableToLot else 0.0
      val updatedSup = freshSup.copy(
        currentBalance = freshSup.currentBalance + balanceDelta,
        isSupplier = true,
        syncPending = true,
        updatedAt = now,
      )
      dao.upsertPaymentEntity(updatedSup)
      enqueueOutboxSet(SarimFirestoreSchema.COL_ENTITIES, updatedSup.id, SarimFirestoreSchema.entityToMap(updatedSup))
    } else if (existingLot != null && !adjustSupplierPayable) {
      supplierId = existingLot.supplierId
      supplierNameFinal = existingLot.supplierName
    }

    val basePendingOnMat = if (sameMatEdit && adjustSupplierPayable) {
      ((existingMat?.pendingSupplierAmount ?: 0.0) - existingLot!!.totalPayable).coerceAtLeast(0.0)
    } else {
      existingMat?.pendingSupplierAmount ?: 0.0
    }
    val addedPendingToMat = if (existingLot == null || adjustSupplierPayable) applyPayableToLot else 0.0
    val newPending = basePendingOnMat + addedPendingToMat
    val matIdResolved = existingMat?.id ?: SarimUuid.generateUUID(SarimUuid.PREFIX_MAT, tsMs = now)
    val purchaseLotId = existingLot?.id ?: SarimUuid.generateUUID(SarimUuid.PREFIX_LOT, tsMs = now)
    val purchaseLot = (existingLot ?: RawMaterialPurchaseEntity(
      id = purchaseLotId,
      materialId = matIdResolved,
      materialName = cleanMat,
      dateEpoch = dateEpoch,
      unitName = unitName.trim().ifBlank { "kg" },
      unitsBought = unitsBought,
      weightPerUnitKg = weightPerUnitKg,
      costPerUnit = costPerUnit,
      totalKg = totalKg,
      totalAmount = totalAmount,
      supplierMode = supplierMode,
      supplierId = supplierId,
      supplierName = supplierNameFinal,
      paymentStatus = if (applyPayableToLot > 0.001) "pending" else "paid",
      totalPayable = applyPayableToLot,
      purchaseDate = SarimFormat.dateInput(dateEpoch),
      updatedAt = now,
    )).copy(
      materialId = matIdResolved,
      materialName = cleanMat,
      dateEpoch = dateEpoch,
      unitName = unitName.trim().ifBlank { "kg" },
      unitsBought = unitsBought,
      weightPerUnitKg = weightPerUnitKg,
      costPerUnit = costPerUnit,
      totalKg = totalKg,
      totalAmount = totalAmount,
      supplierMode = supplierMode,
      supplierId = supplierId,
      supplierName = supplierNameFinal,
      paymentStatus = if (applyPayableToLot > 0.001) "pending" else "paid",
      totalPayable = applyPayableToLot,
      purchaseDate = SarimFormat.dateInput(dateEpoch),
      syncPending = true,
      updatedAt = now,
    )
    val postEditLotsForMat = if (existingMat != null) {
      dao.getAllPurchases().filter { !it.isDeleted && it.materialId == matIdResolved && it.id != purchaseLot.id } + purchaseLot
    } else {
      listOf(purchaseLot)
    }
    val newAvgCost = when {
      newStock <= 0.0001 -> 0.0
      existingLot == null && postEditLotsForMat.size == 1 && prevStock > 0.0001 ->
        ((prevStock * prevAvg) + totalAmount) / newStock
      else -> recomputeMaterialAvgCostPerKg(
        materialId = matIdResolved,
        targetRemainingStockKg = newStock,
        lotsOverride = postEditLotsForMat,
        fallbackAvgCost = if (prevStock > 0.0001) ((prevStock * prevAvg) + totalAmount) / newStock else costPerUnit / weightPerUnitKg,
      )
    }

    val activeExistingSupplierId = existingMat?.supplierId?.takeIf { sid ->
      sid.isNotBlank() && dao.getAllPaymentEntities().any { !it.isDeleted && it.id == sid }
    }
    val otherActiveLotWithSup = if (existingLot != null && existingMat != null && supplierMode == "NONE") {
      dao.getAllPurchases().firstOrNull {
        !it.isDeleted && it.id != existingLot.id && it.materialId == existingMat.id && !it.supplierId.isNullOrBlank()
      }
    } else null
    val resolvedMatSupplierId = supplierId
      ?: otherActiveLotWithSup?.supplierId
      ?: if (existingLot != null && supplierMode == "NONE") null else activeExistingSupplierId
    val resolvedMatSupplierName = supplierNameFinal
      ?: otherActiveLotWithSup?.supplierName
      ?: if (resolvedMatSupplierId != null) existingMat?.supplierName else null
    val matEntity = (existingMat ?: RawMaterialEntity(id = matIdResolved, name = cleanMat)).copy(
      name = cleanMat,
      unitName = unitName.trim().ifBlank { "kg" },
      conversionFactorKg = weightPerUnitKg,
      stockKg = newStock,
      collectedKg = newCollected,
      avgCostPerKg = newAvgCost,
      pendingSupplierAmount = newPending,
      paymentStatus = if (newPending > 0.001) "pending" else "paid",
      supplierId = resolvedMatSupplierId,
      supplierName = resolvedMatSupplierName,
      purchasesTracked = true,
      syncPending = true,
      updatedAt = now,
    )
    dao.upsertRawMaterial(matEntity)
    enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, matEntity.id, SarimFirestoreSchema.materialToMap(matEntity))

    dao.upsertPurchase(purchaseLot)
    enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, purchaseLot.id, SarimFirestoreSchema.purchaseLotToMap(purchaseLot))

    // Keep a live payable PAYMENT_IN
    // invoice linked to this purchase lot so `hasLiveSupplierInvoice`, Economic Health, and Unified Records stay consistent.
    if (existingLot != null && !supplierUnchanged && !existingLot.supplierId.isNullOrBlank()) {
      detachOrDeleteLotPayableInvoices(
        lotId = existingLot.id,
        supplierId = existingLot.supplierId,
        lotTotalAmount = existingLot.totalAmount,
        now = now,
      )
    }
    if (!supplierId.isNullOrBlank()) {
      val matchingInvoices = dao.getAllPaymentTransactions().filter { tx ->
        !tx.isDeleted && tx.isPayable && tx.type == "PAYMENT_IN" &&
          tx.entityId == supplierId && purchaseLot.id in SarimLinkEngine.txMaterialIds(tx)
      }
      if (matchingInvoices.isEmpty()) {
        val invoiceAmount = if (existingLot != null && !adjustSupplierPayable) applyPayableToLot else totalAmount
        if (invoiceAmount > 0.001) {
          createLotPayableInvoice(
            lot = purchaseLot,
            supplierId = supplierId,
            supplierName = supplierNameFinal.orEmpty(),
            amount = invoiceAmount,
            dateEpoch = dateEpoch,
            now = now,
          )
        }
      } else if (existingLot != null && supplierUnchanged && adjustSupplierPayable) {
        val delta = totalAmount - existingLot.totalAmount
        matchingInvoices.forEach { tx ->
          val ids = SarimLinkEngine.txMaterialIds(tx)
          if (ids.size <= 1) {
            if (totalAmount > 0.001) {
              val upd = tx.copy(
                amount = totalAmount,
                entityOrExpenseName = supplierNameFinal ?: tx.entityOrExpenseName,
                dateEpoch = dateEpoch,
                dateStr = SarimFormat.dateInput(dateEpoch),
                description = "Material purchase: ${matEntity.name}",
                syncPending = true,
                updatedAt = now,
              )
              dao.upsertPaymentTransaction(upd)
              enqueueOutboxSet(SarimFirestoreSchema.COL_TRANSACTIONS, upd.id, SarimFirestoreSchema.transactionToMap(upd))
            } else {
              dao.softDeletePaymentTransaction(tx.id, now)
              enqueueOutboxDelete(
                collection = SarimFirestoreSchema.COL_TRANSACTIONS,
                docId = tx.id,
                title = "${tx.type}: ${tx.entityOrExpenseName}",
                subtitle = tx.description,
                amountText = "${tx.amount}",
                snapshotMap = SarimFirestoreSchema.transactionToMap(tx),
              )
            }
          } else {
            val nextAmt = (tx.amount + delta).coerceAtLeast(0.0)
            val upd = tx.copy(amount = nextAmt, syncPending = true, updatedAt = now)
            dao.upsertPaymentTransaction(upd)
            enqueueOutboxSet(SarimFirestoreSchema.COL_TRANSACTIONS, upd.id, SarimFirestoreSchema.transactionToMap(upd))
          }
        }
      }
    }
  }

  private suspend fun createLotPayableInvoice(
    lot: RawMaterialPurchaseEntity,
    supplierId: String,
    supplierName: String,
    amount: Double,
    dateEpoch: Long,
    now: Long,
  ) {
    val invoiceTx = PaymentTransactionEntity(
      id = SarimUuid.generateUUID(SarimUuid.PREFIX_PAY, tsMs = now),
      dateEpoch = dateEpoch,
      type = "PAYMENT_IN",
      entityOrExpenseName = supplierName,
      entityId = supplierId,
      amount = amount,
      description = "Material purchase: ${lot.materialName}",
      addToLedger = false,
      dateStr = SarimFormat.dateInput(dateEpoch),
      timeStr = SarimFormat.formatTime(now),
      isExpense = false,
      isPayable = true,
      entityType = "payee",
      materialId = lot.id,
      materialIdsJson = JsonCodecs.encodeStrings(listOf(lot.id)),
      createdBy = creatorName(),
      createdAt = now,
      updatedAt = now,
    )
    dao.upsertPaymentTransaction(invoiceTx)
    enqueueOutboxSet(SarimFirestoreSchema.COL_TRANSACTIONS, invoiceTx.id, SarimFirestoreSchema.transactionToMap(invoiceTx))
  }

  private suspend fun detachOrDeleteLotPayableInvoices(
    lotId: String,
    supplierId: String,
    lotTotalAmount: Double,
    now: Long,
    groupId: String? = null,
  ) {
    val matching = dao.getAllPaymentTransactions().filter { tx ->
      !tx.isDeleted && tx.isPayable && tx.type == "PAYMENT_IN" &&
        tx.entityId == supplierId && lotId in SarimLinkEngine.txMaterialIds(tx)
    }
    matching.forEach { tx ->
      val nextIds = SarimLinkEngine.txMaterialIds(tx).filter { it != lotId }
      if (nextIds.isEmpty()) {
        dao.softDeletePaymentTransaction(tx.id, now)
        enqueueOutboxDelete(
          collection = SarimFirestoreSchema.COL_TRANSACTIONS,
          docId = tx.id,
          title = "${tx.type}: ${tx.entityOrExpenseName}",
          subtitle = tx.description,
          amountText = "${tx.amount}",
          snapshotMap = SarimFirestoreSchema.transactionToMap(tx),
          groupId = groupId,
        )
      } else {
        val upd = tx.copy(
          materialId = nextIds.firstOrNull(),
          materialIdsJson = JsonCodecs.encodeStrings(nextIds),
          amount = (tx.amount - lotTotalAmount).coerceAtLeast(0.0),
          syncPending = true,
          updatedAt = now,
        )
        dao.upsertPaymentTransaction(upd)
        enqueueOutboxSet(SarimFirestoreSchema.COL_TRANSACTIONS, upd.id, SarimFirestoreSchema.transactionToMap(upd))
      }
    }
  }

  private suspend fun recomputeMaterialAvgCostPerKg(
    materialId: String,
    targetRemainingStockKg: Double,
    lotsOverride: List<RawMaterialPurchaseEntity>? = null,
    fallbackAvgCost: Double = 0.0,
  ): Double {
    if (targetRemainingStockKg <= 0.0001) return 0.0
    val activeLots = (lotsOverride ?: dao.getAllPurchases().filter { !it.isDeleted && it.materialId == materialId })
      .filter { !it.isDeleted && it.materialId == materialId && it.totalKg > 0.0001 }
    if (activeLots.isEmpty()) return fallbackAvgCost.coerceAtLeast(0.0)

    val allFormulas = dao.getAllFormulas().filter { !it.isDeleted }.associateBy { it.id }
    val allMats = dao.getAllRawMaterials().filter { !it.isDeleted }.associateBy { it.id }
    data class MatMove(val day: Long, val isOut: Boolean, val createdAt: Long, val kg: Double, val cost: Double)
    val moves = mutableListOf<MatMove>()
    var lotsKg = 0.0
    var lotsCost = 0.0
    activeLots.forEach { lot ->
      lotsKg += lot.totalKg
      lotsCost += lot.totalAmount
      moves += MatMove(SarimFormat.startOfDay(lot.dateEpoch), false, lot.createdAt, lot.totalKg, lot.totalAmount)
    }
    var batchUsedKg = 0.0
    dao.getAllFactoryBatches().filter { !it.isDeleted }.forEach { b ->
      val matsUsed = JsonCodecs.decodeFormulaMaterialsUsed(b.materialsUsedJson)
      val usedForThisMat = if (matsUsed.isNotEmpty()) {
        matsUsed.filter { it.id == materialId }.sumOf { it.quantity }
      } else {
        allFormulas[b.formulaId]?.let { f ->
          FormulaCalculator.flattenRawMaterials(f, b.unitsProduced, allFormulas, allMats)[materialId] ?: 0.0
        } ?: 0.0
      }
      if (usedForThisMat > 0.0001) {
        batchUsedKg += usedForThisMat
        moves += MatMove(SarimFormat.startOfDay(b.dateEpoch), true, b.createdAt, usedForThisMat, 0.0)
      }
    }
    if (kotlin.math.abs(lotsKg - batchUsedKg - targetRemainingStockKg) <= 0.05) {
      var poolKg = 0.0
      var poolVal = 0.0
      moves.sortedWith(compareBy({ it.day }, { it.isOut }, { it.createdAt })).forEach { m ->
        if (!m.isOut) {
          poolKg += m.kg
          poolVal += m.cost
        } else {
          val avg = if (poolKg > 0.0001) poolVal / poolKg else 0.0
          val takeKg = minOf(m.kg, poolKg.coerceAtLeast(0.0))
          poolVal = (poolVal - takeKg * avg).coerceAtLeast(0.0)
          poolKg = (poolKg - m.kg).coerceAtLeast(0.0)
        }
      }
      if (poolKg > 0.0001 && poolVal >= 0.0) return poolVal / poolKg
    }
    return if (lotsKg > 0.0001) (lotsCost / lotsKg).coerceAtLeast(0.0) else fallbackAvgCost.coerceAtLeast(0.0)
  }

  suspend fun deletePurchaseLot(lotId: String) {
    val now = epochMillis()
    val lot = dao.getAllPurchases().firstOrNull { it.id == lotId } ?: return
    if (lot.isDeleted) return
    val mat = dao.getAllRawMaterials().firstOrNull { it.id == lot.materialId && !it.isDeleted }
    SarimLinkEngine.getPurchaseLotDeleteBlockReason(lot, mat)?.let { msg ->
      throw IllegalStateException(msg)
    }
    val hasLinkedInvoices = !lot.supplierId.isNullOrBlank() && dao.getAllPaymentTransactions().any { tx ->
      !tx.isDeleted && tx.isPayable && tx.type == "PAYMENT_IN" &&
        tx.entityId == lot.supplierId && lot.id in SarimLinkEngine.txMaterialIds(tx)
    }
    val groupId = if (hasLinkedInvoices) SarimUuid.generateUUID("${SarimUuid.PREFIX_GRP}_lot", tsMs = now) else null
    if (mat != null) {
      val remainingLots = dao.getAllPurchases().filter { !it.isDeleted && it.id != lot.id && it.materialId == mat.id }
      val newStock = (mat.stockKg - lot.totalKg).coerceAtLeast(0.0)
      val newCollected = (mat.collectedKg - lot.totalKg).coerceAtLeast(0.0)
      val newAvg = recomputeMaterialAvgCostPerKg(
        materialId = mat.id,
        targetRemainingStockKg = newStock,
        lotsOverride = remainingLots,
        fallbackAvgCost = mat.avgCostPerKg,
      )
      val newPending = (mat.pendingSupplierAmount - lot.totalPayable).coerceAtLeast(0.0)
      val otherLotWithSup = remainingLots.firstOrNull { !it.supplierId.isNullOrBlank() }
      val clearSup = lot.supplierId == mat.supplierId && otherLotWithSup == null
      val updatedMat = mat.copy(
        stockKg = newStock,
        collectedKg = newCollected,
        avgCostPerKg = newAvg,
        pendingSupplierAmount = newPending,
        paymentStatus = if (newPending > 0.001) "pending" else "paid",
        supplierId = if (clearSup) null else (otherLotWithSup?.supplierId ?: mat.supplierId),
        supplierName = if (clearSup) null else (otherLotWithSup?.supplierName ?: mat.supplierName),
        syncPending = true,
        updatedAt = now,
      )
      dao.upsertRawMaterial(updatedMat)
      enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, updatedMat.id, SarimFirestoreSchema.materialToMap(updatedMat))
    }
    if (!lot.supplierId.isNullOrBlank()) {
      detachOrDeleteLotPayableInvoices(
        lotId = lot.id,
        supplierId = lot.supplierId!!,
        lotTotalAmount = lot.totalAmount,
        now = now,
        groupId = groupId,
      )
      if (lot.totalPayable > 0.0) {
        dao.getAllPaymentEntities().firstOrNull { it.id == lot.supplierId && !it.isDeleted }?.let { sup ->
          val updatedSup = sup.copy(
            currentBalance = sup.currentBalance - lot.totalPayable,
            syncPending = true,
            updatedAt = now,
          )
          dao.upsertPaymentEntity(updatedSup)
          enqueueOutboxSet(SarimFirestoreSchema.COL_ENTITIES, updatedSup.id, SarimFirestoreSchema.entityToMap(updatedSup))
        }
      }
    }
    dao.softDeletePurchase(lotId, now)
    enqueueOutboxDelete(
      collection = SarimFirestoreSchema.COL_INVENTORY,
      docId = lotId,
      title = "Purchase: ${lot.materialName}",
      subtitle = "${lot.unitsBought} ${lot.unitName} · ${lot.totalKg} kg",
      amountText = "${lot.totalAmount}",
      snapshotMap = SarimFirestoreSchema.purchaseLotToMap(lot),
      groupId = groupId,
      recordType = "purchase_lot",
    )
  }

  /**
   * Distribute (sell) raw material out of stock: the reverse of [saveRawMaterialPurchase].
   * Stock goes down; when a buyer entity is chosen/created the amount is booked as a receivable
   * (their balance moves toward DEBIT, i.e. they owe us). Editing reverses the old effect first.
   */
  suspend fun saveRawMaterialDistribution(
    editingId: String?,
    materialId: String,
    dateEpoch: Long,
    dateStr: String,
    unitName: String,
    unitsSold: Double,
    weightPerUnitKg: Double,
    pricePerUnit: Double,
    buyerMode: String,
    existingBuyerId: String?,
    newBuyerName: String,
    newBuyerPhone: String,
  ) {
    val now = epochMillis()
    // Same guards as saveRawMaterialPurchase, mirrored for the sale side.
    if (SarimFormat.isFutureDate(dateEpoch)) throw IllegalStateException("Date cannot be in the future.")
    if (!unitsSold.isFinite() || unitsSold <= 0.0) throw IllegalStateException("Enter a quantity greater than zero.")
    if (!weightPerUnitKg.isFinite() || weightPerUnitKg <= 0.0) throw IllegalStateException("Enter the weight per unit (kg) greater than zero.")
    if (!pricePerUnit.isFinite() || pricePerUnit < 0.0) throw IllegalStateException("Enter a valid price per unit.")
    @Suppress("NAME_SHADOWING")
    val unitName = unitName.trim().ifBlank { "kg" }
    val totalKg = unitsSold * weightPerUnitKg
    val totalAmount = unitsSold * pricePerUnit
    val old = editingId?.let { id -> dao.getAllDistributions().firstOrNull { it.id == id && !it.isDeleted } }
    if (editingId != null && old == null) throw IllegalStateException("This distribution no longer exists.")

    val mat = dao.getAllRawMaterials().firstOrNull { it.id == materialId && !it.isDeleted }
      ?: throw IllegalStateException("Pick a saved raw material to distribute.")
    val availableKg = mat.stockKg + (if (old != null && old.materialId == mat.id) old.totalKg else 0.0)
    if (totalKg > availableKg + 0.0005) {
      throw IllegalStateException("Only ${SarimFormat.formatQty(availableKg, 3)} kg of ${mat.name} is in stock.")
    }

    val wantsBuyer = buyerMode == "EXISTING" || buyerMode == "NEW"
    if (wantsBuyer && totalAmount <= 0.0) throw IllegalStateException("Enter a price to book a receivable.")
    if (buyerMode == "NEW") {
      val clean = newBuyerName.trim()
      if (clean.isBlank()) throw IllegalStateException("Enter the buyer name, or choose Cash.")
      val wanted = clean.replace(Regex("\\s+"), " ").lowercase()
      dao.getAllPaymentEntities()
        .firstOrNull { !it.isDeleted && !it.isExpenseEntity && it.name.trim().replace(Regex("\\s+"), " ").lowercase() == wanted }
        ?.let { dup -> throw IllegalStateException("A buyer named \"${dup.name}\" already exists. Choose Existing buyer and pick it from the list.") }
    }
    if (buyerMode == "EXISTING" &&
      dao.getAllPaymentEntities().none { it.id == existingBuyerId && !it.isDeleted }
    ) {
      throw IllegalStateException("Pick the buyer from the list, or choose Cash.")
    }

    // 1) Reverse the previous version (stock + receivable).
    if (old != null) {
      applyDistributionStock(old.materialId, +old.totalKg, now)
      applyBuyerBalance(old.buyerId, +old.totalAmount, now)
    }
    // 2) Apply the new version.
    applyDistributionStock(mat.id, -totalKg, now)
    var buyerId: String? = null
    var buyerName: String? = null
    when {
      buyerMode == "EXISTING" -> {
        val buyer = dao.getAllPaymentEntities().first { it.id == existingBuyerId && !it.isDeleted }
        buyerId = buyer.id
        buyerName = buyer.name
        applyBuyerBalance(buyer.id, -totalAmount, now)
      }
      buyerMode == "NEW" -> {
        val rec = PaymentEntityRecord(
          id = SarimUuid.generateUUID(SarimUuid.PREFIX_ENT, tsMs = now),
          name = newBuyerName.trim(),
          phone = newBuyerPhone.trim(),
          wallet = "",
          ledgerPage = "",
          openingType = "DEBIT",
          openingAmount = 0.0,
          currentBalance = -totalAmount,
          photoUri = "",
          address = "",
          category = "",
          notes = "",
          editHistoryJson = "[]",
          type = "payor",
          syncPending = true,
          createdAt = now,
          updatedAt = now,
        )
        dao.upsertPaymentEntity(rec)
        enqueueOutboxSet(SarimFirestoreSchema.COL_ENTITIES, rec.id, SarimFirestoreSchema.entityToMap(rec))
        buyerId = rec.id
        buyerName = rec.name
      }
    }
    val savedDist = RawMaterialDistributionEntity(
        id = old?.id ?: SarimUuid.generateUUID("dst", tsMs = now),
        materialId = mat.id,
        materialName = mat.name,
        dateEpoch = dateEpoch,
        dateStr = dateStr,
        unitName = unitName,
        unitsSold = unitsSold,
        weightPerUnitKg = weightPerUnitKg,
        pricePerUnit = pricePerUnit,
        totalKg = totalKg,
        totalAmount = totalAmount,
        buyerMode = if (buyerId != null) "ENTITY" else "NONE",
        buyerId = buyerId,
        buyerName = buyerName,
        syncPending = true,
        createdAt = old?.createdAt ?: now,
        updatedAt = now,
    )
    dao.upsertDistribution(savedDist)
    enqueueOutboxSet(SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS, savedDist.id, SarimFirestoreSchema.distributionToMap(savedDist))
    syncDistributionLedgerEntry(savedDist, now)
  }

  /**
   * Writes (or updates / removes) the buyer-ledger row of a distribution so a sale shows up in the entity ledger as a
   * "Credit sale". The balance itself is already moved by [applyBuyerBalance]; this row only makes it visible and keeps
   * the running "balance after" consistent. Cash-in-hand ignores it (see [isMaterialSale]).
   */
  private suspend fun syncDistributionLedgerEntry(d: RawMaterialDistributionEntity, now: Long) {
    val buyerId = d.buyerId
    if (buyerId.isNullOrBlank()) {
      removeDistributionLedgerEntry(d.id, now)
      return
    }
    val existing = dao.getAllPaymentTransactions().firstOrNull { it.category == MATERIAL_SALE_CATEGORY && it.materialId == d.id }
    val tx = PaymentTransactionEntity(
      id = existing?.id ?: SarimUuid.generateUUID(SarimUuid.PREFIX_PAY, tsMs = now),
      dateEpoch = d.dateEpoch,
      type = "PAYMENT_OUT",
      entityOrExpenseName = d.buyerName.orEmpty(),
      entityId = buyerId,
      amount = d.totalAmount,
      description = "Material sale: ${d.materialName} · ${SarimFormat.dateInput(d.dateEpoch)}",
      addToLedger = false,
      dateStr = d.dateStr,
      timeStr = SarimFormat.formatTime(now),
      isExpense = false,
      isPayable = false,
      entityType = "payor",
      materialId = d.id,
      materialIdsJson = JsonCodecs.encodeStrings(listOf(d.id)),
      category = MATERIAL_SALE_CATEGORY,
      createdBy = existing?.createdBy ?: creatorName(),
      createdAt = existing?.createdAt ?: now,
      updatedAt = now,
      isEdited = existing != null,
    )
    dao.upsertPaymentTransaction(tx)
    enqueueOutboxSet(SarimFirestoreSchema.COL_TRANSACTIONS, tx.id, SarimFirestoreSchema.transactionToMap(tx))
  }

  /** Removes the buyer-ledger row with no Recycle Bin entry of its own: it follows its distribution. */
  private suspend fun removeDistributionLedgerEntry(distId: String, now: Long) {
    val tx = dao.getAllPaymentTransactions()
      .firstOrNull { !it.isDeleted && it.category == MATERIAL_SALE_CATEGORY && it.materialId == distId } ?: return
    dao.softDeletePaymentTransaction(tx.id, now)
    dao.removeOutboxForDoc(SarimFirestoreSchema.COL_TRANSACTIONS, tx.id)
    dao.insertOutbox(
      NdappOutboxEntity(
        id = SarimUuid.generateUUID(SarimUuid.PREFIX_OB, tsMs = now),
        action = "delete",
        collection = SarimFirestoreSchema.COL_TRANSACTIONS,
        docId = tx.id,
        payload = null,
        createdAt = now,
      )
    )
  }

  suspend fun deleteRawMaterialDistribution(id: String) {
    val now = epochMillis()
    val d = dao.getAllDistributions().firstOrNull { it.id == id && !it.isDeleted } ?: return
    applyDistributionStock(d.materialId, +d.totalKg, now)
    applyBuyerBalance(d.buyerId, +d.totalAmount, now)
    removeDistributionLedgerEntry(id, now)
    dao.softDeleteDistribution(id, now)
    enqueueOutboxDelete(
      collection = SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS,
      docId = id,
      title = "Distribution: ${d.materialName}",
      subtitle = "${d.unitsSold} ${d.unitName} · ${d.totalKg} kg",
      amountText = "${d.totalAmount}",
      snapshotMap = SarimFirestoreSchema.distributionToMap(d),
      groupId = null,
      recordType = "vendor_distribution",
    )
  }

  private suspend fun applyDistributionStock(materialId: String, deltaKg: Double, now: Long) {
    val m = dao.getAllRawMaterials().firstOrNull { it.id == materialId && !it.isDeleted } ?: return
    val updated = m.copy(stockKg = (m.stockKg + deltaKg).coerceAtLeast(0.0), syncPending = true, updatedAt = now)
    dao.upsertRawMaterial(updated)
    enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, updated.id, SarimFirestoreSchema.materialToMap(updated))
  }

  private suspend fun applyBuyerBalance(entityId: String?, delta: Double, now: Long) {
    if (entityId.isNullOrBlank() || delta == 0.0) return
    val e = dao.getAllPaymentEntities().firstOrNull { it.id == entityId && !it.isDeleted } ?: return
    val updated = e.copy(currentBalance = e.currentBalance + delta, syncPending = true, updatedAt = now)
    dao.upsertPaymentEntity(updated)
    enqueueOutboxSet(SarimFirestoreSchema.COL_ENTITIES, updated.id, SarimFirestoreSchema.entityToMap(updated))
  }

  suspend fun deleteRawMaterial(id: String) {
    val now = epochMillis()
    val mat = dao.getAllRawMaterials().firstOrNull { it.id == id }
    if (mat?.isDeleted == true) return
    // A sale (distribution) moved stock out and booked a buyer receivable; deleting the material underneath it would
    // orphan that receivable. Purchases reverse their supplier payable here, so sales must be reversed first.
    val liveDistributions = dao.getAllDistributions().count { !it.isDeleted && it.materialId == id }
    if (liveDistributions > 0) {
      throw IllegalStateException(
        "Cannot delete ${mat?.name ?: "this material"}: it has $liveDistributions distribution(s). " +
          "Delete them from Distribute Raw Materials first so the stock and buyer receivables are reversed."
      )
    }
    // Unlink the supplier first so its payable payments / balance are reversed.
    if (mat != null && !mat.supplierId.isNullOrBlank()) unlinkSupplierFromMaterial(id)
    val lots = dao.getAllPurchases().filter { !it.isDeleted && it.materialId == id }
    val groupId = if (lots.isNotEmpty()) SarimUuid.generateUUID("${SarimUuid.PREFIX_GRP}_mat", tsMs = now) else null

    lots.forEach { lot ->
      if (!lot.supplierId.isNullOrBlank()) {
        detachOrDeleteLotPayableInvoices(
          lotId = lot.id,
          supplierId = lot.supplierId!!,
          lotTotalAmount = lot.totalAmount,
          now = now,
          groupId = groupId,
        )
        if (lot.totalPayable > 0.0) {
          dao.getAllPaymentEntities().firstOrNull { it.id == lot.supplierId && !it.isDeleted }?.let { sup ->
            val updatedSup = sup.copy(
              currentBalance = sup.currentBalance - lot.totalPayable,
              syncPending = true,
              updatedAt = now,
            )
            dao.upsertPaymentEntity(updatedSup)
            enqueueOutboxSet(SarimFirestoreSchema.COL_ENTITIES, updatedSup.id, SarimFirestoreSchema.entityToMap(updatedSup))
          }
        }
      }
      dao.softDeletePurchase(lot.id, now)
      enqueueOutboxDelete(
        collection = SarimFirestoreSchema.COL_INVENTORY,
        docId = lot.id,
        title = "Purchase: ${lot.materialName}",
        subtitle = "${lot.totalKg} kg",
        amountText = "${lot.totalAmount}",
        snapshotMap = SarimFirestoreSchema.purchaseLotToMap(lot),
        groupId = groupId,
        recordType = "purchase_lot",
      )
    }

    dao.softDeleteRawMaterial(id, now)
    enqueueOutboxDelete(
      collection = SarimFirestoreSchema.COL_INVENTORY,
      docId = id,
      title = "Material: ${mat?.name ?: id}",
      subtitle = "${mat?.stockKg ?: 0.0} kg",
      amountText = "${mat?.avgCostPerKg ?: 0.0}/kg",
      snapshotMap = mat?.let { SarimFirestoreSchema.materialToMap(it) },
      groupId = groupId,
    )
  }

  /**
   * Explicitly unlinks a supplier from a raw material, clears supplier metadata on the material and
   * matching purchase lots, and reverses linked payable balances/transactions.
   */
  suspend fun unlinkSupplierFromMaterial(
    materialId: String,
    reverseTransactions: Boolean = true,
  ): Int {
    val now = epochMillis()
    val mat = dao.getAllRawMaterials().firstOrNull { !it.isDeleted && it.id == materialId }
      ?: throw IllegalStateException("Material not found.")
    val oldSupplierId = mat.supplierId?.takeIf { it.isNotBlank() } ?: return 0
    val groupId = SarimUuid.generateUUID("${SarimUuid.PREFIX_GRP}_unlink", tsMs = now)
    var reversedCount = 0

    // Gather lots & initial remaining payable BEFORE reverting transactions mutates lot.totalPayable.
    val linkedLots = dao.getAllPurchases().filter { !it.isDeleted && it.materialId == materialId && it.supplierId == oldSupplierId }
    val linkedLotIds = linkedLots.map { it.id }.toSet()
    val initialLotPayableSum = linkedLots.sumOf { it.totalPayable.coerceAtLeast(0.0) }

    // 1. Reverse & soft-delete explicit payable PaymentTransaction records linked to this material/lots + supplier
    val linkedPayables = dao.getAllPaymentTransactions().filter { tx ->
      !tx.isDeleted && tx.isPayable && tx.entityId == oldSupplierId &&
        SarimLinkEngine.txMaterialIds(tx).any { it == materialId || it in linkedLotIds }
    }
    var txRevertedAmount = 0.0
    if (reverseTransactions) {
      linkedPayables.forEach { tx ->
        txRevertedAmount += if (tx.type == "PAYMENT_IN") tx.amount else -tx.amount
        revertPaymentTransactionEffects(tx, now, unlinkSupplierTargets = false)
        tx.ledgerId?.takeIf { it.isNotBlank() }?.let { lid ->
          softDeleteLedgerByIdWithTombstone(lid, now, groupId = groupId)
        }
        dao.softDeletePaymentTransaction(tx.id, now)
        enqueueOutboxDelete(
          collection = SarimFirestoreSchema.COL_TRANSACTIONS,
          docId = tx.id,
          title = "${tx.type}: ${tx.entityOrExpenseName}",
          subtitle = tx.description,
          amountText = "${tx.amount}",
          snapshotMap = SarimFirestoreSchema.transactionToMap(tx),
          groupId = groupId,
        )
        reversedCount++
      }
    }

    // 2. Unlink matching purchase lots
    linkedLots.forEach { lot ->
      val clearedLot = lot.copy(
        supplierMode = "NONE",
        supplierId = null,
        supplierName = null,
        totalPayable = 0.0,
        paymentStatus = "pending",
        syncPending = true,
        updatedAt = now,
      )
      dao.upsertPurchase(clearedLot)
      enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, clearedLot.id, SarimFirestoreSchema.purchaseLotToMap(clearedLot))
      reversedCount++
    }

    // 3. Reconcile supplier entity balance if lots carried direct payable beyond any linked payables
    val remainingLotBalanceToReverse = (initialLotPayableSum - txRevertedAmount.coerceAtLeast(0.0)).coerceAtLeast(0.0)
    if (reverseTransactions && remainingLotBalanceToReverse > 0.001) {
      dao.getAllPaymentEntities().firstOrNull { !it.isDeleted && it.id == oldSupplierId }?.let { sup ->
        val updatedSup = sup.copy(
          currentBalance = sup.currentBalance - remainingLotBalanceToReverse,
          syncPending = true,
          updatedAt = now,
        )
        dao.upsertPaymentEntity(updatedSup)
        enqueueOutboxSet(SarimFirestoreSchema.COL_ENTITIES, updatedSup.id, SarimFirestoreSchema.entityToMap(updatedSup))
      }
    }

    // 4. Clear supplier link on the raw material and reset payable status
    val updatedMat = mat.copy(
      supplierId = null,
      supplierName = null,
      pendingSupplierAmount = 0.0,
      paymentStatus = "pending",
      syncPending = true,
      updatedAt = now,
    )
    dao.upsertRawMaterial(updatedMat)
    enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, updatedMat.id, SarimFirestoreSchema.materialToMap(updatedMat))
    return reversedCount + 1
  }

  suspend fun saveFormula(
    editingId: String?,
    name: String,
    additionalCost: Double,
    costFactor: Double,
    ingredients: List<FormulaIngredient>,
    actor: String = "Admin",
  ) {
    val now = epochMillis()
    val liveFormulas = dao.getAllFormulas().filter { !it.isDeleted }.associateBy { it.id }
    val existing = editingId?.let { id -> dao.getAllFormulas().firstOrNull { it.id == id && !it.isDeleted } }
    if (editingId != null && existing == null) throw IllegalStateException("This formula no longer exists.")
    // Formula store entry validation, enforced here so no caller can skip it.
    val cleanName = name.trim().replace(Regex("\\s+"), " ")
    if (cleanName.isBlank()) throw IllegalStateException("Enter a formula name")
    if (ingredients.isEmpty()) throw IllegalStateException("Add at least one ingredient with quantity")
    if (!additionalCost.isFinite() || additionalCost < 0.0) throw IllegalStateException("Additional cost cannot be negative.")
    if (!costFactor.isFinite() || costFactor <= 0.0) throw IllegalStateException("Cost factor must be greater than zero.")
    if (ingredients.any { !it.qtyKg.isFinite() || it.qtyKg !in 0.001..1_000_000.0 }) {
      throw IllegalStateException("Each ingredient quantity must be between 0.001 and 1,000,000 kg.")
    }
    liveFormulas.values
      .firstOrNull { it.id != existing?.id && it.name.trim().replace(Regex("\\s+"), " ").equals(cleanName, ignoreCase = true) }
      ?.let { dup -> throw IllegalStateException("A formula named \"${dup.name}\" already exists. Choose a different name or edit that formula.") }
    val engineFormulas = FormulaCalculator.engineFormulas(liveFormulas)
    ingredients.filter { it.refType.equals("FORMULA", ignoreCase = true) }.forEach { link ->
      if (liveFormulas[link.refId] == null) {
        throw IllegalStateException("Linked formula ${link.refName.ifBlank { "(unknown)" }} no longer exists.")
      }
      if (existing != null && !SarimFormulaEngine.canLink(engineFormulas, existing.id, link.refId)) {
        throw IllegalStateException("Cannot link ${link.refName}: it already uses this formula, which would create a loop.")
      }
    }
    val nextHistoryJson = if (existing == null) "[]" else {
      val changes = formulaEditChanges(existing, cleanName.uppercase(), additionalCost, costFactor, ingredients)
      // Ingredient lines are always recorded (changed or not) so each entry shows the full recipe; only a real change adds an entry.
      if (changes.none { it.from != it.to }) existing.editHistoryJson else {
        val history = JsonCodecs.decodeEditHistory(existing.editHistoryJson).toMutableList()
        history.add(0, EditHistoryEntry(now, "Edited formula ${cleanName.uppercase()}", by = actor, changes = changes))
        JsonCodecs.encodeEditHistory(history.take(100))
      }
    }
    val savedFormula = (existing ?: FormulaEntity(name = cleanName)).copy(
      name = cleanName.uppercase(),
      additionalCostPerUnit = additionalCost,
      costAdjustmentFactor = costFactor,
      ingredientsJson = JsonCodecs.encodeIngredients(ingredients),
      editHistoryJson = nextHistoryJson,
      syncPending = true,
      updatedAt = now,
    )
    dao.upsertFormula(savedFormula)
    touchRecycleOnUpsert(SarimFirestoreSchema.COL_FORMULAS, savedFormula.id, now)
    touchTimestampKey("formulas_timestamp", SarimFirestoreSchema.COL_FORMULAS, now)
  }

  /**
   * The edit-history lines for one formula save: name / cost / factor only when they changed, plus EVERY ingredient
   * line of the saved recipe (unchanged ones have the same from and to), followed by ingredients that were removed.
   */
  private fun formulaEditChanges(
    existing: FormulaEntity,
    newName: String,
    additionalCost: Double,
    costFactor: Double,
    ingredients: List<FormulaIngredient>,
  ): List<com.example.data.model.EditHistoryChange> {
    fun num(v: Double) = if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()
    val oldIngs = JsonCodecs.decodeIngredients(existing.ingredientsJson)
    fun key(i: FormulaIngredient) = "${i.refType}:${i.refId}"
    val oldBy = oldIngs.associateBy { key(it) }
    val newBy = ingredients.associateBy { key(it) }
    val core = SarimLinkEngine.buildEditDiffs(
      listOf(
        QuadrupleDiff("name", "Name", existing.name, newName),
        QuadrupleDiff("additionalCost", "Additional cost / unit", num(existing.additionalCostPerUnit), num(additionalCost)),
        QuadrupleDiff("factor", "Cost factor", num(existing.costAdjustmentFactor), num(costFactor)),
      )
    )
    val lines = (ingredients.map { key(it) } + oldIngs.map { key(it) }).distinct().map { k ->
      val o = oldBy[k]
      val n = newBy[k]
      com.example.data.model.EditHistoryChange(
        fieldKey = "ingredient:$k",
        label = (n ?: o)!!.refName.ifBlank { "Ingredient" },
        from = o?.let { "${num(it.qtyKg)} kg" } ?: "—",
        to = n?.let { "${num(it.qtyKg)} kg" } ?: "Removed",
      )
    }
    return core + lines
  }

  suspend fun deleteFormulaEditHistoryEntry(formulaId: String, index: Int, expected: EditHistoryEntry? = null): Boolean {
    val now = epochMillis()
    val existing = dao.getAllFormulas().firstOrNull { it.id == formulaId && !it.isDeleted }
      ?: throw IllegalStateException("This formula no longer exists.")
    val history = JsonCodecs.decodeEditHistory(existing.editHistoryJson).toMutableList()
    history.removeAt(resolveHistoryIndex(history, index, expected))
    dao.upsertFormula(existing.copy(editHistoryJson = JsonCodecs.encodeEditHistory(history), syncPending = true, updatedAt = now))
    touchTimestampKey("formulas_timestamp", SarimFirestoreSchema.COL_FORMULAS, now)
    return true
  }

  suspend fun deleteFormula(id: String) {
    val now = epochMillis()
    val f = dao.getAllFormulas().firstOrNull { it.id == id }
    if (f?.isDeleted == true) return
    if (f != null) {
      SarimLinkEngine.getFormulaDeleteBlockReason(
        formula = f,
        stores = dao.getAllStores(),
        formulas = dao.getAllFormulas(),
      )?.let { msg -> throw IllegalStateException(msg) }
    }
    val childCalcs = dao.getAllMixCalcs().filter { !it.isDeleted && it.formulaId == id }
    val groupId = if (childCalcs.isNotEmpty()) SarimUuid.generateUUID("${SarimUuid.PREFIX_GRP}_fml", tsMs = now) else null
    childCalcs.forEach { mc ->
      dao.softDeleteMixCalc(mc.id, now)
      recordSingletonDeletion(
        collection = SarimFirestoreSchema.COL_FORMULAS,
        docId = mc.id,
        title = "Mix Calc: ${mc.name}",
        subtitle = mc.formulaName,
        amountText = mc.summaryText,
        snapshotMap = linkedMapOf<String, Any?>(
          "id" to mc.id,
          "kind" to mc.kind,
          "name" to mc.name,
          "formulaId" to mc.formulaId,
          "unit" to mc.unit,
          "mode" to mc.mode,
          "inputValue" to mc.inputValue,
        ),
        groupId = groupId,
        recordType = "saved_mix_calcs",
      )
    }
    dao.softDeleteFormula(id, now)
    val snapshot = f?.let {
      linkedMapOf<String, Any?>(
        "id" to it.id,
        "name" to it.name,
        "additionalCost" to it.additionalCostPerUnit,
        "factor" to it.costAdjustmentFactor,
        "unitsAvailable" to it.unitsAvailable,
        "unitsUsed" to it.unitsUsed,
      )
    }
    recordSingletonDeletion(
      collection = SarimFirestoreSchema.COL_FORMULAS,
      docId = id,
      title = f?.name ?: "Formula",
      subtitle = "${f?.unitsAvailable ?: 0.0} units",
      amountText = "${f?.additionalCostPerUnit ?: 0.0}",
      snapshotMap = snapshot,
      groupId = groupId,
    )
  }

  private fun missingMaterialName(matId: String, root: FormulaEntity, formulas: Collection<FormulaEntity>): String {
    for (f in listOf(root) + formulas) {
      JsonCodecs.decodeIngredients(f.ingredientsJson)
        .firstOrNull { it.refId == matId && it.refName.isNotBlank() && !com.example.util.SarimDisplayNames.looksLikeId(it.refName) }
        ?.let { return it.refName.trim() }
    }
    return "an unnamed material"
  }

  suspend fun saveFactoryBatch(
    dateEpoch: Long,
    formula: FormulaEntity,
    units: Double,
    editingId: String? = null,
  ) {
    val now = epochMillis()
    val existing = editingId?.let { id -> dao.getAllFactoryBatches().firstOrNull { it.id == id && !it.isDeleted } }
    // The screen's copy can be stale after a sync or a delete on another device: never silently re-create the batch.
    if (editingId != null && existing == null) throw IllegalStateException("This batch no longer exists.")
    if (existing != null && com.example.data.backup.YearCloseMerge.isMergedId(existing.id)) {
      throw IllegalStateException("This batch cannot be edited.")
    }

    // Whole units only, and a used batch can't be updated.
    if (SarimFormat.isFutureDate(dateEpoch)) throw IllegalStateException("Date cannot be in the future.")
    if (units <= 0.0) throw IllegalStateException("Invalid units")
    if (units != kotlin.math.floor(units)) throw IllegalStateException("Units must be a whole number.")
    if (existing != null) {
      SarimLinkEngine.getFactoryBatchUsedBlockReason(existing, dao.getAllFactoryBatches().filter { !it.isDeleted }, dao.getAllProductionEntries(), "update")
        ?.let { throw IllegalStateException(it) }
    }

    // Validate before any DB mutation so failed checks leave stocks & formulas untouched
    val allFormulasInit = dao.getAllFormulas().filter { !it.isDeleted }.associateBy { it.id }.toMutableMap()
    val allMaterialsInit = dao.getAllRawMaterials().filter { !it.isDeleted }.associateBy { it.id }.toMutableMap()
    if (existing != null) {
      val oldFormula = allFormulasInit[existing.formulaId]
      // The pool after the edit (same formula: +new −old units; other formula: −old units) can't go negative.
      if (oldFormula != null) {
        val delta = if (oldFormula.id == formula.id) units - existing.unitsProduced else -existing.unitsProduced
        if (oldFormula.unitsAvailable + delta < -1e-9) {
          throw IllegalStateException(
            "Cannot change this batch: its units are already used in manufacturing entries. Delete or reduce those first.",
          )
        }
      }
      val oldMatsUsed = JsonCodecs.decodeFormulaMaterialsUsed(existing.materialsUsedJson)
      if (oldMatsUsed.isNotEmpty()) {
        oldMatsUsed.forEach { used ->
          allMaterialsInit[used.id]?.let { mat ->
            allMaterialsInit[mat.id] = mat.copy(stockKg = mat.stockKg + used.quantity)
          }
        }
      } else if (oldFormula != null) {
        val flatOld = FormulaCalculator.flattenRawMaterials(oldFormula, existing.unitsProduced, allFormulasInit, allMaterialsInit)
        flatOld.forEach { (matId, kgUsed) ->
          allMaterialsInit[matId]?.let { mat ->
            allMaterialsInit[mat.id] = mat.copy(stockKg = mat.stockKg + kgUsed)
          }
        }
      }
      if (oldFormula != null) {
        allFormulasInit[oldFormula.id] = oldFormula.copy(
          unitsAvailable = (oldFormula.unitsAvailable - existing.unitsProduced).coerceAtLeast(0.0),
        )
      }
    }

    val targetFormulaCheck = allFormulasInit[formula.id] ?: throw IllegalStateException("Selected formula not found.")
    val flatRawCheck = FormulaCalculator.flattenRawMaterials(targetFormulaCheck, units, allFormulasInit, allMaterialsInit)
    if (flatRawCheck.isEmpty()) {
      throw IllegalStateException("No formula configured for this store. Assign a formula to it in Store Manager first.")
    }
    val notInInventory = flatRawCheck.keys.filter { allMaterialsInit[it] == null }
    if (notInInventory.isNotEmpty()) {
      val names = notInInventory.joinToString(", ") { "\"${missingMaterialName(it, targetFormulaCheck, allFormulasInit.values)}\"" }
      throw IllegalStateException(
        "Cannot produce: $names ${if (notInInventory.size == 1) "is" else "are"} not in Raw Material Inventory. " +
          "Add ${if (notInInventory.size == 1) "it" else "them"} with the Add Raw Material button first."
      )
    }
    val shortages = flatRawCheck.mapNotNull { (matId, kgUsed) ->
      val mat = allMaterialsInit.getValue(matId)
      if (mat.stockKg + 1e-6 < kgUsed) Triple(mat.name, mat.stockKg, kgUsed) else null
    }
    SarimLinkEngine.factoryShortageMessage(shortages)?.let { throw IllegalStateException(it) }

    // All checks passed — apply reversals (if edit) & new deductions
    if (existing != null) {
      val priorFormulas = dao.getAllFormulas().filter { !it.isDeleted }.associateBy { it.id }
      val oldFormula = priorFormulas[existing.formulaId]
      val priorMats = dao.getAllRawMaterials().filter { !it.isDeleted }.associateBy { it.id }
      val oldMatsUsed = JsonCodecs.decodeFormulaMaterialsUsed(existing.materialsUsedJson)
      if (oldMatsUsed.isNotEmpty()) {
        oldMatsUsed.forEach { used ->
          priorMats[used.id]?.let { mat ->
            val restored = mat.copy(stockKg = mat.stockKg + used.quantity, syncPending = true, updatedAt = now)
            dao.upsertRawMaterial(restored)
            enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, restored.id, SarimFirestoreSchema.materialToMap(restored))
          }
        }
      } else if (oldFormula != null) {
        val flatOld = FormulaCalculator.flattenRawMaterials(oldFormula, existing.unitsProduced, priorFormulas, priorMats)
        flatOld.forEach { (matId, kgUsed) ->
          priorMats[matId]?.let { mat ->
            val restored = mat.copy(stockKg = mat.stockKg + kgUsed, syncPending = true, updatedAt = now)
            dao.upsertRawMaterial(restored)
            enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, restored.id, SarimFirestoreSchema.materialToMap(restored))
          }
        }
      }
      if (oldFormula != null) {
        dao.upsertFormula(
          oldFormula.copy(
            unitsAvailable = (oldFormula.unitsAvailable - existing.unitsProduced).coerceAtLeast(0.0),
            syncPending = true,
            updatedAt = now,
          )
        )
      }
    }

    val allFormulas = dao.getAllFormulas().filter { !it.isDeleted }.associateBy { it.id }
    val allMaterials = dao.getAllRawMaterials().filter { !it.isDeleted }.associateBy { it.id }
    val targetFormula = allFormulas[formula.id] ?: formula
    val summary = FormulaCalculator.computeFormulaSummary(targetFormula, allFormulas, allMaterials)
    val flatRaw = FormulaCalculator.flattenRawMaterials(targetFormula, units, allFormulas, allMaterials)
    var rawUsedKg = 0.0
    val matsUsedList = mutableListOf<JsonCodecs.FormulaMaterialUsed>()
    flatRaw.forEach { (matId, kgUsed) ->
      rawUsedKg += kgUsed
      val mat = allMaterials[matId]
      matsUsedList += JsonCodecs.FormulaMaterialUsed(
        id = matId,
        name = mat?.name ?: matId,
        quantity = kgUsed,
        // The material's per-kg cost is stored here (`inventoryItem.cost`), not the line total.
        cost = mat?.avgCostPerKg ?: 0.0,
      )
      if (mat != null) {
        val updated = mat.copy(
          stockKg = (mat.stockKg - kgUsed).coerceAtLeast(0.0),
          syncPending = true,
          updatedAt = now,
        )
        dao.upsertRawMaterial(updated)
        enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, updated.id, SarimFirestoreSchema.materialToMap(updated))
      }
    }

    // The formula's additional cost is the FLATTENED additional cost (own + linked sub-formulas), the same figure
    // costPerUnit is built from; using only the formula's own cost made totalCost != costPerUnit * units.
    val additionalTotal = (summary.totalCostPerUnit - summary.rawMaterialCostPerUnit) * units
    val materialsTotal = summary.rawMaterialCostPerUnit * units
    val totalCost = materialsTotal + additionalTotal
    val outputKg = summary.unitWeightKg * units

    dao.upsertFormula(
      targetFormula.copy(
        unitsAvailable = targetFormula.unitsAvailable + units,
        syncPending = true,
        updatedAt = now,
      )
    )
    touchTimestampKey("formulas_timestamp", SarimFirestoreSchema.COL_FORMULAS, now)

    // The edit form shows the batch's date; left alone the batch keeps its date and time, changed on purpose it moves
    // to the picked day at the same time of day.
    val batchEpoch = when {
      existing == null -> dateEpoch
      SarimFormat.dateInput(dateEpoch) == existing.dateStr.ifBlank { SarimFormat.dateInput(existing.dateEpoch) } -> existing.dateEpoch
      else -> SarimLinkEngine.moveToDay(existing.dateEpoch, dateEpoch)
    }
    val batch = FactoryBatchEntity(
      id = existing?.id ?: SarimUuid.generateUUID(SarimUuid.PREFIX_FPROD, tsMs = now),
      dateEpoch = batchEpoch,
      formulaId = targetFormula.id,
      formulaName = targetFormula.name,
      // Batches carry the store that uses the formula (`currentFactoryEntryStore`); its pool needs it.
      // Keep the old store only while the formula is unchanged; a new formula belongs to the store that uses it.
      store = existing?.store?.takeIf { it.isNotBlank() && existing.formulaId == targetFormula.id }
        ?: dao.getAllStores().firstOrNull { !it.isDeleted && it.formulaId == targetFormula.id }?.storeKey.orEmpty(),
      unitsProduced = units,
      rawUsedKg = rawUsedKg,
      outputKg = outputKg,
      materialsCost = materialsTotal,
      additionalCost = additionalTotal,
      totalCost = totalCost,
      costPerUnit = summary.totalCostPerUnit,
      dateStr = SarimFormat.dateInput(batchEpoch),
      timeStr = existing?.timeStr?.takeIf { it.isNotBlank() } ?: SarimFormat.formatTime(now),
      materialsUsedJson = JsonCodecs.encodeFormulaMaterialsUsed(matsUsedList),
      createdAt = existing?.createdAt ?: now,
      updatedAt = now,
    )
    dao.upsertFactoryBatch(batch)
    enqueueOutboxSet(SarimFirestoreSchema.COL_FACTORY, batch.id, SarimFirestoreSchema.factoryBatchToMap(batch))
  }

  suspend fun deleteFactoryBatch(id: String) {
    val now = epochMillis()
    val batch = dao.getAllFactoryBatches().firstOrNull { it.id == id } ?: return
    val allMats = dao.getAllRawMaterials().filter { !it.isDeleted }.associateBy { it.id }
    val allFormulas = dao.getAllFormulas().filter { !it.isDeleted }.associateBy { it.id }

    SarimLinkEngine.getFactoryBatchDeleteBlockReason(
      batch = batch,
      formula = allFormulas[batch.formulaId],
      factoryBatches = dao.getAllFactoryBatches(),
      production = dao.getAllProductionEntries(),
    )?.let { msg -> throw IllegalStateException(msg) }

    val matsUsed = JsonCodecs.decodeFormulaMaterialsUsed(batch.materialsUsedJson)
    if (matsUsed.isNotEmpty()) {
      matsUsed.forEach { used ->
        allMats[used.id]?.let { mat ->
          val updated = mat.copy(stockKg = mat.stockKg + used.quantity, syncPending = true, updatedAt = now)
          dao.upsertRawMaterial(updated)
          enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, updated.id, SarimFirestoreSchema.materialToMap(updated))
        }
      }
    } else {
      allFormulas[batch.formulaId]?.let { formula ->
        val flatRaw = FormulaCalculator.flattenRawMaterials(formula, batch.unitsProduced, allFormulas, allMats)
        flatRaw.forEach { (matId, kgUsed) ->
          allMats[matId]?.let { mat ->
            val updated = mat.copy(stockKg = mat.stockKg + kgUsed, syncPending = true, updatedAt = now)
            dao.upsertRawMaterial(updated)
            enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, updated.id, SarimFirestoreSchema.materialToMap(updated))
          }
        }
      }
    }

    allFormulas[batch.formulaId]?.let { formula ->
      dao.upsertFormula(
        formula.copy(
          unitsAvailable = (formula.unitsAvailable - batch.unitsProduced).coerceAtLeast(0.0),
          syncPending = true,
          updatedAt = now,
        )
      )
      touchTimestampKey("formulas_timestamp", SarimFirestoreSchema.COL_FORMULAS, now)
    }

    dao.softDeleteFactoryBatch(id, now)
    enqueueOutboxDelete(
      collection = SarimFirestoreSchema.COL_FACTORY,
      docId = id,
      title = "Factory Batch: ${batch.formulaName}",
      subtitle = "${batch.unitsProduced} units · ${batch.outputKg} kg",
      amountText = "${batch.totalCost}",
      snapshotMap = SarimFirestoreSchema.factoryBatchToMap(batch),
    )
  }

  private suspend fun syncCustomerOldDebtTransaction(
    cust: CustomerEntity,
    oldName: String?,
    now: Long,
    oldDebitChanged: Boolean = true,
    nameOrPhoneChanged: Boolean = true,
  ) {
    val col = if (cust.isRepCustomer) SarimFirestoreSchema.COL_REP else SarimFirestoreSchema.COL_SALES
    val existingOld = dao.getAllSales().firstOrNull {
      !it.isDeleted && (it.mode == "OLD_DEBT" || it.transactionType == "OLD_DEBT") &&
        (it.customerId == cust.id || (it.isRepSale == cust.isRepCustomer && (it.customerName.equals(cust.name, true) || (oldName != null && it.customerName.equals(oldName, true)))))
    }
    if (!oldDebitChanged && existingOld == null) return
    if (cust.oldDebit > 0.001) {
      if (existingOld != null && !oldDebitChanged) {
        val partyNeedsUpdate = nameOrPhoneChanged ||
          existingOld.customerId != cust.id ||
          existingOld.customerName != cust.name ||
          existingOld.customerPhone != cust.phone
        if (partyNeedsUpdate) {
          val nameDiff = existingOld.customerName != cust.name
          val phoneDiff = existingOld.customerPhone != cust.phone
          val updatedOld = existingOld.copy(
            customerId = cust.id,
            customerName = cust.name,
            customerPhone = cust.phone,
            syncPending = true,
            updatedAt = now,
          )
          dao.upsertSale(updatedOld)
          if (nameDiff || phoneDiff) {
            enqueueOutboxPatch(
              col,
              updatedOld.id,
              SarimFirestoreSchema.salePartyPatchMap(
                id = updatedOld.id,
                updatedAt = now,
                customerName = cust.name.takeIf { nameDiff },
                customerPhone = cust.phone.takeIf { phoneDiff },
              ),
            )
          }
        }
        return
      }
      val partial = existingOld?.partialPaymentReceived ?: 0.0
      val nextCreditReceived = partial >= cust.oldDebit - 0.01
      val tx = if (existingOld != null) {
        existingOld.copy(
          customerId = cust.id,
          customerName = cust.name,
          customerPhone = cust.phone,
          totalValue = cust.oldDebit,
          balanceAfter = cust.currentCredit,
          creditReceived = nextCreditReceived,
          syncPending = true,
          updatedAt = now,
        )
      } else {
        SaleTransactionEntity(
          id = SarimUuid.generateUUID(SarimUuid.PREFIX_OLD_DEBT, tsMs = now),
          dateEpoch = cust.createdAt,
          mode = "OLD_DEBT",
          customerId = cust.id,
          customerName = cust.name,
          repName = if (cust.isRepCustomer) cust.repName.ifBlank { "Direct" } else "ADMIN",
          storeKey = "",
          storeName = "",
          quantityKg = 0.0,
          pricePerKg = 0.0,
          totalValue = cust.oldDebit,
          totalCost = 0.0,
          profit = 0.0,
          paymentType = "CREDIT",
          amountReceived = 0.0,
          balanceAfter = cust.currentCredit,
          addToLedger = false,
          isRepSale = cust.isRepCustomer,
          dateStr = SarimFormat.dateInput(cust.createdAt),
          timeStr = SarimFormat.formatTime(cust.createdAt),
          customerPhone = cust.phone,
          creditReceived = nextCreditReceived,
          isCollection = false,
          notes = "Previous balance",
          transactionType = "OLD_DEBT",
          affectsInventory = false,
          partialPaymentReceived = partial,
          collectionAllocsJson = "[]",
          syncPending = true,
          createdAt = cust.createdAt,
          updatedAt = now,
        )
      }
      dao.upsertSale(tx)
      if (existingOld == null) {
        enqueueOutboxSet(col, tx.id, SarimFirestoreSchema.saleToMap(tx))
      } else {
        val patch = linkedMapOf<String, Any?>(
          "id" to tx.id,
          "updatedAt" to now,
          "syncedAt" to SarimFirestoreSchema.isoUtc(now),
        )
        // Only what changed: re-sending an unchanged amount would still overwrite a newer value written elsewhere.
        if (kotlin.math.abs(existingOld.totalValue - tx.totalValue) > 0.001) patch["totalValue"] = tx.totalValue
        if (existingOld.creditReceived != tx.creditReceived) patch["creditReceived"] = tx.creditReceived
        if (existingOld.customerName != tx.customerName) patch["customerName"] = tx.customerName
        if (existingOld.customerPhone != tx.customerPhone) patch["customerPhone"] = tx.customerPhone
        enqueueOutboxPatch(col, tx.id, patch, if (existingOld.syncPending) ({ SarimFirestoreSchema.saleToMap(tx) }) else null)
      }
    } else if (existingOld != null && oldDebitChanged) {
      dao.softDeleteSale(existingOld.id, now)
      enqueueOutboxDelete(
        collection = col,
        docId = existingOld.id,
        title = "Old Debt: ${cust.name}",
        subtitle = "Previous balance cleared",
        amountText = "${existingOld.totalValue}",
        snapshotMap = SarimFirestoreSchema.saleToMap(existingOld),
      )
    }
  }

  suspend fun saveCustomer(
    editingId: String?,
    name: String,
    phone: String,
    address: String,
    oldDebit: Double,
    customSalePrice: Double?,
    ledgerPage: String,
    photoUri: String,
    isRepCustomer: Boolean,
    repName: String,
    actor: String = "Admin",
    locationConfirmed: Boolean? = null,
  ): CustomerEntity {
    val now = epochMillis()
    val existing = editingId?.let { id -> dao.getAllCustomers().firstOrNull { it.id == id } }
    val cleanName = name.trim()
    val cleanPhone = phone.trim()
    val cleanAddress = address.trim()
    val cleanPage = ledgerPage.trim().take(12)
    val cleanRep = repName.trim()
    val cleanPhoto = photoUri.trim()

    if (existing == null) {
      val resolvedConfirmed = locationConfirmed ?: false
      val entity = CustomerEntity(
        id = SarimUuid.generateUUID(if (isRepCustomer) SarimUuid.PREFIX_REP_CUST else SarimUuid.PREFIX_CUST, tsMs = now),
        name = cleanName,
        phone = cleanPhone,
        address = cleanAddress,
        oldDebit = oldDebit,
        customSalePrice = customSalePrice,
        ledgerPage = cleanPage,
        photoUri = cleanPhoto,
        isRepCustomer = isRepCustomer,
        repName = cleanRep,
        locationConfirmed = resolvedConfirmed,
        currentCredit = oldDebit,
        editHistoryJson = "[]",
        syncPending = true,
        createdAt = now,
        updatedAt = now,
      )
      dao.upsertCustomer(entity)
      val targetCol = if (isRepCustomer) SarimFirestoreSchema.COL_CLIENTS else SarimFirestoreSchema.COL_CUSTOMERS
      enqueueOutboxSet(targetCol, entity.id, SarimFirestoreSchema.customerToMap(entity))
      syncCustomerOldDebtTransaction(entity, null, now, oldDebitChanged = oldDebit > 0.001, nameOrPhoneChanged = false)
      val pKey = customerPhotoKey(entity)
      if (cleanPhoto.isNotBlank()) {
        upsertPhotoKey(pKey, cleanPhoto, now)
      }
      return entity
    }

    val nameChanged = cleanName != existing.name.trim()
    val nameKeyChanged = !existing.name.trim().equals(cleanName, ignoreCase = true)
    val phoneChanged = cleanPhone != existing.phone.trim()
    val addressChanged = cleanAddress != existing.address.trim()
    val oldDebitChanged = kotlin.math.abs(oldDebit - existing.oldDebit) > 0.001
    val prevPrice = existing.customSalePrice
    val customPriceChanged = when {
      customSalePrice == null && prevPrice == null -> false
      customSalePrice == null || prevPrice == null -> true
      else -> kotlin.math.abs(customSalePrice - prevPrice) > 0.001
    }
    val ledgerPageChanged = cleanPage != existing.ledgerPage.trim()
    val repNameChanged = cleanRep != existing.repName.trim()
    val isRepChanged = isRepCustomer != existing.isRepCustomer
    val photoChanged = cleanPhoto != existing.photoUri.trim()
    val resolvedConfirmed = locationConfirmed ?: when {
      addressChanged && !cleanAddress.startsWith("GPS:", ignoreCase = true) -> false
      else -> existing.locationConfirmed
    }
    val locationConfirmedChanged = resolvedConfirmed != existing.locationConfirmed

    val anyChanged = nameChanged || phoneChanged || addressChanged || oldDebitChanged ||
      customPriceChanged || ledgerPageChanged || repNameChanged || isRepChanged ||
      photoChanged || locationConfirmedChanged
    if (!anyChanged) return existing

    if (oldDebitChanged) {
      // The opening balance cannot drop below what was already collected against it.
      val oldDebtTx = dao.getAllSales().firstOrNull {
        !it.isDeleted && (it.mode == "OLD_DEBT" || it.transactionType == "OLD_DEBT") &&
          (it.customerId == existing.id || (it.isRepSale == existing.isRepCustomer && it.customerName.equals(existing.name, true)))
      }
      SarimLinkEngine.getOldDebtEditIssue(oldDebit, oldDebtTx?.partialPaymentReceived ?: 0.0)?.let { throw IllegalStateException(it) }
    }

    val history = JsonCodecs.decodeEditHistory(existing.editHistoryJson).toMutableList()
    val changes = SarimLinkEngine.buildEditDiffs(
      listOfNotNull(
        if (nameChanged) QuadrupleDiff("name", "Name", existing.name, cleanName) else null,
        if (phoneChanged) QuadrupleDiff("phone", "Phone", existing.phone, cleanPhone) else null,
        if (addressChanged) QuadrupleDiff("address", "Address", existing.address, cleanAddress) else null,
        if (oldDebitChanged) QuadrupleDiff("oldDebit", "Old Debit", existing.oldDebit.toString(), oldDebit.toString()) else null,
        if (customPriceChanged) QuadrupleDiff("customSalePrice", "Custom Rate", existing.customSalePrice?.toString() ?: "Default", customSalePrice?.toString() ?: "Default") else null,
        if (ledgerPageChanged) QuadrupleDiff("ledgerPage", "Ledger Page", existing.ledgerPage, cleanPage) else null,
        if (repNameChanged) QuadrupleDiff("repName", "Rep", existing.repName, cleanRep) else null,
        if (photoChanged) QuadrupleDiff(
          "photo",
          "Photo",
          if (existing.photoUri.isBlank()) "None" else "Set",
          if (cleanPhoto.isBlank()) "Removed" else "Updated",
        ) else null,
      )
    )
    val summaryText = if (changes.isNotEmpty()) {
      "Updated details for $cleanName"
    } else {
      "Updated profile for $cleanName"
    }
    history.add(0, EditHistoryEntry(now, summaryText, by = actor, changes = changes))
    val nextHistoryJson = JsonCodecs.encodeEditHistory(history.take(100))

    val oldPKey = customerPhotoKey(existing)
    val tentativeEntity = existing.copy(
      name = if (nameChanged) cleanName else existing.name,
      phone = if (phoneChanged) cleanPhone else existing.phone,
      address = if (addressChanged) cleanAddress else existing.address,
      oldDebit = if (oldDebitChanged) oldDebit else existing.oldDebit,
      customSalePrice = if (customPriceChanged) customSalePrice else existing.customSalePrice,
      ledgerPage = if (ledgerPageChanged) cleanPage else existing.ledgerPage,
      photoUri = if (photoChanged) cleanPhoto else existing.photoUri,
      isRepCustomer = if (isRepChanged) isRepCustomer else existing.isRepCustomer,
      repName = if (repNameChanged) cleanRep else existing.repName,
      locationConfirmed = if (locationConfirmedChanged) resolvedConfirmed else existing.locationConfirmed,
      currentCredit = if (oldDebitChanged) existing.currentCredit + (oldDebit - existing.oldDebit) else existing.currentCredit,
      editHistoryJson = nextHistoryJson,
      syncPending = true,
      updatedAt = now,
    )
    val newPKey = customerPhotoKey(tentativeEntity)
    val entity = if (!photoChanged && oldPKey != newPKey && existing.photoUri.trim() == oldPKey) {
      tentativeEntity.copy(photoUri = newPKey)
    } else {
      tentativeEntity
    }

    dao.upsertCustomer(entity)
    val targetCol = if (entity.isRepCustomer) SarimFirestoreSchema.COL_CLIENTS else SarimFirestoreSchema.COL_CUSTOMERS
    val patchMap = SarimFirestoreSchema.customerPartialPatchMap(
      id = entity.id,
      updatedAt = now,
      name = entity.name.takeIf { nameChanged },
      phone = entity.phone.takeIf { phoneChanged },
      address = entity.address.takeIf { addressChanged },
      oldDebit = entity.oldDebit.takeIf { oldDebitChanged },
      currentCredit = entity.currentCredit.takeIf { oldDebitChanged },
      includeCustomSalePrice = customPriceChanged,
      customSalePrice = entity.customSalePrice,
      ledgerPage = entity.ledgerPage.takeIf { ledgerPageChanged },
      includeSalesRep = (repNameChanged || isRepChanged),
      salesRep = if (entity.isRepCustomer) entity.repName else null,
      locationConfirmed = entity.locationConfirmed.takeIf { locationConfirmedChanged },
      editHistoryJson = nextHistoryJson,
    )
    enqueueOutboxPatch(targetCol, entity.id, patchMap, if (existing.syncPending) ({ SarimFirestoreSchema.customerToMap(entity) }) else null)

    if (nameChanged || phoneChanged) {
      val saleCol = if (entity.isRepCustomer) SarimFirestoreSchema.COL_REP else SarimFirestoreSchema.COL_SALES
      var touchedLedger = false
      dao.getAllSales().filter {
        !it.isDeleted && it.isRepSale == entity.isRepCustomer &&
          it.mode != "OLD_DEBT" && it.transactionType != "OLD_DEBT" &&
          (it.customerId == entity.id || it.customerName.equals(existing.name, true))
      }.forEach { s ->
        val nextTxName = if (nameChanged) entity.name else s.customerName
        val nextTxPhone = if (phoneChanged) entity.phone else s.customerPhone
        val txChanged = s.customerId != entity.id || s.customerName != nextTxName || s.customerPhone != nextTxPhone
        if (txChanged) {
          val nameDiff = s.customerName != nextTxName
          val phoneDiff = s.customerPhone != nextTxPhone
          val updatedTx = s.copy(
            customerId = entity.id,
            customerName = nextTxName,
            customerPhone = nextTxPhone,
            syncPending = true,
            updatedAt = now,
          )
          dao.upsertSale(updatedTx)
          if (nameDiff || phoneDiff) {
            enqueueOutboxPatch(
              saleCol,
              updatedTx.id,
              SarimFirestoreSchema.salePartyPatchMap(
                id = updatedTx.id,
                updatedAt = now,
                customerName = nextTxName.takeIf { nameDiff },
                customerPhone = nextTxPhone.takeIf { phoneDiff },
              ),
              if (s.syncPending) ({ SarimFirestoreSchema.saleToMap(updatedTx) }) else null,
            )
          }
        }
        if (nameKeyChanged || nameChanged) {
          s.ledgerId?.takeIf { it.isNotBlank() }?.let { lid ->
            dao.getAllDailyLedger().firstOrNull { it.id == lid && !it.isDeleted }?.let { led ->
              if (led.party != entity.name) {
                dao.upsertLedgerEntry(led.copy(party = entity.name, updatedAt = now))
                touchedLedger = true
              }
            }
          }
        }
      }
      if (!entity.isRepCustomer && (nameKeyChanged || nameChanged)) {
        dao.getAllDailyLedger().filter {
          !it.isDeleted && it.party.equals(existing.name, true)
        }.forEach { led ->
          val link = JsonCodecs.decodeLedgerLink(led.linkJson)
          if (link?.get("kind") == "customer") {
            val updatedLink = link.toMutableMap().apply { this["name"] = entity.name }
            dao.upsertLedgerEntry(
              led.copy(party = entity.name, linkJson = JsonCodecs.encodeLedgerLink(updatedLink), updatedAt = now)
            )
            touchedLedger = true
          }
        }
      }
      if (touchedLedger) touchTimestampKey("daily_ledger_timestamp", SarimFirestoreSchema.COL_DAILY_LEDGER, now)
    }

    if (oldDebitChanged || nameChanged || phoneChanged) {
      syncCustomerOldDebtTransaction(
        cust = entity,
        oldName = existing.name,
        now = now,
        oldDebitChanged = oldDebitChanged,
        nameOrPhoneChanged = nameChanged || phoneChanged,
      )
    }

    if (photoChanged) {
      if (oldPKey != newPKey) {
        markPhotoDeleted(oldPKey, now)
      }
      if (cleanPhoto.isNotBlank()) {
        upsertPhotoKey(newPKey, cleanPhoto, now)
      } else {
        markPhotoDeleted(newPKey, now)
      }
    } else if (oldPKey != newPKey) {
      val preservedData = cleanPhoto.takeIf { it.isNotBlank() && it != oldPKey } ?: photoData(oldPKey)
      if (!preservedData.isNullOrBlank()) {
        markPhotoDeleted(oldPKey, now)
        upsertPhotoKey(newPKey, preservedData, now)
      } else if (existing.photoUri.isNotBlank()) {
        markPhotoDeleted(oldPKey, now)
      }
    }
    return entity
  }

  suspend fun forgetLedgerParty(partyName: String, now: Long = epochMillis()): Int {
    val clean = partyName.trim()
    if (clean.isBlank()) return 0
    var clearedCount = 0
    dao.getAllDailyLedger().filter {
      !it.isDeleted && it.sourceType == "MANUAL" && it.type != "TRANSFER" && it.party.equals(clean, ignoreCase = true)
    }.forEach { led ->
      dao.upsertLedgerEntry(led.copy(party = "", updatedAt = now))
      clearedCount++
    }
    if (clearedCount > 0) touchTimestampKey("daily_ledger_timestamp", SarimFirestoreSchema.COL_DAILY_LEDGER, now)
    return clearedCount
  }

  suspend fun deleteCustomer(id: String) {
    val now = epochMillis()
    val c = dao.getAllCustomers().firstOrNull { it.id == id }
    if (c?.isDeleted == true) return
    val targetCol = if (c?.isRepCustomer == true) SarimFirestoreSchema.COL_CLIENTS else SarimFirestoreSchema.COL_CUSTOMERS
    val groupId = SarimUuid.generateUUID("${SarimUuid.PREFIX_GRP}_cust", tsMs = now)

    if (c != null) {
      val saleCol = if (c.isRepCustomer) SarimFirestoreSchema.COL_REP else SarimFirestoreSchema.COL_SALES
      val custSales = dao.getAllSales().filter {
        !it.isDeleted && it.isRepSale == c.isRepCustomer &&
          (it.customerId == c.id || it.customerName.equals(c.name, true))
      }
      // Refuse (before changing anything) when a transaction is locked by a
      // Calculator settlement or rep transfer. Linked collections are deleted together, so they don't block.
      val settlementsNow = dao.getAllSettlements()
      custSales.firstNotNullOfOrNull { SarimLinkEngine.getSaleBlockReason(it, settlementsNow, ignoreChildren = true) }
        ?.let { msg -> throw IllegalStateException("Cannot delete \"${c.name}\": $msg") }
      custSales.forEach { s ->
        // Reverse everything the sale did (CHORA stock, linked ledger row, links); the customer record itself is deleted below.
        applySaleReversalOnDeleteOrEdit(s, now, adjustCustomer = false)
        dao.softDeleteSale(s.id, now)
        enqueueOutboxDelete(
          collection = saleCol,
          docId = s.id,
          title = "${s.mode}: ${s.customerName}",
          subtitle = "${s.quantityKg} kg",
          amountText = "${s.totalValue}",
          snapshotMap = SarimFirestoreSchema.saleToMap(s),
          groupId = groupId,
        )
      }
      forgetLedgerParty(c.name, now)
      markPhotoDeleted(customerPhotoKey(c), now)
    }

    dao.softDeleteCustomer(id, now)
    enqueueOutboxDelete(
      collection = targetCol,
      docId = id,
      title = c?.name ?: "Customer",
      subtitle = com.example.util.PhoneNumbers.primary(c?.phone),
      amountText = "",
      snapshotMap = c?.let { SarimFirestoreSchema.customerToMap(it) },
      groupId = groupId,
    )
  }

  private suspend fun applySaleReversalOnDeleteOrEdit(
    sale: SaleTransactionEntity,
    now: Long,
    adjustCustomer: Boolean = true,
    groupId: String? = null,
  ) {
    val saleCol = if (sale.isRepSale) SarimFirestoreSchema.COL_REP else SarimFirestoreSchema.COL_SALES

    // Reverse FIFO child -> parent allocations
    val allocs = JsonCodecs.decodeAllocations(sale.allocationsJson)
    if (allocs.isNotEmpty()) {
      val allSales = dao.getAllSales()
      allocs.forEach { alloc ->
        allSales.firstOrNull { it.id == alloc.saleId && !it.isDeleted }?.let { parent ->
          val newPartial = (parent.partialPaymentReceived - alloc.amount).coerceAtLeast(0.0)
          val stillPaid = newPartial >= parent.totalValue - 0.01
          // Newer collections stay applied; a "full" flag only survives while the sale is still fully paid.
          val newCollAllocs = JsonCodecs.decodeCollectionAllocs(parent.collectionAllocsJson)
            .filter { it.cid != sale.id }
            .map { if (!stillPaid && it.full) it.copy(full = false) else it }
          val updatedParent = parent.copy(
            partialPaymentReceived = newPartial,
            collectionAllocsJson = JsonCodecs.encodeCollectionAllocs(newCollAllocs),
            creditReceived = stillPaid,
            syncPending = true,
            updatedAt = now,
          )
          dao.upsertSale(updatedParent)
          enqueueOutboxSet(saleCol, updatedParent.id, SarimFirestoreSchema.saleToMap(updatedParent))
        }
      }
    }

    // Reverse Customer totals (only when record actually belongs to a registered customer rather than a Rep-linked Admin delivery)
    val isRepLinkedAdmin = SarimLinkEngine.isRepLinkedAdminSale(sale) || sale.isRepReturn
    if (!isRepLinkedAdmin && adjustCustomer) {
      val cashCollected = if (sale.collectedAmount > 0.0) sale.collectedAmount else sale.amountReceived
      dao.getAllCustomers().firstOrNull {
        !it.isDeleted && it.isRepCustomer == sale.isRepSale &&
          (it.id == sale.customerId || it.name.equals(sale.customerName, true))
      }?.let { cust ->
        val creditDelta = when (sale.mode) {
          "SALE" -> if (sale.paymentType == "CREDIT") -sale.totalValue else 0.0
          "COLLECTION" -> cashCollected + sale.expiredValue
          "MONEY_OUT" -> -sale.totalValue.takeIf { it > 0.0 }.let { it ?: cashCollected }
          "OLD_DEBT" -> -sale.totalValue
          else -> 0.0
        }
        val qtyDelta = if (sale.mode == "SALE") -sale.quantityKg else 0.0
        val valDelta = if (sale.mode == "SALE") -sale.totalValue else 0.0
        val recDelta = when {
          sale.mode == "COLLECTION" -> -cashCollected
          sale.mode == "SALE" && sale.paymentType == "CASH" -> -sale.totalValue
          else -> 0.0
        }
        val updatedCust = cust.copy(
          currentCredit = cust.currentCredit + creditDelta,
          totalQuantityKg = (cust.totalQuantityKg + qtyDelta).coerceAtLeast(0.0),
          totalSaleValue = (cust.totalSaleValue + valDelta).coerceAtLeast(0.0),
          totalReceived = (cust.totalReceived + recDelta).coerceAtLeast(0.0),
          syncPending = true,
          updatedAt = now,
        )
        dao.upsertCustomer(updatedCust)
        val custCol = if (updatedCust.isRepCustomer) SarimFirestoreSchema.COL_CLIENTS else SarimFirestoreSchema.COL_CUSTOMERS
        enqueueOutboxSet(custCol, updatedCust.id, SarimFirestoreSchema.customerToMap(updatedCust))
      }
    }

    // Reverse CHORA only for non-RepReturn collections where CHORA was incremented directly
    if (sale.expiredQtyKg > 0.0 && !sale.isRepReturn && sale.mode != "REP_RETURN") {
      dao.getAllRawMaterials().firstOrNull { it.name.equals("CHORA", ignoreCase = true) && !it.isDeleted }?.let { chora ->
        val updatedChora = chora.copy(
          stockKg = (chora.stockKg - sale.expiredQtyKg).coerceAtLeast(0.0),
          collectedKg = (chora.collectedKg - sale.expiredQtyKg).coerceAtLeast(0.0),
          syncPending = true,
          updatedAt = now,
        )
        dao.upsertRawMaterial(updatedChora)
        enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, updatedChora.id, SarimFirestoreSchema.materialToMap(updatedChora))
      }
    }

    // Remove linked ledger entry if present
    sale.ledgerId?.takeIf { it.isNotBlank() }?.let { lid ->
      softDeleteLedgerByIdWithTombstone(lid, now, groupId = groupId)
    }
  }

  suspend fun saveSaleOrCollection(
    editingId: String?,
    dateEpoch: Long,
    mode: String, // SALE, COLLECTION, MONEY_OUT
    customerName: String,
    newCustomerPhone: String,
    repName: String,
    store: StoreEntity?,
    quantityKg: Double,
    costPerKg: Double,
    paymentType: String,
    amountReceived: Double,
    expiredQtyKg: Double,
    returnedQtyKg: Double,
    addToLedger: Boolean,
    isRepSale: Boolean,
    lat: Double? = null,
    lng: Double? = null,
    notes: String = "",
    costSource: String? = null,
    linkedLedgerId: String? = null,
    actor: String = "Admin",
    customerId: String? = null,
  ): SaleTransactionEntity {
    val now = epochMillis()
    val existing = editingId?.let { id -> dao.getAllSales().firstOrNull { it.id == id } }
    val allSettlementsPre = dao.getAllSettlements()

    val cleanRep = repName.trim().ifBlank { "Direct" }
    val isRepLinkedAdmin = !isRepSale && mode == "SALE" &&
      !cleanRep.equals("Direct", true) && !cleanRep.equals("NONE", true) && !cleanRep.equals("ADMIN", true)
    val effectiveCustomerName = if (isRepLinkedAdmin) cleanRep else customerName.trim()
    val effectivePaymentType = if (isRepLinkedAdmin) "CREDIT" else paymentType
    val effectiveAddToLedger = if (isRepLinkedAdmin) false else addToLedger
    val targetCustomerId = customerId?.takeIf { it.isNotBlank() }
      ?: existing?.customerId?.takeIf { it.isNotBlank() && existing.customerName.equals(effectiveCustomerName, ignoreCase = true) }

    val allCusts = dao.getAllCustomers().filter { !it.isDeleted }
    val existingCustMatch = if (isRepLinkedAdmin) null else {
      targetCustomerId?.let { cid -> allCusts.firstOrNull { it.id == cid && it.isRepCustomer == isRepSale } }
        ?: allCusts.firstOrNull { it.name.equals(effectiveCustomerName, ignoreCase = true) && it.isRepCustomer == isRepSale }
    }
    val repPriceContact = if (isRepLinkedAdmin) {
      allCusts.firstOrNull { !it.isRepCustomer && it.name.equals(effectiveCustomerName, ignoreCase = true) }
    } else null
    // No store on the entry (a collection) falls back to the default store's price, never an arbitrary constant.
    val fallbackStorePrice = store?.salePricePerKg
      ?: com.example.util.DefaultStore.resolve(dao.getAllStores(), "")?.salePricePerKg
      ?: 0.0
    val pickedSupplyStr = SarimFormat.dateInput(dateEpoch)
    val isSameSaleBasis = existing != null && mode == "SALE" && existing.mode == "SALE" &&
      existing.isRepSale == isRepSale && (
        if (isRepSale) {
          existing.customerName.equals(effectiveCustomerName, true) &&
            existing.dateStr.ifBlank { SarimFormat.dateInput(existing.dateEpoch) } == pickedSupplyStr
        } else {
          existing.storeKey == (store?.storeKey ?: "") &&
            existing.customerName.equals(effectiveCustomerName, true) &&
            existing.supplyDate.ifBlank { existing.dateStr.ifBlank { SarimFormat.dateInput(existing.dateEpoch) } } == pickedSupplyStr
        }
      )
    val lockedUnitPrice = if (isSameSaleBasis && existing!!.pricePerKg > 0.0) existing.pricePerKg else null
    val effectiveCostPerKg = if (isSameSaleBasis && existing!!.quantityKg > 0.0) existing.totalCost / existing.quantityKg else costPerKg
    val effectiveCostSource = if (isSameSaleBasis && !existing!!.costSource.isNullOrBlank()) existing.costSource else costSource

    val anticipatedPricePerKg = lockedUnitPrice ?: existingCustMatch?.customSalePrice ?: repPriceContact?.customSalePrice ?: fallbackStorePrice
    val anticipatedTotal = if (mode == "SALE") SarimLinkEngine.round2(quantityKg * anticipatedPricePerKg) else amountReceived
    val txId = editingId ?: SarimUuid.generateUUID(SarimUuid.PREFIX_SALE, tsMs = now)
    // A customer sale is recorded on the device date (kept on edit) with the picked date as its supply
    // date; collections, money-out and rep-tab sales are recorded on the picked date. See SarimLinkEngine.recordDates.
    val rd = SarimLinkEngine.recordDates(mode, isRepSale, dateEpoch, now, existing?.dateEpoch, existing?.dateStr, existing?.supplyDate)
    val recordEpoch = rd.recordEpoch
    val dateStr = rd.dateStr
    val supplyStr = rd.supplyStr
    val allSalesPre = dao.getAllSales()

    // Compute Goods Credit on Collection expired qty before running credit guard so both cash + expired credit are guarded.
    var expUnitPrice = 0.0
    var expVal = 0.0
    if (mode == "COLLECTION" && expiredQtyKg > 0.0) {
      expUnitPrice = SarimLinkEngine.goodsCreditUnitPrice(
        name = effectiveCustomerName,
        sales = allSalesPre,
        fallbackPrice = anticipatedPricePerKg,
        isRepProfile = isRepSale,
        excludeSaleId = txId,
        cutoffEpoch = recordEpoch,
      )
      val partyOwedAfterCash = (SarimLinkEngine.partyOutstanding(
        name = effectiveCustomerName,
        sales = allSalesPre,
        isRepProfile = isRepSale,
        settlements = allSettlementsPre,
        excludeSaleId = txId,
      ) - amountReceived).coerceAtLeast(0.0)
      expVal = SarimLinkEngine.planGoodsCredit(expiredQtyKg, expUnitPrice, partyOwedAfterCash).value
    }

    // Standard control (also enforced in the forms): a customer's balance must stay Debt or Settled on every date. Doing it
    // here as well means no other path (restore, approvals, direct calls) can silently create an overpayment that the
    // clamped balance then hides. It runs before anything is reversed so a refusal leaves the data untouched.
    val creditGuardDelta = when {
      mode == "SALE" && effectivePaymentType.equals("CREDIT", ignoreCase = true) -> anticipatedTotal
      mode == "COLLECTION" -> -SarimLinkEngine.round2(amountReceived + expVal)
      mode == "MONEY_OUT" -> amountReceived
      else -> 0.0
    }
    val existingMovedDebt = existing != null &&
      (existing.mode == "COLLECTION" || existing.isCollection || existing.mode == "OLD_DEBT" || existing.paymentType.equals("CREDIT", ignoreCase = true))
    if (effectiveCustomerName.isNotBlank() && (creditGuardDelta != 0.0 || existingMovedDebt)) {
      SarimLinkEngine.creditBlockForChange(
        sales = allSalesPre.filter { !it.isDeleted },
        settlements = allSettlementsPre,
        original = existing,
        newParty = effectiveCustomerName,
        newIsRep = isRepSale,
        newDateEpoch = recordEpoch,
        newDelta = creditGuardDelta,
      )?.let { b ->
        throw IllegalStateException(
          "This would leave ${b.party} with a credit balance of ${SarimFormat.formatRs(-b.lowestBalance)} " +
            "(more collected than owed). Reduce the amount or adjust the related entries first.",
        )
      }
    }
    if (existing != null) {
      SarimLinkEngine.getSaleEditLinkIssue(
        existing = existing,
        newMode = mode,
        newPaymentType = effectivePaymentType,
        newCustomerName = effectiveCustomerName,
        newTotalValue = anticipatedTotal,
        settlements = allSettlementsPre,
      )?.let { msg -> throw IllegalStateException(msg) }
      if ((existing.mode == "COLLECTION" || existing.isCollection) && existing.expiredQtyKg > 0.0 && expiredQtyKg < existing.expiredQtyKg) {
        val diff = existing.expiredQtyKg - expiredQtyKg
        val choraStock = dao.getAllRawMaterials().firstOrNull { !it.isDeleted && it.name.equals("CHORA", true) }?.stockKg ?: 0.0
        if (choraStock + 1e-6 < diff) {
          throw IllegalStateException("Cannot reduce expired qty by ${SarimLinkEngine.round2(diff)} kg: insufficient CHORA stock.")
        }
      }
      applySaleReversalOnDeleteOrEdit(existing, now)
    }

    var cust = if (isRepLinkedAdmin) {
      null
    } else {
      val liveCusts = dao.getAllCustomers().filter { !it.isDeleted }
      (targetCustomerId?.let { cid -> liveCusts.firstOrNull { it.id == cid && it.isRepCustomer == isRepSale } }
        ?: liveCusts.firstOrNull { it.name.equals(effectiveCustomerName, ignoreCase = true) && it.isRepCustomer == isRepSale })
        ?: throw IllegalStateException(
          "Customer \"$effectiveCustomerName\" does not exist. Add the customer first using Add Customer.",
        )
    }

    val pricePerKg = lockedUnitPrice ?: cust?.customSalePrice ?: repPriceContact?.customSalePrice ?: fallbackStorePrice

    val saleCol = if (isRepSale) SarimFirestoreSchema.COL_REP else SarimFirestoreSchema.COL_SALES

    // Collections are no longer applied to sales: they only lower the party's balance. A credit sale becomes
    // paid exclusively through Calculator reconciliation.
    val allocList = emptyList<JsonCodecs.AllocationItem>()
    val expAllocated = 0.0

    val totalValue = when (mode) {
      "SALE" -> SarimLinkEngine.round2(quantityKg * pricePerKg)
      "COLLECTION" -> amountReceived
      else -> amountReceived
    }
    val totalCost = if (mode == "SALE") SarimLinkEngine.round2(quantityKg * effectiveCostPerKg) else 0.0
    val profit = when (mode) {
      "SALE" -> SarimLinkEngine.round2(totalValue - totalCost)
      else -> 0.0
    }

    val currentCredBefore = cust?.currentCredit ?: 0.0
    val updatedCredit = when (mode) {
      "SALE" -> if (effectivePaymentType == "CREDIT") currentCredBefore + totalValue else currentCredBefore
      "COLLECTION" -> currentCredBefore - (amountReceived + expVal)
      "MONEY_OUT" -> currentCredBefore + amountReceived
      else -> currentCredBefore
    }

    if (cust != null) {
      val updatedCust = cust.copy(
        currentCredit = updatedCredit,
        totalQuantityKg = cust.totalQuantityKg + if (mode == "SALE") quantityKg else 0.0,
        totalSaleValue = cust.totalSaleValue + if (mode == "SALE") totalValue else 0.0,
        totalReceived = cust.totalReceived + if (mode == "COLLECTION") amountReceived else if (mode == "SALE" && effectivePaymentType == "CASH") totalValue else 0.0,
        syncPending = true,
        updatedAt = now,
      )
      dao.upsertCustomer(updatedCust)
      val custCol = if (updatedCust.isRepCustomer) SarimFirestoreSchema.COL_CLIENTS else SarimFirestoreSchema.COL_CUSTOMERS
      enqueueOutboxSet(custCol, updatedCust.id, SarimFirestoreSchema.customerToMap(updatedCust))
    }

    if (mode == "COLLECTION" && expiredQtyKg > 0.0) {
      val chora = dao.getAllRawMaterials().firstOrNull { it.name.equals("CHORA", ignoreCase = true) && !it.isDeleted }
      if (chora != null) {
        val updatedChora = chora.copy(
          stockKg = chora.stockKg + expiredQtyKg,
          collectedKg = chora.collectedKg + expiredQtyKg,
          syncPending = true,
          updatedAt = now,
        )
        dao.upsertRawMaterial(updatedChora)
        enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, updatedChora.id, SarimFirestoreSchema.materialToMap(updatedChora))
      }
    }

    val ledgerEligible = effectiveAddToLedger && (
      (mode == "SALE" && effectivePaymentType == "CASH") ||
        (mode == "COLLECTION" && amountReceived > 0.0) ||
        (mode == "MONEY_OUT" && amountReceived > 0.0)
      )
    val ledgerId = linkedLedgerId?.takeIf { it.isNotBlank() } ?: if (ledgerEligible) {
      existing?.ledgerId ?: SarimUuid.generateUUID(SarimUuid.PREFIX_DAILY_LEDGER, tsMs = now)
    } else null

    val history = existing?.let { JsonCodecs.decodeEditHistory(it.editHistoryJson) }?.toMutableList() ?: mutableListOf()
    if (existing != null) {
      val changes = SarimLinkEngine.buildEditDiffs(
        listOf(
          QuadrupleDiff("dateStr", "Date", existing.dateStr, dateStr),
          QuadrupleDiff("supplyDate", "Supply Date", existing.supplyDate.ifBlank { existing.dateStr }, supplyStr),
          QuadrupleDiff("mode", "Mode", existing.mode, mode),
          QuadrupleDiff("customerName", "Customer", existing.customerName, effectiveCustomerName),
          QuadrupleDiff("store", "Store", existing.storeName, store?.name ?: ""),
          QuadrupleDiff("quantityKg", "Qty (kg)", existing.quantityKg.toString(), quantityKg.toString()),
          QuadrupleDiff("paymentType", "Payment", existing.paymentType, effectivePaymentType),
          QuadrupleDiff("amountReceived", "Received", existing.amountReceived.toString(), amountReceived.toString()),
          QuadrupleDiff("expiredQtyKg", "Expired (kg)", existing.expiredQtyKg.toString(), expiredQtyKg.toString()),
          QuadrupleDiff("returnedQtyKg", "Returned (kg)", existing.returnedQtyKg.toString(), returnedQtyKg.toString()),
          QuadrupleDiff("notes", "Notes", existing.notes, notes.trim()),
        )
      )
      history.add(0, EditHistoryEntry(now, "Edited $mode · $effectiveCustomerName", by = actor, changes = changes))
    }

    val preserveExistingSettlement = existing != null && existing.paymentType.equals("CREDIT", ignoreCase = true) && existing.creditReceived
    val computedCreditReceived = when {
      effectivePaymentType == "CASH" || mode == "COLLECTION" -> true
      mode == "SALE" && effectivePaymentType == "CREDIT" ->
        preserveExistingSettlement || (existing != null && existing.partialPaymentReceived >= totalValue - 0.01 && totalValue > 0.0)
      mode == "OLD_DEBT" || existing?.transactionType == "OLD_DEBT" ->
        preserveExistingSettlement || (existing != null && existing.partialPaymentReceived >= totalValue - 0.01 && totalValue > 0.0)
      else -> false
    }
    val keepManualMeta = computedCreditReceived && effectivePaymentType == "CREDIT" && existing != null

    val saleEntity = SaleTransactionEntity(
      id = txId,
      dateEpoch = recordEpoch,
      mode = mode,
      customerId = cust?.id ?: "",
      customerName = effectiveCustomerName,
      repName = cleanRep,
      storeKey = store?.storeKey ?: "",
      storeName = store?.name ?: "",
      quantityKg = quantityKg,
      pricePerKg = pricePerKg,
      totalValue = totalValue,
      totalCost = totalCost,
      profit = profit,
      paymentType = effectivePaymentType,
      amountReceived = amountReceived,
      expiredQtyKg = expiredQtyKg,
      returnedQtyKg = returnedQtyKg,
      balanceAfter = updatedCredit,
      addToLedger = ledgerEligible,
      isRepSale = isRepSale,
      latitude = lat,
      longitude = lng,
      dateStr = dateStr,
      supplyDate = supplyStr,
      timeStr = existing?.timeStr?.takeIf { it.isNotBlank() } ?: SarimFormat.formatTime(now),
      customerPhone = cust?.phone ?: "",
      creditReceived = computedCreditReceived,
      creditReceivedDate = if (keepManualMeta) existing?.creditReceivedDate else null,
      creditReceivedTime = if (keepManualMeta) existing?.creditReceivedTime else null,
      creditReceivedManually = if (keepManualMeta) (existing?.creditReceivedManually == true) else false,
      isCollection = (mode == "COLLECTION"),
      ledgerId = ledgerId,
      notes = notes.trim(),
      transactionType = existing?.transactionType ?: mode,
      costSource = effectiveCostSource ?: if (mode == "SALE" && store != null) "store" else existing?.costSource,
      affectsInventory = !isRepSale && mode == "SALE",
      isMoneyOut = (mode == "MONEY_OUT"),
      isRepReturn = false,
      expiredValue = expVal,
      expiredUnitPrice = expUnitPrice,
      expiredAllocated = expAllocated,
      collectedAmount = if (mode == "COLLECTION" || mode == "MONEY_OUT") amountReceived else 0.0,
      allocationsJson = JsonCodecs.encodeAllocations(allocList),
      partialPaymentReceived = existing?.partialPaymentReceived ?: 0.0,
      collectionAllocsJson = existing?.collectionAllocsJson ?: "[]",
      editHistoryJson = JsonCodecs.encodeEditHistory(history.take(100)),
      isEdited = existing != null,
      editedAt = if (existing != null) editedAtIso(now) else null,
      isMerged = existing?.isMerged == true,
      transferFrom = existing?.transferFrom,
      createdBy = existing?.createdBy ?: creatorName(),
      createdAt = existing?.createdAt ?: now,
      updatedAt = now,
    )
    dao.upsertSale(saleEntity)
    enqueueOutboxSet(saleCol, saleEntity.id, SarimFirestoreSchema.saleToMap(saleEntity))
    announceLocalTx(saleCol, saleEntity.id, existing?.let { SarimFirestoreSchema.saleToMap(it) }, SarimFirestoreSchema.saleToMap(saleEntity))
    refreshStoredCredit(saleEntity.customerName, saleEntity.isRepSale, now, customerId = saleEntity.customerId)

    if (linkedLedgerId == null && ledgerEligible && ledgerId != null) {
      val ledgerType = if (mode == "MONEY_OUT") "OUT" else "IN"
      val amt = if (mode == "SALE") totalValue else amountReceived
      if (amt > 0.0) {
        dao.upsertLedgerEntry(
          DailyLedgerEntity(
            id = ledgerId,
            dateEpoch = recordEpoch,
            type = ledgerType,
            amount = amt,
            mode = "Cash",
            party = effectiveCustomerName,
            note = "$mode · ${store?.name ?: ""}".trim(' ', '·'),
            category = if (mode == "SALE") "Cash Sale" else if (mode == "COLLECTION") "Collection" else "Customer Payout",
            sourceType = "SALE",
            sourceId = txId,
            dateStr = dateStr,
            linkJson = JsonCodecs.encodeLedgerLink(mapOf("saleId" to txId, "isRep" to isRepSale)),
            updatedAt = now,
          )
        )
        touchRecycleOnUpsert(SarimFirestoreSchema.COL_DAILY_LEDGER, ledgerId, now)
        touchTimestampKey("daily_ledger_timestamp", SarimFirestoreSchema.COL_DAILY_LEDGER, now)
      }
    }
    return saleEntity
  }

  suspend fun saveRepReturn(
    editingId: String?,
    dateEpoch: Long,
    repName: String,
    expiredQtyKg: Double,
    returnedQtyKg: Double,
    fallbackUnitPrice: Double = 400.0,
    actor: String = "Admin",
  ): SaleTransactionEntity {
    val cleanRep = repName.trim()
    require(cleanRep.isNotBlank() && !cleanRep.equals("Direct", true)) {
      "Select a sales representative."
    }
    require(expiredQtyKg >= 0.0 && returnedQtyKg >= 0.0 && (expiredQtyKg + returnedQtyKg) > 0.0) {
      "Enter an expired and/or returned quantity."
    }
    val now = epochMillis()
    val allSales = dao.getAllSales()
    val allSettlements = dao.getAllSettlements()
    val reconciledReturns = SarimLinkEngine.reconciledRepReturnIds(allSettlements)
    val existing = editingId?.let { id -> allSales.firstOrNull { it.id == id && !it.isDeleted } }
    if (existing != null && existing.id in reconciledReturns) {
      throw IllegalStateException("This return is already reconciled in the Calculator, so it can no longer be edited.")
    }

    val pendingDeliveries = SarimLinkEngine.getPendingRepDeliveries(cleanRep, allSales, allSettlements)
    val pendingDeliveredKg = SarimLinkEngine.round2(pendingDeliveries.sumOf { it.quantityKg })
    val alreadyPendingKg = SarimLinkEngine.round2(
      SarimLinkEngine.getPendingRepReturns(cleanRep, allSales, allSettlements)
        .filter { it.id != editingId }
        .sumOf { it.expiredQtyKg + it.returnedQtyKg }
    )
    if (SarimLinkEngine.round2(alreadyPendingKg + expiredQtyKg + returnedQtyKg) > pendingDeliveredKg + 0.0001) {
      throw IllegalStateException(
        "$cleanRep only has $pendingDeliveredKg kg awaiting reconciliation ($alreadyPendingKg kg already pending return)."
      )
    }

    val txId = editingId ?: SarimUuid.generateUUID(SarimUuid.PREFIX_SALE, tsMs = now)
    val dateStr = SarimFormat.dateInput(dateEpoch)
    val repUnitPrice = SarimLinkEngine.goodsCreditUnitPrice(cleanRep, allSales, fallbackUnitPrice, isRepProfile = false, excludeSaleId = txId, cutoffEpoch = dateEpoch)
    val repOwed = SarimLinkEngine.partyOutstanding(cleanRep, allSales, isRepProfile = false, settlements = allSettlements, excludeSaleId = txId)
    val creditPlan = SarimLinkEngine.planGoodsCredit(expiredQtyKg + returnedQtyKg, repUnitPrice, repOwed)
    val history = existing?.let { JsonCodecs.decodeEditHistory(it.editHistoryJson) }?.toMutableList() ?: mutableListOf()
    if (existing != null) {
      val changes = SarimLinkEngine.buildEditDiffs(
        listOf(
          QuadrupleDiff("expiredQtyKg", "Expired (kg)", existing.expiredQtyKg.toString(), SarimLinkEngine.round2(expiredQtyKg).toString()),
          QuadrupleDiff("returnedQtyKg", "Returned (kg)", existing.returnedQtyKg.toString(), SarimLinkEngine.round2(returnedQtyKg).toString()),
        )
      )
      history.add(0, EditHistoryEntry(now, "Edited REP_RETURN · $cleanRep", by = actor, changes = changes))
    }

    // Edit: the form shows the return's date; unchanged it keeps its date and time, changed it moves to the picked day.
    val returnEpoch = when {
      existing == null -> dateEpoch
      SarimFormat.dateInput(dateEpoch) == existing.dateStr.ifBlank { SarimFormat.dateInput(existing.dateEpoch) } -> existing.dateEpoch
      else -> SarimLinkEngine.moveToDay(existing.dateEpoch, dateEpoch)
    }
    val entity = SaleTransactionEntity(
      id = txId,
      dateEpoch = returnEpoch,
      mode = "REP_RETURN",
      customerId = "",
      customerName = cleanRep,
      repName = cleanRep,
      storeKey = "",
      storeName = "",
      quantityKg = 0.0,
      pricePerKg = 0.0,
      totalValue = 0.0,
      totalCost = 0.0,
      profit = 0.0,
      paymentType = "REP_RETURN",
      amountReceived = 0.0,
      expiredQtyKg = SarimLinkEngine.round2(expiredQtyKg),
      returnedQtyKg = SarimLinkEngine.round2(returnedQtyKg),
      returnValue = creditPlan.value,
      returnUnitPrice = if (creditPlan.value > 0.0) repUnitPrice else 0.0,
      balanceAfter = (repOwed - creditPlan.value).coerceAtLeast(0.0),
      addToLedger = false,
      isRepSale = false,
      dateStr = SarimFormat.dateInput(returnEpoch),
      supplyDate = SarimFormat.dateInput(returnEpoch),
      timeStr = existing?.timeStr?.takeIf { it.isNotBlank() } ?: SarimFormat.formatTime(now),
      creditReceived = true,
      isCollection = false,
      affectsInventory = false,
      isMoneyOut = false,
      isRepReturn = true,
      transactionType = "REP_RETURN",
      editHistoryJson = JsonCodecs.encodeEditHistory(history.take(100)),
      isEdited = existing != null,
      editedAt = if (existing != null) editedAtIso(now) else null,
      isMerged = existing?.isMerged == true,
      transferFrom = existing?.transferFrom,
      createdBy = existing?.createdBy ?: creatorName(),
      createdAt = existing?.createdAt ?: now,
      updatedAt = now,
    )
    dao.upsertSale(entity)
    enqueueOutboxSet(SarimFirestoreSchema.COL_SALES, entity.id, SarimFirestoreSchema.saleToMap(entity))
    return entity
  }

  suspend fun deleteSale(id: String) {
    val now = epochMillis()
    val sale = dao.getAllSales().firstOrNull { it.id == id }
    if (sale?.isDeleted == true) return
    if (sale != null) {
      SarimLinkEngine.getSaleBlockReason(sale, dao.getAllSettlements())?.let { msg ->
        throw IllegalStateException(msg)
      }
      SarimLinkEngine.getCollectionDeleteBlockReason(sale, dao.getAllRawMaterials(), dao.getAllSales())?.let { msg ->
        throw IllegalStateException(msg)
      }
      if (sale.customerName.isNotBlank()) {
        SarimLinkEngine.creditBlockForChange(
          sales = dao.getAllSales().filter { !it.isDeleted },
          settlements = dao.getAllSettlements(),
          original = sale,
          newParty = null,
          newIsRep = sale.isRepSale,
          newDateEpoch = sale.dateEpoch,
          newDelta = null,
        )?.let { b ->
          throw IllegalStateException(
            "Deleting this entry would leave ${b.party} with a credit balance of ${SarimFormat.formatRs(-b.lowestBalance)} " +
              "because collections were already received against it. Delete or reduce those collections first.",
          )
        }
      }
      applySaleReversalOnDeleteOrEdit(sale, now)
    }
    dao.softDeleteSale(id, now)
    val targetCol = if (sale?.isRepSale == true) SarimFirestoreSchema.COL_REP else SarimFirestoreSchema.COL_SALES
    val dispAmt = when {
      sale == null -> 0.0
      sale.mode == "COLLECTION" || sale.mode == "MONEY_OUT" -> sale.amountReceived.takeIf { it > 0.0 } ?: sale.totalValue
      sale.isRepReturn -> sale.returnValue
      else -> sale.totalValue
    }
    enqueueOutboxDelete(
      collection = targetCol,
      docId = id,
      title = "${sale?.mode ?: "SALE"}: ${sale?.customerName ?: id}",
      subtitle = if (sale?.isRepReturn == true) "${sale.expiredQtyKg} exp / ${sale.returnedQtyKg} ret kg" else "${sale?.quantityKg ?: 0.0} kg",
      amountText = "$dispAmt",
      snapshotMap = sale?.let { SarimFirestoreSchema.saleToMap(it) },
    )
    sale?.let { refreshStoredCredit(it.customerName, it.isRepSale, now, customerId = it.customerId) }
  }

  suspend fun savePaymentEntity(
    editingId: String?,
    name: String,
    phone: String,
    wallet: String,
    ledgerPage: String,
    openingType: String,
    openingAmount: Double,
    photoUri: String,
    address: String = "",
    category: String = "",
    notes: String = "",
    actor: String = "Admin",
  ): PaymentEntityRecord {
    val now = epochMillis()
    val existing = editingId?.let { id -> dao.getAllPaymentEntities().firstOrNull { it.id == id } }
    val cleanName = name.trim()
    val cleanPhone = phone.trim()
    val cleanWallet = wallet.trim()
    val cleanPage = ledgerPage.trim().take(12)
    val cleanPhoto = photoUri.trim()
    val resolvedAddress = address.trim().ifBlank { existing?.address ?: "" }
    val resolvedCategory = category.trim().ifBlank { existing?.category ?: "" }
    val resolvedNotes = notes.trim().ifBlank { existing?.notes ?: "" }

    if (existing == null) {
      val signedOpening = if (openingType == "CREDIT") openingAmount else -openingAmount
      val rec = PaymentEntityRecord(
        id = SarimUuid.generateUUID(SarimUuid.PREFIX_ENT, tsMs = now),
        name = cleanName,
        phone = cleanPhone,
        wallet = cleanWallet,
        ledgerPage = cleanPage,
        openingType = openingType,
        openingAmount = openingAmount,
        currentBalance = signedOpening,
        photoUri = cleanPhoto,
        address = resolvedAddress,
        category = resolvedCategory,
        notes = resolvedNotes,
        editHistoryJson = "[]",
        type = if (openingType == "DEBIT") "payor" else "payee",
        syncPending = true,
        createdAt = now,
        updatedAt = now,
      )
      dao.upsertPaymentEntity(rec)
      enqueueOutboxSet(SarimFirestoreSchema.COL_ENTITIES, rec.id, SarimFirestoreSchema.entityToMap(rec))
      if (cleanPhoto.isNotBlank()) {
        upsertPhotoKey("entity:${rec.id}", cleanPhoto, now)
      }
      return rec
    }

    val nameChanged = cleanName != existing.name.trim()
    val nameKeyChanged = !existing.name.trim().equals(cleanName, ignoreCase = true)
    val phoneChanged = cleanPhone != existing.phone.trim()
    val walletChanged = cleanWallet != existing.wallet.trim()
    val ledgerPageChanged = cleanPage != existing.ledgerPage.trim()
    val normalizedOpeningType = if (openingType == "DEBIT") "DEBIT" else "CREDIT"
    val openingTypeChanged = normalizedOpeningType != existing.openingType
    val openingAmountChanged = kotlin.math.abs(openingAmount - existing.openingAmount) > 0.001
    val openingChanged = openingTypeChanged || openingAmountChanged
    val addressChanged = resolvedAddress != existing.address.trim()
    val categoryChanged = resolvedCategory != existing.category.trim()
    val notesChanged = resolvedNotes != existing.notes.trim()
    val photoChanged = cleanPhoto != existing.photoUri.trim()

    val anyChanged = nameChanged || phoneChanged || walletChanged || ledgerPageChanged ||
      openingChanged || addressChanged || categoryChanged || notesChanged || photoChanged
    if (!anyChanged) return existing

    val signedOpening = if (normalizedOpeningType == "CREDIT") openingAmount else -openingAmount
    val prevSigned = if (existing.openingType == "CREDIT") existing.openingAmount else -existing.openingAmount
    val delta = signedOpening - prevSigned

    val history = JsonCodecs.decodeEditHistory(existing.editHistoryJson).toMutableList()
    val changes = SarimLinkEngine.buildEditDiffs(
      listOfNotNull(
        if (nameChanged) QuadrupleDiff("name", "Name", existing.name, cleanName) else null,
        if (phoneChanged) QuadrupleDiff("phone", "Phone", existing.phone, cleanPhone) else null,
        if (walletChanged) QuadrupleDiff("wallet", "Wallet", existing.wallet, cleanWallet) else null,
        if (ledgerPageChanged) QuadrupleDiff("ledgerPage", "Ledger Page", existing.ledgerPage, cleanPage) else null,
        if (openingTypeChanged) QuadrupleDiff("openingType", "Opening Type", existing.openingType, normalizedOpeningType) else null,
        if (openingAmountChanged) QuadrupleDiff("openingAmount", "Opening Balance", existing.openingAmount.toString(), openingAmount.toString()) else null,
        if (addressChanged) QuadrupleDiff("address", "Address", existing.address, resolvedAddress) else null,
        if (categoryChanged) QuadrupleDiff("category", "Category", existing.category, resolvedCategory) else null,
        if (notesChanged) QuadrupleDiff("notes", "Notes", existing.notes, resolvedNotes) else null,
        if (photoChanged) QuadrupleDiff(
          "photo",
          "Photo",
          if (existing.photoUri.isBlank()) "None" else "Set",
          if (cleanPhoto.isBlank()) "Removed" else "Updated",
        ) else null,
      )
    )
    history.add(0, EditHistoryEntry(now, "Edited entity $cleanName", by = actor, changes = changes))
    val nextHistoryJson = JsonCodecs.encodeEditHistory(history.take(100))

    val nextType = if (openingTypeChanged) {
      if (normalizedOpeningType == "DEBIT") "payor" else "payee"
    } else existing.type
    // The stored balance drifts (it is only ever nudged by deltas), so on an opening-balance edit re-derive it from
    // opening + supplier invoices + payments, exactly like every screen/tile does. Falls back to the delta only
    // if the entity cannot be found in the live computation.
    val nextCurrentBalance = if (openingChanged) {
      val candidate = existing.copy(openingType = normalizedOpeningType, openingAmount = openingAmount)
      val allEntities = dao.getAllPaymentEntities().map { if (it.id == existing.id) candidate else it }
      SarimLinkEngine.withLiveEntityBalances(
        allEntities,
        dao.getAllRawMaterials(),
        dao.getAllPurchases(),
        dao.getAllPaymentTransactions(),
      ).firstOrNull { it.id == existing.id }?.currentBalance ?: (existing.currentBalance + delta)
    } else existing.currentBalance

    val rec = existing.copy(
      name = if (nameChanged) cleanName else existing.name,
      phone = if (phoneChanged) cleanPhone else existing.phone,
      wallet = if (walletChanged) cleanWallet else existing.wallet,
      ledgerPage = if (ledgerPageChanged) cleanPage else existing.ledgerPage,
      openingType = if (openingTypeChanged) normalizedOpeningType else existing.openingType,
      openingAmount = if (openingAmountChanged) openingAmount else existing.openingAmount,
      currentBalance = nextCurrentBalance,
      photoUri = if (photoChanged) cleanPhoto else existing.photoUri,
      address = if (addressChanged) resolvedAddress else existing.address,
      category = if (categoryChanged) resolvedCategory else existing.category,
      notes = if (notesChanged) resolvedNotes else existing.notes,
      editHistoryJson = nextHistoryJson,
      type = nextType,
      syncPending = true,
      updatedAt = now,
    )
    dao.upsertPaymentEntity(rec)

    val patchMap = SarimFirestoreSchema.entityPartialPatchMap(
      id = rec.id,
      updatedAt = now,
      name = rec.name.takeIf { nameChanged },
      type = rec.type.takeIf { openingTypeChanged },
      phone = rec.phone.takeIf { phoneChanged },
      wallet = rec.wallet.takeIf { walletChanged },
      address = rec.address.takeIf { addressChanged },
      openingBalance = signedOpening.takeIf { openingChanged },
      currentBalance = rec.currentBalance.takeIf { openingChanged },
      ledgerPage = rec.ledgerPage.takeIf { ledgerPageChanged },
      includeCategory = categoryChanged,
      category = rec.category,
      notes = rec.notes.takeIf { notesChanged },
      editHistoryJson = nextHistoryJson,
    )
    enqueueOutboxPatch(SarimFirestoreSchema.COL_ENTITIES, rec.id, patchMap, if (existing.syncPending) ({ SarimFirestoreSchema.entityToMap(rec) }) else null)

    // Propagate entity rename across transactions, expenses, payment transfers, and inventory suppliers
    if (nameChanged || nameKeyChanged) {
      val syncedIso = SarimFirestoreSchema.isoUtc(now)
      var touchedLedger = false
      dao.getAllPaymentTransactions().filter { !it.isDeleted && it.entityId == rec.id }.forEach { tx ->
        if (tx.entityOrExpenseName != rec.name) {
          val updatedTx = tx.copy(entityOrExpenseName = rec.name, syncPending = true, updatedAt = now)
          dao.upsertPaymentTransaction(updatedTx)
          enqueueOutboxPatch(
            SarimFirestoreSchema.COL_TRANSACTIONS,
            updatedTx.id,
            linkedMapOf(
              "id" to updatedTx.id,
              "entityName" to rec.name,
              "updatedAt" to now,
              "syncedAt" to syncedIso,
            ),
            if (tx.syncPending) ({ SarimFirestoreSchema.transactionToMap(updatedTx) }) else null,
          )
        }
        tx.expenseId?.let { expId ->
          dao.getAllExpenses().firstOrNull { it.id == expId && !it.isDeleted }?.let { exp ->
            if (exp.name != rec.name) {
              val updatedExp = exp.copy(name = rec.name, syncPending = true, updatedAt = now)
              dao.upsertExpense(updatedExp)
              enqueueOutboxPatch(
                SarimFirestoreSchema.COL_EXPENSES,
                updatedExp.id,
                linkedMapOf(
                  "id" to updatedExp.id,
                  "name" to rec.name,
                  "updatedAt" to now,
                  "syncedAt" to syncedIso,
                ),
                if (exp.syncPending) ({ SarimFirestoreSchema.expenseToMap(updatedExp) }) else null,
              )
            }
          }
        }
        tx.ledgerId?.takeIf { it.isNotBlank() }?.let { lid ->
          dao.getAllDailyLedger().firstOrNull { it.id == lid && !it.isDeleted }?.let { led ->
            if (led.party != rec.name) {
              dao.upsertLedgerEntry(led.copy(party = rec.name, updatedAt = now))
              touchedLedger = true
            }
          }
        }
      }
      if (touchedLedger) touchTimestampKey("daily_ledger_timestamp", SarimFirestoreSchema.COL_DAILY_LEDGER, now)

      dao.getAllRawMaterials().filter { !it.isDeleted && it.supplierId == rec.id }.forEach { mat ->
        if (mat.supplierName != rec.name) {
          val updatedMat = mat.copy(supplierName = rec.name, syncPending = true, updatedAt = now)
          dao.upsertRawMaterial(updatedMat)
          enqueueOutboxPatch(
            SarimFirestoreSchema.COL_INVENTORY,
            updatedMat.id,
            linkedMapOf(
              "id" to updatedMat.id,
              "supplierName" to rec.name,
              "updatedAt" to now,
              "syncedAt" to syncedIso,
            ),
            if (mat.syncPending) ({ SarimFirestoreSchema.materialToMap(updatedMat) }) else null,
          )
        }
      }
      dao.getAllPurchases().filter { !it.isDeleted && it.supplierId == rec.id }.forEach { lot ->
        if (lot.supplierName != rec.name) {
          val updatedLot = lot.copy(supplierName = rec.name, syncPending = true, updatedAt = now)
          dao.upsertPurchase(updatedLot)
          enqueueOutboxPatch(
            SarimFirestoreSchema.COL_INVENTORY,
            updatedLot.id,
            linkedMapOf(
              "id" to updatedLot.id,
              "supplierName" to rec.name,
              "updatedAt" to now,
              "syncedAt" to syncedIso,
            ),
            if (lot.syncPending) ({ SarimFirestoreSchema.purchaseLotToMap(updatedLot) }) else null,
          )
        }
      }
      dao.getAllPaymentTransfers().filter { !it.isDeleted && (it.fromEntityId == rec.id || it.toEntityId == rec.id) }.forEach { tr ->
        val updatedTr = tr.copy(
          fromEntityName = if (tr.fromEntityId == rec.id) rec.name else tr.fromEntityName,
          toEntityName = if (tr.toEntityId == rec.id) rec.name else tr.toEntityName,
          syncPending = true,
          updatedAt = now,
        )
        dao.upsertPaymentTransfer(updatedTr)
        val outPatch = linkedMapOf<String, Any?>(
          "id" to updatedTr.outDocId,
          "updatedAt" to now,
          "syncedAt" to syncedIso,
        )
        if (tr.fromEntityId == rec.id) outPatch["entityName"] = rec.name
        if (tr.toEntityId == rec.id) {
          outPatch["transferPeerEntityName"] = rec.name
          outPatch["description"] = SarimFirestoreSchema.transferDescription("Transfer to ${rec.name}", updatedTr.note)
        }
        enqueueOutboxPatch(SarimFirestoreSchema.COL_TRANSACTIONS, updatedTr.outDocId, outPatch)
      }
    }

    if (photoChanged) {
      val pKey = "entity:${rec.id}"
      if (cleanPhoto.isNotBlank()) {
        upsertPhotoKey(pKey, cleanPhoto, now)
      } else {
        markPhotoDeleted(pKey, now)
      }
    }
    return rec
  }

  private suspend fun assertPaymentTxCashDeleteAllowed(tx: PaymentTransactionEntity) {
    SarimLinkEngine.getPaymentTxDeleteBlockReason(
      tx = tx,
      allTxs = dao.getAllPaymentTransactions(),
      sales = dao.getAllSales(),
      settlements = dao.getAllSettlements(),
      factoryBatches = dao.getAllFactoryBatches(),
      productions = dao.getAllProductionEntries(),
    )?.let { msg -> throw IllegalStateException(msg) }
  }

  /**
   * Run on every Payments refresh: every material / purchase lot that names a
   * supplier must have a payee entity, and its supplierId must point at that entity.
   * - no entity with that exact name (payee) or id -> create a supplier entity (reusing the stored supplierId)
   * - entity found under a different id -> repoint the material / lot to the existing entity
   * Idempotent: writes nothing once everything is consistent.
   */
  suspend fun syncSuppliersToEntities() {
    val now = epochMillis()
    val entities = dao.getAllPaymentEntities().filter { !it.isDeleted }.toMutableList()
    val mats = dao.getAllRawMaterials().filter { !it.isDeleted && !it.supplierName.isNullOrBlank() }
    val lots = dao.getAllPurchases().filter { !it.isDeleted && !it.supplierName.isNullOrBlank() }

    fun findEntity(name: String, sid: String?) = entities.firstOrNull { e ->
      (e.name == name && e.type == "payee") || (!sid.isNullOrBlank() && e.id == sid)
    }

    suspend fun ensureEntity(name: String, sid: String?): PaymentEntityRecord? {
      if (findEntity(name, sid) != null) return null
      val id = sid?.takeIf { SarimUuid.validateUUID(it) } ?: SarimUuid.generateUUID(SarimUuid.PREFIX_SUPP, tsMs = now)
      val pending = dao.getAllRawMaterials()
        .filter { !it.isDeleted && it.supplierId == id }
        .sumOf { it.pendingSupplierAmount }
      val created = PaymentEntityRecord(
        id = id,
        name = name,
        type = "payee",
        isSupplier = true,
        openingType = "CREDIT",
        openingAmount = 0.0,
        currentBalance = pending,
        createdAt = now,
        updatedAt = now,
      )
      dao.upsertPaymentEntity(created)
      enqueueOutboxSet(SarimFirestoreSchema.COL_ENTITIES, created.id, SarimFirestoreSchema.entityToMap(created))
      entities += created
      return created
    }

    for (m in mats) {
      val name = m.supplierName ?: continue
      ensureEntity(name, m.supplierId)
      val ent = findEntity(name, m.supplierId) ?: continue
      if (!m.supplierId.isNullOrBlank() && ent.id != m.supplierId) {
        val fixed = m.copy(supplierId = ent.id, syncPending = true, updatedAt = now)
        dao.upsertRawMaterial(fixed)
        enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, fixed.id, SarimFirestoreSchema.materialToMap(fixed))
      }
    }
    for (l in lots) {
      val name = l.supplierName ?: continue
      ensureEntity(name, l.supplierId)
      val ent = findEntity(name, l.supplierId) ?: continue
      if (!l.supplierId.isNullOrBlank() && ent.id != l.supplierId) {
        val fixed = l.copy(supplierId = ent.id, syncPending = true, updatedAt = now)
        dao.upsertPurchase(fixed)
        enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, fixed.id, SarimFirestoreSchema.purchaseLotToMap(fixed))
      }
    }
  }

  suspend fun deletePaymentEntity(id: String) {
    val now = epochMillis()
    val e = dao.getAllPaymentEntities().firstOrNull { it.id == id }
    if (e?.isDeleted == true) return
    val groupId = SarimUuid.generateUUID("${SarimUuid.PREFIX_GRP}_ent", tsMs = now)

    val allTxs = dao.getAllPaymentTransactions()
    val linkedTxs = allTxs.filter { !it.isDeleted && it.entityId == id }
    if (e != null) {
      SarimLinkEngine.getEntityDeleteBlockReason(
        entity = e,
        allTxs = allTxs,
        sales = dao.getAllSales(),
        settlements = dao.getAllSettlements(),
        factoryBatches = dao.getAllFactoryBatches(),
        productions = dao.getAllProductionEntries(),
      )?.let { msg -> throw IllegalStateException(msg) }
    }

    // Reverse each payment's effects (lot payable / material pending / paid status) before the payments are removed,
    // exactly like deleting them one by one.
    linkedTxs.forEach { tx -> revertPaymentTransactionEffects(tx, now) }

    // Unlink supplier from raw materials & purchase lots (payable on them belonged to this supplier, so it is cleared)
    dao.getAllRawMaterials().filter { !it.isDeleted && it.supplierId == id }.forEach { mat ->
      val updatedMat = mat.copy(supplierId = null, supplierName = null, pendingSupplierAmount = 0.0, paymentStatus = "pending", syncPending = true, updatedAt = now)
      dao.upsertRawMaterial(updatedMat)
      enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, updatedMat.id, SarimFirestoreSchema.materialToMap(updatedMat))
    }
    dao.getAllPurchases().filter { !it.isDeleted && it.supplierId == id }.forEach { lot ->
      val updatedLot = lot.copy(supplierId = null, supplierName = null, supplierMode = "NONE", totalPayable = 0.0, paymentStatus = "pending", syncPending = true, updatedAt = now)
      dao.upsertPurchase(updatedLot)
      enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, updatedLot.id, SarimFirestoreSchema.purchaseLotToMap(updatedLot))
    }

    // Cascade delete linked payment transactions + expenses + ledger + photos
    linkedTxs.forEach { tx ->
      tx.ledgerId?.takeIf { it.isNotBlank() }?.let { lid ->
        softDeleteLedgerByIdWithTombstone(lid, now, groupId = groupId)
      }
      tx.expenseId?.let { expId ->
        val exp = dao.getAllExpenses().firstOrNull { it.id == expId }
        dao.softDeleteExpense(expId, now)
        markPhotoDeleted("expense:$expId", now)
        enqueueOutboxDelete(
          collection = SarimFirestoreSchema.COL_EXPENSES,
          docId = expId,
          title = tx.entityOrExpenseName,
          subtitle = "Expense",
          amountText = "${tx.amount}",
          snapshotMap = exp?.let { SarimFirestoreSchema.expenseToMap(it) },
          groupId = groupId,
        )
      }
      dao.softDeletePaymentTransaction(tx.id, now)
      enqueueOutboxDelete(
        collection = SarimFirestoreSchema.COL_TRANSACTIONS,
        docId = tx.id,
        title = "${tx.type}: ${tx.entityOrExpenseName}",
        subtitle = tx.description,
        amountText = "${tx.amount}",
        snapshotMap = SarimFirestoreSchema.transactionToMap(tx),
        groupId = groupId,
      )
    }

    // Cascade delete paired payment transfers involving this entity
    dao.getAllPaymentTransfers().filter { !it.isDeleted && (it.fromEntityId == id || it.toEntityId == id) }.forEach { tr ->
      deletePaymentTransfer(tr.id, groupIdOverride = groupId)
    }

    if (e != null) forgetLedgerParty(e.name, now)
    markPhotoDeleted("entity:$id", now)
    dao.softDeletePaymentEntity(id, now)
    enqueueOutboxDelete(
      collection = SarimFirestoreSchema.COL_ENTITIES,
      docId = id,
      title = e?.name ?: "Entity",
      subtitle = com.example.util.PhoneNumbers.primary(e?.phone),
      amountText = "${e?.currentBalance ?: 0.0}",
      snapshotMap = e?.let { SarimFirestoreSchema.entityToMap(it) },
      groupId = groupId,
    )
    if (e?.isExpenseEntity == true) {
      OperatingCategoriesHelper.prune(dao, safeReader, uuidRegistry, now = now, markDirty = true)
    }
  }

  private suspend fun revertPaymentTransactionEffects(
    tx: PaymentTransactionEntity,
    now: Long,
    unlinkSupplierTargets: Boolean = true,
    restoreLotPayables: Boolean = true,
  ) {
    if (!tx.entityId.isNullOrBlank()) {
      dao.getAllPaymentEntities().firstOrNull { it.id == tx.entityId && !it.isDeleted }?.let { ent ->
        val reversedBal = if (tx.type == "PAYMENT_IN") ent.currentBalance - tx.amount else ent.currentBalance + tx.amount
        val updatedEnt = ent.copy(currentBalance = reversedBal, syncPending = true, updatedAt = now)
        dao.upsertPaymentEntity(updatedEnt)
        enqueueOutboxSet(SarimFirestoreSchema.COL_ENTITIES, updatedEnt.id, SarimFirestoreSchema.entityToMap(updatedEnt))
      }
    }

    val consumed = JsonCodecs.decodeConsumedCredits(tx.consumedCreditsJson)
    var restoredCreditTotal = 0.0
    if (consumed.isNotEmpty()) {
      val allPay = dao.getAllPaymentTransactions()
      consumed.forEach { item ->
        allPay.firstOrNull { it.id == item.id && !it.isDeleted }?.let { inTx ->
          val addAmt = if (item.amount > 0.0) item.amount else tx.amount
          restoredCreditTotal += addAmt
          val updatedIn = inTx.copy(
            supplierCreditAmount = inTx.supplierCreditAmount + addAmt,
            syncPending = true,
            updatedAt = now,
          )
          dao.upsertPaymentTransaction(updatedIn)
          enqueueOutboxSet(SarimFirestoreSchema.COL_TRANSACTIONS, updatedIn.id, SarimFirestoreSchema.transactionToMap(updatedIn))
        }
      }
    }

    val remainingToRestore = (tx.amount - tx.supplierCreditAmount - restoredCreditTotal).coerceAtLeast(0.0)
    if (restoreLotPayables && tx.isPayable && tx.type == "PAYMENT_OUT" && remainingToRestore > 0.001) {
      val matIds = SarimLinkEngine.txMaterialIds(tx).toList()
      var remRestore = remainingToRestore
      val matchingLots = dao.getAllPurchases()
        .filter {
          !it.isDeleted && if (matIds.isNotEmpty()) {
            it.id in matIds || it.materialId in matIds
          } else {
            !tx.entityId.isNullOrBlank() && it.supplierId == tx.entityId
          }
        }
        .sortedByDescending { it.dateEpoch }
      val matDeltaMap = linkedMapOf<String, Double>()
      for (lot in matchingLots) {
        if (remRestore <= 0.001) break
        val cap = (lot.totalAmount - lot.totalPayable).coerceAtLeast(0.0)
        if (cap <= 0.001) continue
        val addBack = minOf(remRestore, cap)
        remRestore -= addBack
        val updatedLot = lot.copy(
          totalPayable = lot.totalPayable + addBack,
          paymentStatus = "pending",
          syncPending = true,
          updatedAt = now,
        )
        dao.upsertPurchase(updatedLot)
        enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, updatedLot.id, SarimFirestoreSchema.purchaseLotToMap(updatedLot))
        matDeltaMap[lot.materialId] = (matDeltaMap[lot.materialId] ?: 0.0) + addBack
      }
      if (remRestore > 0.001 && matIds.isNotEmpty()) {
        matIds.firstOrNull { id -> dao.getAllRawMaterials().any { !it.isDeleted && it.id == id } }?.let { mId ->
          matDeltaMap[mId] = (matDeltaMap[mId] ?: 0.0) + remRestore
        }
      }
      matDeltaMap.forEach { (matId, delta) ->
        if (delta <= 0.001) return@forEach
        dao.getAllRawMaterials().firstOrNull { !it.isDeleted && it.id == matId }?.let { mat ->
          val updatedMat = mat.copy(
            pendingSupplierAmount = mat.pendingSupplierAmount + delta,
            paymentStatus = "pending",
            syncPending = true,
            updatedAt = now,
          )
          dao.upsertRawMaterial(updatedMat)
          enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, updatedMat.id, SarimFirestoreSchema.materialToMap(updatedMat))
        }
      }
    }

    // Deleting a payable PAYMENT_IN supplier invoice
    // unlinks the referenced purchase lot(s) / material(s) and recalculates parent material pending amounts.
    if (unlinkSupplierTargets && tx.isPayable && tx.type == "PAYMENT_IN" && !tx.entityId.isNullOrBlank()) {
      val ids = SarimLinkEngine.txMaterialIds(tx)
      if (ids.isNotEmpty()) {
        val affectedParentMatIds = linkedSetOf<String>()
        dao.getAllPurchases().filter { !it.isDeleted && it.supplierId == tx.entityId && it.id in ids }.forEach { lot ->
          affectedParentMatIds += lot.materialId
          val clearedLot = lot.copy(
            supplierMode = "NONE",
            supplierId = null,
            supplierName = null,
            totalPayable = 0.0,
            paymentStatus = "pending",
            syncPending = true,
            updatedAt = now,
          )
          dao.upsertPurchase(clearedLot)
          enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, clearedLot.id, SarimFirestoreSchema.purchaseLotToMap(clearedLot))
        }
        dao.getAllRawMaterials().filter { !it.isDeleted && it.supplierId == tx.entityId && it.id in ids }.forEach { mat ->
          affectedParentMatIds.remove(mat.id)
          val clearedMat = mat.copy(
            supplierId = null,
            supplierName = null,
            pendingSupplierAmount = 0.0,
            paymentStatus = "pending",
            syncPending = true,
            updatedAt = now,
          )
          dao.upsertRawMaterial(clearedMat)
          enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, clearedMat.id, SarimFirestoreSchema.materialToMap(clearedMat))
        }
        if (affectedParentMatIds.isNotEmpty()) {
          val liveLots = dao.getAllPurchases().filter { !it.isDeleted }
          affectedParentMatIds.forEach { mId ->
            dao.getAllRawMaterials().firstOrNull { !it.isDeleted && it.id == mId }?.let { mat ->
              val childLots = liveLots.filter { it.materialId == mId }
              val newPending = childLots.sumOf { it.totalPayable.coerceAtLeast(0.0) }
              val fallbackSupLot = childLots.firstOrNull { !it.supplierId.isNullOrBlank() }
              val clearMatSup = mat.supplierId == tx.entityId && childLots.none { it.supplierId == tx.entityId }
              val updMat = mat.copy(
                pendingSupplierAmount = newPending,
                paymentStatus = if (newPending > 0.001) "pending" else "paid",
                supplierId = if (clearMatSup) fallbackSupLot?.supplierId else mat.supplierId,
                supplierName = if (clearMatSup) fallbackSupLot?.supplierName else mat.supplierName,
                syncPending = true,
                updatedAt = now,
              )
              dao.upsertRawMaterial(updMat)
              enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, updMat.id, SarimFirestoreSchema.materialToMap(updMat))
            }
          }
        }
      }
    }
  }

  suspend fun savePaymentTransaction(
    editingId: String?,
    dateEpoch: Long,
    type: String, // EXPENSE, PAYMENT_IN, PAYMENT_OUT
    name: String,
    amount: Double,
    description: String,
    photoUri: String,
    addToLedger: Boolean,
    category: String? = null,
    linkedLedgerId: String? = null,
    actor: String = "Admin",
    entityId: String? = null,
  ): PaymentTransactionEntity {
    val now = epochMillis()
    val cleanName = name.trim()
    val dateStr = SarimFormat.dateInput(dateEpoch)
    val existing = editingId?.let { id -> dao.getAllPaymentTransactions().firstOrNull { it.id == id } }
    val consumedOnExistingIn = if (existing?.type == "PAYMENT_IN") {
      (existing.amount - existing.supplierCreditAmount).coerceAtLeast(0.0)
    } else 0.0
    if (type != "EXPENSE") {
      val liveEntitiesCheck = dao.getAllPaymentEntities().filter { !it.isDeleted }
      val targetEidCheck = entityId?.takeIf { it.isNotBlank() }
        ?: existing?.entityId?.takeIf { it.isNotBlank() && existing.entityOrExpenseName.equals(cleanName, ignoreCase = true) }
      val matchedCheck = (targetEidCheck?.let { eid -> liveEntitiesCheck.firstOrNull { it.id == eid } }
        ?: liveEntitiesCheck.firstOrNull { it.name.equals(cleanName, ignoreCase = true) })
        ?: throw IllegalStateException(
          "Entity \"$cleanName\" does not exist. Add the entity first using Add Entity.",
        )
      if (existing != null && existing.type == "PAYMENT_IN" && consumedOnExistingIn > 0.01) {
        if (type != "PAYMENT_IN" || (!existing.entityId.isNullOrBlank() && matchedCheck.id != existing.entityId)) {
          throw IllegalStateException(
            "Cannot change type or supplier: ${SarimFormat.formatRs(consumedOnExistingIn)} of this invoice was already settled by supplier payments. Delete or adjust those payments first."
          )
        }
        if (amount + 0.01 < consumedOnExistingIn) {
          throw IllegalStateException(
            "Amount cannot be lower than ${SarimFormat.formatRs(consumedOnExistingIn)} already settled by supplier payments."
          )
        }
      }
    } else if (existing != null && existing.type == "PAYMENT_IN" && consumedOnExistingIn > 0.01) {
      throw IllegalStateException(
        "Cannot change to Expense: ${SarimFormat.formatRs(consumedOnExistingIn)} of this invoice was already settled by supplier payments."
      )
    }
    val preserveLotLinksOnInEdit = existing != null &&
      existing.type == "PAYMENT_IN" &&
      type == "PAYMENT_IN" &&
      existing.isPayable &&
      SarimLinkEngine.txMaterialIds(existing).isNotEmpty() &&
      (entityId.isNullOrBlank() || entityId == existing.entityId) &&
      existing.entityOrExpenseName.equals(cleanName, ignoreCase = true)
    if (existing != null) {
      revertPaymentTransactionEffects(existing, now, unlinkSupplierTargets = !preserveLotLinksOnInEdit)
    }

    if (type == "EXPENSE") {
      appendCategoryToKv("categories", category?.takeIf { it.isNotBlank() } ?: cleanName, now)
    }

    val entity = if (type != "EXPENSE") {
      val liveEntities = dao.getAllPaymentEntities().filter { !it.isDeleted }
      val targetEntityId = entityId?.takeIf { it.isNotBlank() }
        ?: existing?.entityId?.takeIf { it.isNotBlank() && existing.entityOrExpenseName.equals(cleanName, ignoreCase = true) }
      (targetEntityId?.let { eid -> liveEntities.firstOrNull { it.id == eid } }
        ?: liveEntities.firstOrNull { it.name.equals(cleanName, ignoreCase = true) })
        ?: throw IllegalStateException(
          "Entity \"$cleanName\" does not exist. Add the entity first using Add Entity.",
        )
    } else null

    if (entity != null) {
      val nextImpact = if (type == "PAYMENT_IN") amount else -amount
      val newBal = entity.currentBalance + nextImpact
      val updatedEnt = entity.copy(currentBalance = newBal, syncPending = true, updatedAt = now)
      dao.upsertPaymentEntity(updatedEnt)
      enqueueOutboxSet(SarimFirestoreSchema.COL_ENTITIES, updatedEnt.id, SarimFirestoreSchema.entityToMap(updatedEnt))
    }

    // FIFO supplier payable settlement + consumed supplier credit for PAYMENT_OUT
    val settledMatIds = if (preserveLotLinksOnInEdit) {
      SarimLinkEngine.txMaterialIds(existing!!).toMutableList()
    } else {
      mutableListOf()
    }
    val consumedCredits = mutableListOf<JsonCodecs.ConsumedCreditItem>()
    var isPayableOut = false
    var supplierCreditAmt = 0.0
    if (type == "PAYMENT_OUT" && entity != null) {
      var remainingPay = amount
      val openLots = dao.getAllPurchases()
        .filter { !it.isDeleted && it.supplierId == entity.id && it.totalPayable > 0.001 }
        .sortedBy { it.dateEpoch }
      for (lot in openLots) {
        if (remainingPay <= 0.001) break
        val take = minOf(remainingPay, lot.totalPayable)
        remainingPay -= take
        val lotLeft = (lot.totalPayable - take).coerceAtLeast(0.0)
        val updatedLot = lot.copy(
          totalPayable = lotLeft,
          paymentStatus = if (lotLeft <= 0.001) "paid" else "pending",
          syncPending = true,
          updatedAt = now,
        )
        dao.upsertPurchase(updatedLot)
        enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, updatedLot.id, SarimFirestoreSchema.purchaseLotToMap(updatedLot))

        dao.getAllRawMaterials().firstOrNull { it.id == lot.materialId && !it.isDeleted }?.let { mat ->
          val matLeft = (mat.pendingSupplierAmount - take).coerceAtLeast(0.0)
          val updatedMat = mat.copy(
            pendingSupplierAmount = matLeft,
            paymentStatus = if (matLeft <= 0.001) "paid" else "pending",
            syncPending = true,
            updatedAt = now,
          )
          dao.upsertRawMaterial(updatedMat)
          enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, updatedMat.id, SarimFirestoreSchema.materialToMap(updatedMat))
        }
        settledMatIds += lot.id
        isPayableOut = true
      }
      if (remainingPay > 0.001) {
        val openMats = dao.getAllRawMaterials()
          .filter { !it.isDeleted && !it.purchasesTracked && it.supplierId == entity.id && it.pendingSupplierAmount > 0.001 }
        for (mat in openMats) {
          if (remainingPay <= 0.001) break
          val take = minOf(remainingPay, mat.pendingSupplierAmount)
          remainingPay -= take
          val matLeft = (mat.pendingSupplierAmount - take).coerceAtLeast(0.0)
          val updatedMat = mat.copy(
            pendingSupplierAmount = matLeft,
            paymentStatus = if (matLeft <= 0.001) "paid" else "pending",
            syncPending = true,
            updatedAt = now,
          )
          dao.upsertRawMaterial(updatedMat)
          enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, updatedMat.id, SarimFirestoreSchema.materialToMap(updatedMat))
          settledMatIds += mat.id
          isPayableOut = true
        }
      }
      if (remainingPay > 0.001) {
        val allEntityIn = dao.getAllPaymentTransactions()
          .filter { !it.isDeleted && it.entityId == entity.id && it.type == "PAYMENT_IN" }
        val toConsume = SarimLinkEngine.planSupplierCreditConsumption(remainingPay, allEntityIn)
        toConsume.forEach { item ->
          allEntityIn.firstOrNull { it.id == item.id }?.let { inTx ->
            val updatedIn = inTx.copy(
              supplierCreditAmount = (inTx.supplierCreditAmount - item.amount).coerceAtLeast(0.0),
              syncPending = true,
              updatedAt = now,
            )
            dao.upsertPaymentTransaction(updatedIn)
            enqueueOutboxSet(SarimFirestoreSchema.COL_TRANSACTIONS, updatedIn.id, SarimFirestoreSchema.transactionToMap(updatedIn))
            consumedCredits += item
            isPayableOut = true
          }
        }
      }
      // Paying a supplier more than is owed is an ADVANCE (a prepayment the supplier owes back in goods), not money
      // that disappears. It is recorded on this row and netted against the supplier's future payables.
      val isSupplierEntity = entity.isSupplier ||
        dao.getAllPurchases().any { !it.isDeleted && it.supplierId == entity.id } ||
        dao.getAllRawMaterials().any { !it.isDeleted && it.supplierId == entity.id }
      val advance = SarimLinkEngine.round2(remainingPay - consumedCredits.sumOf { it.amount })
      if (isSupplierEntity && advance > 0.001) {
        supplierCreditAmt = advance
        isPayableOut = true
      }
    } else if (type == "PAYMENT_IN" && entity != null) {
      val hasSupMaterials = entity.isSupplier ||
        dao.getAllRawMaterials().any { !it.isDeleted && it.supplierId == entity.id } ||
        dao.getAllPurchases().any { !it.isDeleted && it.supplierId == entity.id }
      if (hasSupMaterials) {
        if (!entity.isSupplier) {
          val supMarked = (dao.getAllPaymentEntities().firstOrNull { it.id == entity.id } ?: entity)
            .copy(isSupplier = true, syncPending = true, updatedAt = now)
          dao.upsertPaymentEntity(supMarked)
          enqueueOutboxSet(SarimFirestoreSchema.COL_ENTITIES, supMarked.id, SarimFirestoreSchema.entityToMap(supMarked))
        }
        supplierCreditAmt = (amount - consumedOnExistingIn).coerceAtLeast(0.0)
        isPayableOut = true
      }
    }

    val txId = editingId ?: SarimUuid.generateUUID(SarimUuid.PREFIX_PAY, tsMs = now)
    val ledgerId = linkedLedgerId?.takeIf { it.isNotBlank() }
      ?: if (addToLedger && amount > 0.0) (existing?.ledgerId ?: SarimUuid.generateUUID(SarimUuid.PREFIX_DAILY_LEDGER, tsMs = now)) else null
    val expId = existing?.expenseId ?: SarimUuid.generateUUID(SarimUuid.PREFIX_EXP, tsMs = now)

    val expenseRec = ExpenseRecordEntity(
      id = expId,
      name = cleanName,
      amount = amount,
      date = dateStr,
      dateEpoch = dateEpoch,
      description = description.trim(),
      category = when (type) {
        "PAYMENT_IN" -> "IN"
        "PAYMENT_OUT" -> "OUT"
        else -> category?.takeIf { it.isNotBlank() } ?: "operating"
      },
      ledgerId = ledgerId,
      isEdited = existing != null,
      editedAt = if (existing != null) editedAtIso(now) else null,
      createdBy = existing?.createdBy ?: creatorName(),
      createdAt = existing?.createdAt ?: now,
      updatedAt = now,
    )
    val prevExpense = if (type == "EXPENSE") dao.getAllExpenses().firstOrNull { it.id == expenseRec.id } else null
    dao.upsertExpense(expenseRec)
    enqueueOutboxSet(SarimFirestoreSchema.COL_EXPENSES, expenseRec.id, SarimFirestoreSchema.expenseToMap(expenseRec))
    if (type == "EXPENSE") {
      announceLocalTx(SarimFirestoreSchema.COL_EXPENSES, expenseRec.id, prevExpense?.let { SarimFirestoreSchema.expenseToMap(it) }, SarimFirestoreSchema.expenseToMap(expenseRec))
    }

    val history = existing?.let { JsonCodecs.decodeEditHistory(it.editHistoryJson) }?.toMutableList() ?: mutableListOf()
    if (existing != null) {
      val resolvedCat = if (type == "EXPENSE") (category?.takeIf { it.isNotBlank() } ?: cleanName) else ""
      val changes = SarimLinkEngine.buildEditDiffs(
        listOf(
          QuadrupleDiff("dateStr", "Date", existing.dateStr, dateStr),
          QuadrupleDiff("type", "Type", existing.type, type),
          QuadrupleDiff("entityOrExpenseName", "Party", existing.entityOrExpenseName, cleanName),
          QuadrupleDiff("amount", "Amount", existing.amount.toString(), amount.toString()),
          QuadrupleDiff("category", "Category", existing.category ?: "", resolvedCat),
          QuadrupleDiff("description", "Description", existing.description, description.trim()),
        )
      )
      history.add(0, EditHistoryEntry(now, "Edited $type · $cleanName", by = actor, changes = changes))
    }

    val txEntity = PaymentTransactionEntity(
      id = txId,
      dateEpoch = dateEpoch,
      type = type,
      entityOrExpenseName = cleanName,
      entityId = entity?.id,
      amount = amount,
      description = description.trim(),
      photoUri = photoUri,
      addToLedger = addToLedger || !linkedLedgerId.isNullOrBlank(),
      dateStr = dateStr,
      timeStr = existing?.timeStr?.takeIf { it.isNotBlank() } ?: SarimFormat.formatTime(now),
      isExpense = (type == "EXPENSE"),
      expenseId = expenseRec.id,
      isPayable = isPayableOut,
      ledgerId = ledgerId,
      entityType = entity?.type ?: if (type == "EXPENSE") "expense" else "",
      materialId = settledMatIds.firstOrNull(),
      materialIdsJson = JsonCodecs.encodeStrings(settledMatIds.distinct()),
      consumedCreditsJson = JsonCodecs.encodeConsumedCredits(consumedCredits),
      category = if (type == "EXPENSE") (category?.takeIf { it.isNotBlank() } ?: cleanName) else null,
      supplierCreditAmount = supplierCreditAmt,
      editHistoryJson = JsonCodecs.encodeEditHistory(history.take(100)),
      isEdited = existing != null,
      editedAt = if (existing != null) editedAtIso(now) else null,
      isMerged = existing?.isMerged == true,
      createdBy = existing?.createdBy ?: creatorName(),
      createdAt = existing?.createdAt ?: now,
      updatedAt = now,
    )
    dao.upsertPaymentTransaction(txEntity)
    enqueueOutboxSet(SarimFirestoreSchema.COL_TRANSACTIONS, txEntity.id, SarimFirestoreSchema.transactionToMap(txEntity))
    announceLocalTx(SarimFirestoreSchema.COL_TRANSACTIONS, txEntity.id, existing?.let { SarimFirestoreSchema.transactionToMap(it) }, SarimFirestoreSchema.transactionToMap(txEntity))

    val pKey = "expense:${expenseRec.id}"
    if (photoUri.isNotBlank()) {
      upsertPhotoKey(pKey, photoUri, now)
    } else if (existing?.photoUri?.isNotBlank() == true) {
      markPhotoDeleted(pKey, now)
    }

    if (linkedLedgerId == null) {
      if (addToLedger && ledgerId != null) {
        dao.upsertLedgerEntry(
          DailyLedgerEntity(
            id = ledgerId,
            dateEpoch = dateEpoch,
            type = if (type == "PAYMENT_IN") "IN" else "OUT",
            amount = amount,
            mode = "Cash",
            party = cleanName,
            note = description.trim(),
            category = if (type == "EXPENSE") (category?.takeIf { it.isNotBlank() } ?: cleanName) else type,
            sourceType = "PAYMENT",
            sourceId = txId,
            dateStr = dateStr,
            linkJson = JsonCodecs.encodeLedgerLink(mapOf("txId" to txId, "expenseId" to expenseRec.id)),
            updatedAt = now,
          )
        )
        touchRecycleOnUpsert(SarimFirestoreSchema.COL_DAILY_LEDGER, ledgerId, now)
        touchTimestampKey("daily_ledger_timestamp", SarimFirestoreSchema.COL_DAILY_LEDGER, now)
      } else if (existing?.ledgerId != null) {
        softDeleteLedgerByIdWithTombstone(existing.ledgerId!!, now)
      }
    }
    if (existing != null) {
      OperatingCategoriesHelper.prune(dao, safeReader, uuidRegistry, now = now, markDirty = true)
    }
    return txEntity
  }

  suspend fun deletePaymentTransaction(id: String) {
    val now = epochMillis()
    val tx = dao.getAllPaymentTransactions().firstOrNull { it.id == id }
    if (tx?.isDeleted == true) return
    if (tx != null && tx.isMaterialSale) {
      val distId = tx.materialId.orEmpty()
      if (dao.getAllDistributions().any { it.id == distId && !it.isDeleted }) {
        deleteRawMaterialDistribution(distId)
      } else {
        // Orphan sale row (its distribution is already gone): still undo the receivable and drop the row.
        applyBuyerBalance(tx.entityId, +tx.amount, now)
        removeDistributionLedgerEntry(distId, now)
      }
      return
    }
    val allExpenses = dao.getAllExpenses()
    val mirrorExpenses = if (tx != null) {
      allExpenses.filter { exp ->
        !exp.isDeleted && (
          exp.id == tx.expenseId ||
            exp.id == tx.id ||
            (!tx.ledgerId.isNullOrBlank() && exp.ledgerId == tx.ledgerId)
          )
      }
    } else {
      allExpenses.filter { !it.isDeleted && it.id == id }
    }
    val (_, exclusiveOuts) = if (tx != null) {
      SarimLinkEngine.describeSupplierLinkImpact(
        tx = tx,
        materials = dao.getAllRawMaterials(),
        lots = dao.getAllPurchases(),
        payments = dao.getAllPaymentTransactions(),
      )
    } else emptyList<String>() to emptyList()
    val groupId = if (mirrorExpenses.isNotEmpty() || tx?.expenseId != null || exclusiveOuts.isNotEmpty()) {
      SarimUuid.generateUUID("${SarimUuid.PREFIX_GRP}_pay", tsMs = now)
    } else null

    if (tx != null) {
      assertPaymentTxCashDeleteAllowed(tx)
      revertPaymentTransactionEffects(tx, now)

      tx.ledgerId?.takeIf { it.isNotBlank() }?.let { lid ->
        softDeleteLedgerByIdWithTombstone(lid, now, groupId = groupId)
      }
    }

    exclusiveOuts.forEach { outTx ->
      revertPaymentTransactionEffects(outTx, now, unlinkSupplierTargets = false, restoreLotPayables = false)
      outTx.ledgerId?.takeIf { it.isNotBlank() }?.let { lid ->
        softDeleteLedgerByIdWithTombstone(lid, now, groupId = groupId)
      }
      outTx.expenseId?.takeIf { it.isNotBlank() }?.let { eid ->
        allExpenses.firstOrNull { !it.isDeleted && it.id == eid }?.let { outExp ->
          dao.softDeleteExpense(outExp.id, now)
          markPhotoDeleted("expense:${outExp.id}", now)
          enqueueOutboxDelete(
            collection = SarimFirestoreSchema.COL_EXPENSES,
            docId = outExp.id,
            title = outTx.entityOrExpenseName,
            subtitle = "Expense",
            amountText = "${outTx.amount}",
            snapshotMap = SarimFirestoreSchema.expenseToMap(outExp),
            groupId = groupId,
          )
        }
      }
      dao.softDeletePaymentTransaction(outTx.id, now)
      enqueueOutboxDelete(
        collection = SarimFirestoreSchema.COL_TRANSACTIONS,
        docId = outTx.id,
        title = "${outTx.type}: ${outTx.entityOrExpenseName}",
        subtitle = outTx.description,
        amountText = "${outTx.amount}",
        snapshotMap = SarimFirestoreSchema.transactionToMap(outTx),
        groupId = groupId,
      )
    }

    mirrorExpenses.forEach { exp ->
      dao.softDeleteExpense(exp.id, now)
      markPhotoDeleted("expense:${exp.id}", now)
      enqueueOutboxDelete(
        collection = SarimFirestoreSchema.COL_EXPENSES,
        docId = exp.id,
        title = tx?.entityOrExpenseName ?: exp.name,
        subtitle = "Expense",
        amountText = "${tx?.amount ?: exp.amount}",
        snapshotMap = SarimFirestoreSchema.expenseToMap(exp),
        groupId = groupId,
      )
    }

    dao.softDeletePaymentTransaction(id, now)
    enqueueOutboxDelete(
      collection = SarimFirestoreSchema.COL_TRANSACTIONS,
      docId = id,
      title = "${tx?.type ?: "PAYMENT"}: ${tx?.entityOrExpenseName ?: id}",
      subtitle = tx?.description ?: "",
      amountText = "${tx?.amount ?: 0.0}",
      snapshotMap = tx?.let { SarimFirestoreSchema.transactionToMap(it) },
      groupId = groupId,
    )
    if (tx == null || tx.type == "EXPENSE" || tx.isExpense) {
      cleanupOrphanedExpenseEntitiesForNames(
        names = listOfNotNull(tx?.entityOrExpenseName, tx?.category),
        now = now,
        groupId = groupId,
      )
      OperatingCategoriesHelper.prune(dao, safeReader, uuidRegistry, now = now, markDirty = true)
    }
  }

  suspend fun deleteAllExpensesByName(name: String) {
    val cleanName = JsonCodecs.extractDisplayLabel(name).trim()
    val now = epochMillis()
    dao.getAllPaymentTransactions()
      .filter {
        !it.isDeleted &&
          (it.type == "EXPENSE" || it.isExpense) &&
          (it.entityOrExpenseName.trim().equals(cleanName, ignoreCase = true) ||
            (it.category?.trim()?.equals(cleanName, ignoreCase = true) == true))
      }
      .forEach { deletePaymentTransaction(it.id) }
    dao.getAllExpenses()
      .filter {
        !it.isDeleted &&
          !it.category.equals("IN", ignoreCase = true) &&
          !it.category.equals("OUT", ignoreCase = true) &&
          (it.name.trim().equals(cleanName, ignoreCase = true) ||
            it.category.trim().equals(cleanName, ignoreCase = true))
      }
      .forEach { exp ->
        dao.softDeleteExpense(exp.id, now)
        markPhotoDeleted("expense:${exp.id}", now)
        enqueueOutboxDelete(
          collection = SarimFirestoreSchema.COL_EXPENSES,
          docId = exp.id,
          title = exp.name,
          subtitle = "Expense",
          amountText = "${exp.amount}",
          snapshotMap = SarimFirestoreSchema.expenseToMap(exp),
        )
      }
    cleanupOrphanedExpenseEntitiesForNames(listOf(cleanName), now)
    OperatingCategoriesHelper.prune(dao, safeReader, uuidRegistry, now = now, markDirty = true)
  }

  suspend fun resolveLedgerTargetForInput(
    type: String,
    scope: String,
    party: String,
    category: String,
    overrideChoice: String? = null,
  ): SarimLinkEngine.LedgerLinkTarget {
    return SarimLinkEngine.resolveLedgerTarget(
      type = type,
      scope = scope,
      party = party,
      category = category,
      entities = dao.getAllPaymentEntities(),
      customers = dao.getAllCustomers(),
      sales = dao.getAllSales(),
      overrideChoice = overrideChoice,
    )
  }

  private suspend fun checkAndRemoveLedgerLink(entry: DailyLedgerEntity, now: Long, groupId: String? = null) {
    val link = JsonCodecs.decodeLedgerLink(entry.linkJson) ?: return
    val kind = link["kind"]?.toString()?.trim()?.lowercase().orEmpty()
    when (kind) {
      "entity", "expense" -> {
        val txId = link["txId"]?.toString()?.takeIf { it.isNotBlank() }
        if (txId != null) {
          val tx = dao.getAllPaymentTransactions().firstOrNull { it.id == txId && !it.isDeleted }
          if (tx != null) {
            assertPaymentTxCashDeleteAllowed(tx)
            revertPaymentTransactionEffects(tx, now)
            tx.expenseId?.let { expId ->
              val exp = dao.getAllExpenses().firstOrNull { it.id == expId }
              dao.softDeleteExpense(expId, now)
              markPhotoDeleted("expense:$expId", now)
              enqueueOutboxDelete(
                collection = SarimFirestoreSchema.COL_EXPENSES,
                docId = expId,
                title = tx.entityOrExpenseName,
                subtitle = "Expense",
                amountText = "${tx.amount}",
                snapshotMap = exp?.let { SarimFirestoreSchema.expenseToMap(it) },
                groupId = groupId,
              )
            }
            dao.softDeletePaymentTransaction(tx.id, now)
            enqueueOutboxDelete(
              collection = SarimFirestoreSchema.COL_TRANSACTIONS,
              docId = tx.id,
              title = "${tx.type}: ${tx.entityOrExpenseName}",
              subtitle = tx.description,
              amountText = "${tx.amount}",
              snapshotMap = SarimFirestoreSchema.transactionToMap(tx),
              groupId = groupId,
            )
            if (tx.type == "EXPENSE" || tx.isExpense) {
              cleanupOrphanedExpenseEntitiesForNames(listOfNotNull(tx.entityOrExpenseName, tx.category), now, groupId)
              OperatingCategoriesHelper.prune(dao, safeReader, uuidRegistry, now = now, markDirty = true)
            }
          }
        } else {
          val expId = link["expenseId"]?.toString()?.takeIf { it.isNotBlank() }
          if (expId != null) {
            val exp = dao.getAllExpenses().firstOrNull { it.id == expId && !it.isDeleted }
            if (exp != null) {
              dao.softDeleteExpense(expId, now)
              markPhotoDeleted("expense:$expId", now)
              enqueueOutboxDelete(
                collection = SarimFirestoreSchema.COL_EXPENSES,
                docId = expId,
                title = exp.name,
                subtitle = "Expense",
                amountText = "${exp.amount}",
                snapshotMap = SarimFirestoreSchema.expenseToMap(exp),
                groupId = groupId,
              )
              cleanupOrphanedExpenseEntitiesForNames(listOf(exp.name, exp.category), now, groupId)
              OperatingCategoriesHelper.prune(dao, safeReader, uuidRegistry, now = now, markDirty = true)
            }
          }
        }
      }
      "customer" -> {
        val saleId = link["saleId"]?.toString()?.takeIf { it.isNotBlank() }
        if (saleId != null) {
          val sale = dao.getAllSales().firstOrNull { it.id == saleId && !it.isDeleted }
          if (sale != null) {
            SarimLinkEngine.getSaleBlockReason(sale, dao.getAllSettlements())?.let { throw IllegalStateException(it) }
            SarimLinkEngine.getCollectionDeleteBlockReason(sale, dao.getAllRawMaterials(), dao.getAllSales())?.let { throw IllegalStateException(it) }
            applySaleReversalOnDeleteOrEdit(sale, now, groupId = groupId)
            dao.softDeleteSale(sale.id, now)
            enqueueOutboxDelete(
              collection = if (sale.isRepSale) SarimFirestoreSchema.COL_REP else SarimFirestoreSchema.COL_SALES,
              docId = sale.id,
              title = "${sale.mode}: ${sale.customerName}",
              subtitle = "${sale.quantityKg} kg",
              amountText = "${sale.amountReceived.takeIf { it > 0.0 } ?: sale.totalValue}",
              snapshotMap = SarimFirestoreSchema.saleToMap(sale),
              groupId = groupId,
            )
          }
        }
      }
    }
  }

  private suspend fun postLedgerLink(
    entry: DailyLedgerEntity,
    target: SarimLinkEngine.LedgerLinkTarget,
  ): String {
    return when (target) {
      is SarimLinkEngine.LedgerLinkTarget.EntityTarget -> {
        val payType = if (entry.type == "IN") "PAYMENT_IN" else "PAYMENT_OUT"
        val tx = savePaymentTransaction(
          editingId = null,
          dateEpoch = entry.dateEpoch,
          type = payType,
          name = target.entity.name,
          amount = entry.amount,
          description = entry.note,
          photoUri = "",
          addToLedger = false,
          category = entry.category,
          linkedLedgerId = entry.id,
          entityId = target.entity.id,
        )
        JsonCodecs.encodeLedgerLink(
          mapOf(
            "kind" to "entity",
            "entityId" to target.entity.id,
            "txId" to tx.id,
            "name" to target.entity.name,
          )
        )
      }
      is SarimLinkEngine.LedgerLinkTarget.CustomerTarget -> {
        val saleMode = if (entry.type == "OUT") "MONEY_OUT" else "COLLECTION"
        val sale = saveSaleOrCollection(
          editingId = null,
          dateEpoch = entry.dateEpoch,
          mode = saleMode,
          customerName = target.name,
          newCustomerPhone = "",
          repName = "Direct",
          store = null,
          quantityKg = 0.0,
          costPerKg = 0.0,
          paymentType = if (saleMode == "MONEY_OUT") "MONEY_OUT" else "COLLECTION",
          amountReceived = entry.amount,
          expiredQtyKg = 0.0,
          returnedQtyKg = 0.0,
          addToLedger = false,
          isRepSale = false,
          notes = entry.note,
          linkedLedgerId = entry.id,
          customerId = target.customer?.id,
        )
        JsonCodecs.encodeLedgerLink(
          buildMap {
            put("kind", "customer")
            put("saleId", sale.id)
            if (sale.customerId.isNotBlank()) put("customerId", sale.customerId)
            put("name", target.name)
          }
        )
      }
      is SarimLinkEngine.LedgerLinkTarget.ExpenseTarget -> {
        val tx = savePaymentTransaction(
          editingId = null,
          dateEpoch = entry.dateEpoch,
          type = "EXPENSE",
          name = target.name,
          amount = entry.amount,
          description = entry.note,
          photoUri = "",
          addToLedger = false,
          category = entry.category.ifBlank { target.name },
          linkedLedgerId = entry.id,
        )
        JsonCodecs.encodeLedgerLink(
          mapOf(
            "kind" to "expense",
            "txId" to tx.id,
            "expenseId" to (tx.expenseId ?: ""),
            "name" to target.name,
          )
        )
      }
      SarimLinkEngine.LedgerLinkTarget.None, is SarimLinkEngine.LedgerLinkTarget.AmbiguousTarget -> ""
    }
  }

  suspend fun saveDailyLedgerEntry(
    editingId: String?,
    dateEpoch: Long,
    type: String,
    amount: Double,
    mode: String,
    toMode: String,
    party: String,
    refNo: String,
    note: String,
    category: String? = null,
    scope: String = "",
    linkedTargetChoice: String? = null, // null = auto, "NONE", "ENTITY", "CUSTOMER", "EXPENSE"
  ) {
    val now = epochMillis()
    val existing = editingId?.let { id -> dao.getAllDailyLedger().firstOrNull { it.id == id } }
    if (existing != null && SarimLinkEngine.isTabOwnedLedgerRow(existing)) {
      throw IllegalStateException(SarimLinkEngine.tabEntryNotice(existing))
    }

    val resolvedCat = category?.takeIf { it.isNotBlank() }
      ?: if (type == "TRANSFER") "Account Transfer" else if (party.isNotBlank()) party.trim() else (existing?.category ?: "General")
    val entryId = editingId ?: SarimUuid.generateUUID(SarimUuid.PREFIX_DAILY_LEDGER, tsMs = now)
    val draft = DailyLedgerEntity(
      id = entryId,
      dateEpoch = dateEpoch,
      type = type,
      amount = amount,
      mode = mode.trim().ifBlank { "Cash" },
      toMode = if (type == "TRANSFER") toMode.trim() else "",
      party = if (type == "TRANSFER") "" else party.trim(),
      refNo = refNo.trim(),
      note = note.trim(),
      category = resolvedCat,
      sourceType = "MANUAL",
      sourceId = "",
      scope = scope.ifBlank { existing?.scope ?: "" },
      dateStr = SarimFormat.dateInput(dateEpoch),
      linkJson = "",
      createdAt = existing?.createdAt ?: now,
      updatedAt = now,
    )

    if (existing != null) {
      checkAndRemoveLedgerLink(existing, now)
    }

    val resolvedTarget = SarimLinkEngine.resolveLedgerTarget(
      type = draft.type,
      scope = draft.scope,
      party = draft.party,
      category = draft.category,
      entities = dao.getAllPaymentEntities(),
      customers = dao.getAllCustomers(),
      sales = dao.getAllSales(),
      overrideChoice = linkedTargetChoice,
    )
    val linkJson = postLedgerLink(draft, resolvedTarget)

    dao.upsertLedgerEntry(draft.copy(linkJson = linkJson))
    touchRecycleOnUpsert(SarimFirestoreSchema.COL_DAILY_LEDGER, entryId, now)
    touchTimestampKey("daily_ledger_timestamp", SarimFirestoreSchema.COL_DAILY_LEDGER, now)
  }

  suspend fun deleteDailyLedgerEntry(id: String) {
    val now = epochMillis()
    val l = dao.getAllDailyLedger().firstOrNull { it.id == id }
    if (l?.isDeleted == true) return
    if (l != null && SarimLinkEngine.isTabOwnedLedgerRow(l)) {
      throw IllegalStateException(SarimLinkEngine.tabEntryNotice(l))
    }
    val groupId = if (l != null && !l.linkJson.isNullOrBlank()) {
      SarimUuid.generateUUID("${SarimUuid.PREFIX_GRP}_dl", tsMs = now)
    } else null
    if (l != null) {
      checkAndRemoveLedgerLink(l, now, groupId = groupId)
    }
    dao.softDeleteLedgerEntry(id, now)
    recordSingletonDeletion(
      collection = SarimFirestoreSchema.COL_DAILY_LEDGER,
      docId = id,
      title = l?.party?.ifBlank { l.mode } ?: "Ledger Entry",
      subtitle = l?.category ?: l?.type ?: "",
      amountText = "${l?.amount ?: 0.0}",
      snapshotMap = l?.let { SarimFirestoreSchema.dailyLedgerEntryToMap(it) },
      groupId = groupId,
    )
  }

  /** Reconciles tab-owned Daily Ledger rows against live Sales, Payments, and Calculator Settlements. */
  suspend fun syncLedgerFromTabs(now: Long = epochMillis()) {
    val allLedger = dao.getAllDailyLedger()
    val byId = allLedger.associateBy { it.id }
    val activeSales = dao.getAllSales().filter { !it.isDeleted }.associateBy { it.id }
    val activePayments = dao.getAllPaymentTransactions().filter { !it.isDeleted }.associateBy { it.id }
    val activeCalcs = dao.getAllSettlements().filter { !it.isDeleted }.associateBy { it.id }
    var changed = false

    // 1. Prune orphan tab-owned rows whose source record was deleted or toggled addToLedger = false
    allLedger.filter { !it.isDeleted && SarimLinkEngine.isTabOwnedLedgerRow(it) }.forEach { led ->
      val keep = when (led.sourceType.uppercase()) {
        "SALE" -> activeSales[led.sourceId]?.let { s ->
          s.addToLedger && (s.mode == "COLLECTION" || s.mode == "MONEY_OUT" || (s.mode == "SALE" && s.paymentType == "CASH"))
        } == true
        "PAYMENT" -> activePayments[led.sourceId]?.addToLedger == true
        "CALCULATOR" -> activeCalcs[led.sourceId]?.addToLedger == true
        else -> true
      }
      if (!keep) {
        if (softDeleteLedgerWithTombstone(led, now)) changed = true
      }
    }

    // 2. Ensure Sales with addToLedger=true have an up-to-date ledger row
    activeSales.values.filter { s ->
      !s.isRepSale && s.addToLedger && (
        (s.mode == "SALE" && s.paymentType == "CASH" && s.totalValue > 0.0) ||
          ((s.mode == "COLLECTION" || s.mode == "MONEY_OUT") && (s.amountReceived > 0.0 || s.totalValue > 0.0))
        )
    }.forEach { s ->
      val lid = s.ledgerId?.takeIf { it.isNotBlank() } ?: return@forEach
      val amt = if (s.mode == "SALE") s.totalValue else s.amountReceived.takeIf { it > 0.0 } ?: s.totalValue
      val wantType = if (s.mode == "MONEY_OUT") "OUT" else "IN"
      val wantDateStr = s.dateStr.ifBlank { SarimFormat.dateInput(s.dateEpoch) }
      val cur = byId[lid]
      if (
        cur == null ||
        cur.isDeleted ||
        kotlin.math.abs(cur.amount - amt) > 0.01 ||
        cur.party != s.customerName ||
        cur.type != wantType ||
        cur.dateEpoch != s.dateEpoch ||
        cur.dateStr != wantDateStr
      ) {
        dao.upsertLedgerEntry(
          DailyLedgerEntity(
            id = lid,
            dateEpoch = s.dateEpoch,
            type = wantType,
            amount = amt,
            mode = cur?.mode?.takeIf { it.isNotBlank() } ?: "Cash",
            party = s.customerName,
            note = modeLabelForSale(s),
            category = if (s.mode == "SALE") "Cash Sale" else if (s.mode == "COLLECTION") "Collection" else "Customer Payout",
            sourceType = "SALE",
            sourceId = s.id,
            dateStr = wantDateStr,
            linkJson = JsonCodecs.encodeLedgerLink(mapOf("saleId" to s.id, "isRep" to s.isRepSale)),
            createdAt = cur?.createdAt ?: s.createdAt,
            updatedAt = now,
          )
        )
        touchRecycleOnUpsert(SarimFirestoreSchema.COL_DAILY_LEDGER, lid, now)
        changed = true
      }
    }

    // 3. Ensure Payments with addToLedger=true have an up-to-date ledger row
    activePayments.values.filter { it.addToLedger && it.amount > 0.0 }.forEach { tx ->
      val lid = tx.ledgerId?.takeIf { it.isNotBlank() } ?: return@forEach
      val wantType = if (tx.type == "PAYMENT_IN") "IN" else "OUT"
      val wantDateStr = tx.dateStr.ifBlank { SarimFormat.dateInput(tx.dateEpoch) }
      val cur = byId[lid]
      val linkedByManual = cur?.let { !SarimLinkEngine.isTabOwnedLedgerRow(it) } == true
      if (
        !linkedByManual && (
          cur == null ||
            cur.isDeleted ||
            kotlin.math.abs(cur.amount - tx.amount) > 0.01 ||
            cur.party != tx.entityOrExpenseName ||
            cur.type != wantType ||
            cur.dateEpoch != tx.dateEpoch ||
            cur.dateStr != wantDateStr
          )
      ) {
        dao.upsertLedgerEntry(
          DailyLedgerEntity(
            id = lid,
            dateEpoch = tx.dateEpoch,
            type = wantType,
            amount = tx.amount,
            mode = cur?.mode?.takeIf { it.isNotBlank() } ?: "Cash",
            party = tx.entityOrExpenseName,
            note = tx.description,
            category = if (tx.type == "EXPENSE") (tx.category ?: tx.entityOrExpenseName) else tx.type,
            sourceType = "PAYMENT",
            sourceId = tx.id,
            dateStr = tx.dateStr.ifBlank { SarimFormat.dateInput(tx.dateEpoch) },
            linkJson = JsonCodecs.encodeLedgerLink(mapOf("txId" to tx.id, "expenseId" to (tx.expenseId ?: ""))),
            createdAt = cur?.createdAt ?: tx.createdAt,
            updatedAt = now,
          )
        )
        touchRecycleOnUpsert(SarimFirestoreSchema.COL_DAILY_LEDGER, lid, now)
        changed = true
      }
    }

    if (changed) {
      touchTimestampKey("daily_ledger_timestamp", SarimFirestoreSchema.COL_DAILY_LEDGER, now)
    }

    // Every sync / remote change funnels through here, so also re-derive sale links and customer balances.
    reconcileLinkedData(now)
  }

  private fun modeLabelForSale(s: SaleTransactionEntity): String =
    "${s.mode} · ${s.storeName}".trim(' ', '·')

  private suspend fun revertSettlementLinks(s: CalculatorSettlementEntity, now: Long, groupId: String?) {
    val allSales = dao.getAllSales()
    val linkedSalesIds = JsonCodecs.decodeStrings(s.linkedSalesIdsJson).toSet()
    val linkedRepSalesIds = JsonCodecs.decodeStrings(s.linkedRepSalesIdsJson).toSet()

    // Check if transferSaleId is already settled before reversing
    s.transferSaleId?.takeIf { it.isNotBlank() }?.let { tId ->
      allSales.firstOrNull { it.id == tId && !it.isDeleted }?.let { transferSale ->
        if (transferSale.creditReceived || transferSale.partialPaymentReceived > 0.01) {
          throw IllegalStateException("The transfer to ${transferSale.customerName} is already paid or reconciled.")
        }
        dao.softDeleteSale(tId, now)
        enqueueOutboxDelete(
          collection = SarimFirestoreSchema.COL_SALES,
          docId = tId,
          title = "Rep Transfer: ${s.repName} to ${transferSale.customerName}",
          subtitle = "${transferSale.quantityKg} kg",
          amountText = "${transferSale.totalValue}",
          snapshotMap = SarimFirestoreSchema.saleToMap(transferSale),
          groupId = groupId,
        )
      }
    }

    // Revert Admin sales reconciled by this settlement (restores CREDIT status, zeroes amountReceived, clears usedInCalcId)
    allSales.filter { !it.isDeleted && (!it.isRepSale && (it.id in linkedSalesIds || it.usedInCalcId == s.id)) }.forEach { sale ->
      val isDeliverySale = sale.mode == "SALE" && sale.transactionType != "OLD_DEBT"
      val reverted = sale.copy(
        paymentType = if (isDeliverySale) "CREDIT" else sale.paymentType,
        amountReceived = if (isDeliverySale) 0.0 else sale.amountReceived,
        creditReceived = false,
        creditReceivedDate = null,
        creditReceivedTime = null,
        creditReceivedManually = false,
        usedInCalcId = null,
        syncPending = true,
        updatedAt = now,
      )
      dao.upsertSale(reverted)
      enqueueOutboxSet(SarimFirestoreSchema.COL_SALES, reverted.id, SarimFirestoreSchema.saleToMap(reverted))
    }

    // Revert Rep sub-sales (`rep`) linked by this settlement
    allSales.filter { !it.isDeleted && it.isRepSale && (it.id in linkedRepSalesIds || it.usedInCalcId == s.id) }.forEach { repSale ->
      val revertedCredit = if (SarimLinkEngine.isRepCreditSale(repSale)) SarimLinkEngine.creditReceivedWithoutCalc(repSale) else repSale.creditReceived
      val reverted = repSale.copy(
        usedInCalcId = null,
        creditReceived = revertedCredit,
        creditReceivedDate = if (revertedCredit) repSale.creditReceivedDate else null,
        creditReceivedTime = if (revertedCredit) repSale.creditReceivedTime else null,
        creditReceivedManually = if (revertedCredit) repSale.creditReceivedManually else false,
        syncPending = true,
        updatedAt = now,
      )
      dao.upsertSale(reverted)
      enqueueOutboxSet(SarimFirestoreSchema.COL_REP, reverted.id, SarimFirestoreSchema.saleToMap(reverted))
    }

    // Reverse linked return log & return production record
    s.returnLogId?.takeIf { it.isNotBlank() }?.let { rLogId ->
      val log = dao.getAllReturns().firstOrNull { !it.isDeleted && it.id == rLogId }
      if (log != null) {
        dao.softDeleteReturnLog(rLogId, now)
        enqueueOutboxDelete(
          collection = SarimFirestoreSchema.COL_RETURNS,
          docId = rLogId,
          title = "Return: ${log.seller}",
          subtitle = "${s.returnedKg} kg",
          amountText = "${s.returnedKg} kg",
          snapshotMap = SarimFirestoreSchema.returnLogToMap(log),
          groupId = groupId,
        )
      }
    }
    s.returnEntryId?.takeIf { it.isNotBlank() }?.let { rEntryId ->
      val prodRet = dao.getAllProductionEntries().firstOrNull { !it.isDeleted && it.id == rEntryId }
      if (prodRet != null) {
        dao.softDeleteProductionEntry(rEntryId, now)
        enqueueOutboxDelete(
          collection = SarimFirestoreSchema.COL_PRODUCTION,
          docId = rEntryId,
          title = "Return: ${s.repName}",
          subtitle = "${s.returnedKg} kg",
          amountText = "${s.returnedKg} kg",
          snapshotMap = SarimFirestoreSchema.productionToMap(prodRet),
          groupId = groupId,
        )
      }
    }

    // Reverse CHORA if expired was applied
    if (s.expiredKg > 0.0 && s.expiredApplied) {
      dao.getAllRawMaterials().firstOrNull { it.name.equals("CHORA", ignoreCase = true) && !it.isDeleted }?.let { chora ->
        val updatedChora = chora.copy(
          stockKg = (chora.stockKg - s.expiredKg).coerceAtLeast(0.0),
          collectedKg = (chora.collectedKg - s.expiredKg).coerceAtLeast(0.0),
          syncPending = true,
          updatedAt = now,
        )
        dao.upsertRawMaterial(updatedChora)
        enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, updatedChora.id, SarimFirestoreSchema.materialToMap(updatedChora))
      }
    }

    // Soft-delete prior ledger rows created by this settlement
    var touchedLedger = false
    dao.getAllDailyLedger().filter { !it.isDeleted && it.sourceType == "CALCULATOR" && it.sourceId == s.id }.forEach { l ->
      if (softDeleteLedgerWithTombstone(l, now, groupId = groupId)) touchedLedger = true
    }
    if (touchedLedger) touchTimestampKey("daily_ledger_timestamp", SarimFirestoreSchema.COL_DAILY_LEDGER, now)
  }

  suspend fun saveCalculatorSettlement(settlement: CalculatorSettlementEntity) {
    val now = epochMillis()
    val existing = dao.getAllSettlements().firstOrNull { it.id == settlement.id && !it.isDeleted }

    val dateStr = settlement.dateStr.ifBlank { SarimFormat.dateInput(settlement.dateEpoch) }
    val statusClass = when {
      settlement.status.contains("SHORT", ignoreCase = true) -> "status-short"
      settlement.status.contains("OVER", ignoreCase = true) -> "status-over"
      else -> "status-ok"
    }

    val oldFieldCatsLower = existing?.let { OperatingCategoriesHelper.settlementCategoryNames(it, isFieldExpense = true).mapTo(hashSetOf()) { n -> n.lowercase() } }.orEmpty()
    val oldCommCatsLower = existing?.let { OperatingCategoriesHelper.settlementCategoryNames(it, isFieldExpense = false).mapTo(hashSetOf()) { n -> n.lowercase() } }.orEmpty()
    val newFieldCatsLower = OperatingCategoriesHelper.settlementCategoryNames(settlement, isFieldExpense = true).mapTo(hashSetOf()) { it.lowercase() }
    val newCommCatsLower = OperatingCategoriesHelper.settlementCategoryNames(settlement, isFieldExpense = false).mapTo(hashSetOf()) { it.lowercase() }
    val removedFieldCatsLower = oldFieldCatsLower - newFieldCatsLower
    val removedCommCatsLower = oldCommCatsLower - newCommCatsLower

    JsonCodecs.decodeLineItems(settlement.expenseItemsJson).forEach {
      appendCategoryToKv("field_expense_categories", it.category, now)
    }
    JsonCodecs.decodeLineItems(settlement.commissionItemsJson).forEach {
      appendCategoryToKv("commission_categories", it.category, now)
    }

    val history = existing?.let { JsonCodecs.decodeEditHistory(it.editHistoryJson) }?.toMutableList() ?: mutableListOf()
    if (existing != null) {
      val origDateStr = existing.dateStr.ifBlank { SarimFormat.dateInput(existing.dateEpoch) }
      val changes = SarimLinkEngine.buildEditDiffs(
        listOf(
          QuadrupleDiff("seller", "Rep", existing.repName, settlement.repName),
          QuadrupleDiff("dateStr", "Date", origDateStr, dateStr),
          QuadrupleDiff("totalSold", "Total Sold", existing.totalSoldKg.toString(), settlement.totalSoldKg.toString()),
          QuadrupleDiff("returned", "Returned", existing.returnedKg.toString(), settlement.returnedKg.toString()),
          QuadrupleDiff("expired", "Expired", existing.expiredKg.toString(), settlement.expiredKg.toString()),
          QuadrupleDiff("shared", "Shared", existing.sharedDeductionKg.toString(), settlement.sharedDeductionKg.toString()),
          QuadrupleDiff("creditQty", "Credit Qty", existing.creditSalesQty.toString(), settlement.creditSalesQty.toString()),
          QuadrupleDiff("prevColl", "Recovered Credit", existing.recoveredCredit.toString(), settlement.recoveredCredit.toString()),
          QuadrupleDiff("fieldExpenses", "Field Expenses", existing.fieldExpenses.toString(), settlement.fieldExpenses.toString()),
          QuadrupleDiff("commissionPaid", "Comm Paid", existing.commissionPaid.toString(), settlement.commissionPaid.toString()),
          QuadrupleDiff("received", "Cash Received", existing.receivedCash.toString(), settlement.receivedCash.toString()),
          QuadrupleDiff("status", "Status", existing.status, settlement.status),
        )
      )
      history.add(0, EditHistoryEntry(now, "Edited Settlement · ${settlement.repName}", by = creatorName().orEmpty().ifBlank { "Admin" }, changes = changes))
    }

    val isFullEdit = if (existing == null) {
      false
    } else {
      val origDateStr = existing.dateStr.ifBlank { SarimFormat.dateInput(existing.dateEpoch) }
      val origRetType = existing.returnType ?: if (!existing.returnRep.isNullOrBlank()) "TRANSFER" else "RETURN"
      val newRetType = settlement.returnType ?: if (!settlement.returnRep.isNullOrBlank()) "TRANSFER" else "RETURN"
      val origRetTarget = if (origRetType.equals("TRANSFER", true)) existing.returnRep.orEmpty() else existing.returnStoreKey
      val newRetTarget = if (newRetType.equals("TRANSFER", true)) settlement.returnRep.orEmpty() else settlement.returnStoreKey
      !settlement.repName.equals(existing.repName, ignoreCase = false) ||
        dateStr != origDateStr ||
        kotlin.math.abs(SarimLinkEngine.round2(settlement.totalSoldKg) - SarimLinkEngine.round2(existing.totalSoldKg)) > 0.005 ||
        kotlin.math.abs(SarimLinkEngine.round2(settlement.returnedKg) - SarimLinkEngine.round2(existing.returnedKg)) > 0.005 ||
        kotlin.math.abs(SarimLinkEngine.round2(settlement.expiredKg) - SarimLinkEngine.round2(existing.expiredKg)) > 0.005 ||
        (settlement.returnedKg > 0.0001 && (
          !newRetType.equals(origRetType, ignoreCase = true) ||
            !newRetTarget.equals(origRetTarget, ignoreCase = true)
          ))
    }

    if (existing != null && !isFullEdit) {
      if (com.example.data.backup.YearCloseMerge.isMergedId(existing.id) || existing.isMerged) {
        throw IllegalStateException("Merged opening balance records cannot be modified or deleted.")
      }
      var touchedLedger = false
      dao.getAllDailyLedger().filter { !it.isDeleted && it.sourceType == "CALCULATOR" && it.sourceId == existing.id }.forEach { l ->
        if (softDeleteLedgerWithTombstone(l, now)) touchedLedger = true
      }
      val quickUpdated = settlement.copy(
        fromDateEpoch = existing.fromDateEpoch,
        dateStr = dateStr,
        returnStoreKey = existing.returnStoreKey,
        returnLogId = existing.returnLogId,
        returnEntryId = existing.returnEntryId,
        transferSaleId = existing.transferSaleId,
        returnRep = existing.returnRep,
        returnType = existing.returnType,
        statusClass = statusClass,
        expiredApplied = existing.expiredApplied,
        linkedSalesIdsJson = existing.linkedSalesIdsJson,
        linkedRepSalesIdsJson = existing.linkedRepSalesIdsJson,
        linkedRepReturnIdsJson = existing.linkedRepReturnIdsJson,
        editHistoryJson = JsonCodecs.encodeEditHistory(history.take(100)),
        isEdited = true,
        editedAt = editedAtIso(now),
        isMerged = existing.isMerged,
        createdAt = existing.createdAt,
        syncPending = true,
        updatedAt = now,
      )
      dao.upsertSettlement(quickUpdated)
      enqueueOutboxSet(SarimFirestoreSchema.COL_CALCULATOR, quickUpdated.id, SarimFirestoreSchema.settlementToMap(quickUpdated))
      writeCalculatorLedgerEntries(quickUpdated, dateStr, now, touchedLedger)
      if (removedFieldCatsLower.isNotEmpty() || removedCommCatsLower.isNotEmpty()) {
        OperatingCategoriesHelper.pruneSettlementCategories(
          dao = dao,
          safeReader = safeReader,
          uuidRegistry = uuidRegistry,
          now = now,
          markDirty = true,
          extraRemovedFieldLower = removedFieldCatsLower,
          extraRemovedCommLower = removedCommCatsLower,
        )
      }
      return
    }

    if (existing != null) {
      SarimLinkEngine.getCalcEditBlockReason(
        entry = existing,
        settlements = dao.getAllSettlements(),
        sales = dao.getAllSales(),
        production = dao.getAllProductionEntries(),
        stockTransfers = dao.getAllStockTransfers(),
        rawMaterials = dao.getAllRawMaterials(),
      )?.let { msg -> throw IllegalStateException(msg) }
      revertSettlementLinks(existing, now, groupId = null)
    }

    var returnLogId: String? = null
    var returnEntryId: String? = null
    var transferSaleId: String? = null
    var effectiveReturnType: String? = null
    var effectiveReturnRep: String? = null
    val isTransfer = settlement.returnedKg > 0.0 &&
      settlement.returnType.equals("TRANSFER", ignoreCase = true) &&
      !settlement.returnRep.isNullOrBlank()

    if (isTransfer) {
      val targetRep = settlement.returnRep!!.trim()
      val targetContact = dao.getAllCustomers().firstOrNull {
        !it.isDeleted && !it.isRepCustomer && it.name.equals(targetRep, ignoreCase = true)
      }
      val fallbackStorePrice = dao.getAllStores().firstOrNull { !it.isDeleted && it.storeKey == settlement.returnStoreKey }?.salePricePerKg
        ?: dao.getAllStores().firstOrNull { !it.isDeleted }?.salePricePerKg
        ?: 0.0
      val transferUnitPrice = targetContact?.customSalePrice?.takeIf { it > 0.0 } ?: fallbackStorePrice
      val transferTotal = SarimLinkEngine.round2(settlement.returnedKg * transferUnitPrice)
      val transferCostPerKg = (if (settlement.netSoldKg > 0.0001 && settlement.totalCost > 0.0) settlement.totalCost / settlement.netSoldKg else 0.0)
        .takeIf { it > 0.0 }
        ?: com.example.util.CostIndex.build(dao.getAllProductionEntries().filter { !it.isDeleted }).costPerKgOrFormula(
          storeKey = settlement.returnStoreKey.ifBlank { com.example.util.DefaultStore.resolve(dao.getAllStores(), "")?.storeKey.orEmpty() },
          dateStr = dateStr,
          stores = dao.getAllStores().filter { !it.isDeleted },
          production = dao.getAllProductionEntries().filter { !it.isDeleted },
          formulas = dao.getAllFormulas().filter { !it.isDeleted },
          materials = dao.getAllRawMaterials().filter { !it.isDeleted },
        )
      val transferTotalCost = SarimLinkEngine.round2(settlement.returnedKg * transferCostPerKg)
      val transferProfit = SarimLinkEngine.round2(transferTotal - transferTotalCost)
      val tId = SarimUuid.generateUUID(SarimUuid.PREFIX_SALE, tsMs = now)
      val transferSale = SaleTransactionEntity(
        id = tId,
        dateEpoch = settlement.dateEpoch,
        mode = "SALE",
        customerId = "",
        customerName = targetRep,
        repName = targetRep,
        storeKey = "",
        storeName = "",
        quantityKg = SarimLinkEngine.round2(settlement.returnedKg),
        pricePerKg = transferUnitPrice,
        totalValue = transferTotal,
        totalCost = transferTotalCost,
        profit = transferProfit,
        paymentType = "CREDIT",
        amountReceived = 0.0,
        dateStr = dateStr,
        supplyDate = dateStr,
        timeStr = SarimFormat.formatTime(now),
        creditReceived = false,
        isRepSale = false,
        affectsInventory = false,
        isRepTransfer = true,
        repTransferFrom = settlement.repName,
        notes = "Transferred from ${settlement.repName}",
        transactionType = "SALE",
        syncPending = true,
        createdAt = now,
        updatedAt = now,
      )
      dao.upsertSale(transferSale)
      enqueueOutboxSet(SarimFirestoreSchema.COL_SALES, transferSale.id, SarimFirestoreSchema.saleToMap(transferSale))
      transferSaleId = transferSale.id
      effectiveReturnType = "TRANSFER"
      effectiveReturnRep = targetRep
    } else if (settlement.returnedKg > 0.0 && settlement.returnStoreKey.isNotBlank()) {
      val log = ReturnLogEntity(
        id = SarimUuid.generateUUID(SarimUuid.PREFIX_RETLOG, tsMs = now),
        date = dateStr,
        time = SarimFormat.formatTime(now),
        store = settlement.returnStoreKey,
        quantity = settlement.returnedKg,
        seller = settlement.repName,
        dateEpoch = settlement.dateEpoch,
        updatedAt = now,
      )
      returnLogId = log.id
      dao.upsertReturnLog(log)
      enqueueOutboxSet(SarimFirestoreSchema.COL_RETURNS, log.id, SarimFirestoreSchema.returnLogToMap(log))

      val allStores = dao.getAllStores().filter { !it.isDeleted }
      val allProduction = dao.getAllProductionEntries().filter { !it.isDeleted }
      val allFormulas = dao.getAllFormulas().filter { !it.isDeleted }
      val allMaterials = dao.getAllRawMaterials().filter { !it.isDeleted }
      val retStore = allStores.firstOrNull { it.storeKey == settlement.returnStoreKey }
      val retSalePrice = retStore?.salePricePerKg ?: 0.0
      val retCostPerKg = com.example.util.CostIndex.build(allProduction).costPerKgOrFormula(
        storeKey = settlement.returnStoreKey,
        dateStr = dateStr,
        stores = allStores,
        production = allProduction,
        formulas = allFormulas,
        materials = allMaterials,
      )
      val retTotalCost = SarimLinkEngine.round2(settlement.returnedKg * retCostPerKg)
      val retTotalValue = SarimLinkEngine.round2(settlement.returnedKg * retSalePrice)
      val retTotalProfit = SarimLinkEngine.round2(retTotalValue - retTotalCost)
      val retProfitPerKg = SarimLinkEngine.round2(retSalePrice - retCostPerKg)
      val prodReturn = ProductionEntryEntity(
        id = SarimUuid.generateUUID(SarimUuid.PREFIX_RET, tsMs = now),
        dateEpoch = settlement.dateEpoch,
        storeKey = settlement.returnStoreKey,
        storeName = retStore?.name ?: settlement.returnStoreKey.uppercase(),
        formulaId = retStore?.formulaId ?: "",
        formulaName = "Return",
        grossWeightKg = settlement.returnedKg,
        containerWeightKg = 0.0,
        netWeightKg = settlement.returnedKg,
        formulaUnitsUsed = 0.0,
        formulaUnitCost = 0.0,
        totalFormulaCost = retTotalCost,
        costPerKg = retCostPerKg,
        salePricePerKg = retSalePrice,
        profitPerKg = retProfitPerKg,
        totalValue = retTotalValue,
        totalProfit = retTotalProfit,
        dateStr = dateStr,
        timeStr = SarimFormat.formatTime(now),
        isReturn = true,
        returnedBy = settlement.repName,
        returnNote = "Returned by ${settlement.repName}",
        returnLogId = returnLogId,
        createdBy = creatorName(),
        syncPending = true,
        createdAt = now,
        updatedAt = now,
      )
      returnEntryId = prodReturn.id
      dao.upsertProductionEntry(prodReturn)
      enqueueOutboxSet(SarimFirestoreSchema.COL_PRODUCTION, prodReturn.id, SarimFirestoreSchema.productionToMap(prodReturn))
      effectiveReturnType = "RETURN"
    }

    // Reconcile pending Admin deliveries (customerName == repName, paymentType == CREDIT, !creditReceived) + Rep sub-sales + Rep returns
    val allSales = dao.getAllSales()
    val allSettlements = dao.getAllSettlements()
    val cycle = SarimLinkEngine.getCalcCycleSelection(
      repName = settlement.repName,
      sales = allSales,
      settlements = allSettlements,
      manualFromEpoch = settlement.fromDateEpoch,
      toEpoch = settlement.toDateEpoch,
      excludeCalcId = settlement.id,
    )

    // Credit is stamped as received on the settlement's own date so a back-dated settlement stays inside its period.
    val settleDate = dateStr
    val settleTime = SarimFormat.formatTime(now)
    val linkedSalesIds = mutableListOf<String>()
    cycle.selectedDeliveries.forEach { delivery ->
      val reconciled = SarimLinkEngine.markDeliveryReconciled(delivery, settlement.id, settleDate, settleTime, now)
      dao.upsertSale(reconciled)
      enqueueOutboxSet(SarimFirestoreSchema.COL_SALES, reconciled.id, SarimFirestoreSchema.saleToMap(reconciled))
      linkedSalesIds += reconciled.id
    }

    val linkedRepSalesIds = mutableListOf<String>()
    cycle.pendingRepSales.forEach { repSale ->
      // Reconciled credit sales are settled by the Calculator, so mark them received (Collections stay as-is).
      val reconciled = SarimLinkEngine.markRepSaleReconciled(repSale, settlement.id, settleDate, settleTime, now)
      dao.upsertSale(reconciled)
      enqueueOutboxSet(SarimFirestoreSchema.COL_REP, reconciled.id, SarimFirestoreSchema.saleToMap(reconciled))
      linkedRepSalesIds += reconciled.id
    }

    val coveredReturnIds = SarimLinkEngine.pickReturnsCovered(
      pending = cycle.pendingReturns,
      retTarget = settlement.returnedKg,
      expTarget = settlement.expiredKg,
    ).map { it.id }

    // Rep returns covered by this settlement carry the link on the row too (background only, nothing visible):
    // the balance logic reads `linkedRepReturnIds`, and the row is locked / reverted together with the settlement.
    val coveredReturnSet = coveredReturnIds.toSet()
    cycle.pendingReturns.filter { it.id in coveredReturnSet }.forEach { ret ->
      val stamped = SarimLinkEngine.stampReturnReconciled(ret, settlement.id, now)
      dao.upsertSale(stamped)
      enqueueOutboxSet(SarimFirestoreSchema.COL_SALES, stamped.id, SarimFirestoreSchema.saleToMap(stamped))
    }

    val updatedSettlement = settlement.copy(
      dateStr = dateStr,
      returnStoreKey = if (isTransfer) "" else if (settlement.returnedKg > 0.0) settlement.returnStoreKey else "",
      returnLogId = returnLogId,
      returnEntryId = returnEntryId,
      transferSaleId = transferSaleId,
      returnRep = effectiveReturnRep,
      returnType = effectiveReturnType,
      statusClass = statusClass,
      expiredApplied = settlement.expiredKg > 0.0,
      linkedSalesIdsJson = JsonCodecs.encodeStrings(linkedSalesIds),
      linkedRepSalesIdsJson = JsonCodecs.encodeStrings(linkedRepSalesIds),
      linkedRepReturnIdsJson = JsonCodecs.encodeStrings(coveredReturnIds),
      editHistoryJson = JsonCodecs.encodeEditHistory(history.take(100)),
      isEdited = existing != null,
      editedAt = if (existing != null) editedAtIso(now) else null,
      isMerged = existing?.isMerged == true,
      createdAt = existing?.createdAt ?: settlement.createdAt,
      syncPending = true,
      updatedAt = now,
    )
    dao.upsertSettlement(updatedSettlement)
    enqueueOutboxSet(SarimFirestoreSchema.COL_CALCULATOR, updatedSettlement.id, SarimFirestoreSchema.settlementToMap(updatedSettlement))

    if (settlement.expiredKg > 0.0) {
      val chora = dao.getAllRawMaterials().firstOrNull { it.name.equals("CHORA", ignoreCase = true) && !it.isDeleted }
      if (chora != null) {
        val updatedChora = chora.copy(
          stockKg = chora.stockKg + settlement.expiredKg,
          collectedKg = chora.collectedKg + settlement.expiredKg,
          syncPending = true,
          updatedAt = now,
        )
        dao.upsertRawMaterial(updatedChora)
        enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, updatedChora.id, SarimFirestoreSchema.materialToMap(updatedChora))
      }
    }

    writeCalculatorLedgerEntries(updatedSettlement, dateStr, now, touchedBefore = false)
    // Reconciling / re-saving a settlement changes which rep sales and returns count toward balances.
    reconcileLinkedData(now)
    if (removedFieldCatsLower.isNotEmpty() || removedCommCatsLower.isNotEmpty()) {
      OperatingCategoriesHelper.pruneSettlementCategories(
        dao = dao,
        safeReader = safeReader,
        uuidRegistry = uuidRegistry,
        now = now,
        markDirty = true,
        extraRemovedFieldLower = removedFieldCatsLower,
        extraRemovedCommLower = removedCommCatsLower,
      )
    }
  }

  private suspend fun writeCalculatorLedgerEntries(
    settlement: CalculatorSettlementEntity,
    dateStr: String,
    now: Long,
    touchedBefore: Boolean,
  ) {
    var touched = touchedBefore
    if (settlement.addToLedger) {
      val calcLink = JsonCodecs.encodeLedgerLink(mapOf("calcId" to settlement.id))
      val grossCashIn = SarimLinkEngine.round2(settlement.receivedCash + settlement.fieldExpenses + settlement.commissionPaid)
      if (grossCashIn > 0.0) {
        val row = DailyLedgerEntity(
          dateEpoch = settlement.dateEpoch,
          type = "IN",
          amount = grossCashIn,
          mode = "Cash",
          party = settlement.repName,
          note = if (settlement.fieldExpenses > 0.0 || settlement.commissionPaid > 0.0) "Rep Gross Cash Collected" else "Rep Settlement Cash",
          category = "Calculator",
          sourceType = "CALCULATOR",
          sourceId = settlement.id,
          dateStr = dateStr,
          linkJson = calcLink,
          updatedAt = now,
        )
        dao.upsertLedgerEntry(row)
        touchRecycleOnUpsert(SarimFirestoreSchema.COL_DAILY_LEDGER, row.id, now)
        touched = true
      }
      if (settlement.fieldExpenses > 0.0) {
        val row = DailyLedgerEntity(
          dateEpoch = settlement.dateEpoch,
          type = "OUT",
          amount = settlement.fieldExpenses,
          mode = "Cash",
          party = settlement.repName,
          note = "Rep Field Expenses",
          category = "Field Expenses",
          sourceType = "CALCULATOR",
          sourceId = settlement.id,
          dateStr = dateStr,
          linkJson = calcLink,
          updatedAt = now,
        )
        dao.upsertLedgerEntry(row)
        touchRecycleOnUpsert(SarimFirestoreSchema.COL_DAILY_LEDGER, row.id, now)
        touched = true
      }
      if (settlement.commissionPaid > 0.0) {
        val row = DailyLedgerEntity(
          dateEpoch = settlement.dateEpoch,
          type = "OUT",
          amount = settlement.commissionPaid,
          mode = "Cash",
          party = settlement.repName,
          note = "Rep Commission Paid",
          category = "Commission",
          sourceType = "CALCULATOR",
          sourceId = settlement.id,
          dateStr = dateStr,
          linkJson = calcLink,
          updatedAt = now,
        )
        dao.upsertLedgerEntry(row)
        touchRecycleOnUpsert(SarimFirestoreSchema.COL_DAILY_LEDGER, row.id, now)
        touched = true
      }
    }
    if (touched) touchTimestampKey("daily_ledger_timestamp", SarimFirestoreSchema.COL_DAILY_LEDGER, now)
  }

  suspend fun deleteSettlement(id: String) {
    val now = epochMillis()
    val s = dao.getAllSettlements().firstOrNull { it.id == id } ?: return
    if (s.isDeleted) return
    SarimLinkEngine.getCalcEditBlockReason(
      entry = s,
      settlements = dao.getAllSettlements(),
      sales = dao.getAllSales(),
      production = dao.getAllProductionEntries(),
      stockTransfers = dao.getAllStockTransfers(),
      rawMaterials = dao.getAllRawMaterials(),
    )?.let { msg -> throw IllegalStateException(msg) }
    val groupId = SarimUuid.generateUUID("${SarimUuid.PREFIX_GRP}_calc", tsMs = now)

    revertSettlementLinks(s, now, groupId = groupId)

    dao.softDeleteSettlement(id, now)
    enqueueOutboxDelete(
      collection = SarimFirestoreSchema.COL_CALCULATOR,
      docId = id,
      title = "Settlement: ${s.repName}",
      subtitle = "${s.status} · ${s.netSoldKg} kg",
      amountText = "${s.receivedCash}",
      snapshotMap = SarimFirestoreSchema.settlementToMap(s),
      groupId = groupId,
    )
    // Sales / returns released by this settlement count toward customer balances again.
    reconcileLinkedData(now)
    OperatingCategoriesHelper.pruneSettlementCategories(dao, safeReader, uuidRegistry, now = now, markDirty = true)
  }

  suspend fun saveStockTransfer(from: StoreEntity, to: StoreEntity, dateEpoch: Long, qtyKg: Double, note: String) {
    val now = epochMillis()
    // Re-validate against the current database: the screen's figures can be stale after
    // a sync, and other callers must not be able to move stock that is not there.
    if (from.storeKey == to.storeKey) throw IllegalStateException("From and To stores must be different.")
    if (!qtyKg.isFinite() || qtyKg <= 0.0) throw IllegalStateException("Please enter a valid quantity.")
    val liveStores = dao.getAllStores().filter { !it.isDeleted }
    val fromLive = liveStores.firstOrNull { it.storeKey == from.storeKey }
      ?: throw IllegalStateException("Selected store not found.")
    val toLive = liveStores.firstOrNull { it.storeKey == to.storeKey }
      ?: throw IllegalStateException("Selected store not found.")
    val transferDay = SarimFormat.dateInput(dateEpoch)
    val allProds = dao.getAllProductionEntries()
    val allSettlements = dao.getAllSettlements()
    val allTransfers = dao.getAllStockTransfers()
    val allSales = dao.getAllSales()
    // Same rule as the Sales tab: per store, per day. Only what the source store made, got back or received on the
    // transfer day (minus that day's sales and transfers out) can be moved.
    val daySnap = SarimStockCheck.snapshot(fromLive.storeKey, transferDay, allProds, allSales, allSettlements, allTransfers)
    val availableUpTo = daySnap.availableKg
    if (qtyKg - availableUpTo > 1e-6) {
      throw IllegalStateException(
        "Insufficient stock at ${fromLive.name} on $transferDay. Available that day: ${SarimFormat.formatKg(availableUpTo.coerceAtLeast(0.0))} " +
          "(production, returns and transfers in, minus sales and transfers out that day), Requested: ${SarimFormat.formatKg(qtyKg)}.",
      )
    }
    val transfer = StockTransferEntity(
      id = SarimUuid.generateUUID(SarimUuid.PREFIX_TRFPAIR, tsMs = now),
      dateEpoch = dateEpoch,
      fromStoreKey = fromLive.storeKey,
      fromStoreName = fromLive.name,
      toStoreKey = toLive.storeKey,
      toStoreName = toLive.name,
      quantityKg = qtyKg,
      note = note.trim(),
      dateStr = SarimFormat.dateInput(dateEpoch),
      outDocId = SarimUuid.generateUUID(SarimUuid.PREFIX_TRF, tsMs = now),
      inDocId = SarimUuid.generateUUID(SarimUuid.PREFIX_TRF, tsMs = now),
      createdAt = now,
      updatedAt = now,
    )
    dao.upsertStockTransfer(transfer)
    touchRecycleOnUpsert(SarimFirestoreSchema.COL_PRODUCTION, transfer.id, now)
    // One synced document per transfer (the other half is derived in the app).
    val (outPair, _) = SarimFirestoreSchema.stockTransferToOutInMaps(transfer)
    enqueueOutboxSet(SarimFirestoreSchema.COL_PRODUCTION, outPair.first, outPair.second)
    announceLocalTx(SarimFirestoreSchema.COL_PRODUCTION, outPair.first, null, outPair.second)
  }

  suspend fun deleteStockTransfer(id: String) {
    val now = epochMillis()
    val tr = dao.getAllStockTransfers().firstOrNull { it.id == id } ?: return
    if (tr.isDeleted) return
    SarimLinkEngine.getStockTransferDeleteBlockReason(
      transfer = tr,
      production = dao.getAllProductionEntries(),
      sales = dao.getAllSales(),
      stockTransfers = dao.getAllStockTransfers(),
      settlements = dao.getAllSettlements(),
    )?.let { msg -> throw IllegalStateException(msg) }
    val groupId = SarimUuid.generateUUID("${SarimUuid.PREFIX_GRP}_st", tsMs = now)
    val (outPair, inPair) = SarimFirestoreSchema.stockTransferToOutInMaps(tr)
    dao.softDeleteStockTransfer(id, now)
    enqueueOutboxDelete(
      collection = SarimFirestoreSchema.COL_PRODUCTION,
      docId = outPair.first,
      title = "Stock Out: ${tr.fromStoreName} -> ${tr.toStoreName}",
      subtitle = "${tr.quantityKg} kg",
      amountText = "${tr.quantityKg} kg",
      snapshotMap = outPair.second,
      groupId = groupId,
      recordType = "stock_transfer",
    )
    enqueueOutboxDelete(
      collection = SarimFirestoreSchema.COL_PRODUCTION,
      docId = inPair.first,
      title = "Stock In: ${tr.fromStoreName} -> ${tr.toStoreName}",
      subtitle = "${tr.quantityKg} kg",
      amountText = "${tr.quantityKg} kg",
      snapshotMap = inPair.second,
      groupId = groupId,
      recordType = "stock_transfer",
    )
  }

  suspend fun savePaymentTransfer(
    from: PaymentEntityRecord,
    to: PaymentEntityRecord,
    dateEpoch: Long,
    amount: Double,
    note: String,
    photoUri: String,
    editingId: String? = null,
  ) {
    val now = epochMillis()
    // Validate against the CURRENT entities, not the copies the screen captured
    // (a sync in between would otherwise be overwritten with a stale balance).
    val existing = editingId?.let { eid ->
      dao.getAllPaymentTransfers().firstOrNull { it.id == eid && !it.isDeleted }
        ?: throw IllegalStateException("Original transfer not found.")
    }
    if (existing != null &&
      (com.example.data.backup.YearCloseMerge.isMergedId(existing.id) ||
        com.example.data.backup.YearCloseMerge.isMergedId(existing.outDocId) ||
        com.example.data.backup.YearCloseMerge.isMergedId(existing.inDocId))
    ) {
      throw IllegalStateException("This transfer cannot be edited.")
    }
    val amt = SarimLinkEngine.round2(amount)
    if (from.id == to.id) throw IllegalStateException("From and To entities must be different.")
    if (!amt.isFinite() || amt <= 0.0) throw IllegalStateException("Please enter a valid amount.")
    val liveEntities = dao.getAllPaymentEntities().filter { !it.isDeleted }
    val fromLive = liveEntities.firstOrNull { it.id == from.id } ?: throw IllegalStateException("Selected entity not found.")
    val toLive = liveEntities.firstOrNull { it.id == to.id } ?: throw IllegalStateException("Selected entity not found.")
    if (fromLive.isExpenseEntity || toLive.isExpenseEntity) {
      throw IllegalStateException("Expense-only entities cannot be used in a transfer.")
    }
    val effectiveFromBalance = fromLive.currentBalance +
      (if (existing != null && fromLive.id == existing.fromEntityId) existing.amount else 0.0) -
      (if (existing != null && fromLive.id == existing.toEntityId) existing.amount else 0.0)
    if (amt > effectiveFromBalance + 0.004) {
      throw IllegalStateException(
        "${fromLive.name} only has ${SarimFormat.formatRs(effectiveFromBalance.coerceAtLeast(0.0))} available to transfer.",
      )
    }

    val balanceDeltas = linkedMapOf<String, Double>()
    if (existing != null) {
      balanceDeltas[existing.fromEntityId] = (balanceDeltas[existing.fromEntityId] ?: 0.0) + existing.amount
      balanceDeltas[existing.toEntityId] = (balanceDeltas[existing.toEntityId] ?: 0.0) - existing.amount
    }
    balanceDeltas[fromLive.id] = (balanceDeltas[fromLive.id] ?: 0.0) - amt
    balanceDeltas[toLive.id] = (balanceDeltas[toLive.id] ?: 0.0) + amt

    balanceDeltas.forEach { (eid, delta) ->
      if (kotlin.math.abs(delta) <= 1e-6) return@forEach
      val ent = liveEntities.firstOrNull { it.id == eid } ?: return@forEach
      val updatedEnt = ent.copy(currentBalance = ent.currentBalance + delta, syncPending = true, updatedAt = now)
      dao.upsertPaymentEntity(updatedEnt)
      enqueueOutboxSet(SarimFirestoreSchema.COL_ENTITIES, updatedEnt.id, SarimFirestoreSchema.entityToMap(updatedEnt))
    }

    val cleanNote = note.trim()
    val transfer = (existing ?: PaymentTransferEntity(
      id = SarimUuid.generateUUID(SarimUuid.PREFIX_TRFPAIR, tsMs = now),
      dateEpoch = dateEpoch,
      fromEntityId = fromLive.id,
      fromEntityName = fromLive.name,
      toEntityId = toLive.id,
      toEntityName = toLive.name,
      amount = amt,
      outDocId = SarimUuid.generateUUID(SarimUuid.PREFIX_PAY, tsMs = now),
      inDocId = SarimUuid.generateUUID(SarimUuid.PREFIX_PAY, tsMs = now),
      createdAt = now,
    )).copy(
      dateEpoch = dateEpoch,
      fromEntityId = fromLive.id,
      fromEntityName = fromLive.name,
      toEntityId = toLive.id,
      toEntityName = toLive.name,
      amount = amt,
      note = cleanNote,
      photoUri = photoUri,
      dateStr = SarimFormat.dateInput(dateEpoch),
      syncPending = true,
      updatedAt = now,
    )
    dao.upsertPaymentTransfer(transfer)
    touchRecycleOnUpsert(SarimFirestoreSchema.COL_TRANSACTIONS, transfer.id, now)
    // One synced document per transfer (the other half is derived in the app).
    val (outPair, _) = SarimFirestoreSchema.paymentTransferToOutInMaps(transfer)
    enqueueOutboxSet(SarimFirestoreSchema.COL_TRANSACTIONS, outPair.first, outPair.second)
    announceLocalTx(SarimFirestoreSchema.COL_TRANSACTIONS, outPair.first, null, outPair.second)

    if (photoUri.isNotBlank()) {
      upsertPhotoKey("expense:${transfer.outDocId}", photoUri, now)
      upsertPhotoKey("expense:${transfer.inDocId}", photoUri, now)
    } else if (existing?.photoUri?.isNotBlank() == true) {
      markPhotoDeleted("expense:${transfer.outDocId}", now)
      markPhotoDeleted("expense:${transfer.inDocId}", now)
    }
  }

  suspend fun deletePaymentTransfer(id: String, groupIdOverride: String? = null) {
    val now = epochMillis()
    val tr = dao.getAllPaymentTransfers().firstOrNull { it.id == id } ?: return
    if (tr.isDeleted) return
    val groupId = groupIdOverride ?: SarimUuid.generateUUID("${SarimUuid.PREFIX_GRP}_pt", tsMs = now)

    dao.getAllPaymentEntities().firstOrNull { it.id == tr.fromEntityId && !it.isDeleted }?.let { fromEnt ->
      val restored = fromEnt.copy(currentBalance = fromEnt.currentBalance + tr.amount, syncPending = true, updatedAt = now)
      dao.upsertPaymentEntity(restored)
      enqueueOutboxSet(SarimFirestoreSchema.COL_ENTITIES, restored.id, SarimFirestoreSchema.entityToMap(restored))
    }
    dao.getAllPaymentEntities().firstOrNull { it.id == tr.toEntityId && !it.isDeleted }?.let { toEnt ->
      val restored = toEnt.copy(currentBalance = toEnt.currentBalance - tr.amount, syncPending = true, updatedAt = now)
      dao.upsertPaymentEntity(restored)
      enqueueOutboxSet(SarimFirestoreSchema.COL_ENTITIES, restored.id, SarimFirestoreSchema.entityToMap(restored))
    }

    if (tr.photoUri.isNotBlank()) {
      markPhotoDeleted("expense:${tr.outDocId}", now)
      markPhotoDeleted("expense:${tr.inDocId}", now)
    }

    val (outPair, inPair) = SarimFirestoreSchema.paymentTransferToOutInMaps(tr)
    dao.softDeletePaymentTransfer(id, now)
    enqueueOutboxDelete(
      collection = SarimFirestoreSchema.COL_TRANSACTIONS,
      docId = outPair.first,
      title = "Transfer OUT: ${tr.fromEntityName} -> ${tr.toEntityName}",
      subtitle = tr.note,
      amountText = "${tr.amount}",
      snapshotMap = outPair.second,
      groupId = groupId,
      recordType = "payment_transfer",
    )
    enqueueOutboxDelete(
      collection = SarimFirestoreSchema.COL_TRANSACTIONS,
      docId = inPair.first,
      title = "Transfer IN: ${tr.fromEntityName} -> ${tr.toEntityName}",
      subtitle = tr.note,
      amountText = "${tr.amount}",
      snapshotMap = inPair.second,
      groupId = groupId,
      recordType = "payment_transfer",
    )
  }

  suspend fun saveMixCalc(entity: SavedMixCalcEntity) {
    val now = epochMillis()
    dao.upsertMixCalc(entity.copy(updatedAt = now, syncPending = true))
    touchRecycleOnUpsert(SarimFirestoreSchema.COL_FORMULAS, entity.id, now)
    touchTimestampKey("formulas_timestamp", SarimFirestoreSchema.COL_FORMULAS, now)
  }

  suspend fun deleteMixCalc(id: String) {
    val now = epochMillis()
    val mc = dao.getAllMixCalcs().firstOrNull { it.id == id }
    if (mc?.isDeleted == true) return
    dao.softDeleteMixCalc(id, now)
    val snapshot = mc?.let {
      linkedMapOf<String, Any?>(
        "id" to it.id,
        "kind" to it.kind,
        "name" to it.name,
        "formulaId" to it.formulaId,
        "unit" to it.unit,
        "mode" to it.mode,
        "inputValue" to it.inputValue,
      )
    }
    recordSingletonDeletion(
      collection = SarimFirestoreSchema.COL_FORMULAS,
      docId = id,
      title = "Mix Calc: ${mc?.name ?: id}",
      subtitle = mc?.formulaName ?: "",
      amountText = mc?.summaryText ?: "",
      snapshotMap = snapshot,
      recordType = "saved_mix_calcs",
    )
  }

  suspend fun upsertApproval(req: ApprovalRequestEntity) = dao.upsertApproval(req)

  suspend fun resolveApproval(req: ApprovalRequestEntity, approved: Boolean) {
    val status = if (approved) "approved" else "discarded"
    val updated = req.copy(status = if (approved) "APPROVED" else "DISCARDED", syncPending = true)
    dao.upsertApproval(updated)
    enqueueOutboxSet(
      SarimFirestoreSchema.COL_PENDING,
      req.id,
      mapOf(
        "id" to req.id,
        "status" to status,
        "resolvedAt" to epochMillis(),
      ),
    )
  }

  suspend fun getSalesReps(): List<String> {
    val raw = safeReader.getKvByUserKeyOnce("reps")?.value ?: "[]"
    return JsonCodecs.decodeNamedStrings(raw)
      .distinctBy { it.uppercase() }
  }

  suspend fun saveSalesReps(reps: List<String>) {
    val now = epochMillis()
    val clean = JsonCodecs.extractNamedStrings(reps).distinctBy { it.uppercase() }
    dao.upsertKv(
      KvStoreEntity(
        fullKey = "reps",
        userKey = "reps",
        collection = SarimFirestoreSchema.COL_SETTINGS,
        rowType = "settings",
        value = JsonCodecs.encodeStrings(clean),
        ts = now,
        createdAt = now,
      )
    )
    touchTimestampKey("reps_timestamp", SarimFirestoreSchema.COL_SETTINGS, now)
    dao.upsertKv(
      KvStoreEntity(
        fullKey = "reps_dirty",
        userKey = "reps_dirty",
        collection = SarimFirestoreSchema.COL_SETTINGS,
        rowType = "meta",
        value = "1",
        ts = now,
        createdAt = now,
      )
    )
  }

  suspend fun ensureRepInList(name: String) {
    val clean = name.trim()
    if (clean.isBlank()) return
    val current = getSalesReps()
    if (current.none { it.equals(clean, ignoreCase = true) }) {
      saveSalesReps(current + clean)
    }
  }

  suspend fun dropRepFromList(name: String) {
    val clean = name.trim()
    if (clean.isBlank()) return
    val current = getSalesReps()
    val next = current.filter { !it.equals(clean, ignoreCase = true) }
    if (next.size != current.size) {
      saveSalesReps(next)
    }
  }

  suspend fun upsertLocalAppAccount(acct: AppAccountEntity) {
    dao.upsertAccount(acct)
  }

  suspend fun deleteLocalAppAccount(id: String) {
    dao.deleteAccount(id)
  }

  suspend fun readYearCloseMeta(): Triple<Int, Long?, String?> {
    val raw = safeReader.getKvByUserKeyOnce("settings")?.value ?: "{}"
    val obj = runCatching { SarimJsonObject(raw) }.getOrDefault(SarimJsonObject())
    val count = obj.optInt("fyCloseCount", 0)
    val lastAt = if (obj.has("lastYearClosedAt") && !obj.isNull("lastYearClosedAt")) obj.optLong("lastYearClosedAt") else null
    val lastDate = obj.optString("lastYearClosedDate", "").takeIf { it.isNotBlank() }
    return Triple(count, lastAt, lastDate)
  }

  /**
   * Year-close bookkeeping that is not about transactions (the transactions themselves are merged by
   * `SarimBackupService.closeFinancialYear`): carry customer debt and entity balances forward and
   * record the close in settings.
   */
  suspend fun rollBalancesForwardAndMarkYearClosed() {
    val now = epochMillis()
    val customersList = dao.getAllCustomers().filter { !it.isDeleted }
    customersList.forEach { c ->
      val updated = c.copy(oldDebit = c.currentCredit, totalQuantityKg = 0.0, totalSaleValue = 0.0, totalReceived = 0.0, syncPending = true, updatedAt = now)
      dao.upsertCustomer(updated)
      val col = if (updated.isRepCustomer) SarimFirestoreSchema.COL_CLIENTS else SarimFirestoreSchema.COL_CUSTOMERS
      enqueueOutboxSet(col, updated.id, SarimFirestoreSchema.customerToMap(updated))
    }
    val entitiesList = dao.getAllPaymentEntities().filter { !it.isDeleted }
    entitiesList.forEach { e ->
      val type = if (e.currentBalance >= 0) "CREDIT" else "DEBIT"
      val updated = e.copy(openingType = type, openingAmount = kotlin.math.abs(e.currentBalance), syncPending = true, updatedAt = now)
      dao.upsertPaymentEntity(updated)
      enqueueOutboxSet(SarimFirestoreSchema.COL_ENTITIES, updated.id, SarimFirestoreSchema.entityToMap(updated))
    }
    touchTimestampKey("daily_ledger_timestamp", SarimFirestoreSchema.COL_DAILY_LEDGER, now)

    val (prevCount, _, _) = readYearCloseMeta()
    val nextCount = prevCount + 1
    val closedDateStr = SarimFormat.dateInput(now)
    val settingsObj = readSettingsObject().apply {
      put("fyCloseCount", nextCount)
      put("lastYearClosedAt", now)
      put("lastYearClosedDate", closedDateStr)
    }
    writeSettingsObject(settingsObj, now)
  }

  suspend fun readSettingsObject(): SarimJsonObject {
    val raw = safeReader.getKvByUserKeyOnce("settings")?.value ?: "{}"
    return runCatching { SarimJsonObject(raw) }.getOrDefault(SarimJsonObject())
  }

  /** A backup's `settings` replace the local ones when they differ. */
  suspend fun applyBackupSettings(incoming: SarimJsonObject): Boolean {
    if (incoming.length() == 0) return false
    if (readSettingsObject().toString() == incoming.toString()) return false
    writeSettingsObject(incoming, epochMillis())
    return true
  }

  /** Reverse of a year close: put the counters back to the backup's snapshot. */
  suspend fun restoreYearCloseMeta(count: Int, lastAt: Long?, lastDate: String?) {
    val now = epochMillis()
    val obj = readSettingsObject().apply {
      put("fyCloseCount", count)
      put("lastYearClosedAt", lastAt ?: com.example.platform.SarimJsonNull)
      put("lastYearClosedDate", lastDate ?: com.example.platform.SarimJsonNull)
    }
    writeSettingsObject(obj, now)
  }

  private suspend fun writeSettingsObject(settingsObj: SarimJsonObject, now: Long) {
    dao.upsertKv(
      KvStoreEntity(
        fullKey = "settings",
        userKey = "settings",
        collection = SarimFirestoreSchema.COL_SETTINGS,
        rowType = "settings",
        value = settingsObj.toString(),
        ts = now,
        createdAt = now,
      )
    )
    touchTimestampKey("settings_timestamp", SarimFirestoreSchema.COL_SETTINGS, now)
    dao.upsertKv(
      KvStoreEntity(
        fullKey = "settings_dirty",
        userKey = "settings_dirty",
        collection = SarimFirestoreSchema.COL_SETTINGS,
        rowType = "meta",
        value = "1",
        ts = now,
        createdAt = now,
      )
    )
  }

  /**
   * Rebuilds every customer's stored debt from their live transactions. A stored value can go stale (for example
   * a leftover -1,500 on a customer with no transactions); only customers whose value differs are rewritten.
   */
  /** Re-derives one customer's stored debt from their live transactions (call after their sales change). */
  private suspend fun refreshStoredCredit(
    name: String,
    isRep: Boolean,
    now: Long = epochMillis(),
    customerId: String? = null,
  ) {
    if (name.isBlank() && customerId.isNullOrBlank()) return
    val live = SarimLinkEngine.liveBalances(dao.getAllSales(), dao.getAllSettlements())
    val allCusts = dao.getAllCustomers().filter { !it.isDeleted && it.isRepCustomer == isRep }
    val cust = customerId?.takeIf { it.isNotBlank() }?.let { cid -> allCusts.firstOrNull { it.id == cid } }
      ?: allCusts.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }
      ?: return
    val resolvedName = cust.name.ifBlank { name }
    val target = (live[SarimLinkEngine.liveKey(resolvedName, isRep)] ?: live[SarimLinkEngine.liveKey(name, isRep)] ?: return).coerceAtLeast(0.0)
    if (kotlin.math.abs(cust.currentCredit - target) > 0.01) {
      val updated = cust.copy(currentCredit = target, syncPending = true, updatedAt = now)
      dao.upsertCustomer(updated)
      val col = if (updated.isRepCustomer) SarimFirestoreSchema.COL_CLIENTS else SarimFirestoreSchema.COL_CUSTOMERS
      enqueueOutboxSet(col, updated.id, SarimFirestoreSchema.customerToMap(updated))
    }
  }

  /**
   * Gives settled credit sales that lack a payment date the date of the Calculator settlement that paid them.
   * Sales without a linked, dated settlement are left alone (the real day is unknown). Balances are untouched.
   */
  suspend fun fillSettledPaymentDates(): Int {
    val now = epochMillis()
    val dates = dao.getAllSettlements().filter { !it.isDeleted && it.dateStr.isNotBlank() }.associate { it.id to it.dateStr }
    var n = 0
    dao.getAllSales()
      .filter { !it.isDeleted && it.mode == "SALE" && it.paymentType == "CREDIT" && it.creditReceived && it.creditReceivedDate.isNullOrBlank() }
      .forEach { s ->
        val d = s.usedInCalcId?.let { dates[it] } ?: return@forEach
        val u = s.copy(creditReceivedDate = d, syncPending = true, updatedAt = now)
        dao.upsertSale(u)
        enqueueOutboxSet(if (u.isRepSale) SarimFirestoreSchema.COL_REP else SarimFirestoreSchema.COL_SALES, u.id, SarimFirestoreSchema.saleToMap(u))
        n++
      }
    return n
  }

  suspend fun rebuildCustomerBalances(): Int {
    val now = epochMillis()
    val sales = dao.getAllSales()
    val settlements = dao.getAllSettlements()
    if (sales.isEmpty()) return 0
    val live = SarimLinkEngine.liveBalances(sales, settlements)
    var fixed = 0
    dao.getAllCustomers().filter { !it.isDeleted }.forEach { c ->
      val key = SarimLinkEngine.liveKey(c.name, c.isRepCustomer)
      val target = (live[key] ?: 0.0).coerceAtLeast(0.0)
      // A customer with no local transactions keeps a positive stored debt (their sales may not be synced yet);
      // only a negative leftover is cleared.
      val safeToRewrite = key in live || c.currentCredit < -0.01
      if (safeToRewrite && kotlin.math.abs(c.currentCredit - target) > 0.01) {
        val updated = c.copy(currentCredit = target, syncPending = true, updatedAt = now)
        dao.upsertCustomer(updated)
        val col = if (updated.isRepCustomer) SarimFirestoreSchema.COL_CLIENTS else SarimFirestoreSchema.COL_CUSTOMERS
        enqueueOutboxSet(col, updated.id, SarimFirestoreSchema.customerToMap(updated))
        fixed++
      }
    }
    return fixed
  }

  data class AlignmentSummary(
    val settlements: Int,
    val deliveries: Int,
    val deliveryKg: Double,
    val returns: Int,
    val returnKg: Double,
    val repCreditSales: Int,
    val collections: Int,
  ) {
    val isEmpty: Boolean get() = deliveries + returns + repCreditSales + collections == 0
  }

  /**
   * Marks, for every live Calculator settlement, the records inside its From–To period that it should already have
   * settled (see [SarimLinkEngine.planSettlementAlignment]). With [apply] false nothing is written and the counts are a preview.
   */
  suspend fun alignSettlementLinks(apply: Boolean): AlignmentSummary {
    val now = epochMillis()
    val plan = SarimLinkEngine.planSettlementAlignment(dao.getAllSales(), dao.getAllSettlements(), now)
    val summary = AlignmentSummary(
      settlements = plan.lines.size,
      deliveries = plan.lines.sumOf { it.deliveries },
      deliveryKg = SarimLinkEngine.round2(plan.lines.sumOf { it.deliveryKg }),
      returns = plan.lines.sumOf { it.returns },
      returnKg = SarimLinkEngine.round2(plan.lines.sumOf { it.returnKg }),
      repCreditSales = plan.lines.sumOf { it.repCreditSales },
      collections = plan.lines.sumOf { it.collections },
    )
    if (!apply || plan.isEmpty) return summary
    plan.updatedSales.forEach { sale ->
      dao.upsertSale(sale)
      enqueueOutboxSet(if (sale.isRepSale) SarimFirestoreSchema.COL_REP else SarimFirestoreSchema.COL_SALES, sale.id, SarimFirestoreSchema.saleToMap(sale))
    }
    plan.updatedSettlements.forEach { st ->
      dao.upsertSettlement(st)
      enqueueOutboxSet(SarimFirestoreSchema.COL_CALCULATOR, st.id, SarimFirestoreSchema.settlementToMap(st))
    }
    rebuildCustomerBalances()
    return summary
  }

  suspend fun repairSaleLinks(): Int {
    val now = epochMillis()
    val allSales = dao.getAllSales()
    val plan = SarimLinkEngine.planLinkRepairs(allSales, now)
    if (plan.updatedSales.isEmpty()) return 0

    val touchedCustomers = linkedSetOf<Pair<String, Boolean>>()
    plan.updatedSales.forEach { s ->
      dao.upsertSale(s)
      val col = if (s.isRepSale) SarimFirestoreSchema.COL_REP else SarimFirestoreSchema.COL_SALES
      enqueueOutboxSet(col, s.id, SarimFirestoreSchema.saleToMap(s))
      if (s.customerName.isNotBlank()) touchedCustomers += (s.customerName.lowercase() to s.isRepSale)
    }

    val updatedSalesAll = dao.getAllSales()
    val settlements = dao.getAllSettlements()
    dao.getAllCustomers().filter { !it.isDeleted }.forEach { c ->
      if ((c.name.lowercase() to c.isRepCustomer) in touchedCustomers) {
        val recomputedCredit = SarimLinkEngine.partyOutstanding(
          name = c.name,
          sales = updatedSalesAll,
          isRepProfile = c.isRepCustomer,
          settlements = settlements,
        )
        if (kotlin.math.abs(c.currentCredit - recomputedCredit) > 0.01) {
          val updatedCust = c.copy(currentCredit = recomputedCredit, syncPending = true, updatedAt = now)
          dao.upsertCustomer(updatedCust)
          val custCol = if (updatedCust.isRepCustomer) SarimFirestoreSchema.COL_CLIENTS else SarimFirestoreSchema.COL_CUSTOMERS
          enqueueOutboxSet(custCol, updatedCust.id, SarimFirestoreSchema.customerToMap(updatedCust))
        }
      }
    }
    return plan.updatedSales.size
  }

  // =====================================================================
  // Database-level cascade + orphan cleanup
  // =====================================================================

  /**
   * Idempotent re-derivation of everything that hangs off sales, safe to run after ANY change to the database
   * (local edit, remote delete/update from sync, restore, approval). It never moves money on its own:
   *  - drops payment links that point at deleted collections and rebuilds each credit sale's paid total / settled flag,
   *  - rebuilds every customer's stored debt and totals from live transactions.
   * Stock/inventory reversals are deliberately NOT repeated here: the device that deleted the record already
   * reversed them and synced the result, so repeating them would double count.
   * Returns the number of records rewritten.
   */
  suspend fun reconcileLinkedData(now: Long = epochMillis()): Int {
    var fixed = 0
    val plan = SarimLinkEngine.planLinkRepairs(dao.getAllSales(), now)
    plan.updatedSales.forEach { s ->
      dao.upsertSale(s)
      enqueueOutboxSet(if (s.isRepSale) SarimFirestoreSchema.COL_REP else SarimFirestoreSchema.COL_SALES, s.id, SarimFirestoreSchema.saleToMap(s))
      fixed++
    }
    fixed += repairMirrorLinks(now)
    fixed += rebuildCustomerBalances()
    return fixed
  }

  /**
   * Keeps one original record per save action: extra daily-ledger copies of the same sale / payment are removed
   * (soft-deleted with a tombstone, so they stay recoverable) and each original is re-linked to the copy that stays.
   * Idempotent. Returns the number of records changed.
   */
  suspend fun repairMirrorLinks(now: Long = epochMillis()): Int {
    val plan = SarimLinkEngine.planMirrorRepairs(
      sales = dao.getAllSales(),
      payments = dao.getAllPaymentTransactions(),
      ledger = dao.getAllDailyLedger(),
      now = now,
      expenses = dao.getAllExpenses(),
    )
    if (plan.isEmpty) return 0
    var changed = 0
    plan.duplicateLedgerIds.forEach { id -> if (softDeleteLedgerByIdWithTombstone(id, now)) changed++ }
    val allExpenses = dao.getAllExpenses()
    plan.duplicateExpenseIds.forEach { id ->
      val exp = allExpenses.firstOrNull { it.id == id && !it.isDeleted } ?: return@forEach
      dao.softDeleteExpense(exp.id, now)
      enqueueOutboxDelete(
        collection = SarimFirestoreSchema.COL_EXPENSES,
        docId = exp.id,
        title = exp.name,
        subtitle = "Duplicate expense copy",
        amountText = "${exp.amount}",
        snapshotMap = SarimFirestoreSchema.expenseToMap(exp),
        groupId = null,
      )
      changed++
    }
    plan.relinkedSales.forEach { s ->
      dao.upsertSale(s)
      enqueueOutboxSet(if (s.isRepSale) SarimFirestoreSchema.COL_REP else SarimFirestoreSchema.COL_SALES, s.id, SarimFirestoreSchema.saleToMap(s))
      changed++
    }
    plan.relinkedPayments.forEach { t ->
      dao.upsertPaymentTransaction(t)
      enqueueOutboxSet(SarimFirestoreSchema.COL_TRANSACTIONS, t.id, SarimFirestoreSchema.transactionToMap(t))
      changed++
    }
    return changed
  }

  data class OrphanTransaction(
    val kind: String,
    val id: String,
    val label: String,
    val amount: Double,
    val reason: String,
  )

  data class OrphanClearResult(val cleared: Int, val skipped: List<OrphanTransaction>, val relinked: Int)

  /**
   * Live transactions whose parent no longer exists. Only records untouched for [olderThanMs] are returned so a
   * parent that has simply not synced to this device yet is never mistaken for a missing one (0 = everything).
   * A check is skipped when its parent table is empty on this device (nothing synced yet).
   */
  suspend fun scanOrphanTransactions(
    olderThanMs: Long = ORPHAN_MIN_AGE_MS,
    now: Long = epochMillis(),
  ): List<OrphanTransaction> {
    val cutoff = now - olderThanMs
    val out = mutableListOf<OrphanTransaction>()
    val sales = dao.getAllSales()
    val liveSales = sales.filter { !it.isDeleted }.associateBy { it.id }
    val livePay = dao.getAllPaymentTransactions().filter { !it.isDeleted }
    val liveCalcs = dao.getAllSettlements().filter { !it.isDeleted }.associateBy { it.id }
    val customers = dao.getAllCustomers().filter { !it.isDeleted }
    val entities = dao.getAllPaymentEntities().filter { !it.isDeleted }
    val stores = dao.getAllStores().filter { !it.isDeleted }

    // Tab-owned ledger rows whose source record is gone.
    dao.getAllDailyLedger().filter { !it.isDeleted && it.updatedAt <= cutoff && SarimLinkEngine.isTabOwnedLedgerRow(it) }.forEach { l ->
      val alive = when (l.sourceType.uppercase()) {
        "SALE" -> l.sourceId in liveSales
        "PAYMENT" -> livePay.any { it.id == l.sourceId }
        "CALCULATOR" -> l.sourceId in liveCalcs
        else -> true
      }
      if (!alive) out += OrphanTransaction("LEDGER", l.id, l.party.ifBlank { l.category }, l.amount, "Its ${l.sourceType.lowercase()} was deleted")
    }

    // Sales / collections of a customer that no longer exists.
    if (customers.isNotEmpty()) {
      sales.filter { !it.isDeleted && it.updatedAt <= cutoff && it.customerName.isNotBlank() }.forEach { s ->
        if (SarimLinkEngine.isRepLinkedAdminSale(s) || s.isRepReturn) return@forEach
        val has = customers.any { it.isRepCustomer == s.isRepSale && (it.id == s.customerId || it.name.equals(s.customerName, true)) }
        if (!has) out += OrphanTransaction("SALE", s.id, "${s.mode}: ${s.customerName}", s.totalValue, "Customer no longer exists")
      }
    }

    // Payments to / from an entity that no longer exists.
    if (entities.isNotEmpty()) {
      livePay.filter { it.updatedAt <= cutoff && it.type != "EXPENSE" && !it.entityId.isNullOrBlank() }.forEach { t ->
        if (entities.none { it.id == t.entityId }) {
          out += OrphanTransaction("PAYMENT", t.id, "${t.type}: ${t.entityOrExpenseName}", t.amount, "Entity no longer exists")
        }
      }
      dao.getAllPaymentTransfers().filter { !it.isDeleted && it.updatedAt <= cutoff }.forEach { t ->
        if (entities.none { it.id == t.fromEntityId } || entities.none { it.id == t.toEntityId }) {
          out += OrphanTransaction("PAYMENT_TRANSFER", t.id, "${t.fromEntityName} to ${t.toEntityName}", t.amount, "An entity in this transfer no longer exists")
        }
      }
    }

    // Stock transfers between stores that no longer exist.
    if (stores.isNotEmpty()) {
      dao.getAllStockTransfers().filter { !it.isDeleted && it.updatedAt <= cutoff }.forEach { t ->
        if (stores.none { it.storeKey == t.fromStoreKey } || stores.none { it.storeKey == t.toStoreKey }) {
          out += OrphanTransaction("STOCK_TRANSFER", t.id, "${t.fromStoreName} to ${t.toStoreName}", t.quantityKg, "A store in this transfer no longer exists")
        }
      }
    }
    return out
  }

  /**
   * Removes the orphans found by [scanOrphanTransactions] (to the Recycle Bin, so they can be restored) with the
   * same reversal as deleting them by hand, then cleans stale payment links. Orphans the normal delete rules refuse
   * to remove (for example stock that is already used) are returned in `skipped`.
   */
  suspend fun clearOrphanTransactions(
    olderThanMs: Long = ORPHAN_MIN_AGE_MS,
    now: Long = epochMillis(),
  ): OrphanClearResult {
    val skipped = mutableListOf<OrphanTransaction>()
    var cleared = 0
    scanOrphanTransactions(olderThanMs, now).forEach { o ->
      val ok = runCatching {
        when (o.kind) {
          "LEDGER" -> {
            val l = dao.getAllDailyLedger().firstOrNull { it.id == o.id } ?: return@runCatching
            dao.softDeleteLedgerEntry(l.id, now)
            recordSingletonDeletion(
              collection = SarimFirestoreSchema.COL_DAILY_LEDGER, docId = l.id,
              title = l.party.ifBlank { l.mode }, subtitle = l.category, amountText = "${l.amount}",
              snapshotMap = SarimFirestoreSchema.dailyLedgerEntryToMap(l),
            )
          }
          "SALE" -> {
            val s = dao.getAllSales().firstOrNull { it.id == o.id } ?: return@runCatching
            applySaleReversalOnDeleteOrEdit(s, now)
            dao.softDeleteSale(s.id, now)
            enqueueOutboxDelete(
              collection = if (s.isRepSale) SarimFirestoreSchema.COL_REP else SarimFirestoreSchema.COL_SALES,
              docId = s.id, title = o.label, subtitle = "${s.quantityKg} kg", amountText = "${s.totalValue}",
              snapshotMap = SarimFirestoreSchema.saleToMap(s),
            )
          }
          "PAYMENT" -> {
            val t = dao.getAllPaymentTransactions().firstOrNull { it.id == o.id } ?: return@runCatching
            revertPaymentTransactionEffects(t, now)
            t.ledgerId?.takeIf { it.isNotBlank() }?.let { softDeleteLedgerByIdWithTombstone(it, now) }
            dao.softDeletePaymentTransaction(t.id, now)
            enqueueOutboxDelete(
              collection = SarimFirestoreSchema.COL_TRANSACTIONS, docId = t.id, title = o.label,
              subtitle = t.description, amountText = "${t.amount}", snapshotMap = SarimFirestoreSchema.transactionToMap(t),
            )
          }
          "PAYMENT_TRANSFER" -> deletePaymentTransfer(o.id)
          "STOCK_TRANSFER" -> deleteStockTransfer(o.id)
        }
      }.isSuccess
      if (ok) cleared++ else skipped += o
    }
    if (cleared > 0) touchTimestampKey("daily_ledger_timestamp", SarimFirestoreSchema.COL_DAILY_LEDGER, now)
    val relinked = reconcileLinkedData(now)
    return OrphanClearResult(cleared, skipped, relinked)
  }

  /**
   * The index comes from the list the screen showed. A sync or another edit can change the list before the delete
   * runs, so when [expected] is given the entry is found by value, and the delete is refused if it is gone.
   */
  private fun resolveHistoryIndex(history: List<EditHistoryEntry>, index: Int, expected: EditHistoryEntry?): Int {
    if (expected == null) {
      if (index !in history.indices) throw IllegalStateException("This history entry no longer exists.")
      return index
    }
    if (history.getOrNull(index) == expected) return index
    val found = history.indexOf(expected)
    if (found < 0) throw IllegalStateException("This history entry has changed or was already deleted. Reopen and try again.")
    return found
  }

  suspend fun deleteCustomerEditHistoryEntry(customerId: String, index: Int, expected: EditHistoryEntry? = null): Boolean {
    val now = epochMillis()
    val existing = dao.getAllCustomers().firstOrNull { it.id == customerId && !it.isDeleted }
      ?: throw IllegalStateException("This customer no longer exists.")
    val history = JsonCodecs.decodeEditHistory(existing.editHistoryJson).toMutableList()
    history.removeAt(resolveHistoryIndex(history, index, expected))
    val nextHistoryJson = JsonCodecs.encodeEditHistory(history)
    val updated = existing.copy(
      editHistoryJson = nextHistoryJson,
      syncPending = true,
      updatedAt = now,
    )
    dao.upsertCustomer(updated)
    val col = if (updated.isRepCustomer) SarimFirestoreSchema.COL_CLIENTS else SarimFirestoreSchema.COL_CUSTOMERS
    enqueueOutboxPatch(col, updated.id, SarimFirestoreSchema.editHistoryPatchMap(updated.id, nextHistoryJson, now))
    return true
  }

  suspend fun deletePaymentEntityEditHistoryEntry(entityId: String, index: Int, expected: EditHistoryEntry? = null): Boolean {
    val now = epochMillis()
    val existing = dao.getAllPaymentEntities().firstOrNull { it.id == entityId && !it.isDeleted }
      ?: throw IllegalStateException("This entity no longer exists.")
    val history = JsonCodecs.decodeEditHistory(existing.editHistoryJson).toMutableList()
    history.removeAt(resolveHistoryIndex(history, index, expected))
    val nextHistoryJson = JsonCodecs.encodeEditHistory(history)
    val updated = existing.copy(
      editHistoryJson = nextHistoryJson,
      syncPending = true,
      updatedAt = now,
    )
    dao.upsertPaymentEntity(updated)
    enqueueOutboxPatch(SarimFirestoreSchema.COL_ENTITIES, updated.id, SarimFirestoreSchema.editHistoryPatchMap(updated.id, nextHistoryJson, now))
    return true
  }

  suspend fun patchSaleGpsAndConfirmCustomer(
    saleId: String,
    lat: Double,
    lng: Double,
    isApproximate: Boolean = false,
  ): String? {
    val now = epochMillis()
    val sale = dao.getAllSales().firstOrNull { it.id == saleId && !it.isDeleted } ?: return null
    val patchedSale = if (sale.latitude == null || sale.longitude == null) {
      val s = sale.copy(latitude = lat, longitude = lng, syncPending = true, updatedAt = now)
      dao.upsertSale(s)
      val saleCol = if (s.isRepSale) SarimFirestoreSchema.COL_REP else SarimFirestoreSchema.COL_SALES
      enqueueOutboxSet(saleCol, s.id, SarimFirestoreSchema.saleToMap(s))
      s
    } else sale

    if (!patchedSale.isRepSale || isApproximate) return null
    val allCusts = dao.getAllCustomers().filter { !it.isDeleted }
    val customer = allCusts.firstOrNull {
      (patchedSale.customerId.isNotBlank() && it.id == patchedSale.customerId) ||
        (it.isRepCustomer && it.name.equals(patchedSale.customerName, ignoreCase = true))
    } ?: return null

    val cluster = SarimLinkEngine.evaluateAutoLocationCluster(
      customer = customer,
      allSales = dao.getAllSales(),
      currentLat = lat,
      currentLng = lng,
      now = now,
    ) ?: return null

    val gpsAddress = "GPS: ${com.example.platform.SarimNumberFormat.fixed(cluster.first, 6)}, ${com.example.platform.SarimNumberFormat.fixed(cluster.second, 6)}"
    val updatedCust = customer.copy(
      address = gpsAddress,
      locationConfirmed = true,
      syncPending = true,
      updatedAt = now,
    )
    dao.upsertCustomer(updatedCust)
    enqueueOutboxPatch(
      SarimFirestoreSchema.COL_CLIENTS,
      updatedCust.id,
      SarimFirestoreSchema.customerPartialPatchMap(
        id = updatedCust.id,
        updatedAt = now,
        address = gpsAddress,
        locationConfirmed = true,
      ),
    )
    return "Location confirmed for ${updatedCust.name} after 3 consistent visits."
  }

  /**
   * Giving a record a new id (audit "duplicate id" fix) would leave anything that points at the old id dangling.
   * Ledger rows are re-pointed by [repointLedgerSource]; if any other record still references the old id the fix is
   * refused, so it can never silently break a collection, settlement or transfer link.
   */
  private suspend fun assertNoOtherReferences(kind: String, id: String) {
    val quoted = "\"$id\""
    val refs = when (kind) {
      "SALE" ->
        dao.getAllSales().any {
          !it.isDeleted && it.id != id &&
            (it.relatedSaleId == id || it.allocationsJson.contains(quoted) || it.collectionAllocsJson.contains(quoted))
        } || dao.getAllSettlements().any {
          !it.isDeleted && (it.transferSaleId == id || it.linkedSalesIdsJson.contains(quoted))
        }
      "PRODUCTION" -> dao.getAllSettlements().any { !it.isDeleted && it.returnEntryId == id }
      "PAYMENT" -> dao.getAllPaymentTransfers().any { !it.isDeleted && (it.outDocId == id || it.inDocId == id) }
      else -> false
    }
    if (refs) {
      throw IllegalStateException(
        "This record is referenced by other records (collections, a Calculator settlement or a transfer). " +
          "Fix or delete those first, then give this record a new id.",
      )
    }
  }

  private suspend fun repointLedgerSource(sourceType: String, oldId: String, newId: String, now: Long) {
    dao.getAllDailyLedger()
      .filter { !it.isDeleted && it.sourceType.equals(sourceType, true) && it.sourceId == oldId }
      .forEach { l ->
        val moved = l.copy(sourceId = newId, syncPending = true, updatedAt = now)
        dao.upsertLedgerEntry(moved)
        touchRecycleOnUpsert(SarimFirestoreSchema.COL_DAILY_LEDGER, moved.id, now)
        enqueueOutboxSet(SarimFirestoreSchema.COL_DAILY_LEDGER, moved.id, SarimFirestoreSchema.dailyLedgerEntryToMap(moved))
      }
  }

  /** Value validation for audit fixes: dates not in the future, numbers finite and in range. */
  private fun auditNumber(v: Double?, label: String, min: Double = 0.0, max: Double = 1_000_000_000.0): Double {
    if (v == null || !v.isFinite()) throw IllegalStateException("$label must be a number.")
    if (v < min) throw IllegalStateException("$label cannot be less than ${SarimLinkEngine.round2(min)}.")
    if (v > max) throw IllegalStateException("$label is too large.")
    return v
  }

  private fun auditDate(epoch: Long): Long {
    if (epoch <= 0L) throw IllegalStateException("Pick a date.")
    if (SarimFormat.isFutureDate(epoch)) throw IllegalStateException("Date cannot be in the future.")
    return epoch
  }

  suspend fun applyAuditFix(recordType: String, recordId: String, valNum: Double): Boolean =
    applyAuditFix(recordType = recordType, recordId = recordId, fieldKey = "", newValue = valNum.toString())

  suspend fun applyAuditFix(
    recordType: String,
    recordId: String,
    fieldKey: String,
    newValue: String,
  ): Boolean {
    val now = epochMillis()
    val numVal = SarimFormat.parseSafeDouble(newValue)
    return when (recordType) {
      "LINK_REPAIR" -> repairSaleLinks() > 0
      "SALE" -> {
        val sale = dao.getAllSales().firstOrNull { it.id == recordId && !it.isDeleted } ?: return false
        val col = if (sale.isRepSale) SarimFirestoreSchema.COL_REP else SarimFirestoreSchema.COL_SALES
        if (fieldKey == "newId") {
          assertNoOtherReferences("SALE", sale.id)
          val newId = SarimUuid.generateUUID(SarimUuid.PREFIX_SALE, tsMs = now)
          val cloned = sale.copy(id = newId, syncPending = true, updatedAt = now)
          dao.upsertSale(cloned)
          repointLedgerSource("SALE", sale.id, newId, now)
          enqueueOutboxSet(col, cloned.id, SarimFirestoreSchema.saleToMap(cloned))
          dao.softDeleteSale(sale.id, now)
          enqueueOutboxDelete(
            collection = col,
            docId = sale.id,
            title = "Replaced Duplicate ID: ${sale.customerName}",
            subtitle = sale.id,
            amountText = "${sale.totalValue}",
            snapshotMap = SarimFirestoreSchema.saleToMap(sale),
          )
          return true
        }
        fun adjustSaleSettlementAfterValueChange(s: SaleTransactionEntity): SaleTransactionEntity {
          return when {
            s.paymentType.equals("CASH", ignoreCase = true) -> {
              s.copy(amountReceived = s.totalValue, creditReceived = true, creditReceivedDate = null, creditReceivedTime = null, creditReceivedManually = false)
            }
            s.mode == "SALE" && s.paymentType.equals("CREDIT", ignoreCase = true) -> {
              val hasCollectionAllocs = JsonCodecs.decodeCollectionAllocs(s.collectionAllocsJson).isNotEmpty()
              if (hasCollectionAllocs) {
                s
              } else {
                val clampedPartial = s.partialPaymentReceived.coerceAtMost(s.totalValue).coerceAtLeast(0.0)
                val settled = !s.usedInCalcId.isNullOrBlank() ||
                  (s.creditReceived && s.creditReceivedManually) ||
                  (s.totalValue > 0.0 && clampedPartial >= s.totalValue - 0.01)
                s.copy(
                  partialPaymentReceived = clampedPartial,
                  creditReceived = settled,
                  creditReceivedDate = if (settled) s.creditReceivedDate else null,
                  creditReceivedTime = if (settled) s.creditReceivedTime else null,
                  creditReceivedManually = if (settled) s.creditReceivedManually else false,
                )
              }
            }
            else -> s
          }
        }
        val updated = when (fieldKey) {
          "dateEpoch" -> {
            val epoch = auditDate(newValue.toLongOrNull() ?: return false)
            val ds = SarimFormat.dateInput(epoch)
            val oldDs = sale.dateStr.ifBlank { SarimFormat.dateInput(sale.dateEpoch) }
            val nextSupply = if (sale.supplyDate.isBlank() || sale.supplyDate == oldDs) ds else sale.supplyDate
            sale.copy(dateEpoch = epoch, dateStr = ds, supplyDate = nextSupply, syncPending = true, updatedAt = now)
          }
          "creditReceived" -> {
            val flag = newValue.equals("true", ignoreCase = true) || newValue == "1"
            val amtReceived = if (sale.paymentType.equals("CASH", ignoreCase = true) && flag && sale.amountReceived <= 0.0) {
              sale.totalValue
            } else {
              sale.amountReceived
            }
            val isCreditSale = SarimLinkEngine.isSettleableSale(sale)
            sale.copy(
              creditReceived = flag,
              creditReceivedDate = if (isCreditSale && flag) (sale.creditReceivedDate ?: SarimFormat.dateInput(now)) else null,
              creditReceivedTime = if (isCreditSale && flag) (sale.creditReceivedTime ?: SarimFormat.formatTime(now)) else null,
              creditReceivedManually = isCreditSale && flag,
              amountReceived = amtReceived,
              syncPending = true,
              updatedAt = now,
            )
          }
          "quantityKg" -> {
            val q = auditNumber(numVal ?: return false, "Quantity", min = 0.001, max = 1_000_000.0)
            val recoveredPrice = when {
              sale.pricePerKg > 0.0 -> sale.pricePerKg
              sale.quantityKg > 0.0001 && sale.totalValue > 0.0 -> SarimLinkEngine.round2(sale.totalValue / sale.quantityKg)
              else -> dao.getAllStores().firstOrNull { !it.isDeleted && it.storeKey.equals(sale.storeKey, ignoreCase = true) }?.salePricePerKg ?: 0.0
            }
            val newTotal = if (recoveredPrice > 0.0) SarimLinkEngine.round2(q * recoveredPrice) else sale.totalValue
            val newCost = SarimLinkEngine.round2(if (sale.quantityKg > 0.0001) (sale.totalCost / sale.quantityKg) * q else sale.totalCost)
            adjustSaleSettlementAfterValueChange(
              sale.copy(
                quantityKg = q,
                pricePerKg = recoveredPrice,
                totalValue = newTotal,
                totalCost = newCost,
                profit = SarimLinkEngine.round2(newTotal - newCost),
                syncPending = true,
                updatedAt = now,
              )
            )
          }
          "totalValue" -> {
            val v = auditNumber(numVal ?: return false, "Total value")
            val p = if (sale.quantityKg > 0.0001) SarimLinkEngine.round2(v / sale.quantityKg) else sale.pricePerKg
            adjustSaleSettlementAfterValueChange(
              sale.copy(
                totalValue = v,
                pricePerKg = p,
                profit = SarimLinkEngine.round2(v - sale.totalCost),
                syncPending = true,
                updatedAt = now,
              )
            )
          }
          "totalCost" -> {
            val c = auditNumber(numVal ?: return false, "Total cost", min = 0.01)
            sale.copy(
              totalCost = c,
              profit = SarimLinkEngine.round2(sale.totalValue - c),
              syncPending = true,
              updatedAt = now,
            )
          }
          "profit" -> {
            val p = auditNumber(numVal ?: return false, "Profit", min = -1_000_000_000.0)
            sale.copy(profit = p, syncPending = true, updatedAt = now)
          }
          else -> {
            val price = auditNumber(numVal ?: return false, "Unit price", min = 0.01)
            val newTotal = SarimLinkEngine.round2(sale.quantityKg * price)
            adjustSaleSettlementAfterValueChange(
              sale.copy(
                pricePerKg = price,
                totalValue = newTotal,
                profit = SarimLinkEngine.round2(newTotal - sale.totalCost),
                syncPending = true,
                updatedAt = now,
              )
            )
          }
        }
        dao.upsertSale(updated)
        enqueueOutboxSet(col, updated.id, SarimFirestoreSchema.saleToMap(updated))
        // Sync linked Daily Ledger rows AND recalculate collection links & customer balances.
        syncLedgerFromTabs(now)
        true
      }
      "PRODUCTION" -> {
        val prod = dao.getAllProductionEntries().firstOrNull { it.id == recordId && !it.isDeleted } ?: return false
        if (fieldKey == "newId") {
          assertNoOtherReferences("PRODUCTION", prod.id)
          val newId = SarimUuid.generateUUID(SarimUuid.PREFIX_PROD, tsMs = now)
          val cloned = prod.copy(id = newId, syncPending = true, updatedAt = now)
          dao.upsertProductionEntry(cloned)
          enqueueOutboxSet(SarimFirestoreSchema.COL_PRODUCTION, cloned.id, SarimFirestoreSchema.productionToMap(cloned))
          dao.softDeleteProductionEntry(prod.id, now)
          enqueueOutboxDelete(
            collection = SarimFirestoreSchema.COL_PRODUCTION,
            docId = prod.id,
            title = "Replaced Duplicate ID: ${prod.storeName}",
            subtitle = prod.id,
            amountText = "${prod.netWeightKg} kg",
            snapshotMap = SarimFirestoreSchema.productionToMap(prod),
          )
          return true
        }
        val updated = when (fieldKey) {
          "dateEpoch" -> {
            val epoch = auditDate(newValue.toLongOrNull() ?: return false)
            val ds = SarimFormat.dateInput(epoch)
            if (!prod.isReturn) {
              // Moving the entry takes its stock away from the day it leaves.
              val oldDay = prod.dateStr.ifBlank { SarimFormat.dateInput(prod.dateEpoch) }
              if (oldDay != ds) assertStoreDayRemainingNonNegative(prod.storeKey, oldDay, prod.id, 0.0)
            }
            prod.copy(dateEpoch = epoch, dateStr = ds, syncPending = true, updatedAt = now)
          }
          "totalProfit" -> {
            val p = auditNumber(numVal ?: return false, "Profit", min = -1_000_000_000.0)
            val perKg = if (prod.netWeightKg > 0.0001) p / prod.netWeightKg else prod.profitPerKg
            prod.copy(totalProfit = p, profitPerKg = perKg, syncPending = true, updatedAt = now)
          }
          "formulaId" -> {
            val formula = dao.getAllFormulas().firstOrNull { it.id == newValue && !it.isDeleted } ?: return false
            val allMats = dao.getAllRawMaterials().filter { !it.isDeleted }.associateBy { it.id }
            val allFormulas = dao.getAllFormulas().filter { !it.isDeleted }.associateBy { it.id }
            val unitCost = FormulaCalculator.computeFormulaSummary(formula, allFormulas, allMats).totalCostPerUnit
            val unitsUsed = prod.formulaUnitsUsed.takeIf { it > 0.0 } ?: 1.0
            val totalFormulaCost = unitsUsed * unitCost
            val costPerKg = if (prod.netWeightKg > 0.0001) totalFormulaCost / prod.netWeightKg else 0.0
            prod.copy(
              formulaId = formula.id,
              formulaName = formula.name,
              formulaUnitsUsed = unitsUsed,
              formulaUnitCost = unitCost,
              totalFormulaCost = totalFormulaCost,
              costPerKg = costPerKg,
              profitPerKg = prod.salePricePerKg - costPerKg,
              totalProfit = prod.totalValue - totalFormulaCost,
              syncPending = true,
              updatedAt = now,
            )
          }
          else -> {
            val gross = auditNumber(numVal ?: return false, "Gross weight", min = 0.001, max = 1_000_000.0)
            val net = (gross - prod.containerWeightKg).coerceAtLeast(0.0)
            if (net <= 0.0) throw IllegalStateException("Net production must be greater than zero. Please check weights.")
            if (!prod.isReturn) {
              assertStoreDayRemainingNonNegative(
                prod.storeKey, prod.dateStr.ifBlank { SarimFormat.dateInput(prod.dateEpoch) }, prod.id, net,
              )
            }
            val costPerKg = if (net > 0.0001) prod.totalFormulaCost / net else 0.0
            val totalVal = net * prod.salePricePerKg
            prod.copy(
              grossWeightKg = gross,
              netWeightKg = net,
              costPerKg = costPerKg,
              profitPerKg = prod.salePricePerKg - costPerKg,
              totalValue = totalVal,
              totalProfit = totalVal - prod.totalFormulaCost,
              syncPending = true,
              updatedAt = now,
            )
          }
        }
        dao.upsertProductionEntry(updated)
        enqueueOutboxSet(SarimFirestoreSchema.COL_PRODUCTION, updated.id, SarimFirestoreSchema.productionToMap(updated))
        if (!updated.isReturn) {
          repriceSalesForProductionDay(updated.storeKey, updated.dateStr.ifBlank { SarimFormat.dateInput(updated.dateEpoch) }, now)
        }
        true
      }
      "MATERIAL" -> {
        val mat = dao.getAllRawMaterials().firstOrNull { it.id == recordId && !it.isDeleted } ?: return false
        val minVal = if (fieldKey == "avgCostPerKg" || (fieldKey == "stockKg" && mat.stockKg >= -0.001)) 0.01 else 0.0
        val valN = auditNumber(numVal ?: return false, if (fieldKey == "avgCostPerKg") "Cost per kg" else "Stock (kg)", min = minVal)
        val updated = if (fieldKey == "avgCostPerKg") {
          mat.copy(avgCostPerKg = valN, syncPending = true, updatedAt = now)
        } else {
          mat.copy(stockKg = valN, syncPending = true, updatedAt = now)
        }
        dao.upsertRawMaterial(updated)
        enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, updated.id, SarimFirestoreSchema.materialToMap(updated))
        true
      }
      "PAYMENT" -> {
        val tx = dao.getAllPaymentTransactions().firstOrNull { it.id == recordId && !it.isDeleted } ?: return false
        if (fieldKey == "newId") {
          assertNoOtherReferences("PAYMENT", tx.id)
          val newId = SarimUuid.generateUUID(SarimUuid.PREFIX_PAY, tsMs = now)
          val cloned = tx.copy(id = newId, syncPending = true, updatedAt = now)
          dao.upsertPaymentTransaction(cloned)
          repointLedgerSource("PAYMENT", tx.id, newId, now)
          enqueueOutboxSet(SarimFirestoreSchema.COL_TRANSACTIONS, cloned.id, SarimFirestoreSchema.transactionToMap(cloned))
          dao.softDeletePaymentTransaction(tx.id, now)
          enqueueOutboxDelete(
            collection = SarimFirestoreSchema.COL_TRANSACTIONS,
            docId = tx.id,
            title = "Replaced Duplicate ID: ${tx.entityOrExpenseName}",
            subtitle = tx.id,
            amountText = "${tx.amount}",
            snapshotMap = SarimFirestoreSchema.transactionToMap(tx),
          )
          return true
        }
        when (fieldKey) {
          "dateEpoch" -> {
            val epoch = auditDate(newValue.toLongOrNull() ?: return false)
            savePaymentTransaction(
              editingId = tx.id,
              dateEpoch = epoch,
              type = tx.type,
              name = tx.entityOrExpenseName,
              amount = tx.amount,
              description = tx.description,
              photoUri = tx.photoUri,
              addToLedger = tx.addToLedger,
              category = tx.category,
              entityId = tx.entityId,
            )
          }
          "type" -> {
            val nextType = newValue.trim().uppercase()
            if (nextType !in setOf("EXPENSE", "PAYMENT_IN", "PAYMENT_OUT")) return false
            savePaymentTransaction(
              editingId = tx.id,
              dateEpoch = tx.dateEpoch,
              type = nextType,
              name = tx.entityOrExpenseName,
              amount = tx.amount,
              description = tx.description,
              photoUri = tx.photoUri,
              addToLedger = tx.addToLedger,
              category = tx.category,
              entityId = if (nextType == "EXPENSE") null else tx.entityId,
            )
          }
          "entityId" -> {
            val ent = dao.getAllPaymentEntities().firstOrNull { it.id == newValue && !it.isDeleted } ?: return false
            savePaymentTransaction(
              editingId = tx.id,
              dateEpoch = tx.dateEpoch,
              type = tx.type,
              name = ent.name,
              amount = tx.amount,
              description = tx.description,
              photoUri = tx.photoUri,
              addToLedger = tx.addToLedger,
              category = tx.category,
              entityId = ent.id,
            )
          }
          else -> {
            val amt = auditNumber(numVal ?: return false, "Amount", min = 0.01)
            savePaymentTransaction(
              editingId = tx.id,
              dateEpoch = tx.dateEpoch,
              type = tx.type,
              name = tx.entityOrExpenseName,
              amount = amt,
              description = tx.description,
              photoUri = tx.photoUri,
              addToLedger = tx.addToLedger,
              category = tx.category,
              entityId = tx.entityId,
            )
          }
        }
        true
      }
      "EXPENSE" -> {
        val exp = dao.getAllExpenses().firstOrNull { it.id == recordId && !it.isDeleted } ?: return false
        val linkedTx = dao.getAllPaymentTransactions().firstOrNull { !it.isDeleted && it.expenseId == exp.id }
        if (fieldKey == "newId") {
          assertNoOtherReferences("EXPENSE", exp.id)
          val newId = SarimUuid.generateUUID(SarimUuid.PREFIX_EXP, tsMs = now)
          val cloned = exp.copy(id = newId, syncPending = true, updatedAt = now)
          dao.upsertExpense(cloned)
          repointLedgerSource("EXPENSE", exp.id, newId, now)
          if (linkedTx != null) {
            val updatedTx = linkedTx.copy(expenseId = newId, syncPending = true, updatedAt = now)
            dao.upsertPaymentTransaction(updatedTx)
            enqueueOutboxSet(SarimFirestoreSchema.COL_TRANSACTIONS, updatedTx.id, SarimFirestoreSchema.transactionToMap(updatedTx))
          }
          enqueueOutboxSet(SarimFirestoreSchema.COL_EXPENSES, cloned.id, SarimFirestoreSchema.expenseToMap(cloned))
          dao.softDeleteExpense(exp.id, now)
          enqueueOutboxDelete(
            collection = SarimFirestoreSchema.COL_EXPENSES,
            docId = exp.id,
            title = "Replaced Duplicate ID: ${exp.name}",
            subtitle = exp.id,
            amountText = "${exp.amount}",
            snapshotMap = SarimFirestoreSchema.expenseToMap(exp),
          )
          return true
        }
        when (fieldKey) {
          "dateEpoch" -> {
            val epoch = auditDate(newValue.toLongOrNull() ?: return false)
            val ds = SarimFormat.dateInput(epoch)
            if (linkedTx != null) {
              savePaymentTransaction(
                editingId = linkedTx.id,
                dateEpoch = epoch,
                type = linkedTx.type,
                name = linkedTx.entityOrExpenseName,
                amount = linkedTx.amount,
                description = linkedTx.description,
                photoUri = linkedTx.photoUri,
                addToLedger = linkedTx.addToLedger,
                category = linkedTx.category,
              )
            } else {
              val updated = exp.copy(dateEpoch = epoch, date = ds, syncPending = true, updatedAt = now)
              dao.upsertExpense(updated)
              enqueueOutboxSet(SarimFirestoreSchema.COL_EXPENSES, updated.id, SarimFirestoreSchema.expenseToMap(updated))
            }
          }
          else -> {
            val amt = auditNumber(numVal ?: return false, "Amount", min = 0.01)
            if (linkedTx != null) {
              savePaymentTransaction(
                editingId = linkedTx.id,
                dateEpoch = linkedTx.dateEpoch,
                type = linkedTx.type,
                name = linkedTx.entityOrExpenseName,
                amount = amt,
                description = linkedTx.description,
                photoUri = linkedTx.photoUri,
                addToLedger = linkedTx.addToLedger,
                category = linkedTx.category,
              )
            } else {
              val updated = exp.copy(amount = amt, syncPending = true, updatedAt = now)
              dao.upsertExpense(updated)
              enqueueOutboxSet(SarimFirestoreSchema.COL_EXPENSES, updated.id, SarimFirestoreSchema.expenseToMap(updated))
            }
          }
        }
        true
      }
      else -> false
    }
  }

  suspend fun deleteAuditRecord(recordType: String, recordId: String): Boolean {
    return when (recordType) {
      "SALE" -> {
        deleteSale(recordId)
        true
      }
      "PRODUCTION" -> {
        deleteProductionEntry(recordId)
        true
      }
      "PAYMENT" -> {
        deletePaymentTransaction(recordId)
        true
      }
      "EXPENSE" -> {
        val linkedTx = dao.getAllPaymentTransactions().firstOrNull { !it.isDeleted && (it.expenseId == recordId || it.id == recordId) }
        if (linkedTx != null) {
          deletePaymentTransaction(linkedTx.id)
        } else {
          val now = epochMillis()
          val exp = dao.getAllExpenses().firstOrNull { it.id == recordId && !it.isDeleted } ?: return false
          dao.softDeleteExpense(exp.id, now)
          markPhotoDeleted("expense:${exp.id}", now)
          enqueueOutboxDelete(
            collection = SarimFirestoreSchema.COL_EXPENSES,
            docId = exp.id,
            title = exp.name,
            subtitle = "Expense",
            amountText = "${exp.amount}",
            snapshotMap = SarimFirestoreSchema.expenseToMap(exp),
          )
          cleanupOrphanedExpenseEntitiesForNames(listOf(exp.name, exp.category), now)
          OperatingCategoriesHelper.prune(dao, safeReader, uuidRegistry, now = now, markDirty = true)
        }
        true
      }
      else -> false
    }
  }

  suspend fun loadZakatConfig(): ZakatConfig {
    val raw = safeReader.getKvByUserKeyOnce(SarimZakatCodec.KV_USER_KEY)?.value
    return SarimZakatCodec.decodeConfig(raw)
  }

  suspend fun saveZakatConfig(config: ZakatConfig) {
    val now = epochMillis()
    val stamped = config.copy(updatedAt = now)
    dao.upsertKv(
      KvStoreEntity(
        fullKey = SarimZakatCodec.KV_USER_KEY,
        userKey = SarimZakatCodec.KV_USER_KEY,
        collection = SarimZakatCodec.KV_COLLECTION,
        rowType = "settings",
        value = SarimZakatCodec.encodeConfig(stamped),
        ts = now,
        createdAt = now,
      )
    )
  }

  /**
   * Zakat periods, their inputs and the paid-Zakat history. Before periods existed there was one global config;
   * it is carried into the current period the first time this is read.
   */
  suspend fun loadZakatBook(now: Long = epochMillis()): ZakatBook {
    val raw = safeReader.getKvByUserKeyOnce(SarimZakatBookCodec.KV_USER_KEY)?.value
    if (!raw.isNullOrBlank()) return SarimZakatBookCodec.decode(raw)
    val legacy = safeReader.getKvByUserKeyOnce(SarimZakatCodec.KV_USER_KEY)?.value
    if (legacy.isNullOrBlank()) return ZakatBook()
    return ZakatBook(
      configs = mapOf(ZakatPeriod.containing(now, 1).id to SarimZakatCodec.decodeConfig(legacy)),
    )
  }

  suspend fun saveZakatBook(book: ZakatBook) {
    val now = epochMillis()
    dao.upsertKv(
      KvStoreEntity(
        fullKey = SarimZakatBookCodec.KV_USER_KEY,
        userKey = SarimZakatBookCodec.KV_USER_KEY,
        collection = SarimZakatCodec.KV_COLLECTION,
        rowType = "settings",
        value = SarimZakatBookCodec.encode(book),
        ts = now,
        createdAt = now,
      )
    )
  }

  private companion object {
    const val SAFE_SNAPSHOT_MAX_CHARS = 700_000
    const val ORPHAN_MIN_AGE_MS = 30L * 24 * 60 * 60 * 1000
  }
}

private suspend fun SafeSqliteCacheReader.getPhotoMetaAllCompat(photoKey: String): String? =
  getAllPhotosOnce().firstOrNull { it.photoKey == photoKey }?.data
