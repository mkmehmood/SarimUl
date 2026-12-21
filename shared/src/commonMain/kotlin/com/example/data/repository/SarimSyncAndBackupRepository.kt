package com.example.data.repository

import com.example.platform.epochMillis

import com.example.data.local.*
import com.example.data.model.AccountSessionInfo
import com.example.data.model.ConflictRecordSnapshot
import com.example.data.model.RolesHelper
import com.example.data.model.SarimUuid
import com.example.data.remote.*
import com.example.util.SarimFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.example.platform.SarimJsonArray
import com.example.platform.SarimJsonObject
data class RecycleBinRecord(
  val id: String,
  val tabCategory: String,
  val title: String,
  val subtitle: String,
  val amountText: String,
  val deletedAt: Long,
  val entityType: String,
  val createdAt: Long = 0L,
  val createdTimeStr: String = "",
  /** Date of the original transaction (not the day it was created or deleted). */
  val occurredOn: String = "",
  /** Every saved field of the original record, for review before restoring. */
  val details: List<RecycleDetail> = emptyList(),
  /** Deletion group shared by everything removed by the same delete action (blank when it stood alone). */
  val groupId: String = "",
  /** Other records removed by the same delete action; shown under this one instead of as separate bin entries. */
  val linked: List<RecycleBinRecord> = emptyList(),
)

data class CollectionStats(
  val name: String,
  val activeCount: Int,
  val deletedCount: Int,
  val pendingSyncCount: Int,
  val fsCount: Int? = null,
  val uploadedCount: Int = 0,
  val downloadedCount: Int = 0,
  val dirtyUuidCount: Int = 0,
  val syncCount: Int = 0,
  val lastSyncMs: Long = 0L,
  val hasLiveListener: Boolean = false,
  val lockOnClose: Boolean = false,
  val sqliteKey: String = name,
  val jsVar: String = name,
  val description: String = "",
)

data class ConfigDocDiagnostic(
  val path: String,
  val description: String,
  val existsInCloud: Boolean? = null,
  val mappings: List<Pair<String, String>> = emptyList(),
  val expectedFields: List<String> = emptyList(),
  val presentFields: Set<String> = emptySet(),
  val fieldPreviews: Map<String, String> = emptyMap(),
  val listenerName: String = "",
)

data class ListenerDiagnostic(
  val name: String,
  val kind: String, // "DOC" | "COLLECTION"
  val handler: String,
  val purpose: String,
  val triggerRule: String,
  val isLive: Boolean = true,
)

data class DatabaseStructureSnapshot(
  val collections: List<CollectionStats> = emptyList(),
  val configDocs: List<ConfigDocDiagnostic> = emptyList(),
  val listeners: List<ListenerDiagnostic> = emptyList(),
  val myDeviceShard: String = "0000",
  val deviceId: String = "",
  val dbStats: DbQuotaStats = DbQuotaStats(),
  val totalUploaded: Int = 0,
  val totalDownloaded: Int = 0,
  val fyCloseCount: Int = 0,
  val lastYearClosedDate: String? = null,
  val lastCloudCheckAt: Long? = null,
  val isCloudLive: Boolean = false,
)

class SarimSyncAndBackupRepository(
  private val dao: SarimDao,
  private val syncManager: SyncRemote,
  private val prefs: LastSyncStore,
  private val safeReader: SafeSqliteCacheReader = SafeSqliteCacheReader(dao),
  val uuidRegistry: UuidSyncRegistry = UuidSyncRegistry(RoomKvStorePersistence(dao, safeReader)),
) {
  private val recycleRestoreEngine = SarimRecycleRestoreEngine(dao, uuidRegistry, safeReader)
  val failedOps = FailedOpsQueue(dao, safeReader)
  var onRemoteActivityAlerts: ((List<RemoteActivityAlert>) -> Unit)? = null
  private val notifiedActivityIds = com.example.platform.SarimSyncMap<String, Boolean>(maxEntries = 2000)
  private val syncMutex = Mutex()
  private val recentLocalPushTs = com.example.platform.SarimSyncMap<String, Long>(maxEntries = 2000)

  companion object {
    private const val HARD_DELETED_IDS_KEY = RecycleBinStateHelper.HARD_DELETED_IDS_KEY
  }

  private fun recordLocalPush(collection: String, docId: String, updatedAt: Long) {
    if (collection.isBlank() || docId.isBlank() || updatedAt <= 0L) return
    recentLocalPushTs["$collection:$docId"] = updatedAt
  }

  private fun shouldKeepRecentlyPushedLocal(
    collection: String,
    docId: String,
    localUpdatedAt: Long,
    remoteUpdatedAt: Long,
  ): Boolean {
    if (localUpdatedAt <= 0L) return false
    val pushedAt = recentLocalPushTs["$collection:$docId"] ?: return false
    return pushedAt == localUpdatedAt && remoteUpdatedAt <= localUpdatedAt
  }

  private suspend fun readHardDeletedGuards(now: Long = epochMillis()): LinkedHashMap<String, Long> {
    val raw = safeReader.getKvByUserKeyOnce(HARD_DELETED_IDS_KEY)?.value?.takeIf { it.isNotBlank() }
      ?: return linkedMapOf()
    val out = linkedMapOf<String, Long>()
    JsonCodecs.decodeObjectPreservingNulls(raw).forEach { (k, v) ->
      val exp = (v as? Number)?.toLong() ?: v?.toString()?.toLongOrNull() ?: 0L
      if (k.isNotBlank() && exp > now) {
        out[k] = exp
      }
    }
    return out
  }

  private suspend fun recordHardDeletedGuards(pairs: List<Pair<String, String>>, now: Long) {
    if (pairs.isEmpty()) return
    val map = readHardDeletedGuards(now)
    val expiresAt = now + SarimFirestoreSchema.TOMBSTONE_EXPIRY_MS
    var changed = false
    pairs.forEach { (col, docId) ->
      if (col.isNotBlank() && docId.isNotBlank()) {
        map["$col:$docId"] = expiresAt
        changed = true
      }
    }
    if (!changed) return
    dao.upsertKv(
      KvStoreEntity(
        fullKey = HARD_DELETED_IDS_KEY,
        userKey = HARD_DELETED_IDS_KEY,
        collection = "meta",
        rowType = "meta",
        value = JsonCodecs.encodeMap(map),
        ts = now,
        createdAt = now,
      )
    )
  }

  suspend fun allHardDeletedDocIds(now: Long = epochMillis()): Set<String> =
    readHardDeletedGuards(now).keys
      .mapNotNull { it.substringAfter(':', "").takeIf { id -> id.isNotBlank() } }
      .toSet()

  suspend fun pruneOrphanedCategoriesNow(now: Long = epochMillis()) {
    OperatingCategoriesHelper.prune(dao, safeReader, uuidRegistry, now = now, markDirty = true)
    OperatingCategoriesHelper.pruneSettlementCategories(dao, safeReader, uuidRegistry, now = now, markDirty = true)
  }

  private suspend fun pruneExpiredHardDeletedGuards(now: Long) {
    val kv = safeReader.getKvByUserKeyOnce(HARD_DELETED_IDS_KEY) ?: return
    val raw = kv.value?.takeIf { it.isNotBlank() } ?: return
    val filtered = readHardDeletedGuards(now)
    val origCount = JsonCodecs.decodeObjectPreservingNulls(raw).size
    if (filtered.size == origCount) return
    if (filtered.isEmpty()) {
      dao.deleteKv(HARD_DELETED_IDS_KEY)
    } else {
      dao.upsertKv(kv.copy(value = JsonCodecs.encodeMap(filtered), ts = now))
    }
  }

  private suspend fun enqueueRecordOutboxDelete(collection: String, docId: String, now: Long) {
    if (collection.isBlank() || docId.isBlank()) return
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
  }

  private suspend fun markSingletonDirty(collection: String, tsKey: String, now: Long) {
    dao.upsertKv(
      KvStoreEntity(
        fullKey = tsKey,
        userKey = tsKey,
        collection = collection,
        rowType = "meta",
        value = now.toString(),
        ts = now,
        createdAt = now,
      )
    )
    val dirtyKey = "${collection}_dirty"
    dao.upsertKv(
      KvStoreEntity(
        fullKey = dirtyKey,
        userKey = dirtyKey,
        collection = collection,
        rowType = "meta",
        value = "1",
        ts = now,
        createdAt = now,
      )
    )
    uuidRegistry.markLocalModified(collection, null, now)
  }

  private suspend fun purgePhotoAssets(
    keys: List<String> = emptyList(),
    prefix: String? = null,
    photoMetas: List<PhotoMetaRow>,
    guardPairs: MutableList<Pair<String, String>>,
    outboxDeletes: MutableList<Pair<String, String>>,
    uuidRemovals: MutableList<Pair<String, String>>,
    allDocIds: MutableSet<String>,
  ) {
    if (keys.isEmpty() && prefix.isNullOrBlank()) return
    photoMetas.forEach { meta ->
      val matchedKey = keys.any { meta.photoKey.equals(it, ignoreCase = true) }
      val matchedPrefix = !prefix.isNullOrBlank() && meta.photoKey.startsWith(prefix)
      if (matchedKey || matchedPrefix) {
        dao.hardDeletePhoto(meta.photoKey)
        guardPairs += SarimFirestoreSchema.COL_PHOTOS to meta.docId
        outboxDeletes += SarimFirestoreSchema.COL_PHOTOS to meta.docId
        uuidRemovals += SarimFirestoreSchema.COL_PHOTOS to meta.docId
        allDocIds += meta.docId
      }
    }
  }

  private fun guardCollectionsForPurge(entityType: String, tabCategoryHint: String = ""): List<String> = when (entityType) {
    "STORE" -> listOf(SarimFirestoreSchema.COL_STORES)
    "CUSTOMER" -> listOf(SarimFirestoreSchema.COL_CUSTOMERS, SarimFirestoreSchema.COL_CLIENTS)
    "ENTITY" -> listOf(SarimFirestoreSchema.COL_ENTITIES)
    "MATERIAL", "PURCHASE_LOT" -> listOf(SarimFirestoreSchema.COL_INVENTORY)
    "FORMULA", "MIX_CALC" -> listOf(SarimFirestoreSchema.COL_FORMULAS)
    "BATCH" -> listOf(SarimFirestoreSchema.COL_FACTORY)
    "PRODUCTION", "STOCK_TRANSFER" -> listOf(SarimFirestoreSchema.COL_PRODUCTION)
    "RETURN" -> listOf(SarimFirestoreSchema.COL_RETURNS)
    "DISTRIBUTION" -> listOf(SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS)
    "EXPENSE" -> listOf(SarimFirestoreSchema.COL_EXPENSES)
    "SALE" -> when (tabCategoryHint) {
      "Rep Tab" -> listOf(SarimFirestoreSchema.COL_REP)
      "Sales Tab" -> listOf(SarimFirestoreSchema.COL_SALES)
      else -> listOf(SarimFirestoreSchema.COL_SALES, SarimFirestoreSchema.COL_REP)
    }
    "PAYMENT", "PAYMENT_TRANSFER" -> listOf(SarimFirestoreSchema.COL_TRANSACTIONS)
    "LEDGER" -> listOf(SarimFirestoreSchema.COL_DAILY_LEDGER)
    "SETTLEMENT" -> listOf(SarimFirestoreSchema.COL_CALCULATOR)
    else -> emptyList()
  }

  private suspend fun assertEligibleForPermanentPurge(
    entityType: String,
    id: String,
    now: Long,
    tabCategoryHint: String = "",
  ) {
    val (activeExists, deletedRowExists) = when (entityType) {
      "STORE" -> {
        val row = dao.getAllStores().firstOrNull { it.storeKey == id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "CUSTOMER" -> {
        val row = dao.getAllCustomers().firstOrNull { it.id == id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "ENTITY" -> {
        val row = dao.getAllPaymentEntities().firstOrNull { it.id == id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "MATERIAL" -> {
        val row = dao.getAllRawMaterials().firstOrNull { it.id == id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "PURCHASE_LOT" -> {
        val row = dao.getAllPurchases().firstOrNull { it.id == id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "FORMULA" -> {
        val row = dao.getAllFormulas().firstOrNull { it.id == id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "MIX_CALC" -> {
        val row = dao.getAllMixCalcs().firstOrNull { it.id == id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "BATCH" -> {
        val row = dao.getAllFactoryBatches().firstOrNull { it.id == id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "PRODUCTION" -> {
        val row = dao.getAllProductionEntries().firstOrNull { it.id == id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "RETURN" -> {
        val row = dao.getAllReturns().firstOrNull { it.id == id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "DISTRIBUTION" -> {
        val row = dao.getAllDistributions().firstOrNull { it.id == id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "EXPENSE" -> {
        val row = dao.getAllExpenses().firstOrNull { it.id == id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "SALE" -> {
        val row = dao.getAllSales().firstOrNull { it.id == id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "PAYMENT" -> {
        val row = dao.getAllPaymentTransactions().firstOrNull { it.id == id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "LEDGER" -> {
        val row = dao.getAllDailyLedger().firstOrNull { it.id == id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "STOCK_TRANSFER" -> {
        val row = dao.getAllStockTransfers().firstOrNull { it.id == id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "PAYMENT_TRANSFER" -> {
        val row = dao.getAllPaymentTransfers().firstOrNull { it.id == id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "SETTLEMENT" -> {
        val row = dao.getAllSettlements().firstOrNull { it.id == id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      else -> false to false
    }
    if (activeExists) {
      throw IllegalStateException("Record must be moved to the Recycle Bin before permanent deletion.")
    }
    val hasTombstone = dao.getAllDeletions().any { it.id == id || it.recordId == id }
    val guards = readHardDeletedGuards(now)
    val alreadyPurgedGuard = guardCollectionsForPurge(entityType, tabCategoryHint).any { col -> "$col:$id" in guards }
    if (!deletedRowExists && !hasTombstone && !alreadyPurgedGuard) {
      throw IllegalStateException("Record must be moved to the Recycle Bin before permanent deletion.")
    }
  }

  private suspend fun purgeRecordForever(
    entityType: String,
    id: String,
    now: Long,
    tabCategoryHint: String = "",
    pruneCategories: Boolean = true,
  ) {
    assertEligibleForPermanentPurge(entityType, id, now, tabCategoryHint)
    val guardPairs = mutableListOf<Pair<String, String>>()
    val outboxDeletes = mutableListOf<Pair<String, String>>()
    val uuidRemovals = mutableListOf<Pair<String, String>>()
    val allDocIds = linkedSetOf(id)
    val photoMetas = dao.getPhotoMetaAll()

    when (entityType) {
      "SALE" -> {
        val isRep = dao.getAllSales().firstOrNull { it.id == id }?.isRepSale ?: (tabCategoryHint == "Rep Tab")
        val col = if (isRep) SarimFirestoreSchema.COL_REP else SarimFirestoreSchema.COL_SALES
        guardPairs += col to id
        outboxDeletes += col to id
        uuidRemovals += col to id
        dao.hardDeleteSale(id)
      }
      "PRODUCTION" -> {
        purgePhotoAssets(prefix = "prod:$id:", photoMetas = photoMetas, guardPairs = guardPairs, outboxDeletes = outboxDeletes, uuidRemovals = uuidRemovals, allDocIds = allDocIds)
        guardPairs += SarimFirestoreSchema.COL_PRODUCTION to id
        outboxDeletes += SarimFirestoreSchema.COL_PRODUCTION to id
        uuidRemovals += SarimFirestoreSchema.COL_PRODUCTION to id
        dao.hardDeleteProductionEntry(id)
      }
      "SETTLEMENT" -> {
        val doomed = dao.getAllSettlements().firstOrNull { it.id == id }
        val removedFieldLower = doomed?.let { s ->
          OperatingCategoriesHelper.settlementCategoryNames(s, isFieldExpense = true).mapTo(hashSetOf()) { it.lowercase() }
        }.orEmpty()
        val removedCommLower = doomed?.let { s ->
          OperatingCategoriesHelper.settlementCategoryNames(s, isFieldExpense = false).mapTo(hashSetOf()) { it.lowercase() }
        }.orEmpty()
        guardPairs += SarimFirestoreSchema.COL_CALCULATOR to id
        outboxDeletes += SarimFirestoreSchema.COL_CALCULATOR to id
        uuidRemovals += SarimFirestoreSchema.COL_CALCULATOR to id
        dao.hardDeleteSettlement(id)
        if (pruneCategories) {
          OperatingCategoriesHelper.pruneSettlementCategories(
            dao = dao,
            safeReader = safeReader,
            uuidRegistry = uuidRegistry,
            now = now,
            markDirty = true,
            extraRemovedFieldLower = removedFieldLower,
            extraRemovedCommLower = removedCommLower,
          )
        }
      }
      "BATCH" -> {
        guardPairs += SarimFirestoreSchema.COL_FACTORY to id
        outboxDeletes += SarimFirestoreSchema.COL_FACTORY to id
        uuidRemovals += SarimFirestoreSchema.COL_FACTORY to id
        dao.hardDeleteFactoryBatch(id)
      }
      "PAYMENT" -> {
        guardPairs += SarimFirestoreSchema.COL_TRANSACTIONS to id
        outboxDeletes += SarimFirestoreSchema.COL_TRANSACTIONS to id
        uuidRemovals += SarimFirestoreSchema.COL_TRANSACTIONS to id
        val tx = dao.getAllPaymentTransactions().firstOrNull { it.id == id }
        val otherActiveTxIds = dao.getAllPaymentTransactions().filter { !it.isDeleted && it.id != id }
        val activeExpIds = otherActiveTxIds.mapNotNullTo(hashSetOf()) { it.expenseId?.takeIf { e -> e.isNotBlank() } }
        val activeTxLedgerIds = otherActiveTxIds.mapNotNullTo(hashSetOf()) { it.ledgerId?.takeIf { l -> l.isNotBlank() } }
        dao.getAllExpenses().filter { exp ->
          val matches = (tx?.expenseId?.isNotBlank() == true && exp.id == tx.expenseId) ||
            exp.id == id ||
            (!tx?.ledgerId.isNullOrBlank() && exp.ledgerId == tx?.ledgerId)
          matches && exp.id !in activeExpIds && (exp.ledgerId.isNullOrBlank() || exp.ledgerId !in activeTxLedgerIds)
        }.forEach { exp ->
          allDocIds += exp.id
          purgePhotoAssets(keys = listOf("expense:${exp.id}"), photoMetas = photoMetas, guardPairs = guardPairs, outboxDeletes = outboxDeletes, uuidRemovals = uuidRemovals, allDocIds = allDocIds)
          guardPairs += SarimFirestoreSchema.COL_EXPENSES to exp.id
          outboxDeletes += SarimFirestoreSchema.COL_EXPENSES to exp.id
          uuidRemovals += SarimFirestoreSchema.COL_EXPENSES to exp.id
          dao.hardDeleteExpense(exp.id)
          removeTombstoneAndEnqueueCloudDelete(exp.id, now)
        }
        purgePhotoAssets(keys = listOf("expense:$id"), photoMetas = photoMetas, guardPairs = guardPairs, outboxDeletes = outboxDeletes, uuidRemovals = uuidRemovals, allDocIds = allDocIds)
        dao.hardDeletePaymentTransaction(id)
      }
      "EXPENSE" -> {
        purgePhotoAssets(keys = listOf("expense:$id"), photoMetas = photoMetas, guardPairs = guardPairs, outboxDeletes = outboxDeletes, uuidRemovals = uuidRemovals, allDocIds = allDocIds)
        guardPairs += SarimFirestoreSchema.COL_EXPENSES to id
        outboxDeletes += SarimFirestoreSchema.COL_EXPENSES to id
        uuidRemovals += SarimFirestoreSchema.COL_EXPENSES to id
        dao.hardDeleteExpense(id)
      }
      "RETURN" -> {
        guardPairs += SarimFirestoreSchema.COL_RETURNS to id
        outboxDeletes += SarimFirestoreSchema.COL_RETURNS to id
        uuidRemovals += SarimFirestoreSchema.COL_RETURNS to id
        dao.hardDeleteReturnLog(id)
      }
      "DISTRIBUTION" -> {
        guardPairs += SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS to id
        outboxDeletes += SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS to id
        uuidRemovals += SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS to id
        dao.hardDeleteDistribution(id)
      }
      "LEDGER" -> {
        guardPairs += SarimFirestoreSchema.COL_DAILY_LEDGER to id
        uuidRemovals += SarimFirestoreSchema.COL_DAILY_LEDGER to id
        dao.hardDeleteLedgerEntry(id)
        markSingletonDirty(SarimFirestoreSchema.COL_DAILY_LEDGER, "daily_ledger_timestamp", now)
      }
      "FORMULA" -> {
        guardPairs += SarimFirestoreSchema.COL_FORMULAS to id
        uuidRemovals += SarimFirestoreSchema.COL_FORMULAS to id
        dao.getAllMixCalcs().filter { it.formulaId == id }.forEach { mc ->
          allDocIds += mc.id
          guardPairs += SarimFirestoreSchema.COL_FORMULAS to mc.id
          uuidRemovals += SarimFirestoreSchema.COL_FORMULAS to mc.id
          dao.hardDeleteMixCalc(mc.id)
          removeTombstoneAndEnqueueCloudDelete(mc.id, now)
        }
        dao.hardDeleteFormula(id)
        markSingletonDirty(SarimFirestoreSchema.COL_FORMULAS, "formulas_timestamp", now)
      }
      "MIX_CALC" -> {
        guardPairs += SarimFirestoreSchema.COL_FORMULAS to id
        uuidRemovals += SarimFirestoreSchema.COL_FORMULAS to id
        dao.hardDeleteMixCalc(id)
        markSingletonDirty(SarimFirestoreSchema.COL_FORMULAS, "formulas_timestamp", now)
      }
      "STORE" -> {
        guardPairs += SarimFirestoreSchema.COL_STORES to id
        uuidRemovals += SarimFirestoreSchema.COL_STORES to id
        dao.hardDeleteStore(id)
        markSingletonDirty(SarimFirestoreSchema.COL_STORES, "stores_timestamp", now)
      }
      "MATERIAL" -> {
        guardPairs += SarimFirestoreSchema.COL_INVENTORY to id
        outboxDeletes += SarimFirestoreSchema.COL_INVENTORY to id
        uuidRemovals += SarimFirestoreSchema.COL_INVENTORY to id
        dao.hardDeleteRawMaterial(id)
      }
      "PURCHASE_LOT" -> {
        guardPairs += SarimFirestoreSchema.COL_INVENTORY to id
        outboxDeletes += SarimFirestoreSchema.COL_INVENTORY to id
        uuidRemovals += SarimFirestoreSchema.COL_INVENTORY to id
        dao.hardDeletePurchase(id)
      }
      "CUSTOMER" -> {
        val cust = dao.getAllCustomers().firstOrNull { it.id == id }
        val isRep = cust?.isRepCustomer ?: (tabCategoryHint == "Rep Tab")
        val col = if (isRep) SarimFirestoreSchema.COL_CLIENTS else SarimFirestoreSchema.COL_CUSTOMERS
        cust?.let { c ->
          val clean = c.name.trim().lowercase()
          val pKey = if (c.isRepCustomer) "rep-cust:${c.repName}:$clean" else "cust:$clean"
          purgePhotoAssets(keys = listOf(pKey, "cust:$clean"), photoMetas = photoMetas, guardPairs = guardPairs, outboxDeletes = outboxDeletes, uuidRemovals = uuidRemovals, allDocIds = allDocIds)
        }
        guardPairs += col to id
        outboxDeletes += col to id
        uuidRemovals += col to id
        dao.hardDeleteCustomer(id)
      }
      "ENTITY" -> {
        purgePhotoAssets(keys = listOf("entity:$id"), photoMetas = photoMetas, guardPairs = guardPairs, outboxDeletes = outboxDeletes, uuidRemovals = uuidRemovals, allDocIds = allDocIds)
        guardPairs += SarimFirestoreSchema.COL_ENTITIES to id
        outboxDeletes += SarimFirestoreSchema.COL_ENTITIES to id
        uuidRemovals += SarimFirestoreSchema.COL_ENTITIES to id
        dao.hardDeletePaymentEntity(id)
      }
      "STOCK_TRANSFER" -> {
        guardPairs += SarimFirestoreSchema.COL_PRODUCTION to id
        outboxDeletes += SarimFirestoreSchema.COL_PRODUCTION to id
        uuidRemovals += SarimFirestoreSchema.COL_PRODUCTION to id
        dao.getAllStockTransfers().firstOrNull { it.id == id }?.let { tr ->
          allDocIds += tr.outDocId
          allDocIds += tr.inDocId
          guardPairs += SarimFirestoreSchema.COL_PRODUCTION to tr.outDocId
          guardPairs += SarimFirestoreSchema.COL_PRODUCTION to tr.inDocId
          outboxDeletes += SarimFirestoreSchema.COL_PRODUCTION to tr.outDocId
          outboxDeletes += SarimFirestoreSchema.COL_PRODUCTION to tr.inDocId
          uuidRemovals += SarimFirestoreSchema.COL_PRODUCTION to tr.outDocId
          uuidRemovals += SarimFirestoreSchema.COL_PRODUCTION to tr.inDocId
          removeTombstoneAndEnqueueCloudDelete(tr.outDocId, now)
          removeTombstoneAndEnqueueCloudDelete(tr.inDocId, now)
        }
        dao.hardDeleteStockTransfer(id)
      }
      "PAYMENT_TRANSFER" -> {
        guardPairs += SarimFirestoreSchema.COL_TRANSACTIONS to id
        outboxDeletes += SarimFirestoreSchema.COL_TRANSACTIONS to id
        uuidRemovals += SarimFirestoreSchema.COL_TRANSACTIONS to id
        dao.getAllPaymentTransfers().firstOrNull { it.id == id }?.let { tr ->
          allDocIds += tr.outDocId
          allDocIds += tr.inDocId
          purgePhotoAssets(keys = listOf("expense:${tr.id}", "expense:${tr.outDocId}", "expense:${tr.inDocId}").distinct(), photoMetas = photoMetas, guardPairs = guardPairs, outboxDeletes = outboxDeletes, uuidRemovals = uuidRemovals, allDocIds = allDocIds)
          guardPairs += SarimFirestoreSchema.COL_TRANSACTIONS to tr.outDocId
          guardPairs += SarimFirestoreSchema.COL_TRANSACTIONS to tr.inDocId
          outboxDeletes += SarimFirestoreSchema.COL_TRANSACTIONS to tr.outDocId
          outboxDeletes += SarimFirestoreSchema.COL_TRANSACTIONS to tr.inDocId
          uuidRemovals += SarimFirestoreSchema.COL_TRANSACTIONS to tr.outDocId
          uuidRemovals += SarimFirestoreSchema.COL_TRANSACTIONS to tr.inDocId
          removeTombstoneAndEnqueueCloudDelete(tr.outDocId, now)
          removeTombstoneAndEnqueueCloudDelete(tr.inDocId, now)
        }
        dao.hardDeletePaymentTransfer(id)
      }
    }

    recordHardDeletedGuards(guardPairs, now)
    outboxDeletes.distinct().forEach { (col, docId) ->
      enqueueRecordOutboxDelete(col, docId, now)
    }
    removeTombstoneAndEnqueueCloudDelete(id, now)
    uuidRemovals.groupBy({ it.first }, { it.second }).forEach { (col, ids) ->
      uuidRegistry.removeIds(col, ids, now)
    }
    failedOps.removeForDocs(guardPairs)
    failedOps.removeForDocIds(allDocIds)
    allDocIds.forEach { docId -> dao.deleteApprovalsForDoc(docId) }
    if (pruneCategories && entityType in setOf("PAYMENT", "EXPENSE", "ENTITY")) {
      OperatingCategoriesHelper.prune(dao, safeReader, uuidRegistry, now = now, markDirty = true)
    }
  }

  suspend fun purgeExpiredDeletesNow(now: Long = epochMillis()) = syncMutex.withLock {
    purgeExpiredSoftDeletedRows(now)
    pruneExpiredHardDeletedGuards(now)
  }

  private suspend fun purgeExpiredSoftDeletedRows(now: Long) {
    val cutoff = now - SarimFirestoreSchema.TOMBSTONE_EXPIRY_MS
    fun expired(isDeleted: Boolean, deletedAt: Long?, updatedAt: Long): Boolean {
      if (!isDeleted) return false
      val ts = deletedAt ?: updatedAt
      return ts in 1L until cutoff
    }
    val expiredDels = dao.getAllDeletions().filter { it.expiresAt in 1L..now }
    var touchedCategories = false
    val expiredFieldCatsLower = hashSetOf<String>()
    val expiredCommCatsLower = hashSetOf<String>()
    dao.getAllStores().filter { expired(it.isDeleted, it.deletedAt, it.updatedAt) }.forEach {
      purgeRecordForever("STORE", it.storeKey, now, pruneCategories = false)
    }
    dao.getAllRawMaterials().filter { expired(it.isDeleted, it.deletedAt, it.updatedAt) }.forEach {
      purgeRecordForever("MATERIAL", it.id, now, pruneCategories = false)
    }
    dao.getAllPurchases().filter { expired(it.isDeleted, it.deletedAt, it.updatedAt) }.forEach {
      purgeRecordForever("PURCHASE_LOT", it.id, now, pruneCategories = false)
    }
    dao.getAllFormulas().filter { expired(it.isDeleted, it.deletedAt, it.updatedAt) }.forEach {
      purgeRecordForever("FORMULA", it.id, now, pruneCategories = false)
    }
    dao.getAllMixCalcs().filter { expired(it.isDeleted, it.deletedAt, it.updatedAt) }.forEach {
      purgeRecordForever("MIX_CALC", it.id, now, pruneCategories = false)
    }
    dao.getAllFactoryBatches().filter { expired(it.isDeleted, it.deletedAt, it.updatedAt) }.forEach {
      purgeRecordForever("BATCH", it.id, now, pruneCategories = false)
    }
    dao.getAllProductionEntries().filter { expired(it.isDeleted, it.deletedAt, it.updatedAt) }.forEach {
      purgeRecordForever("PRODUCTION", it.id, now, pruneCategories = false)
    }
    dao.getAllReturns().filter { expired(it.isDeleted, it.deletedAt, it.updatedAt) }.forEach {
      purgeRecordForever("RETURN", it.id, now, pruneCategories = false)
    }
    dao.getAllDistributions().filter { expired(it.isDeleted, it.deletedAt, it.updatedAt) }.forEach {
      purgeRecordForever("DISTRIBUTION", it.id, now, pruneCategories = false)
    }
    dao.getAllCustomers().filter { expired(it.isDeleted, it.deletedAt, it.updatedAt) }.forEach {
      purgeRecordForever("CUSTOMER", it.id, now, pruneCategories = false)
    }
    dao.getAllSales().filter { expired(it.isDeleted, it.deletedAt, it.updatedAt) }.forEach {
      purgeRecordForever("SALE", it.id, now, pruneCategories = false)
    }
    dao.getAllPaymentEntities().filter { expired(it.isDeleted, it.deletedAt, it.updatedAt) }.forEach {
      purgeRecordForever("ENTITY", it.id, now, pruneCategories = false)
      touchedCategories = true
    }
    dao.getAllPaymentTransactions().filter { expired(it.isDeleted, it.deletedAt, it.updatedAt) }.forEach {
      purgeRecordForever("PAYMENT", it.id, now, pruneCategories = false)
      touchedCategories = true
    }
    dao.getAllExpenses().filter { expired(it.isDeleted, it.deletedAt, it.updatedAt) }.forEach {
      purgeRecordForever("EXPENSE", it.id, now, pruneCategories = false)
      touchedCategories = true
    }
    dao.getAllDailyLedger().filter { expired(it.isDeleted, it.deletedAt, it.updatedAt) }.forEach {
      purgeRecordForever("LEDGER", it.id, now, pruneCategories = false)
    }
    dao.getAllSettlements().filter { expired(it.isDeleted, it.deletedAt, it.updatedAt) }.forEach { s ->
      OperatingCategoriesHelper.settlementCategoryNames(s, isFieldExpense = true).forEach { expiredFieldCatsLower += it.lowercase() }
      OperatingCategoriesHelper.settlementCategoryNames(s, isFieldExpense = false).forEach { expiredCommCatsLower += it.lowercase() }
      purgeRecordForever("SETTLEMENT", s.id, now, pruneCategories = false)
    }
    dao.getAllStockTransfers().filter { expired(it.isDeleted, it.deletedAt, it.updatedAt) }.forEach {
      purgeRecordForever("STOCK_TRANSFER", it.id, now, pruneCategories = false)
    }
    dao.getAllPaymentTransfers().filter { expired(it.isDeleted, it.deletedAt, it.updatedAt) }.forEach {
      purgeRecordForever("PAYMENT_TRANSFER", it.id, now, pruneCategories = false)
    }
    // Expired deleted-photo tombstones drop local image bytes and tombstone state permanently.
    val expiredPhotos = dao.getPhotoMetaAll().filter { expired(it.deleted, null, it.updatedAt) }
    if (expiredPhotos.isNotEmpty()) {
      val pGuards = expiredPhotos.map { SarimFirestoreSchema.COL_PHOTOS to it.docId }
      expiredPhotos.forEach { meta ->
        dao.hardDeletePhoto(meta.photoKey)
        enqueueRecordOutboxDelete(SarimFirestoreSchema.COL_PHOTOS, meta.docId, now)
      }
      recordHardDeletedGuards(pGuards, now)
      uuidRegistry.removeIds(SarimFirestoreSchema.COL_PHOTOS, expiredPhotos.map { it.docId }, now)
      failedOps.removeForDocs(pGuards)
    }
    // Any remaining expired tombstone records also remove their cloud /deletions entry and auxiliary state.
    val activeDelsAfter = dao.getAllDeletions().map { it.id }.toSet()
    val extraDocIds = mutableListOf<String>()
    expiredDels.forEach { d ->
      if (d.id in activeDelsAfter) {
        removeTombstoneAndEnqueueCloudDelete(d.id, now)
        if (d.recordId.isNotBlank() && d.recordId != d.id) {
          removeTombstoneAndEnqueueCloudDelete(d.recordId, now)
        }
        extraDocIds += d.id
        if (d.recordId.isNotBlank()) extraDocIds += d.recordId
        dao.deleteApprovalsForDoc(d.id)
        if (d.recordId.isNotBlank()) dao.deleteApprovalsForDoc(d.recordId)
      }
    }
    if (extraDocIds.isNotEmpty()) failedOps.removeForDocIds(extraDocIds)
    dao.purgeExpiredDeletions(now)
    if (touchedCategories) {
      OperatingCategoriesHelper.prune(dao, safeReader, uuidRegistry, now = now, markDirty = true)
    }
    if (expiredFieldCatsLower.isNotEmpty() || expiredCommCatsLower.isNotEmpty()) {
      OperatingCategoriesHelper.pruneSettlementCategories(
        dao = dao,
        safeReader = safeReader,
        uuidRegistry = uuidRegistry,
        now = now,
        markDirty = true,
        extraRemovedFieldLower = expiredFieldCatsLower,
        extraRemovedCommLower = expiredCommCatsLower,
      )
    }
  }

  suspend fun captureActivityBaseline(): Map<String, Set<String>> =
    RemoteActivityPlanner.captureKnownIdsSnapshot(dao)

  fun dispatchRemoteAlerts(
    beforeKnownIds: Map<String, Set<String>>,
    afterRecords: Map<String, List<RemoteActivityRecord>>,
    now: Long = epochMillis(),
  ) {
    val cb = onRemoteActivityAlerts ?: return
    val rawAlerts = RemoteActivityPlanner.diffSnapshots(
      beforeKnownIdsByCollection = beforeKnownIds,
      afterRecordsByCollection = afterRecords,
      isOwnRecord = { id -> uuidRegistry.isLocalOrigin(id) || notifiedActivityIds.containsKey(id) },
      nowMs = now,
    )
    if (rawAlerts.isEmpty()) return
    rawAlerts.forEach { if (it.targetId.isNotBlank()) notifiedActivityIds[it.targetId] = true }
    cb(rawAlerts)
  }

  suspend fun countPendingSync(): Int {
    return dao.countOutbox() +
      dao.getStoreCounts().pendingCount +
      dao.getRawMaterialCounts().pendingCount +
      dao.getPurchaseCounts().pendingCount +
      dao.getFormulaCounts().pendingCount +
      dao.getFactoryBatchCounts().pendingCount +
      dao.getProductionCounts().pendingCount +
      dao.getReturnCounts().pendingCount +
      dao.getCustomerCounts(isRep = false).pendingCount +
      dao.getCustomerCounts(isRep = true).pendingCount +
      dao.getSaleCounts(isRep = false).pendingCount +
      dao.getSaleCounts(isRep = true).pendingCount +
      dao.getPaymentEntityCounts().pendingCount +
      dao.getPaymentTransactionCounts().pendingCount +
      dao.getExpenseCounts().pendingCount +
      dao.getDailyLedgerCounts().pendingCount +
      dao.getSettlementCounts().pendingCount +
      dao.getStockTransferCounts().pendingCount +
      dao.getPaymentTransferCounts().pendingCount +
      dao.getMixCalcCounts().pendingCount +
      dao.getApprovalCounts().pendingCount +
      dao.getAccountCounts().pendingCount +
      dao.getDeletionCounts().pendingCount +
      dao.getPhotoCounts().pendingCount +
      dao.countDirtyKv()
  }

  suspend fun getDatabaseStructure(liveFs: LiveFirestoreDiagnostics? = null): List<CollectionStats> {
    uuidRegistry.ensureLoaded()
    val regStats = uuidRegistry.getRegistryStats()
    val stores = dao.getStoreCounts()
    val mats = dao.getRawMaterialCounts()
    val purchases = dao.getPurchaseCounts()
    val formulas = dao.getFormulaCounts()
    val batches = dao.getFactoryBatchCounts()
    val prod = dao.getProductionCounts()
    val returnsList = dao.getReturnCounts()
    val distCounts = dao.getDistributionCounts()
    val regularCusts = dao.getCustomerCounts(isRep = false)
    val repClients = dao.getCustomerCounts(isRep = true)
    val regularSales = dao.getSaleCounts(isRep = false)
    val repSales = dao.getSaleCounts(isRep = true)
    val entities = dao.getPaymentEntityCounts()
    val payTx = dao.getPaymentTransactionCounts()
    val exps = dao.getExpenseCounts()
    val ledger = dao.getDailyLedgerCounts()
    val calcs = dao.getSettlementCounts()
    val stockTx = dao.getStockTransferCounts()
    val payTrans = dao.getPaymentTransferCounts()
    val mixCalcs = dao.getMixCalcCounts()
    val pendingApprovals = dao.getApprovalCounts()
    val deletions = dao.getDeletionCounts()
    val photos = dao.getPhotoCounts()
    val kvCount = dao.countKv()
    val outboxCount = dao.countOutbox()
    val accounts = dao.getAccountCounts()

    suspend fun stat(
      name: String,
      active: Int,
      deleted: Int,
      pending: Int,
      liveListener: Boolean = true,
      lockOnClose: Boolean = false,
      sqliteKey: String = name,
      jsVar: String = name,
      desc: String = "",
    ): CollectionStats {
      val uuidStat = regStats.perCollection[name]
      val deltaStat = uuidRegistry.getCollectionDeltaStats(name)
      return CollectionStats(
        name = name,
        activeCount = active,
        deletedCount = deleted,
        pendingSyncCount = pending,
        fsCount = liveFs?.collectionCounts?.get(name),
        uploadedCount = uuidStat?.uploaded ?: 0,
        downloadedCount = uuidStat?.downloaded ?: 0,
        dirtyUuidCount = uuidStat?.dirty ?: 0,
        syncCount = deltaStat.syncCount,
        lastSyncMs = deltaStat.lastSync,
        hasLiveListener = liveListener,
        lockOnClose = lockOnClose,
        sqliteKey = sqliteKey,
        jsVar = jsVar,
        description = desc,
      )
    }

    return listOf(
      stat(SarimFirestoreSchema.COL_PRODUCTION, prod.activeCount, prod.deletedCount, prod.pendingCount, true, true, "productionEntries", "production", "Manufacturing & return entries per store"),
      stat(SarimFirestoreSchema.COL_SALES, regularSales.activeCount, regularSales.deletedCount, regularSales.pendingCount, true, true, "salesTransactions", "sales", "Wholesale sales, collections & payouts"),
      stat(SarimFirestoreSchema.COL_REP, repSales.activeCount, repSales.deletedCount, repSales.pendingCount, true, true, "repSales", "repSales", "Representative field sales & collections"),
      stat(SarimFirestoreSchema.COL_CUSTOMERS, regularCusts.activeCount, regularCusts.deletedCount, regularCusts.pendingCount, true, false, "salesCustomers", "customers", "Direct customer ledger & balances"),
      stat(SarimFirestoreSchema.COL_CLIENTS, repClients.activeCount, repClients.deletedCount, repClients.pendingCount, true, false, "repCustomers", "repCustomers", "Rep client accounts & old debt"),
      stat(SarimFirestoreSchema.COL_TRANSACTIONS, payTx.activeCount, payTx.deletedCount, payTx.pendingCount, true, true, "paymentTransactions", "transactions", "Payment IN/OUT & entity transfers"),
      stat(SarimFirestoreSchema.COL_ENTITIES, entities.activeCount, entities.deletedCount, entities.pendingCount, true, false, "paymentEntities", "entities", "Suppliers, banks, & payees/payors"),
      stat(SarimFirestoreSchema.COL_EXPENSES, exps.activeCount, exps.deletedCount, exps.pendingCount, true, true, "expenses", "expenses", "Operating & supplier expenses"),
      stat(SarimFirestoreSchema.COL_INVENTORY, mats.activeCount + purchases.activeCount, mats.deletedCount + purchases.deletedCount, mats.pendingCount + purchases.pendingCount, true, false, "rawMaterials + lots", "inventory", "Raw materials & FIFO purchase lots"),
      stat(SarimFirestoreSchema.COL_FACTORY, batches.activeCount, batches.deletedCount, batches.pendingCount, true, true, "factoryBatches", "factoryBatches", "Factory mixing batches produced"),
      stat(SarimFirestoreSchema.COL_RETURNS, returnsList.activeCount, returnsList.deletedCount, returnsList.pendingCount, true, true, "returnLogs", "returns", "Rep settlement stock returns"),
      stat(SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS, distCounts.activeCount, distCounts.deletedCount, distCounts.pendingCount, true, true, "rawMaterialDistributions", "vendorDistributions", "Raw material distributions (stock out + receivable)"),
      stat(SarimFirestoreSchema.COL_CALCULATOR, calcs.activeCount, calcs.deletedCount, calcs.pendingCount, true, true, "settlements", "calculatorHistory", "Rep settlement reconciliations"),
      stat(SarimFirestoreSchema.COL_DAILY_LEDGER, ledger.activeCount, ledger.deletedCount, ledger.pendingCount, true, true, "daily_ledger/entries", "dailyLedger", "Singleton daily cashbook entries"),
      stat(SarimFirestoreSchema.COL_FORMULAS, formulas.activeCount + mixCalcs.activeCount, formulas.deletedCount + mixCalcs.deletedCount, formulas.pendingCount + mixCalcs.pendingCount, true, false, "formulas/config", "formulas", "Singleton formulas & mix calcs"),
      stat(SarimFirestoreSchema.COL_STORES, stores.activeCount, stores.deletedCount, stores.pendingCount, true, false, "stores/list", "stores", "Singleton store registry & pricing"),
      stat("stock_transfers", stockTx.activeCount, stockTx.deletedCount, stockTx.pendingCount, false, true, "stockTransfers", "stockTransfers", "Paired in/out store stock transfers"),
      stat("payment_transfers", payTrans.activeCount, payTrans.deletedCount, payTrans.pendingCount, false, true, "paymentTransfers", "paymentTransfers", "Paired entity balance transfers"),
      stat(SarimFirestoreSchema.COL_PENDING, pendingApprovals.totalCount, 0, pendingApprovals.pendingCount, true, false, "approvals", "pendingQueue", "Staff edits awaiting admin review"),
      stat(SarimFirestoreSchema.COL_DELETIONS, deletions.totalCount, 0, deletions.pendingCount, true, false, "deletions", "deletedIds", "90-day tombstone records"),
      stat(SarimFirestoreSchema.COL_PHOTOS, photos.activeCount, photos.deletedCount, photos.pendingCount, false, false, "photos", "photos{}", "Snapshot-synced attachment receipts"),
      stat("kv_store", kvCount, 0, 0, false, false, "kv_store", "kvMeta", "Sync cursors, UUID registry & quota"),
      stat("ndapp_outbox", outboxCount, 0, outboxCount, false, false, "ndapp_outbox", "outbox", "Durable write queue for cloud sync"),
      stat("app_accounts", accounts.totalCount, 0, accounts.pendingCount, false, false, "appAccounts", "accounts", "Workspace member role assignments"),
    )
  }

  suspend fun getDatabaseStructureSnapshot(liveFs: LiveFirestoreDiagnostics? = null): DatabaseStructureSnapshot {
    uuidRegistry.ensureLoaded()
    val cols = getDatabaseStructure(liveFs)
    val regStats = uuidRegistry.getRegistryStats()
    val quota = uuidRegistry.getDbStats()
    val devId = safeReader.getKvByUserKeyOnce("device_id")?.value ?: SarimUuid.currentDeviceId.orEmpty()
    val settingsObj = runCatching { SarimJsonObject(safeReader.getKvByUserKeyOnce("settings")?.value ?: "{}") }.getOrNull()
    val fyCloseCount = settingsObj?.optInt("fyCloseCount", 0) ?: 0
    val lastFyDate = settingsObj?.optString("lastYearClosedDate", "")?.takeIf { it.isNotBlank() }

    val cfgSpecs = listOf(
      ConfigDocDiagnostic(
        path = "settings/config",
        description = "App settings, FY counter, repProfile, reps (init)",
        existsInCloud = liveFs?.configDocs?.get("settings/config")?.exists,
        mappings = listOf("settings" to "settings", "reps" to "reps", "settings_timestamp" to "settings_timestamp"),
        expectedFields = listOf("settings", "settings_timestamp", "reps", "reps_timestamp", "synced"),
        presentFields = liveFs?.configDocs?.get("settings/config")?.presentFields ?: emptySet(),
        fieldPreviews = liveFs?.configDocs?.get("settings/config")?.fieldPreviews ?: emptyMap(),
        listenerName = "onSettingsConfigDoc",
      ),
      ConfigDocDiagnostic(
        path = "settings/team",
        description = "Sales reps directory & role sync",
        existsInCloud = liveFs?.configDocs?.get("settings/team")?.exists,
        mappings = listOf("reps" to "reps", "reps_timestamp" to "updated"),
        expectedFields = listOf("reps", "updated"),
        presentFields = liveFs?.configDocs?.get("settings/team")?.presentFields ?: emptySet(),
        fieldPreviews = liveFs?.configDocs?.get("settings/team")?.fieldPreviews ?: emptyMap(),
        listenerName = "onTeamDoc",
      ),
      ConfigDocDiagnostic(
        path = "settings/yearCloseSignal",
        description = "Cross-device year-close / restore broadcast signal",
        existsInCloud = liveFs?.configDocs?.get("settings/yearCloseSignal")?.exists,
        mappings = listOf("lastHandledYearCloseSignal" to "triggeredAt"),
        expectedFields = listOf("type", "triggeredAt", "triggeredBy", "fyCloseCount"),
        presentFields = liveFs?.configDocs?.get("settings/yearCloseSignal")?.presentFields ?: emptySet(),
        fieldPreviews = liveFs?.configDocs?.get("settings/yearCloseSignal")?.fieldPreviews ?: emptyMap(),
        listenerName = "onYearCloseSignal",
      ),
      ConfigDocDiagnostic(
        path = "formulas/config",
        description = "Factory formulas, costs, adjustment & mix calcs",
        existsInCloud = liveFs?.configDocs?.get("formulas/config")?.exists,
        mappings = listOf("formulas" to "formulas", "savedMixCalcs" to "savedMixCalcs", "formulas_timestamp" to "formulas_timestamp"),
        expectedFields = listOf("formulas", "formulas_timestamp", "savedMixCalcs"),
        presentFields = liveFs?.configDocs?.get("formulas/config")?.presentFields ?: emptySet(),
        fieldPreviews = liveFs?.configDocs?.get("formulas/config")?.fieldPreviews ?: emptyMap(),
        listenerName = "onFormulasDoc",
      ),
      ConfigDocDiagnostic(
        path = "categories/list",
        description = "Operating expense category definitions",
        existsInCloud = liveFs?.configDocs?.get("categories/list")?.exists,
        mappings = listOf("categories" to "categories", "categories_timestamp" to "categories_timestamp"),
        expectedFields = listOf("categories", "categories_timestamp"),
        presentFields = liveFs?.configDocs?.get("categories/list")?.presentFields ?: emptySet(),
        fieldPreviews = liveFs?.configDocs?.get("categories/list")?.fieldPreviews ?: emptyMap(),
        listenerName = "onCategoryDoc",
      ),
      ConfigDocDiagnostic(
        path = "stores/list",
        description = "Store catalog, formulas & per-store sale prices",
        existsInCloud = liveFs?.configDocs?.get("stores/list")?.exists,
        mappings = listOf("stores" to "stores", "stores_timestamp" to "stores_timestamp"),
        expectedFields = listOf("stores", "stores_timestamp"),
        presentFields = liveFs?.configDocs?.get("stores/list")?.presentFields ?: emptySet(),
        fieldPreviews = liveFs?.configDocs?.get("stores/list")?.fieldPreviews ?: emptyMap(),
        listenerName = "onStoresDoc",
      ),
      ConfigDocDiagnostic(
        path = "account/info",
        description = "Account profile metadata & workspace presence",
        existsInCloud = liveFs?.configDocs?.get("account/info")?.exists,
        mappings = listOf("accountSession" to "uid / email / roles"),
        expectedFields = listOf("email", "displayName", "lastActivity"),
        presentFields = liveFs?.configDocs?.get("account/info")?.presentFields ?: emptySet(),
        fieldPreviews = liveFs?.configDocs?.get("account/info")?.fieldPreviews ?: emptyMap(),
        listenerName = "selfUserListener",
      ),
    )

    val listeners = mutableListOf(
      ListenerDiagnostic("users/{uid}", "DOC", "userRef.addSnapshotListener", "Force-logout, suspension, live role changes & lastWrite ping", "Any write to user root doc", true),
      ListenerDiagnostic("settings/config", "DOC", "onSettingsConfigDoc", "Sync settings, FY close count & initial reps list", "settings_timestamp guard", true),
      ListenerDiagnostic("settings/team", "DOC", "onTeamDoc", "Sync sales reps list across team", "updated timestamp change", true),
      ListenerDiagnostic("settings/yearCloseSignal", "DOC", "onYearCloseSignal", "Wipe cache + rebuild after close/restore signal", "triggeredAt > lastHandled && triggeredBy != thisDevice", true),
      ListenerDiagnostic("formulas/config", "DOC", "onFormulasDoc", "Live formula catalog & mix calcs", "formulas_timestamp guard", true),
      ListenerDiagnostic("stores/list", "DOC", "onStoresDoc", "Store list, formula assignments & prices", "stores_timestamp guard", true),
      ListenerDiagnostic("categories/list", "DOC", "onCategoryDoc", "Expense, field-expense & commission categories", "categories_timestamp or union merge", true),
      ListenerDiagnostic("pending", "COLLECTION", "onAdminPending / onOwnPendingResolved", "Real-time staff approval queue & decision feedback", "status == pending or submittedBy.uid == self", true),
      ListenerDiagnostic("deletions", "COLLECTION", "onDeletionsSnapshot", "Propagate soft deletes across devices", "Add / modify / remove on deletions", true),
      ListenerDiagnostic("photos", "COLLECTION", "onPhotosSnapshot", "Receipt & profile photos sync", "Photo doc snapshot updates", true),
    )
    SarimFirestoreSchema.RECORD_COLLECTIONS.forEach { c ->
      listeners += ListenerDiagnostic(c, "COLLECTION", "onRecordCollectionSnapshot($c)", "Live delta merge into Room ($c)", "Doc changes + semantic conflict guards", true)
    }

    return DatabaseStructureSnapshot(
      collections = cols,
      configDocs = cfgSpecs,
      listeners = listeners,
      myDeviceShard = regStats.myDeviceShard,
      deviceId = devId,
      dbStats = quota,
      totalUploaded = regStats.totalUploaded,
      totalDownloaded = regStats.totalDownloaded,
      fyCloseCount = fyCloseCount,
      lastYearClosedDate = lastFyDate,
      lastCloudCheckAt = liveFs?.fetchedAt,
      isCloudLive = liveFs != null,
    )
  }

  suspend fun syncWithFirestore(
    isGated: Boolean = false,
    session: AccountSessionInfo? = null,
    forceFull: Boolean = false,
    targetCollections: Set<String>? = null,
  ): Result<Int> = syncMutex.withLock {
    syncWithFirestoreLocked(
      isGated = isGated,
      session = session,
      forceFull = forceFull,
      targetCollections = targetCollections,
    )
  }

  private suspend fun syncWithFirestoreLocked(
    isGated: Boolean = false,
    session: AccountSessionInfo? = null,
    forceFull: Boolean = false,
    targetCollections: Set<String>? = null,
  ): Result<Int> {
    val user = syncManager.currentSyncUser()
      ?: return Result.failure(IllegalStateException("Sign in to sync with cloud."))
    val whoUid = session?.uid?.takeIf { it.isNotBlank() } ?: user.uid
    val whoName = session?.name?.takeIf { it.isNotBlank() }
      ?: user.displayName?.takeIf { it.isNotBlank() }
      ?: user.email?.substringBefore("@").orEmpty()
    val whoEmail = session?.email?.takeIf { it.isNotBlank() } ?: user.email.orEmpty()

    return try {
      uuidRegistry.loadAll()
      val now = epochMillis()
      var synced = 0
      val touchedCols = linkedSetOf<String>()

      // Capture workspace lastWrite BEFORE emitting our own update so concurrent remote edits aren't masked.
      val lastFullAt = uuidRegistry.getLastFullReconcileAt()
      val isFullReconcile = forceFull || uuidRegistry.isNewDeviceRestoreActive() || lastFullAt == 0L || (now - lastFullAt >= UuidSyncRegistry.FULL_RECONCILE_INTERVAL_MS)
      val prePushWsMeta = if (!isFullReconcile && targetCollections == null) {
        syncManager.fetchWorkspaceRootMeta().getOrNull()
      } else null

      // 0. Purge any expired (>90 day) soft-deleted items and stale guards first so their cloud deletes drain cleanly below.
      purgeExpiredSoftDeletedRows(now)
      pruneExpiredHardDeletedGuards(now)

      // 1. Drain local ndapp_outbox queue first (gated members route into /pending)
      val outboxWritesByCol = linkedMapOf<String, Int>()
      // Anything parked for 30 minutes gets a fresh retry budget.
      runCatching { failedOps.requeueDue(now) }
      safeReader.getOutboxAllOnce().forEach { op ->
        // Exponential backoff between attempts: 2s, 4s, 8s … capped at 30s.
        if (op.attempts > 0 && op.lastAttempt > 0L && now - op.lastAttempt < FailedOpsQueue.backoffMs(op.attempts)) {
          return@forEach
        }
        val isEditFlag = uuidRegistry.wasDownloaded(op.collection, op.docId)
        val res = syncManager.drainOutboxOp(
          op = op,
          isGated = isGated,
          whoUid = whoUid,
          whoName = whoName,
          whoEmail = whoEmail,
          isEdit = isEditFlag,
        )
        if (res.isSuccess) {
          dao.removeOutbox(op.id)
          val pushedUpdatedAt = markLocalDocNotPending(op.collection, op.docId)
          if (pushedUpdatedAt != null && op.action != "delete") {
            recordLocalPush(op.collection, op.docId, pushedUpdatedAt)
          }
          if (isGated && SarimFirestoreSchema.isGatedCollection(op.collection)) {
            touchedCols += SarimFirestoreSchema.COL_PENDING
            outboxWritesByCol[SarimFirestoreSchema.COL_PENDING] = (outboxWritesByCol[SarimFirestoreSchema.COL_PENDING] ?: 0) + 1
            if (op.action == "delete") {
              dao.getAllDeletions().firstOrNull { it.id == op.docId || it.recordId == op.docId }?.let { del ->
                dao.upsertDeletion(del.copy(syncedToCloud = true))
              }
            }
            uuidRegistry.clearDirty(op.collection, op.docId)
            synced++
          } else if (!isGated) {
            if (op.collection.isNotBlank()) {
              touchedCols += op.collection
              outboxWritesByCol[op.collection] = (outboxWritesByCol[op.collection] ?: 0) + 1
            }
            if (op.action == "delete") {
              uuidRegistry.clearDirty(op.collection, op.docId)
            } else if (op.collection.isNotBlank()) {
              uuidRegistry.markUploaded(op.collection, op.docId, now)
            }
            synced++
          }
        } else {
          val err = res.exceptionOrNull()
          if (FailedOpsQueue.isTransientNetworkError(err)) {
            // Offline / weak signal: not the upload's fault, so it does not count toward the limit.
          } else if (op.attempts + 1 >= FailedOpsQueue.MAX_RETRIES) {
            failedOps.add(op, err?.message?.take(300).orEmpty(), now)
          } else {
            dao.bumpOutboxAttempt(op.id, now)
          }
        }
      }
      outboxWritesByCol.forEach { (col, writes) ->
        uuidRegistry.updateSyncStats(col, 0, writes, now)
      }

      if (isGated) {
        // Submit any remaining syncPending gated collection rows via /pending
        val extraPending = submitRemainingPendingGatedRows(whoUid, whoName, whoEmail, now)
        if (extraPending > 0) {
          synced += extraPending
          touchedCols += SarimFirestoreSchema.COL_PENDING
        }
        // Photos are writable by any workspace member per Firestore rules
        val pCount = pushPhotos()
        if (pCount > 0) {
          synced += pCount
          touchedCols += SarimFirestoreSchema.COL_PHOTOS
        }
      } else {
        // 2. Push singleton config/ledger/settings documents matching the Firestore schema
        val allStores = dao.getAllStores()
        if (allStores.any { it.syncPending } || dao.getKvMetaByUserKey("${SarimFirestoreSchema.COL_STORES}_dirty") != null) {
          val pendingMax = allStores.filter { it.syncPending }.maxOfOrNull { it.updatedAt } ?: 0L
          val ts = maxOf(dao.getKvMetaByUserKey("stores_timestamp")?.ts ?: 0L, pendingMax).takeIf { it > 0L } ?: now
          val res = syncManager.pushSingletonDoc(SarimFirestoreSchema.COL_STORES, "list", SarimFirestoreSchema.storesListDocPayload(allStores, ts))
          if (res.isSuccess) {
            allStores.filter { it.syncPending }.forEach { dao.upsertStore(it.copy(syncPending = false)) }
            dao.deleteKv("${SarimFirestoreSchema.COL_STORES}_dirty")
            synced++
            touchedCols += SarimFirestoreSchema.COL_STORES
          } else {
            return Result.failure(res.exceptionOrNull() ?: Exception("Store list sync failed"))
          }
        }

        runCatching { FormulaUnitsReconciler.reconcile(dao, now) }
        val allFormulas = dao.getAllFormulas()
        val allMixCalcs = dao.getAllMixCalcs()
        if (allFormulas.any { it.syncPending } || allMixCalcs.any { it.syncPending } || dao.getKvMetaByUserKey("${SarimFirestoreSchema.COL_FORMULAS}_dirty") != null) {
          val pendingMax = maxOf(
            allFormulas.filter { it.syncPending }.maxOfOrNull { it.updatedAt } ?: 0L,
            allMixCalcs.filter { it.syncPending }.maxOfOrNull { it.updatedAt } ?: 0L,
          )
          val ts = maxOf(dao.getKvMetaByUserKey("formulas_timestamp")?.ts ?: 0L, pendingMax).takeIf { it > 0L } ?: now
          val matMap = dao.getAllRawMaterials().associateBy { it.id }
          val payload = SarimFirestoreSchema.formulasConfigDocPayload(allFormulas, allMixCalcs, matMap, ts, dao.getAllFactoryBatches(), dao.getAllProductionEntries())
          val res = syncManager.pushSingletonDoc(SarimFirestoreSchema.COL_FORMULAS, "config", payload)
          if (res.isSuccess) {
            allFormulas.filter { it.syncPending }.forEach { dao.upsertFormula(it.copy(syncPending = false)) }
            allMixCalcs.filter { it.syncPending }.forEach { dao.upsertMixCalc(it.copy(syncPending = false)) }
            dao.deleteKv("${SarimFirestoreSchema.COL_FORMULAS}_dirty")
            synced++
            touchedCols += SarimFirestoreSchema.COL_FORMULAS
          }
        }

        val allLedger = dao.getAllDailyLedger()
        val hasDirtyManualLedger = allLedger.any { it.syncPending && !SarimLinkEngine.isTabOwnedLedgerRow(it) }
        if (hasDirtyManualLedger || dao.getKvMetaByUserKey("${SarimFirestoreSchema.COL_DAILY_LEDGER}_dirty") != null) {
          val ts = dao.getKvMetaByUserKey("daily_ledger_timestamp")?.ts ?: now
          val res = syncManager.pushSingletonDoc(SarimFirestoreSchema.COL_DAILY_LEDGER, "entries", SarimFirestoreSchema.dailyLedgerDocPayload(allLedger, ts))
          if (res.isSuccess) {
            allLedger.filter { it.syncPending }.forEach { dao.upsertLedgerEntry(it.copy(syncPending = false)) }
            dao.deleteKv("${SarimFirestoreSchema.COL_DAILY_LEDGER}_dirty")
            synced++
            touchedCols += SarimFirestoreSchema.COL_DAILY_LEDGER
          }
        }

        if (dao.getKvMetaByUserKey("settings_dirty") != null || dao.getKvMetaByUserKey("reps_dirty") != null || dao.getKvMetaByUserKey("default_store_dirty") != null) {
          val settingsKv = safeReader.getKvByUserKeyOnce("settings")
          val settingsObj = runCatching { SarimJsonObject(settingsKv?.value ?: "{}") }.getOrDefault(SarimJsonObject())
          val fyCloseCount = settingsObj.optInt("fyCloseCount", 0)
          val lastClosedAt = if (settingsObj.has("lastYearClosedAt") && !settingsObj.isNull("lastYearClosedAt")) settingsObj.optLong("lastYearClosedAt") else null
          val lastClosedDate = settingsObj.optString("lastYearClosedDate", "").takeIf { it.isNotBlank() }
          val settingsTs = dao.getKvMetaByUserKey("settings_timestamp")?.ts ?: settingsKv?.ts ?: now
          val repsKv = safeReader.getKvByUserKeyOnce("reps")
          val repsList = JsonCodecs.decodeNamedStrings(repsKv?.value ?: "[]")
          val repsTs = dao.getKvMetaByUserKey("reps_timestamp")?.ts ?: repsKv?.ts ?: now
          val defaultStoreKv = safeReader.getKvByUserKeyOnce("default_store_key")
          val defaultStoreTs = dao.getKvMetaByUserKey("default_store_key_timestamp")?.ts ?: defaultStoreKv?.ts ?: 0L
          val configPayload = SarimFirestoreSchema.settingsConfigDocPayload(
            fyCloseCount = fyCloseCount,
            lastYearClosedAt = lastClosedAt,
            lastYearClosedDate = lastClosedDate,
            settingsTs = settingsTs,
            reps = repsList,
            repsTs = repsTs,
            defaultStoreKey = defaultStoreKv?.value,
            defaultStoreTs = defaultStoreTs,
            now = now,
          )
          val cfgRes = syncManager.pushSingletonDoc(SarimFirestoreSchema.COL_SETTINGS, "config", configPayload)
          val teamRes = syncManager.pushSingletonDoc(SarimFirestoreSchema.COL_SETTINGS, "team", SarimFirestoreSchema.teamDocPayload(repsList, now))
          if (cfgRes.isSuccess && teamRes.isSuccess) {
            dao.deleteKv("settings_dirty")
            dao.deleteKv("reps_dirty")
            dao.deleteKv("default_store_dirty")
            synced++
            touchedCols += SarimFirestoreSchema.COL_SETTINGS
          }
        }

        listOf(
          SarimFirestoreSchema.COL_CATEGORIES,
          SarimFirestoreSchema.COL_FIELD_EXP_CATS,
          SarimFirestoreSchema.COL_COMM_CATS,
        ).forEach { catCol ->
          if (dao.getKvMetaByUserKey("${catCol}_dirty") != null) {
            val list = JsonCodecs.decodeNamedStrings(
              safeReader.getKvByUserKeyOnce(catCol)?.value ?: "[]",
              excludeCashFlowTypes = (catCol == SarimFirestoreSchema.COL_CATEGORIES),
            )
            val ts = dao.getKvMetaByUserKey("${catCol}_timestamp")?.ts ?: now
            val res = syncManager.pushSingletonDoc(catCol, "list", SarimFirestoreSchema.categoriesDocPayload(catCol, list, ts))
            if (res.isSuccess) {
              dao.deleteKv("${catCol}_dirty")
              synced++
              touchedCols += catCol
            }
          }
        }

        // 3. Push any remaining pending rows across Firestore RECORD_COLLECTIONS
        val invC = pushInventoryAndPurchases()
        if (invC > 0) { synced += invC; touchedCols += SarimFirestoreSchema.COL_INVENTORY }
        val facC = pushFactoryBatches()
        if (facC > 0) { synced += facC; touchedCols += SarimFirestoreSchema.COL_FACTORY }
        val prodC = pushProductionAndTransfers()
        if (prodC > 0) { synced += prodC; touchedCols += SarimFirestoreSchema.COL_PRODUCTION }
        val custC = pushCustomersAndClients()
        if (custC > 0) { synced += custC; touchedCols += SarimFirestoreSchema.COL_CUSTOMERS; touchedCols += SarimFirestoreSchema.COL_CLIENTS }
        val saleC = pushSalesAndRep()
        if (saleC > 0) { synced += saleC; touchedCols += SarimFirestoreSchema.COL_SALES; touchedCols += SarimFirestoreSchema.COL_REP }
        val payC = pushEntitiesTransactionsExpenses()
        if (payC > 0) { synced += payC; touchedCols += SarimFirestoreSchema.COL_ENTITIES; touchedCols += SarimFirestoreSchema.COL_TRANSACTIONS; touchedCols += SarimFirestoreSchema.COL_EXPENSES }
        val retC = pushReturns()
        if (retC > 0) { synced += retC; touchedCols += SarimFirestoreSchema.COL_RETURNS }
        val distC = pushDistributions()
        if (distC > 0) { synced += distC; touchedCols += SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS }
        val calcC = pushSettlements()
        if (calcC > 0) { synced += calcC; touchedCols += SarimFirestoreSchema.COL_CALCULATOR }
        val photoC = pushPhotos()
        if (photoC > 0) { synced += photoC; touchedCols += SarimFirestoreSchema.COL_PHOTOS }

        // 4. Push deletion tombstones
        val unsyncedDels = safeReader.getUnsyncedDeletionsOnce()
        if (unsyncedDels.isNotEmpty()) {
          val delRes = syncManager.pushDeletionTombstones(unsyncedDels)
          if (delRes.isSuccess) {
            synced += delRes.getOrDefault(0)
            unsyncedDels.forEach { dao.upsertDeletion(it.copy(syncedToCloud = true)) }
            touchedCols += SarimFirestoreSchema.COL_DELETIONS
          }
        }
      }

      if (touchedCols.isNotEmpty()) {
        syncManager.emitSyncUpdate(touchedCols)
      }

      // 5. Pull & merge remote state using true delta cursors & lastWrite gating
      pullAndMergeRemoteState(
        now = now,
        isGated = isGated,
        selfUid = whoUid,
        forceFull = isFullReconcile,
        targetCollections = targetCollections,
        localTouchedCollections = touchedCols,
        prePushWsMeta = prePushWsMeta,
      )

      // 6. Stamp kv_store sync timestamp
      dao.upsertKv(
        KvStoreEntity(
          fullKey = "lastSync_all",
          userKey = "lastSync_all",
          collection = "sync",
          rowType = "meta",
          value = SarimFirestoreSchema.isoUtc(now),
          ts = now,
          createdAt = now,
        )
      )
      prefs.setLastSync(now)
      Result.success(synced)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  private suspend fun queuedDocKeys(): Set<Pair<String, String>> {
    val keys = hashSetOf<Pair<String, String>>()
    safeReader.getOutboxAllOnce().forEach { op ->
      if (op.collection.isNotBlank() && op.docId.isNotBlank()) keys += (op.collection to op.docId)
    }
    failedOps.list().forEach { f ->
      if (f.collection.isNotBlank() && f.docId.isNotBlank()) keys += (f.collection to f.docId)
    }
    return keys
  }

  private suspend fun submitRemainingPendingGatedRows(
    whoUid: String,
    whoName: String,
    whoEmail: String,
    now: Long,
  ): Int {
    val queuedKeys = queuedDocKeys()
    val items = mutableListOf<PendingSubmitItem>()
    val markCallbacks = mutableListOf<suspend () -> Unit>()

    dao.getAllRawMaterials().filter { it.syncPending && (SarimFirestoreSchema.COL_INVENTORY to it.id) !in queuedKeys }.forEach { m ->
      items += PendingSubmitItem(
        collection = SarimFirestoreSchema.COL_INVENTORY,
        docId = m.id,
        action = if (m.isDeleted) "delete" else "set",
        data = if (m.isDeleted) null else SarimFirestoreSchema.materialToMap(m),
        isEdit = uuidRegistry.wasDownloaded(SarimFirestoreSchema.COL_INVENTORY, m.id),
      )
      markCallbacks += {
        dao.upsertRawMaterial(m.copy(syncPending = false))
        uuidRegistry.clearDirty(SarimFirestoreSchema.COL_INVENTORY, m.id)
      }
    }
    dao.getAllPurchases().filter { it.syncPending && (SarimFirestoreSchema.COL_INVENTORY to it.id) !in queuedKeys }.forEach { p ->
      items += PendingSubmitItem(
        collection = SarimFirestoreSchema.COL_INVENTORY,
        docId = p.id,
        action = if (p.isDeleted) "delete" else "set",
        data = if (p.isDeleted) null else SarimFirestoreSchema.purchaseLotToMap(p),
        isEdit = uuidRegistry.wasDownloaded(SarimFirestoreSchema.COL_INVENTORY, p.id),
      )
      markCallbacks += {
        dao.upsertPurchase(p.copy(syncPending = false))
        uuidRegistry.clearDirty(SarimFirestoreSchema.COL_INVENTORY, p.id)
      }
    }
    dao.getAllFactoryBatches().filter { it.syncPending && (SarimFirestoreSchema.COL_FACTORY to it.id) !in queuedKeys }.forEach { b ->
      items += PendingSubmitItem(
        collection = SarimFirestoreSchema.COL_FACTORY,
        docId = b.id,
        action = if (b.isDeleted) "delete" else "set",
        data = if (b.isDeleted) null else SarimFirestoreSchema.factoryBatchToMap(b),
        isEdit = uuidRegistry.wasDownloaded(SarimFirestoreSchema.COL_FACTORY, b.id),
      )
      markCallbacks += {
        dao.upsertFactoryBatch(b.copy(syncPending = false))
        uuidRegistry.clearDirty(SarimFirestoreSchema.COL_FACTORY, b.id)
      }
    }
    dao.getAllProductionEntries().filter { it.syncPending && (SarimFirestoreSchema.COL_PRODUCTION to it.id) !in queuedKeys }.forEach { p ->
      items += PendingSubmitItem(
        collection = SarimFirestoreSchema.COL_PRODUCTION,
        docId = p.id,
        action = if (p.isDeleted) "delete" else "set",
        data = if (p.isDeleted) null else SarimFirestoreSchema.productionToMap(p),
        isEdit = uuidRegistry.wasDownloaded(SarimFirestoreSchema.COL_PRODUCTION, p.id),
      )
      markCallbacks += {
        dao.upsertProductionEntry(p.copy(syncPending = false))
        uuidRegistry.clearDirty(SarimFirestoreSchema.COL_PRODUCTION, p.id)
      }
    }
    dao.getAllStockTransfers().filter {
      it.syncPending &&
        (SarimFirestoreSchema.COL_PRODUCTION to it.id) !in queuedKeys &&
        (SarimFirestoreSchema.COL_PRODUCTION to it.outDocId) !in queuedKeys &&
        (SarimFirestoreSchema.COL_PRODUCTION to it.inDocId) !in queuedKeys
    }.forEach { t ->
      val (singleId, singleMap) = SarimFirestoreSchema.stockTransferToSingleMap(t)
      val act = if (t.isDeleted) "delete" else "set"
      items += PendingSubmitItem(SarimFirestoreSchema.COL_PRODUCTION, singleId, act, if (t.isDeleted) null else singleMap, uuidRegistry.wasDownloaded(SarimFirestoreSchema.COL_PRODUCTION, singleId))
      markCallbacks += {
        dao.upsertStockTransfer(t.copy(syncPending = false))
        uuidRegistry.clearDirty(SarimFirestoreSchema.COL_PRODUCTION, singleId)
        uuidRegistry.clearDirty(SarimFirestoreSchema.COL_PRODUCTION, t.outDocId)
        uuidRegistry.clearDirty(SarimFirestoreSchema.COL_PRODUCTION, t.inDocId)
      }
    }
    dao.getAllCustomers().filter {
      val col = if (it.isRepCustomer) SarimFirestoreSchema.COL_CLIENTS else SarimFirestoreSchema.COL_CUSTOMERS
      it.syncPending && (col to it.id) !in queuedKeys
    }.forEach { c ->
      val col = if (c.isRepCustomer) SarimFirestoreSchema.COL_CLIENTS else SarimFirestoreSchema.COL_CUSTOMERS
      items += PendingSubmitItem(col, c.id, if (c.isDeleted) "delete" else "set", if (c.isDeleted) null else SarimFirestoreSchema.customerToMap(c), uuidRegistry.wasDownloaded(col, c.id))
      markCallbacks += {
        dao.upsertCustomer(c.copy(syncPending = false))
        uuidRegistry.clearDirty(col, c.id)
      }
    }
    dao.getAllSales().filter {
      val col = if (it.isRepSale) SarimFirestoreSchema.COL_REP else SarimFirestoreSchema.COL_SALES
      it.syncPending && (col to it.id) !in queuedKeys
    }.forEach { s ->
      val col = if (s.isRepSale) SarimFirestoreSchema.COL_REP else SarimFirestoreSchema.COL_SALES
      items += PendingSubmitItem(col, s.id, if (s.isDeleted) "delete" else "set", if (s.isDeleted) null else SarimFirestoreSchema.saleToMap(s), uuidRegistry.wasDownloaded(col, s.id))
      markCallbacks += {
        dao.upsertSale(s.copy(syncPending = false))
        uuidRegistry.clearDirty(col, s.id)
      }
    }
    dao.getAllPaymentEntities().filter { it.syncPending && (SarimFirestoreSchema.COL_ENTITIES to it.id) !in queuedKeys }.forEach { e ->
      items += PendingSubmitItem(SarimFirestoreSchema.COL_ENTITIES, e.id, if (e.isDeleted) "delete" else "set", if (e.isDeleted) null else SarimFirestoreSchema.entityToMap(e), uuidRegistry.wasDownloaded(SarimFirestoreSchema.COL_ENTITIES, e.id))
      markCallbacks += {
        dao.upsertPaymentEntity(e.copy(syncPending = false))
        uuidRegistry.clearDirty(SarimFirestoreSchema.COL_ENTITIES, e.id)
      }
    }
    val allPayTxsSubmit = dao.getAllPaymentTransactions()
    val mirrorExpenseIdsSubmit = allPayTxsSubmit.mapNotNull { tx -> tx.expenseId?.takeIf { !tx.isDeleted && it.isNotBlank() } }.toSet()
    allPayTxsSubmit.filter { it.syncPending && !it.isMaterialSale && (SarimFirestoreSchema.COL_TRANSACTIONS to it.id) !in queuedKeys }.forEach { t ->
      items += PendingSubmitItem(SarimFirestoreSchema.COL_TRANSACTIONS, t.id, if (t.isDeleted) "delete" else "set", if (t.isDeleted) null else SarimFirestoreSchema.transactionToMap(t), uuidRegistry.wasDownloaded(SarimFirestoreSchema.COL_TRANSACTIONS, t.id))
      markCallbacks += {
        dao.upsertPaymentTransaction(t.copy(syncPending = false))
        uuidRegistry.clearDirty(SarimFirestoreSchema.COL_TRANSACTIONS, t.id)
      }
    }
    dao.getAllPaymentTransfers().filter {
      it.syncPending &&
        (SarimFirestoreSchema.COL_TRANSACTIONS to it.id) !in queuedKeys &&
        (SarimFirestoreSchema.COL_TRANSACTIONS to it.outDocId) !in queuedKeys &&
        (SarimFirestoreSchema.COL_TRANSACTIONS to it.inDocId) !in queuedKeys
    }.forEach { tr ->
      val (singleId, singleMap) = SarimFirestoreSchema.paymentTransferToSingleMap(tr)
      val act = if (tr.isDeleted) "delete" else "set"
      items += PendingSubmitItem(SarimFirestoreSchema.COL_TRANSACTIONS, singleId, act, if (tr.isDeleted) null else singleMap, uuidRegistry.wasDownloaded(SarimFirestoreSchema.COL_TRANSACTIONS, singleId))
      markCallbacks += {
        dao.upsertPaymentTransfer(tr.copy(syncPending = false))
        uuidRegistry.clearDirty(SarimFirestoreSchema.COL_TRANSACTIONS, singleId)
        uuidRegistry.clearDirty(SarimFirestoreSchema.COL_TRANSACTIONS, tr.outDocId)
        uuidRegistry.clearDirty(SarimFirestoreSchema.COL_TRANSACTIONS, tr.inDocId)
      }
    }
    dao.getAllExpenses().filter { it.syncPending && (it.isDeleted || it.id !in mirrorExpenseIdsSubmit) && (SarimFirestoreSchema.COL_EXPENSES to it.id) !in queuedKeys }.forEach { e ->
      items += PendingSubmitItem(SarimFirestoreSchema.COL_EXPENSES, e.id, if (e.isDeleted) "delete" else "set", if (e.isDeleted) null else SarimFirestoreSchema.expenseToMap(e), uuidRegistry.wasDownloaded(SarimFirestoreSchema.COL_EXPENSES, e.id))
      markCallbacks += {
        dao.upsertExpense(e.copy(syncPending = false))
        uuidRegistry.clearDirty(SarimFirestoreSchema.COL_EXPENSES, e.id)
      }
    }
    // Return logs are a retired record type: nothing creates them and live ones are never uploaded again.
    // Only pending DELETES go up, so old cloud copies can still be cleaned out.
    settleLiveReturnLogs()
    dao.getAllReturns().filter { it.syncPending && it.isDeleted && (SarimFirestoreSchema.COL_RETURNS to it.id) !in queuedKeys }.forEach { r ->
      items += PendingSubmitItem(SarimFirestoreSchema.COL_RETURNS, r.id, "delete", null, uuidRegistry.wasDownloaded(SarimFirestoreSchema.COL_RETURNS, r.id))
      markCallbacks += {
        dao.upsertReturnLog(r.copy(syncPending = false))
        uuidRegistry.clearDirty(SarimFirestoreSchema.COL_RETURNS, r.id)
      }
    }
    dao.getAllDistributions().filter { it.syncPending && (SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS to it.id) !in queuedKeys }.forEach { d ->
      items += PendingSubmitItem(SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS, d.id, if (d.isDeleted) "delete" else "set", if (d.isDeleted) null else SarimFirestoreSchema.distributionToMap(d), uuidRegistry.wasDownloaded(SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS, d.id))
      markCallbacks += {
        dao.upsertDistribution(d.copy(syncPending = false))
        uuidRegistry.clearDirty(SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS, d.id)
      }
    }
    dao.getAllSettlements().filter { it.syncPending && (SarimFirestoreSchema.COL_CALCULATOR to it.id) !in queuedKeys }.forEach { c ->
      items += PendingSubmitItem(SarimFirestoreSchema.COL_CALCULATOR, c.id, if (c.isDeleted) "delete" else "set", if (c.isDeleted) null else SarimFirestoreSchema.settlementToMap(c), uuidRegistry.wasDownloaded(SarimFirestoreSchema.COL_CALCULATOR, c.id))
      markCallbacks += {
        dao.upsertSettlement(c.copy(syncPending = false))
        uuidRegistry.clearDirty(SarimFirestoreSchema.COL_CALCULATOR, c.id)
      }
    }

    if (items.isEmpty()) return 0
    val res = syncManager.submitPendingBatch(items, whoUid, whoName, whoEmail)
    if (res.isSuccess) {
      markCallbacks.forEach { it() }
      val allDels = dao.getAllDeletions()
      items.forEach { item ->
        if (item.action == "delete") {
          allDels.firstOrNull { it.id == item.docId || it.recordId == item.docId }?.let { del ->
            if (!del.syncedToCloud) dao.upsertDeletion(del.copy(syncedToCloud = true))
          }
        }
        val pendingDoc = SarimFirestoreSchema.buildPendingDocMap(
          collection = item.collection,
          docId = item.docId,
          action = item.action,
          data = item.data,
          whoUid = whoUid,
          whoName = whoName,
          whoEmail = whoEmail,
          nowMs = now,
          isEdit = item.isEdit,
        )
        SarimFirestorePullMappers.mapToApproval(SarimFirestoreSchema.pendingId(item.collection, item.docId), pendingDoc)?.let {
          dao.upsertApproval(it)
        }
      }
      uuidRegistry.updateSyncStats(SarimFirestoreSchema.COL_PENDING, 0, items.size, now)
      return res.getOrDefault(0)
    }
    return 0
  }

  private suspend fun markLocalDocNotPending(collection: String, docId: String): Long? {
    var updatedAt: Long? = null
    when (collection) {
      SarimFirestoreSchema.COL_PRODUCTION -> {
        dao.getAllProductionEntries().firstOrNull { it.id == docId }?.let {
          dao.upsertProductionEntry(it.copy(syncPending = false))
          updatedAt = it.updatedAt
        }
        dao.getAllStockTransfers().firstOrNull { it.outDocId == docId || it.inDocId == docId || it.id == docId }?.let {
          dao.upsertStockTransfer(it.copy(syncPending = false))
          if (updatedAt == null) updatedAt = it.updatedAt
        }
      }
      SarimFirestoreSchema.COL_SALES, SarimFirestoreSchema.COL_REP -> {
        dao.getAllSales().firstOrNull { it.id == docId }?.let {
          dao.upsertSale(it.copy(syncPending = false))
          updatedAt = it.updatedAt
        }
      }
      SarimFirestoreSchema.COL_CUSTOMERS, SarimFirestoreSchema.COL_CLIENTS -> {
        dao.getAllCustomers().firstOrNull { it.id == docId }?.let {
          dao.upsertCustomer(it.copy(syncPending = false))
          updatedAt = it.updatedAt
        }
      }
      SarimFirestoreSchema.COL_INVENTORY -> {
        dao.getAllRawMaterials().firstOrNull { it.id == docId }?.let {
          dao.upsertRawMaterial(it.copy(syncPending = false))
          updatedAt = it.updatedAt
        }
        dao.getAllPurchases().firstOrNull { it.id == docId }?.let {
          dao.upsertPurchase(it.copy(syncPending = false))
          if (updatedAt == null) updatedAt = it.updatedAt
        }
      }
      SarimFirestoreSchema.COL_FACTORY -> {
        dao.getAllFactoryBatches().firstOrNull { it.id == docId }?.let {
          dao.upsertFactoryBatch(it.copy(syncPending = false))
          updatedAt = it.updatedAt
        }
      }
      SarimFirestoreSchema.COL_ENTITIES -> {
        dao.getAllPaymentEntities().firstOrNull { it.id == docId }?.let {
          dao.upsertPaymentEntity(it.copy(syncPending = false))
          updatedAt = it.updatedAt
        }
      }
      SarimFirestoreSchema.COL_TRANSACTIONS -> {
        dao.getAllPaymentTransactions().firstOrNull { it.id == docId }?.let {
          dao.upsertPaymentTransaction(it.copy(syncPending = false))
          updatedAt = it.updatedAt
        }
        dao.getAllPaymentTransfers().firstOrNull { it.outDocId == docId || it.inDocId == docId || it.id == docId }?.let {
          dao.upsertPaymentTransfer(it.copy(syncPending = false))
          if (updatedAt == null) updatedAt = it.updatedAt
        }
      }
      SarimFirestoreSchema.COL_EXPENSES -> {
        dao.getAllExpenses().firstOrNull { it.id == docId }?.let {
          dao.upsertExpense(it.copy(syncPending = false))
          updatedAt = it.updatedAt
        }
      }
      SarimFirestoreSchema.COL_RETURNS -> {
        dao.getAllReturns().firstOrNull { it.id == docId }?.let {
          dao.upsertReturnLog(it.copy(syncPending = false))
          updatedAt = it.updatedAt
        }
      }
      SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS -> {
        dao.getAllDistributions().firstOrNull { it.id == docId }?.let {
          dao.upsertDistribution(it.copy(syncPending = false))
          updatedAt = it.updatedAt
        }
      }
      SarimFirestoreSchema.COL_CALCULATOR -> {
        dao.getAllSettlements().firstOrNull { it.id == docId }?.let {
          dao.upsertSettlement(it.copy(syncPending = false))
          updatedAt = it.updatedAt
        }
      }
    }
    return updatedAt
  }

  private suspend fun pushInventoryAndPurchases(): Int {
    val queuedKeys = queuedDocKeys()
    var count = 0
    val mats = dao.getAllRawMaterials().filter { it.syncPending && !it.isDeleted && (SarimFirestoreSchema.COL_INVENTORY to it.id) !in queuedKeys }
    val purchases = dao.getAllPurchases().filter { it.syncPending && !it.isDeleted && (SarimFirestoreSchema.COL_INVENTORY to it.id) !in queuedKeys }
    val batch = mats.map { it.id to SarimFirestoreSchema.materialToMap(it) } +
      purchases.map { it.id to SarimFirestoreSchema.purchaseLotToMap(it) }
    if (batch.isNotEmpty()) {
      val res = syncManager.pushCollectionBatch(SarimFirestoreSchema.COL_INVENTORY, batch)
      if (res.isSuccess) {
        count += res.getOrDefault(0)
        mats.forEach { dao.upsertRawMaterial(it.copy(syncPending = false)); recordLocalPush(SarimFirestoreSchema.COL_INVENTORY, it.id, it.updatedAt) }
        purchases.forEach { dao.upsertPurchase(it.copy(syncPending = false)); recordLocalPush(SarimFirestoreSchema.COL_INVENTORY, it.id, it.updatedAt) }
        uuidRegistry.markUploadedBatch(SarimFirestoreSchema.COL_INVENTORY, batch.map { it.first })
        uuidRegistry.updateSyncStats(SarimFirestoreSchema.COL_INVENTORY, 0, batch.size)
      }
    }
    return count
  }

  private suspend fun pushFactoryBatches(): Int {
    val queuedKeys = queuedDocKeys()
    val batches = dao.getAllFactoryBatches().filter { it.syncPending && !it.isDeleted && (SarimFirestoreSchema.COL_FACTORY to it.id) !in queuedKeys }
    if (batches.isEmpty()) return 0
    val docs = batches.map { it.id to SarimFirestoreSchema.factoryBatchToMap(it) }
    val res = syncManager.pushCollectionBatch(SarimFirestoreSchema.COL_FACTORY, docs)
    if (res.isSuccess) {
      batches.forEach { dao.upsertFactoryBatch(it.copy(syncPending = false)); recordLocalPush(SarimFirestoreSchema.COL_FACTORY, it.id, it.updatedAt) }
      uuidRegistry.markUploadedBatch(SarimFirestoreSchema.COL_FACTORY, docs.map { it.first })
      uuidRegistry.updateSyncStats(SarimFirestoreSchema.COL_FACTORY, 0, docs.size)
      return res.getOrDefault(0)
    }
    return 0
  }

  private suspend fun pushProductionAndTransfers(): Int {
    val queuedKeys = queuedDocKeys()
    val prod = dao.getAllProductionEntries().filter { it.syncPending && !it.isDeleted && (SarimFirestoreSchema.COL_PRODUCTION to it.id) !in queuedKeys }
    val transfers = dao.getAllStockTransfers().filter {
      it.syncPending && !it.isDeleted &&
        (SarimFirestoreSchema.COL_PRODUCTION to it.id) !in queuedKeys &&
        (SarimFirestoreSchema.COL_PRODUCTION to it.outDocId) !in queuedKeys &&
        (SarimFirestoreSchema.COL_PRODUCTION to it.inDocId) !in queuedKeys
    }
    val docs = mutableListOf<Pair<String, Map<String, Any?>>>()
    prod.forEach { docs += it.id to SarimFirestoreSchema.productionToMap(it) }
    transfers.forEach { t ->
      docs += SarimFirestoreSchema.stockTransferToSingleMap(t)
    }
    if (docs.isEmpty()) return 0
    val res = syncManager.pushCollectionBatch(SarimFirestoreSchema.COL_PRODUCTION, docs)
    if (res.isSuccess) {
      prod.forEach { dao.upsertProductionEntry(it.copy(syncPending = false)); recordLocalPush(SarimFirestoreSchema.COL_PRODUCTION, it.id, it.updatedAt) }
      transfers.forEach { dao.upsertStockTransfer(it.copy(syncPending = false)) }
      uuidRegistry.markUploadedBatch(SarimFirestoreSchema.COL_PRODUCTION, docs.map { it.first })
      uuidRegistry.updateSyncStats(SarimFirestoreSchema.COL_PRODUCTION, 0, docs.size)
      return res.getOrDefault(0)
    }
    return 0
  }

  private suspend fun pushCustomersAndClients(): Int {
    val queuedKeys = queuedDocKeys()
    var count = 0
    val all = dao.getAllCustomers().filter {
      val col = if (it.isRepCustomer) SarimFirestoreSchema.COL_CLIENTS else SarimFirestoreSchema.COL_CUSTOMERS
      it.syncPending && !it.isDeleted && (col to it.id) !in queuedKeys
    }
    val customers = all.filter { !it.isRepCustomer }
    if (customers.isNotEmpty()) {
      val docs = customers.map { it.id to SarimFirestoreSchema.customerToMap(it) }
      val res = syncManager.pushCollectionBatch(SarimFirestoreSchema.COL_CUSTOMERS, docs)
      if (res.isSuccess) {
        count += res.getOrDefault(0)
        customers.forEach { dao.upsertCustomer(it.copy(syncPending = false)); recordLocalPush(SarimFirestoreSchema.COL_CUSTOMERS, it.id, it.updatedAt) }
        uuidRegistry.markUploadedBatch(SarimFirestoreSchema.COL_CUSTOMERS, docs.map { it.first })
        uuidRegistry.updateSyncStats(SarimFirestoreSchema.COL_CUSTOMERS, 0, docs.size)
      }
    }
    val clients = all.filter { it.isRepCustomer }
    if (clients.isNotEmpty()) {
      val docs = clients.map { it.id to SarimFirestoreSchema.customerToMap(it) }
      val res = syncManager.pushCollectionBatch(SarimFirestoreSchema.COL_CLIENTS, docs)
      if (res.isSuccess) {
        count += res.getOrDefault(0)
        clients.forEach { dao.upsertCustomer(it.copy(syncPending = false)); recordLocalPush(SarimFirestoreSchema.COL_CLIENTS, it.id, it.updatedAt) }
        uuidRegistry.markUploadedBatch(SarimFirestoreSchema.COL_CLIENTS, docs.map { it.first })
        uuidRegistry.updateSyncStats(SarimFirestoreSchema.COL_CLIENTS, 0, docs.size)
      }
    }
    return count
  }

  private suspend fun pushSalesAndRep(): Int {
    val queuedKeys = queuedDocKeys()
    var count = 0
    val all = dao.getAllSales().filter {
      val col = if (it.isRepSale) SarimFirestoreSchema.COL_REP else SarimFirestoreSchema.COL_SALES
      it.syncPending && !it.isDeleted && (col to it.id) !in queuedKeys
    }
    val sales = all.filter { !it.isRepSale }
    if (sales.isNotEmpty()) {
      val docs = sales.map { it.id to SarimFirestoreSchema.saleToMap(it) }
      val res = syncManager.pushCollectionBatch(SarimFirestoreSchema.COL_SALES, docs)
      if (res.isSuccess) {
        count += res.getOrDefault(0)
        sales.forEach { dao.upsertSale(it.copy(syncPending = false)); recordLocalPush(SarimFirestoreSchema.COL_SALES, it.id, it.updatedAt) }
        uuidRegistry.markUploadedBatch(SarimFirestoreSchema.COL_SALES, docs.map { it.first })
        uuidRegistry.updateSyncStats(SarimFirestoreSchema.COL_SALES, 0, docs.size)
      }
    }
    val rep = all.filter { it.isRepSale }
    if (rep.isNotEmpty()) {
      val docs = rep.map { it.id to SarimFirestoreSchema.saleToMap(it) }
      val res = syncManager.pushCollectionBatch(SarimFirestoreSchema.COL_REP, docs)
      if (res.isSuccess) {
        count += res.getOrDefault(0)
        rep.forEach { dao.upsertSale(it.copy(syncPending = false)); recordLocalPush(SarimFirestoreSchema.COL_REP, it.id, it.updatedAt) }
        uuidRegistry.markUploadedBatch(SarimFirestoreSchema.COL_REP, docs.map { it.first })
        uuidRegistry.updateSyncStats(SarimFirestoreSchema.COL_REP, 0, docs.size)
      }
    }
    return count
  }

  private suspend fun pushEntitiesTransactionsExpenses(): Int {
    val queuedKeys = queuedDocKeys()
    var count = 0
    val entities = dao.getAllPaymentEntities().filter { it.syncPending && !it.isDeleted && (SarimFirestoreSchema.COL_ENTITIES to it.id) !in queuedKeys }
    if (entities.isNotEmpty()) {
      val docs = entities.map { it.id to SarimFirestoreSchema.entityToMap(it) }
      val res = syncManager.pushCollectionBatch(SarimFirestoreSchema.COL_ENTITIES, docs)
      if (res.isSuccess) {
        count += res.getOrDefault(0)
        entities.forEach { dao.upsertPaymentEntity(it.copy(syncPending = false)); recordLocalPush(SarimFirestoreSchema.COL_ENTITIES, it.id, it.updatedAt) }
        uuidRegistry.markUploadedBatch(SarimFirestoreSchema.COL_ENTITIES, docs.map { it.first })
        uuidRegistry.updateSyncStats(SarimFirestoreSchema.COL_ENTITIES, 0, docs.size)
      }
    }
    val allPayTxs = dao.getAllPaymentTransactions()
    val mirrorExpenseIds = allPayTxs.mapNotNull { tx -> tx.expenseId?.takeIf { !tx.isDeleted && it.isNotBlank() } }.toSet()
    val txs = allPayTxs.filter { it.syncPending && !it.isDeleted && !it.isMaterialSale && (SarimFirestoreSchema.COL_TRANSACTIONS to it.id) !in queuedKeys }
    val transfers = dao.getAllPaymentTransfers().filter {
      it.syncPending && !it.isDeleted &&
        (SarimFirestoreSchema.COL_TRANSACTIONS to it.id) !in queuedKeys &&
        (SarimFirestoreSchema.COL_TRANSACTIONS to it.outDocId) !in queuedKeys &&
        (SarimFirestoreSchema.COL_TRANSACTIONS to it.inDocId) !in queuedKeys
    }
    val txDocs = mutableListOf<Pair<String, Map<String, Any?>>>()
    txs.forEach { txDocs += it.id to SarimFirestoreSchema.transactionToMap(it) }
    transfers.forEach { tr ->
      txDocs += SarimFirestoreSchema.paymentTransferToSingleMap(tr)
    }
    if (txDocs.isNotEmpty()) {
      val res = syncManager.pushCollectionBatch(SarimFirestoreSchema.COL_TRANSACTIONS, txDocs)
      if (res.isSuccess) {
        count += res.getOrDefault(0)
        txs.forEach { dao.upsertPaymentTransaction(it.copy(syncPending = false)); recordLocalPush(SarimFirestoreSchema.COL_TRANSACTIONS, it.id, it.updatedAt) }
        transfers.forEach { dao.upsertPaymentTransfer(it.copy(syncPending = false)); recordLocalPush(SarimFirestoreSchema.COL_TRANSACTIONS, it.id, it.updatedAt) }
        uuidRegistry.markUploadedBatch(SarimFirestoreSchema.COL_TRANSACTIONS, txDocs.map { it.first })
        uuidRegistry.updateSyncStats(SarimFirestoreSchema.COL_TRANSACTIONS, 0, txDocs.size)
      }
    }
    val exps = dao.getAllExpenses().filter { it.syncPending && !it.isDeleted && it.id !in mirrorExpenseIds && (SarimFirestoreSchema.COL_EXPENSES to it.id) !in queuedKeys }
    if (exps.isNotEmpty()) {
      val docs = exps.map { it.id to SarimFirestoreSchema.expenseToMap(it) }
      val res = syncManager.pushCollectionBatch(SarimFirestoreSchema.COL_EXPENSES, docs)
      if (res.isSuccess) {
        count += res.getOrDefault(0)
        exps.forEach { dao.upsertExpense(it.copy(syncPending = false)); recordLocalPush(SarimFirestoreSchema.COL_EXPENSES, it.id, it.updatedAt) }
        uuidRegistry.markUploadedBatch(SarimFirestoreSchema.COL_EXPENSES, docs.map { it.first })
        uuidRegistry.updateSyncStats(SarimFirestoreSchema.COL_EXPENSES, 0, docs.size)
      }
    }
    return count
  }

  /** Return logs are retired (a settlement keeps returnLogId empty): never upload one, just clear its pending flag. */
  private suspend fun settleLiveReturnLogs() {
    dao.getAllReturns().filter { it.syncPending && !it.isDeleted }.forEach { dao.upsertReturnLog(it.copy(syncPending = false)) }
  }

  private suspend fun pushReturns(): Int {
    settleLiveReturnLogs()
    return 0
  }

  private suspend fun pushDistributions(): Int {
    val rows = dao.getAllDistributions().filter { it.syncPending && !it.isDeleted }
    if (rows.isEmpty()) return 0
    val docs = rows.map { it.id to SarimFirestoreSchema.distributionToMap(it) }
    val res = syncManager.pushCollectionBatch(SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS, docs)
    if (res.isSuccess) {
      rows.forEach { dao.upsertDistribution(it.copy(syncPending = false)); recordLocalPush(SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS, it.id, it.updatedAt) }
      uuidRegistry.markUploadedBatch(SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS, docs.map { it.first })
      uuidRegistry.updateSyncStats(SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS, 0, docs.size)
      return res.getOrDefault(0)
    }
    return 0
  }

  private suspend fun pushSettlements(): Int {
    val rows = dao.getAllSettlements().filter { it.syncPending && !it.isDeleted }
    if (rows.isEmpty()) return 0
    val docs = rows.map { it.id to SarimFirestoreSchema.settlementToMap(it) }
    val res = syncManager.pushCollectionBatch(SarimFirestoreSchema.COL_CALCULATOR, docs)
    if (res.isSuccess) {
      rows.forEach { dao.upsertSettlement(it.copy(syncPending = false)); recordLocalPush(SarimFirestoreSchema.COL_CALCULATOR, it.id, it.updatedAt) }
      uuidRegistry.markUploadedBatch(SarimFirestoreSchema.COL_CALCULATOR, docs.map { it.first })
      uuidRegistry.updateSyncStats(SarimFirestoreSchema.COL_CALCULATOR, 0, docs.size)
      return res.getOrDefault(0)
    }
    return 0
  }

  private suspend fun pushPhotos(): Int {
    val photos = safeReader.getPendingPhotosOnce()
    if (photos.isEmpty()) return 0
    val docs = photos.map { p ->
      p.docId to linkedMapOf<String, Any?>(
        "key" to p.photoKey,
        "data" to if (p.deleted) null else p.data,
        "deleted" to p.deleted,
        "updatedAt" to p.updatedAt,
      )
    }
    val res = syncManager.pushCollectionBatch(SarimFirestoreSchema.COL_PHOTOS, docs)
    if (res.isSuccess) {
      photos.forEach { dao.upsertPhoto(it.copy(syncPending = false)) }
      return res.getOrDefault(0)
    }
    return 0
  }

  private suspend fun getTombstoneKeySet(): HashSet<String> {
    val deletedKeySet = hashSetOf<String>()
    dao.getAllDeletionRefs().forEach { d ->
      deletedKeySet += "${d.collection}:${d.recordId}"
      deletedKeySet += d.recordId
    }
    safeReader.getOutboxAllOnce().forEach { op ->
      if (op.action == "delete" && op.docId.isNotBlank()) {
        if (op.collection.isNotBlank()) deletedKeySet += "${op.collection}:${op.docId}"
        deletedKeySet += op.docId
      }
    }
    failedOps.list().forEach { f ->
      if (f.action == "delete" && f.docId.isNotBlank()) {
        if (f.collection.isNotBlank()) deletedKeySet += "${f.collection}:${f.docId}"
        deletedKeySet += f.docId
      }
    }
    readHardDeletedGuards().keys.forEach { key ->
      deletedKeySet += key
    }
    return deletedKeySet
  }

  private fun isTombstoned(keySet: Set<String>, col: String, id: String): Boolean =
    keySet.contains("$col:$id") || keySet.contains(id)

  private data class DeltaFetchOutcome(
    val docs: List<Pair<String, Map<String, Any>>>,
    val usedFullPull: Boolean,
    val nextCursorMs: Long,
  )

  private suspend fun fetchCollectionDeltaOrFull(
    collection: String,
    forceFull: Boolean,
    now: Long,
    updatedField: String = "updatedAt",
  ): DeltaFetchOutcome? {
    val prevCursor = uuidRegistry.getCollectionCursor(collection)
    val shouldFull = forceFull || prevCursor <= 0L
    if (shouldFull) {
      val docs = syncManager.fetchCollectionDocs(collection).getOrNull() ?: return null
      val maxTs = docs.maxOfOrNull { (_, m) -> SarimFirestoreSchema.parseEpoch(m[updatedField]) } ?: 0L
      val nextCursor = maxOf(prevCursor, maxTs, 1L)
      return DeltaFetchOutcome(docs = docs, usedFullPull = true, nextCursorMs = nextCursor)
    }
    val sinceMs = if (prevCursor <= 1L) 0L else (prevCursor - UuidSyncRegistry.DELTA_SKEW_OVERLAP_MS).coerceAtLeast(0L)
    val deltaRes = syncManager.fetchCollectionDocsSince(collection, sinceMs, updatedField)
    if (deltaRes.isSuccess) {
      val docs = deltaRes.getOrDefault(emptyList())
      val maxTs = docs.maxOfOrNull { (_, m) -> SarimFirestoreSchema.parseEpoch(m[updatedField]) } ?: 0L
      val nextCursor = maxOf(prevCursor, maxTs)
      return DeltaFetchOutcome(docs = docs, usedFullPull = false, nextCursorMs = nextCursor)
    }
    // Self-healing fallback: if range query fails (e.g., missing index or mixed legacy field types), pull full collection once.
    val fullDocs = syncManager.fetchCollectionDocs(collection).getOrNull() ?: return null
    val maxTs = fullDocs.maxOfOrNull { (_, m) -> SarimFirestoreSchema.parseEpoch(m[updatedField]) } ?: 0L
    val nextCursor = maxOf(prevCursor, maxTs, 1L)
    return DeltaFetchOutcome(docs = fullDocs, usedFullPull = true, nextCursorMs = nextCursor)
  }

  private fun parseWorkspaceLastWrite(wsMeta: Map<String, Any>?): Pair<Long, Set<String>> {
    if (wsMeta == null) return 0L to emptySet()
    val lw = wsMeta["lastWrite"] as? Map<*, *> ?: return 0L to emptySet()
    val ts = SarimFirestoreSchema.parseEpoch(lw["ts"])
    val cols = (lw["collections"] as? List<*>)
      ?.mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
      ?.toSet()
      .orEmpty()
    return ts to cols
  }

  private suspend fun pullAndMergeRemoteState(
    now: Long,
    isGated: Boolean,
    selfUid: String,
    forceFull: Boolean = false,
    targetCollections: Set<String>? = null,
    localTouchedCollections: Set<String> = emptySet(),
    prePushWsMeta: Map<String, Any>? = null,
  ) {
    val lastFullAt = uuidRegistry.getLastFullReconcileAt()
    val isFullReconcile = forceFull || uuidRegistry.isNewDeviceRestoreActive() || lastFullAt == 0L || (now - lastFullAt >= UuidSyncRegistry.FULL_RECONCILE_INTERVAL_MS)
    val lastSeenWsWriteTs = uuidRegistry.getLastSeenWorkspaceWriteTs()
    val (wsWriteTs, wsWriteCols) = if (!isFullReconcile && targetCollections == null) {
      parseWorkspaceLastWrite(prePushWsMeta)
    } else 0L to emptySet()

    // Determine exact collections to pull:
    // - null => pull all collections (using delta cursors unless isFullReconcile)
    // - empty => nothing changed remotely or locally (0 collection scans!)
    // - non-empty => pull only touched collections (+ deletions delta)
    val collectionsToPull: Set<String>? = when {
      isFullReconcile -> null
      targetCollections != null -> (targetCollections + localTouchedCollections + setOf(SarimFirestoreSchema.COL_DELETIONS)).filter { it.isNotBlank() }.toSet()
      wsWriteTs > 0L && wsWriteTs <= lastSeenWsWriteTs -> {
        if (localTouchedCollections.isEmpty()) emptySet()
        else (localTouchedCollections + setOf(SarimFirestoreSchema.COL_DELETIONS)).filter { it.isNotBlank() }.toSet()
      }
      wsWriteTs > lastSeenWsWriteTs && wsWriteCols.isNotEmpty() ->
        (wsWriteCols + localTouchedCollections + setOf(SarimFirestoreSchema.COL_DELETIONS)).filter { it.isNotBlank() }.toSet()
      else -> null
    }

    if (collectionsToPull != null && collectionsToPull.isEmpty()) {
      return
    }

    val pullAll = collectionsToPull == null
    var allSucceeded = true

    val activityBaseline = if (onRemoteActivityAlerts != null) {
      runCatching { RemoteActivityPlanner.captureKnownIdsSnapshot(dao) }.getOrDefault(emptyMap())
    } else emptyMap()
    val pulledActivityRecords = linkedMapOf<String, List<RemoteActivityRecord>>()

    // 1. Deletions first (delta via `tombstoned_at`, full reconcile on initial/24h/forced)
    purgeExpiredSoftDeletedRows(now)
    pruneExpiredHardDeletedGuards(now)
    if (pullAll || SarimFirestoreSchema.COL_DELETIONS in collectionsToPull) {
      val delOutcome = fetchCollectionDeltaOrFull(
        collection = SarimFirestoreSchema.COL_DELETIONS,
        forceFull = isFullReconcile,
        now = now,
        updatedField = "tombstoned_at",
      )
      if (delOutcome != null) {
        val removedIds = if (delOutcome.usedFullPull) {
          val remoteIds = delOutcome.docs.map { it.first }.toSet()
          val unsyncedIds = safeReader.getUnsyncedDeletionsOnce().mapTo(hashSetOf()) { it.id }
          dao.getAllDeletionRefs().map { it.id }.filter { it !in unsyncedIds && it !in remoteIds }
        } else emptyList()
        applyRemoteDeletionsSnapshot(delOutcome.docs, removedIds, now)
        uuidRegistry.setCollectionCursor(SarimFirestoreSchema.COL_DELETIONS, delOutcome.nextCursorMs, now)
      } else {
        allSucceeded = false
      }
    }

    // 2. Singleton documents (only pull singletons whose collection changed or on full reconcile)
    if (pullAll || SarimFirestoreSchema.COL_STORES in collectionsToPull) {
      val res = syncManager.fetchSingletonDoc(SarimFirestoreSchema.COL_STORES, "list")
      if (res.isSuccess) res.getOrNull()?.let { applyRemoteStoresDoc(it) } else allSucceeded = false
    }
    if (pullAll || SarimFirestoreSchema.COL_FORMULAS in collectionsToPull) {
      val res = syncManager.fetchSingletonDoc(SarimFirestoreSchema.COL_FORMULAS, "config")
      if (res.isSuccess) res.getOrNull()?.let { applyRemoteFormulasDoc(it) } else allSucceeded = false
    }
    if (pullAll || SarimFirestoreSchema.COL_DAILY_LEDGER in collectionsToPull) {
      val res = syncManager.fetchSingletonDoc(SarimFirestoreSchema.COL_DAILY_LEDGER, "entries")
      if (res.isSuccess) {
        res.getOrNull()?.let { doc ->
          if (activityBaseline.isNotEmpty()) {
            pulledActivityRecords["daily_ledger"] = RemoteActivityPlanner.mapLedgerDocEntries(doc)
          }
          applyRemoteDailyLedgerDoc(doc)
        }
      } else allSucceeded = false
    }
    if (pullAll || SarimFirestoreSchema.COL_SETTINGS in collectionsToPull) {
      val cfgRes = syncManager.fetchSingletonDoc(SarimFirestoreSchema.COL_SETTINGS, "config")
      if (cfgRes.isSuccess) cfgRes.getOrNull()?.let { applyRemoteSettingsConfigDoc(it) } else allSucceeded = false
      val teamRes = syncManager.fetchSingletonDoc(SarimFirestoreSchema.COL_SETTINGS, "team")
      if (teamRes.isSuccess) teamRes.getOrNull()?.let { applyRemoteTeamDoc(it) } else allSucceeded = false
    }

    listOf(
      SarimFirestoreSchema.COL_CATEGORIES,
      SarimFirestoreSchema.COL_FIELD_EXP_CATS,
      SarimFirestoreSchema.COL_COMM_CATS,
    ).forEach { catCol ->
      if (pullAll || catCol in collectionsToPull) {
        val res = syncManager.fetchSingletonDoc(catCol, "list")
        if (res.isSuccess) res.getOrNull()?.let { applyRemoteCategoryDoc(catCol, it, now) } else allSucceeded = false
      }
    }

    // 3. Photos (delta via `updatedAt`)
    if (pullAll || SarimFirestoreSchema.COL_PHOTOS in collectionsToPull) {
      val photoOutcome = fetchCollectionDeltaOrFull(
        collection = SarimFirestoreSchema.COL_PHOTOS,
        forceFull = isFullReconcile,
        now = now,
        updatedField = "updatedAt",
      )
      if (photoOutcome != null) {
        if (photoOutcome.docs.isNotEmpty()) applyRemotePhotosSnapshot(photoOutcome.docs)
        uuidRegistry.setCollectionCursor(SarimFirestoreSchema.COL_PHOTOS, photoOutcome.nextCursorMs, now)
      } else {
        allSucceeded = false
      }
    }

    // 4. Record collections (delta via `updatedAt`, automatic full fallback on error)
    var pulledAnyCategoryBearing = false
    SarimFirestoreSchema.RECORD_COLLECTIONS.forEach { col ->
      if (!pullAll && col !in collectionsToPull) return@forEach
      val outcome = fetchCollectionDeltaOrFull(
        collection = col,
        forceFull = isFullReconcile,
        now = now,
        updatedField = "updatedAt",
      )
      if (outcome != null) {
        if (col in setOf(SarimFirestoreSchema.COL_TRANSACTIONS, SarimFirestoreSchema.COL_EXPENSES, SarimFirestoreSchema.COL_ENTITIES, SarimFirestoreSchema.COL_CALCULATOR)) {
          pulledAnyCategoryBearing = true
        }
        if (activityBaseline.isNotEmpty() && col in RemoteActivityPlanner.REMOTE_KEYS && outcome.docs.isNotEmpty()) {
          pulledActivityRecords[col] = outcome.docs.map { (id, m) -> RemoteActivityPlanner.mapRawDoc(col, id, m) }
        }
        if (outcome.docs.isNotEmpty() || outcome.usedFullPull) {
          applyRemoteRecordSnapshotLocked(collection = col, docs = outcome.docs, removedIds = emptyList(), isFullPull = outcome.usedFullPull)
        } else {
          uuidRegistry.updateSyncStats(col, 0, 0, now)
        }
        uuidRegistry.setCollectionCursor(col, outcome.nextCursorMs, now)
      } else {
        allSucceeded = false
      }
    }

    if (pulledAnyCategoryBearing || isFullReconcile) {
      OperatingCategoriesHelper.prune(dao, safeReader, uuidRegistry, now = now, markDirty = !isGated)
      OperatingCategoriesHelper.pruneSettlementCategories(dao, safeReader, uuidRegistry, now = now, markDirty = !isGated)
    }

    if (activityBaseline.isNotEmpty() && pulledActivityRecords.isNotEmpty()) {
      dispatchRemoteAlerts(activityBaseline, pulledActivityRecords, now)
    }

    // 5. Pending approvals & accounts (pull on full reconcile or when pending/settings touched)
    val shouldCheckPending = pullAll || SarimFirestoreSchema.COL_PENDING in collectionsToPull
    val shouldCheckAccounts = pullAll || SarimFirestoreSchema.COL_SETTINGS in collectionsToPull
    if (!isGated) {
      if (shouldCheckPending) {
        val pendingRes = syncManager.fetchCollectionDocs(SarimFirestoreSchema.COL_PENDING)
        if (pendingRes.isSuccess) {
          val items = pendingRes.getOrNull().orEmpty()
            .mapNotNull { (id, m) -> SarimFirestorePullMappers.mapToApproval(id, m) }
            .filter { it.status == "PENDING" }
          replaceAdminPendingFromSnapshot(items)
        } else allSucceeded = false
      }
      if (shouldCheckAccounts) {
        val wsUid = runCatching { syncManager.resolveWorkspaceRootUid() }.getOrNull()
        if (!wsUid.isNullOrBlank()) {
          val acctsRes = syncManager.loadWorkspaceAccounts(wsUid)
          if (acctsRes.isSuccess) {
            acctsRes.getOrNull()?.let { replaceAccountsFromCloud(it) }
          } else allSucceeded = false
        }
      }
    } else if (selfUid.isNotBlank() && shouldCheckPending) {
      val ownRes = syncManager.fetchOwnPendingDocs(selfUid)
      if (ownRes.isSuccess) {
        val pendingItems = ownRes.getOrNull().orEmpty().mapNotNull { (id, m) -> SarimFirestorePullMappers.mapToApproval(id, m) }
        dao.clearApprovals()
        pendingItems.filter { it.status == "PENDING" }.forEach { dao.upsertApproval(it) }
      } else allSucceeded = false
    }

    if (allSucceeded) {
      if (isFullReconcile && pullAll) {
        uuidRegistry.setLastFullReconcileAt(now, now)
      }
      if (wsWriteTs > 0L) {
        uuidRegistry.setLastSeenWorkspaceWriteTs(wsWriteTs, now)
      }
    }
  }

  // =====================================================================
  // Admin Approvals & Member Pending Resolution
  // =====================================================================

  suspend fun resolveApprovals(
    items: List<ApprovalRequestEntity>,
    approved: Boolean,
    deciderUid: String,
    deciderName: String,
  ): Result<Int> {
    if (items.isEmpty()) return Result.success(0)
    val res = if (approved) {
      syncManager.commitApprovalsBatch(items, deciderUid, deciderName)
    } else {
      syncManager.discardApprovalsBatch(items, deciderUid, deciderName)
    }
    if (res.isFailure) return res

    val touchedCols = linkedSetOf(SarimFirestoreSchema.COL_PENDING)
    items.forEach { req ->
      dao.deleteApproval(req.id)
      dao.removeOutboxForDoc(SarimFirestoreSchema.COL_PENDING, req.id)
      if (approved && req.targetCollection.isNotBlank() && req.docId.isNotBlank()) {
        touchedCols += req.targetCollection
        if (req.action == "delete") {
          softOrHardDeleteRecordFromApproval(req)
        } else {
          applyApprovedDocToLocalRoom(req)
        }
      }
    }
    syncManager.emitSyncUpdate(touchedCols)
    return res
  }

  suspend fun handleOwnPendingResolved(req: ApprovalRequestEntity) {
    if (req.status == "DISCARDED" && req.targetCollection.isNotBlank() && req.docId.isNotBlank()) {
      val cloudDoc = syncManager.fetchSingleCloudDoc(req.targetCollection, req.docId).getOrNull()
      if (req.action == "delete") {
        dao.deleteDeletion(req.docId)
        dao.removeOutboxForDoc(req.targetCollection, req.docId)
        if (cloudDoc != null) {
          upsertSingleRemoteDocToRoom(req.targetCollection, req.docId, cloudDoc)
        } else {
          restoreLocalRecordByCollection(req.targetCollection, req.docId)
        }
      } else {
        if (cloudDoc != null) {
          upsertSingleRemoteDocToRoom(req.targetCollection, req.docId, cloudDoc)
        } else {
          hardDeleteLocalRecordByCollection(req.targetCollection, req.docId)
        }
      }
    } else if (req.status == "APPROVED" && req.targetCollection.isNotBlank() && req.docId.isNotBlank()) {
      if (req.action != "delete") {
        val cloudDoc = syncManager.fetchSingleCloudDoc(req.targetCollection, req.docId).getOrNull()
        if (cloudDoc != null) {
          upsertSingleRemoteDocToRoom(req.targetCollection, req.docId, cloudDoc)
        } else {
          markLocalDocNotPending(req.targetCollection, req.docId)
        }
      }
    }
    dao.deleteApproval(req.id)
    syncManager.deleteOwnPendingDoc(req.id)
  }

  private suspend fun applyApprovedDocToLocalRoom(req: ApprovalRequestEntity) {
    val rawMap = runCatching {
      SarimFirestoreSchema.jsonObjectToMap(SarimJsonObject(req.payloadJson))
    }.getOrDefault(emptyMap())
    val needFullFallback = req.isEdit && when (req.targetCollection) {
      SarimFirestoreSchema.COL_CUSTOMERS, SarimFirestoreSchema.COL_CLIENTS ->
        dao.getAllCustomers().none { it.id == req.docId }
      SarimFirestoreSchema.COL_ENTITIES ->
        dao.getAllPaymentEntities().none { it.id == req.docId }
      else -> false
    }
    val resolvedMap = if (needFullFallback) {
      syncManager.fetchSingleCloudDoc(req.targetCollection, req.docId).getOrNull() ?: rawMap
    } else {
      rawMap
    }
    // An edit travels as a patch (e.g. a rename of the dependent sales/transactions carries only the name). Lay it over
    // the local row so approving it cannot reset the fields it never mentioned; with no local row to land on it is dropped.
    val applyMap = PatchOverlay.resolve(dao, req.targetCollection, req.docId, resolvedMap) ?: return
    upsertSingleRemoteDocToRoom(req.targetCollection, req.docId, applyMap)
  }

  private suspend fun softOrHardDeleteRecordFromApproval(req: ApprovalRequestEntity) {
    val now = epochMillis()
    var title: String? = req.targetSummary.takeIf { it.isNotBlank() }
    var detail: String? = null
    var amountText: String? = null
    var snapshotMap: Map<String, Any?>? = null
    var recordType = req.targetCollection

    when (req.targetCollection) {
      SarimFirestoreSchema.COL_INVENTORY -> {
        dao.getAllRawMaterials().firstOrNull { it.id == req.docId }?.let { mat ->
          title = "Material: ${mat.name}"
          detail = "${mat.stockKg} kg"
          amountText = "${mat.avgCostPerKg}/kg"
          snapshotMap = SarimFirestoreSchema.materialToMap(mat)
          dao.upsertRawMaterial(mat.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
        dao.getAllPurchases().firstOrNull { it.id == req.docId }?.let { lot ->
          title = "Purchase: ${lot.materialName}"
          detail = "${lot.unitsBought} ${lot.unitName} · ${lot.totalKg} kg"
          amountText = "${lot.totalAmount}"
          snapshotMap = SarimFirestoreSchema.purchaseLotToMap(lot)
          recordType = "purchase_lot"
          dao.upsertPurchase(lot.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
      }
      SarimFirestoreSchema.COL_FACTORY -> {
        dao.getAllFactoryBatches().firstOrNull { it.id == req.docId }?.let { batch ->
          title = "Factory Batch: ${batch.formulaName}"
          detail = "${batch.unitsProduced} units"
          amountText = "${batch.totalCost}"
          snapshotMap = SarimFirestoreSchema.factoryBatchToMap(batch)
          dao.upsertFactoryBatch(batch.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
      }
      SarimFirestoreSchema.COL_PRODUCTION -> {
        dao.getAllProductionEntries().firstOrNull { it.id == req.docId }?.let { prod ->
          title = "Production: ${prod.storeName}"
          detail = "${prod.netWeightKg} kg · ${prod.formulaName}"
          amountText = "${prod.totalValue}"
          snapshotMap = SarimFirestoreSchema.productionToMap(prod)
          dao.upsertProductionEntry(prod.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
        dao.getAllStockTransfers().firstOrNull { it.outDocId == req.docId || it.inDocId == req.docId || it.id == req.docId }?.let { tr ->
          title = "Stock Transfer: ${tr.fromStoreName} -> ${tr.toStoreName}"
          detail = "${tr.quantityKg} kg"
          amountText = "${tr.quantityKg} kg"
          recordType = "stock_transfer"
          dao.upsertStockTransfer(tr.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
      }
      SarimFirestoreSchema.COL_CUSTOMERS, SarimFirestoreSchema.COL_CLIENTS -> {
        dao.getAllCustomers().firstOrNull { it.id == req.docId }?.let { cust ->
          title = "Customer: ${cust.name}"
          detail = com.example.util.PhoneNumbers.primary(cust.phone).ifBlank { "Credit: ${cust.currentCredit}" }
          amountText = "${cust.currentCredit}"
          snapshotMap = SarimFirestoreSchema.customerToMap(cust)
          dao.upsertCustomer(cust.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
      }
      SarimFirestoreSchema.COL_SALES, SarimFirestoreSchema.COL_REP -> {
        dao.getAllSales().firstOrNull { it.id == req.docId }?.let { sale ->
          title = "${sale.mode}: ${sale.customerName}"
          detail = "${sale.quantityKg} kg · ${sale.paymentType}"
          amountText = "${sale.totalValue}"
          snapshotMap = SarimFirestoreSchema.saleToMap(sale)
          dao.upsertSale(sale.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
      }
      SarimFirestoreSchema.COL_ENTITIES -> {
        dao.getAllPaymentEntities().firstOrNull { it.id == req.docId }?.let { ent ->
          title = "Entity: ${ent.name}"
          detail = com.example.util.PhoneNumbers.primary(ent.phone).ifBlank { ent.type }
          amountText = "${ent.currentBalance}"
          snapshotMap = SarimFirestoreSchema.entityToMap(ent)
          dao.upsertPaymentEntity(ent.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
      }
      SarimFirestoreSchema.COL_TRANSACTIONS -> {
        dao.getAllPaymentTransactions().firstOrNull { it.id == req.docId }?.let { tx ->
          title = "${tx.type}: ${tx.entityOrExpenseName}"
          detail = tx.description.ifBlank { "Payment entry" }
          amountText = "${tx.amount}"
          snapshotMap = SarimFirestoreSchema.transactionToMap(tx)
          dao.upsertPaymentTransaction(tx.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
          dao.getAllExpenses().filter { exp ->
            !exp.isDeleted && (
              (tx.expenseId?.isNotBlank() == true && exp.id == tx.expenseId) ||
                exp.id == tx.id ||
                (!tx.ledgerId.isNullOrBlank() && exp.ledgerId == tx.ledgerId)
              )
          }.forEach { exp ->
            dao.upsertExpense(exp.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
          }
        }
        dao.getAllPaymentTransfers().firstOrNull { it.outDocId == req.docId || it.inDocId == req.docId || it.id == req.docId }?.let { tr ->
          title = "Payment Transfer: ${tr.fromEntityName} -> ${tr.toEntityName}"
          detail = tr.note.ifBlank { "Balance transfer" }
          amountText = "${tr.amount}"
          recordType = "payment_transfer"
          dao.upsertPaymentTransfer(tr.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
      }
      SarimFirestoreSchema.COL_EXPENSES -> {
        dao.getAllExpenses().firstOrNull { it.id == req.docId }?.let { exp ->
          title = "Expense: ${exp.name}"
          detail = exp.description.ifBlank { exp.category }
          amountText = "${exp.amount}"
          snapshotMap = SarimFirestoreSchema.expenseToMap(exp)
          dao.upsertExpense(exp.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
      }
      SarimFirestoreSchema.COL_RETURNS -> {
        dao.getAllReturns().firstOrNull { it.id == req.docId }?.let { ret ->
          title = "Return: ${ret.seller}"
          detail = "${ret.quantity} kg -> ${ret.store.uppercase()}"
          amountText = "${ret.quantity} kg"
          snapshotMap = SarimFirestoreSchema.returnLogToMap(ret)
          dao.upsertReturnLog(ret.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
      }
      SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS -> {
        dao.getAllDistributions().firstOrNull { it.id == req.docId }?.let { dist ->
          title = "Distribution: ${dist.materialName}"
          detail = "${dist.unitsSold} ${dist.unitName} · ${dist.totalKg} kg"
          amountText = "${dist.totalAmount}"
          snapshotMap = SarimFirestoreSchema.distributionToMap(dist)
          dao.upsertDistribution(dist.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
      }
      SarimFirestoreSchema.COL_CALCULATOR -> {
        dao.getAllSettlements().firstOrNull { it.id == req.docId }?.let { s ->
          title = "Settlement: ${s.repName}"
          detail = "${s.status} · ${s.netSoldKg} kg"
          amountText = "${s.receivedCash}"
          snapshotMap = SarimFirestoreSchema.settlementToMap(s)
          dao.upsertSettlement(s.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
      }
      SarimFirestoreSchema.COL_STORES -> {
        dao.getAllStores().firstOrNull { it.storeKey == req.docId }?.let { st ->
          title = "Store: ${st.name}"
          detail = st.storeKey
          amountText = "${st.salePricePerKg}/kg"
          dao.softDeleteStore(st.storeKey, now)
        }
      }
      SarimFirestoreSchema.COL_FORMULAS -> {
        dao.getAllFormulas().firstOrNull { it.id == req.docId }?.let { f ->
          title = "Formula: ${f.name}"
          detail = "${f.unitsAvailable} units"
          amountText = "${f.additionalCostPerUnit}"
          dao.upsertFormula(f.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
        dao.getAllMixCalcs().firstOrNull { it.id == req.docId }?.let { mc ->
          title = "Mix Calc: ${mc.name}"
          detail = "${mc.formulaName} · ${mc.mode}"
          amountText = "${mc.inputValue} ${mc.unit}"
          recordType = "saved_mix_calcs"
          dao.upsertMixCalc(mc.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
      }
      SarimFirestoreSchema.COL_DAILY_LEDGER -> {
        dao.getAllDailyLedger().firstOrNull { it.id == req.docId }?.let { l ->
          title = "Ledger ${l.type}: ${l.mode}"
          detail = l.party.ifBlank { l.note }
          amountText = "${l.amount}"
          snapshotMap = SarimFirestoreSchema.dailyLedgerEntryToMap(l)
          dao.upsertLedgerEntry(l.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
      }
      SarimFirestoreSchema.COL_PHOTOS -> {
        safeReader.getAllPhotosOnce().firstOrNull { it.docId == req.docId || it.photoKey == req.docId }?.let { p ->
          dao.upsertPhoto(p.copy(deleted = true, updatedAt = now, syncPending = false))
        }
      }
    }

    dao.upsertDeletion(
      DeletionTombstoneEntity(
        id = req.docId,
        recordId = req.docId,
        collection = req.targetCollection,
        recordType = recordType,
        deletedAt = now,
        expiresAt = now + SarimFirestoreSchema.TOMBSTONE_EXPIRY_MS,
        syncedToCloud = true,
        displayName = title,
        displayDetail = detail,
        displayAmount = amountText,
        snapshotJson = snapshotMap?.let { JsonCodecs.encodeMap(it) },
        deletedBy = "Admin Approval",
      )
    )
  }

  private suspend fun upsertSingleRemoteDocToRoom(col: String, docId: String, m: Map<String, Any?>) {
    when (col) {
      SarimFirestoreSchema.COL_INVENTORY -> {
        if (SarimFirestoreSchema.bool(m["isPurchaseLot"])) {
          SarimFirestorePullMappers.mapToPurchaseLot(docId, m)?.let { dao.upsertPurchase(it.copy(syncPending = false)) }
        } else {
          SarimFirestorePullMappers.mapToMaterial(docId, m)?.let { dao.upsertRawMaterial(it.copy(syncPending = false)) }
        }
      }
      SarimFirestoreSchema.COL_FACTORY -> {
        SarimFirestorePullMappers.mapToFactoryBatch(docId, m)?.let { dao.upsertFactoryBatch(it.copy(syncPending = false)) }
      }
      SarimFirestoreSchema.COL_PRODUCTION -> {
        if (!SarimFirestoreSchema.bool(m["isTransfer"])) {
          SarimFirestoreSchema.mapToProduction(docId, m)?.let { dao.upsertProductionEntry(it.copy(syncPending = false)) }
        }
      }
      SarimFirestoreSchema.COL_CUSTOMERS -> {
        val existing = dao.getAllCustomers().firstOrNull { it.id == docId }
        SarimFirestoreSchema.mergeCustomerPatch(existing, docId, m, isRepCustomer = false, preservedPhotoUri = existing?.photoUri.orEmpty())
          ?.let { dao.upsertCustomer(it.copy(syncPending = false)) }
      }
      SarimFirestoreSchema.COL_CLIENTS -> {
        val existing = dao.getAllCustomers().firstOrNull { it.id == docId }
        SarimFirestoreSchema.mergeCustomerPatch(existing, docId, m, isRepCustomer = true, preservedPhotoUri = existing?.photoUri.orEmpty())
          ?.let { dao.upsertCustomer(it.copy(syncPending = false)) }
      }
      SarimFirestoreSchema.COL_SALES -> {
        SarimFirestoreSchema.mapToSale(docId, m, isRep = false)?.let { dao.upsertSale(it.copy(syncPending = false)) }
      }
      SarimFirestoreSchema.COL_REP -> {
        SarimFirestoreSchema.mapToSale(docId, m, isRep = true)?.let { dao.upsertSale(it.copy(syncPending = false)) }
      }
      SarimFirestoreSchema.COL_ENTITIES -> {
        val existing = dao.getAllPaymentEntities().firstOrNull { it.id == docId }
        SarimFirestoreSchema.mergeEntityPatch(existing, docId, m, preservedPhotoUri = existing?.photoUri.orEmpty())
          ?.let { dao.upsertPaymentEntity(it.copy(syncPending = false)) }
      }
      SarimFirestoreSchema.COL_TRANSACTIONS -> {
        if (!SarimFirestoreSchema.bool(m["isTransfer"])) {
          val existingTx = dao.getAllPaymentTransactions().firstOrNull { it.id == docId }
          SarimFirestoreSchema.mapToTransaction(docId, m)?.let { mapped ->
            val keptPhoto = mapped.photoUri.ifBlank { existingTx?.photoUri.orEmpty() }
            dao.upsertPaymentTransaction(mapped.copy(photoUri = keptPhoto, syncPending = false))
          }
        }
      }
      SarimFirestoreSchema.COL_EXPENSES -> {
        SarimFirestoreSchema.mapToExpense(docId, m)?.let { dao.upsertExpense(it.copy(syncPending = false)) }
      }
      SarimFirestoreSchema.COL_RETURNS -> {
        SarimFirestorePullMappers.mapToReturnLog(docId, m)?.let { dao.upsertReturnLog(it.copy(syncPending = false)) }
      }
      SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS -> {
        SarimFirestorePullMappers.mapToDistribution(docId, m)?.let { dao.upsertDistribution(it.copy(syncPending = false)) }
      }
      SarimFirestoreSchema.COL_CALCULATOR -> {
        SarimFirestorePullMappers.mapToSettlement(docId, m)?.let { dao.upsertSettlement(it.copy(syncPending = false)) }
      }
    }
    RecycleBinStateHelper.clearRecycleStateForUpsert(
      dao = dao,
      safeReader = safeReader,
      collectionAndDocIds = listOf(col to docId),
      enqueueCloudDeletionDelete = false,
    )
  }

  private suspend fun restoreLocalRecordByCollection(col: String, docId: String) {
    when (col) {
      SarimFirestoreSchema.COL_INVENTORY -> {
        dao.restoreRawMaterial(docId)
        dao.restorePurchase(docId)
      }
      SarimFirestoreSchema.COL_FACTORY -> dao.restoreFactoryBatch(docId)
      SarimFirestoreSchema.COL_PRODUCTION -> {
        dao.restoreProductionEntry(docId)
        dao.getAllStockTransfers().firstOrNull { it.outDocId == docId || it.inDocId == docId || it.id == docId }?.let {
          dao.restoreStockTransfer(it.id)
        }
      }
      SarimFirestoreSchema.COL_CUSTOMERS, SarimFirestoreSchema.COL_CLIENTS -> dao.restoreCustomer(docId)
      SarimFirestoreSchema.COL_SALES, SarimFirestoreSchema.COL_REP -> dao.restoreSale(docId)
      SarimFirestoreSchema.COL_ENTITIES -> dao.restorePaymentEntity(docId)
      SarimFirestoreSchema.COL_TRANSACTIONS -> {
        dao.restorePaymentTransaction(docId)
        dao.getAllPaymentTransfers().firstOrNull { it.outDocId == docId || it.inDocId == docId || it.id == docId }?.let {
          dao.restorePaymentTransfer(it.id)
        }
      }
      SarimFirestoreSchema.COL_EXPENSES -> dao.restoreExpense(docId)
      SarimFirestoreSchema.COL_RETURNS -> dao.restoreReturnLog(docId)
      SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS -> dao.restoreDistribution(docId)
      SarimFirestoreSchema.COL_CALCULATOR -> dao.restoreSettlement(docId)
    }
  }

  private suspend fun hardDeleteLocalRecordByCollection(col: String, docId: String) {
    when (col) {
      SarimFirestoreSchema.COL_INVENTORY -> {
        dao.hardDeleteRawMaterial(docId)
        dao.hardDeletePurchase(docId)
      }
      SarimFirestoreSchema.COL_FACTORY -> dao.hardDeleteFactoryBatch(docId)
      SarimFirestoreSchema.COL_PRODUCTION -> {
        dao.hardDeleteProductionEntry(docId)
        dao.getAllStockTransfers().firstOrNull { it.outDocId == docId || it.inDocId == docId || it.id == docId }?.let {
          dao.hardDeleteStockTransfer(it.id)
        }
      }
      SarimFirestoreSchema.COL_CUSTOMERS, SarimFirestoreSchema.COL_CLIENTS -> dao.hardDeleteCustomer(docId)
      SarimFirestoreSchema.COL_SALES, SarimFirestoreSchema.COL_REP -> dao.hardDeleteSale(docId)
      SarimFirestoreSchema.COL_ENTITIES -> dao.hardDeletePaymentEntity(docId)
      SarimFirestoreSchema.COL_TRANSACTIONS -> {
        dao.hardDeletePaymentTransaction(docId)
        dao.getAllPaymentTransfers().firstOrNull { it.outDocId == docId || it.inDocId == docId || it.id == docId }?.let {
          dao.hardDeletePaymentTransfer(it.id)
        }
      }
      SarimFirestoreSchema.COL_EXPENSES -> dao.hardDeleteExpense(docId)
      SarimFirestoreSchema.COL_RETURNS -> dao.hardDeleteReturnLog(docId)
      SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS -> dao.hardDeleteDistribution(docId)
      SarimFirestoreSchema.COL_CALCULATOR -> dao.hardDeleteSettlement(docId)
    }
  }

  // =====================================================================
  // Realtime Snapshot Handlers
  // =====================================================================

  suspend fun replaceAdminPendingFromSnapshot(items: List<ApprovalRequestEntity>) {
    dao.clearApprovals()
    items.forEach { dao.upsertApproval(it) }
  }

  suspend fun replaceAccountsFromCloud(accounts: List<AppAccountEntity>) {
    dao.clearAppAccounts()
    accounts.forEach { dao.upsertAccount(it) }
  }

  suspend fun applyRemoteSettingsConfigDoc(doc: Map<String, Any>, now: Long = epochMillis()) {
    val remoteSettings = doc["settings"] as? Map<*, *>
    val remoteSettingsTs = SarimFirestoreSchema.parseEpoch(doc["settings_timestamp"], null).let {
      if (doc["settings_timestamp"] != null) it else 0L
    }
    if (remoteSettings != null) {
      val localMeta = dao.getKvMetaByUserKey("settings_timestamp")?.ts ?: 0L
      if (dao.getKvMetaByUserKey("settings_dirty") == null || remoteSettingsTs >= localMeta) {
        val obj = SarimJsonObject().apply {
          put("fyCloseCount", (remoteSettings["fyCloseCount"] as? Number)?.toInt() ?: 0)
          remoteSettings["lastYearClosedAt"]?.let { put("lastYearClosedAt", SarimFirestoreSchema.parseEpoch(it)) }
          remoteSettings["lastYearClosedDate"]?.let { put("lastYearClosedDate", it.toString()) }
        }
        dao.upsertKv(
          KvStoreEntity(
            fullKey = "settings",
            userKey = "settings",
            collection = SarimFirestoreSchema.COL_SETTINGS,
            rowType = "settings",
            value = obj.toString(),
            ts = maxOf(remoteSettingsTs, now),
            createdAt = now,
          )
        )
        dao.upsertKv(
          KvStoreEntity(
            fullKey = "settings_timestamp",
            userKey = "settings_timestamp",
            collection = SarimFirestoreSchema.COL_SETTINGS,
            rowType = "meta",
            value = maxOf(remoteSettingsTs, localMeta).toString(),
            ts = maxOf(remoteSettingsTs, localMeta),
            createdAt = now,
          )
        )
        dao.deleteKv("settings_dirty")
      }
    }

    (doc["defaultStoreKey"] as? String)?.let { remoteDefaultStore ->
      val remoteDefaultTs = if (doc["defaultStoreKey_timestamp"] != null) SarimFirestoreSchema.parseEpoch(doc["defaultStoreKey_timestamp"]) else now
      val localDefaultTs = dao.getKvMetaByUserKey("default_store_key_timestamp")?.ts ?: 0L
      if (dao.getKvMetaByUserKey("default_store_dirty") == null && remoteDefaultTs >= localDefaultTs) {
        dao.upsertKv(
          KvStoreEntity(
            fullKey = "default_store_key",
            userKey = "default_store_key",
            collection = SarimFirestoreSchema.COL_SETTINGS,
            rowType = "settings",
            value = remoteDefaultStore,
            ts = remoteDefaultTs,
            createdAt = now,
          )
        )
        dao.upsertKv(
          KvStoreEntity(
            fullKey = "default_store_key_timestamp",
            userKey = "default_store_key_timestamp",
            collection = SarimFirestoreSchema.COL_SETTINGS,
            rowType = "meta",
            value = remoteDefaultTs.toString(),
            ts = remoteDefaultTs,
            createdAt = now,
          )
        )
      }
    }

    val remoteReps = (doc["reps"] as? List<*>)?.let { JsonCodecs.extractNamedStrings(it) }
    if (remoteReps != null) {
      val remoteRepsTs = if (doc["reps_timestamp"] != null) SarimFirestoreSchema.parseEpoch(doc["reps_timestamp"]) else now
      val localRepsTs = dao.getKvMetaByUserKey("reps_timestamp")?.ts ?: 0L
      if (dao.getKvMetaByUserKey("reps_dirty") == null && remoteRepsTs >= localRepsTs) {
        val clean = remoteReps.distinctBy { it.uppercase() }
        dao.upsertKv(
          KvStoreEntity(
            fullKey = "reps",
            userKey = "reps",
            collection = SarimFirestoreSchema.COL_SETTINGS,
            rowType = "settings",
            value = JsonCodecs.encodeStrings(clean),
            ts = remoteRepsTs,
            createdAt = now,
          )
        )
        dao.upsertKv(
          KvStoreEntity(
            fullKey = "reps_timestamp",
            userKey = "reps_timestamp",
            collection = SarimFirestoreSchema.COL_SETTINGS,
            rowType = "meta",
            value = remoteRepsTs.toString(),
            ts = remoteRepsTs,
            createdAt = now,
          )
        )
      }
    }
  }

  suspend fun applyRemoteTeamDoc(doc: Map<String, Any>, now: Long = epochMillis()) {
    val remoteReps = (doc["reps"] as? List<*>)?.let { JsonCodecs.extractNamedStrings(it) } ?: return
    val remoteTs = if (doc["updated"] != null) SarimFirestoreSchema.parseEpoch(doc["updated"]) else now
    val localRepsTs = dao.getKvMetaByUserKey("reps_timestamp")?.ts ?: 0L
    if (dao.getKvMetaByUserKey("reps_dirty") == null && remoteTs >= localRepsTs) {
      val clean = remoteReps.distinctBy { it.uppercase() }
      dao.upsertKv(
        KvStoreEntity(
          fullKey = "reps",
          userKey = "reps",
          collection = SarimFirestoreSchema.COL_SETTINGS,
          rowType = "settings",
          value = JsonCodecs.encodeStrings(clean),
          ts = remoteTs,
          createdAt = now,
        )
      )
      dao.upsertKv(
        KvStoreEntity(
          fullKey = "reps_timestamp",
          userKey = "reps_timestamp",
          collection = SarimFirestoreSchema.COL_SETTINGS,
          rowType = "meta",
          value = remoteTs.toString(),
          ts = remoteTs,
          createdAt = now,
        )
      )
    }
  }

  private suspend fun migrateFormulaReferences(
    fromId: String,
    toFormula: FormulaEntity,
    now: Long,
    markMigratedPending: Boolean,
  ): Int {
    if (fromId.isBlank() || fromId == toFormula.id) return 0
    var touchedStores = 0
    dao.getAllStores().filter { !it.isDeleted && it.formulaId == fromId }.forEach { st ->
      val markPending = markMigratedPending && st.updatedAt > 0L
      dao.upsertStore(
        st.copy(
          formulaId = toFormula.id,
          syncPending = st.syncPending || markPending,
          updatedAt = if (markPending) now else st.updatedAt,
        )
      )
      touchedStores++
    }
    dao.getAllFactoryBatches().filter { !it.isDeleted && it.formulaId == fromId }.forEach { b ->
      dao.upsertFactoryBatch(
        b.copy(
          formulaId = toFormula.id,
          formulaName = toFormula.name,
          syncPending = b.syncPending || markMigratedPending,
          updatedAt = if (markMigratedPending) now else b.updatedAt,
        )
      )
    }
    dao.getAllProductionEntries().filter { !it.isDeleted && it.formulaId == fromId }.forEach { p ->
      dao.upsertProductionEntry(
        p.copy(
          formulaId = toFormula.id,
          formulaName = toFormula.name,
          syncPending = p.syncPending || markMigratedPending,
          updatedAt = if (markMigratedPending) now else p.updatedAt,
        )
      )
    }
    dao.getAllMixCalcs().filter { !it.isDeleted && it.formulaId == fromId }.forEach { c ->
      dao.upsertMixCalc(
        c.copy(
          formulaId = toFormula.id,
          formulaName = toFormula.name,
          syncPending = c.syncPending || markMigratedPending,
          updatedAt = if (markMigratedPending) now else c.updatedAt,
        )
      )
    }
    dao.getAllFormulas().filter { !it.isDeleted && it.id != fromId }.forEach { parent ->
      val ings = JsonCodecs.decodeIngredients(parent.ingredientsJson)
      if (ings.any { it.refType.equals("FORMULA", ignoreCase = true) && it.refId == fromId }) {
        val updatedIngs = ings.map { ing ->
          if (ing.refType.equals("FORMULA", ignoreCase = true) && ing.refId == fromId) {
            ing.copy(refId = toFormula.id, refName = toFormula.name)
          } else ing
        }
        dao.upsertFormula(
          parent.copy(
            ingredientsJson = JsonCodecs.encodeIngredients(updatedIngs),
            syncPending = parent.syncPending || markMigratedPending,
            updatedAt = if (markMigratedPending) now else parent.updatedAt,
          )
        )
      }
    }
    return touchedStores
  }

  private suspend fun healOrphanStoreFormulaLinks(now: Long = epochMillis()) {
    val allFormulas = dao.getAllFormulas()
    val allById = allFormulas.associateBy { it.id }
    val active = allFormulas.filter { !it.isDeleted }
    if (active.isEmpty()) return
    val activeById = active.associateBy { it.id }
    val activeByNormName = active.groupBy { SarimSeedHelper.normalizeFormulaName(it.name) }

    dao.getAllStores().filter { !it.isDeleted }.forEach { st ->
      if (st.formulaId in activeById) return@forEach
      val expectedNormName = allById[st.formulaId]?.name?.let { SarimSeedHelper.normalizeFormulaName(it) }
        ?: when (st.formulaId) {
          "formula_standard" -> "STANDARD"
          "formula_asaan" -> "ASAAN"
          else -> null
        } ?: return@forEach
      val candidates = activeByNormName[expectedNormName].orEmpty()
      val replacement = candidates
        .sortedWith(
          compareByDescending<FormulaEntity> { JsonCodecs.decodeIngredients(it.ingredientsJson).isNotEmpty() }
            .thenByDescending { it.updatedAt }
        )
        .firstOrNull() ?: return@forEach
      dao.upsertStore(
        st.copy(
          formulaId = replacement.id,
          updatedAt = if (st.updatedAt > 0L) st.updatedAt else now,
        )
      )
    }
  }

  suspend fun applyRemoteStoresDoc(doc: Map<String, Any>) {
    val remoteTs = SarimFirestoreSchema.parseEpoch(doc["stores_timestamp"], defaultEpoch = 0L)
    val localStores = dao.getAllStores().associateBy { it.storeKey }
    val tombstones = getTombstoneKeySet()
    val storesList = doc["stores"] as? List<*> ?: emptyList<Any>()
    val remoteKeys = linkedSetOf<String>()
    val nowStores = epochMillis()
    val upsertedStorePairs = mutableListOf<Pair<String, String>>()
    storesList.forEach { raw ->
      val map = raw as? Map<*, *> ?: return@forEach
      val remote = SarimFirestorePullMappers.mapToStore(map)?.copy(updatedAt = remoteTs) ?: return@forEach
      remoteKeys += remote.storeKey
      if (!isTombstoned(tombstones, SarimFirestoreSchema.COL_STORES, remote.storeKey)) {
        val local = localStores[remote.storeKey]
        val localIsSeed = local != null && !local.syncPending && local.updatedAt == 0L
        if (local == null || (!local.syncPending && (remote.updatedAt >= local.updatedAt || localIsSeed))) {
          dao.upsertStore(remote)
          upsertedStorePairs += SarimFirestoreSchema.COL_STORES to remote.storeKey
        }
      }
    }
    if (upsertedStorePairs.isNotEmpty()) {
      RecycleBinStateHelper.clearRecycleStateForUpsert(dao, safeReader, upsertedStorePairs, enqueueCloudDeletionDelete = false, now = nowStores)
    }
    if (storesList.isNotEmpty() || doc.containsKey("stores")) {
      localStores.values.filter { !it.syncPending && !it.isDeleted && it.storeKey !in remoteKeys }.forEach { gone ->
        dao.softDeleteStore(gone.storeKey, nowStores)
        dao.upsertDeletion(
          DeletionTombstoneEntity(
            id = gone.storeKey,
            recordId = gone.storeKey,
            collection = SarimFirestoreSchema.COL_STORES,
            recordType = SarimFirestoreSchema.COL_STORES,
            deletedAt = nowStores,
            expiresAt = nowStores + SarimFirestoreSchema.TOMBSTONE_EXPIRY_MS,
            syncedToCloud = true,
            displayName = "Store: ${gone.name}",
            displayDetail = gone.storeKey,
            displayAmount = "${gone.salePricePerKg}/kg",
          )
        )
      }
      localStores.values
        .filter { !it.syncPending && it.isDeleted && it.storeKey !in remoteKeys && !isTombstoned(tombstones, SarimFirestoreSchema.COL_STORES, it.storeKey) }
        .forEach { goneDeleted ->
          dao.hardDeleteStore(goneDeleted.storeKey)
          uuidRegistry.removeIds(SarimFirestoreSchema.COL_STORES, listOf(goneDeleted.storeKey))
          failedOps.removeForDocs(listOf(SarimFirestoreSchema.COL_STORES to goneDeleted.storeKey))
        }
    }
    healOrphanStoreFormulaLinks()
  }

  suspend fun applyRemoteFormulasDoc(doc: Map<String, Any>) {
    val now = epochMillis()
    val tombstones = getTombstoneKeySet()
    val localFormulasList = dao.getAllFormulas()
    val localFormulas = localFormulasList.associateBy { it.id }
    val localCalcs = dao.getAllMixCalcs().associateBy { it.id }
    val (remoteFormulas, remoteCalcs) = SarimFirestorePullMappers.mapFormulasConfigDoc(doc, localFormulas)
    val remoteIds = remoteFormulas.map { it.id }.toSet()
    val upsertedFormulaPairs = mutableListOf<Pair<String, String>>()

    remoteFormulas.forEach { rf ->
      if (!isTombstoned(tombstones, SarimFirestoreSchema.COL_FORMULAS, rf.id)) {
        val local = localFormulas[rf.id]
        val localEmptyWithRemoteIngredients = local != null &&
          !local.syncPending &&
          JsonCodecs.decodeIngredients(local.ingredientsJson).isEmpty() &&
          JsonCodecs.decodeIngredients(rf.ingredientsJson).isNotEmpty()
        if (local == null || (!local.syncPending && (rf.updatedAt >= local.updatedAt || localEmptyWithRemoteIngredients))) {
          dao.upsertFormula(rf)
          upsertedFormulaPairs += SarimFirestoreSchema.COL_FORMULAS to rf.id
        }

        // Collapse unedited local placeholder/empty formulas with the same name so restart seeding never duplicates them.
        val normName = SarimSeedHelper.normalizeFormulaName(rf.name)
        dao.getAllFormulas()
          .filter {
            !it.isDeleted &&
              it.id != rf.id &&
              it.id !in remoteIds &&
              !it.syncPending &&
              SarimSeedHelper.normalizeFormulaName(it.name) == normName &&
              (it.id in SarimSeedHelper.BUILTIN_SEED_FORMULA_IDS ||
                JsonCodecs.decodeIngredients(it.ingredientsJson).isEmpty())
          }
          .forEach { seedDup ->
            migrateFormulaReferences(seedDup.id, rf, now, markMigratedPending = false)
            dao.hardDeleteFormula(seedDup.id)
          }
      }
    }

    if (doc.containsKey("formulas") && remoteFormulas.isNotEmpty()) {
      val remoteByNormName = remoteFormulas.associateBy { SarimSeedHelper.normalizeFormulaName(it.name) }
      val allFormulasNow = dao.getAllFormulas()
      allFormulasNow
        .filter { !it.isDeleted && !it.syncPending && it.id !in remoteIds }
        .forEach { gone ->
          remoteByNormName[SarimSeedHelper.normalizeFormulaName(gone.name)]?.let { replacement ->
            migrateFormulaReferences(gone.id, replacement, now, markMigratedPending = false)
          }
          dao.upsertFormula(gone.copy(isDeleted = true, deletedAt = now, syncPending = false))
          dao.upsertDeletion(
            DeletionTombstoneEntity(
              id = gone.id,
              recordId = gone.id,
              collection = SarimFirestoreSchema.COL_FORMULAS,
              recordType = SarimFirestoreSchema.COL_FORMULAS,
              deletedAt = now,
              expiresAt = now + SarimFirestoreSchema.TOMBSTONE_EXPIRY_MS,
              syncedToCloud = true,
              displayName = "Formula: ${gone.name}",
              displayDetail = "${gone.unitsAvailable} units",
              displayAmount = "${gone.additionalCostPerUnit}",
            )
          )
        }
      allFormulasNow
        .filter { it.isDeleted && !it.syncPending && it.id !in remoteIds && !isTombstoned(tombstones, SarimFirestoreSchema.COL_FORMULAS, it.id) }
        .forEach { goneDeleted ->
          dao.hardDeleteFormula(goneDeleted.id)
          uuidRegistry.removeIds(SarimFirestoreSchema.COL_FORMULAS, listOf(goneDeleted.id))
          failedOps.removeForDocs(listOf(SarimFirestoreSchema.COL_FORMULAS to goneDeleted.id))
        }
    }

    val remoteCalcIds = remoteCalcs.map { it.id }.toSet()
    remoteCalcs.forEach { rc ->
      if (!isTombstoned(tombstones, SarimFirestoreSchema.COL_FORMULAS, rc.id)) {
        val local = localCalcs[rc.id]
        if (local == null || (!local.syncPending && rc.updatedAt >= local.updatedAt)) {
          dao.upsertMixCalc(rc)
          upsertedFormulaPairs += SarimFirestoreSchema.COL_FORMULAS to rc.id
        }
      }
    }
    if (upsertedFormulaPairs.isNotEmpty()) {
      RecycleBinStateHelper.clearRecycleStateForUpsert(dao, safeReader, upsertedFormulaPairs, enqueueCloudDeletionDelete = false, now = now)
    }
    if (doc.containsKey("formulas") && remoteFormulas.isNotEmpty()) {
      val allCalcsNow = dao.getAllMixCalcs()
      allCalcsNow
        .filter { !it.isDeleted && !it.syncPending && it.id !in remoteCalcIds }
        .forEach { goneCalc ->
          dao.upsertMixCalc(goneCalc.copy(isDeleted = true, deletedAt = now, syncPending = false))
          dao.upsertDeletion(
            DeletionTombstoneEntity(
              id = goneCalc.id,
              recordId = goneCalc.id,
              collection = SarimFirestoreSchema.COL_FORMULAS,
              recordType = "saved_mix_calcs",
              deletedAt = now,
              expiresAt = now + SarimFirestoreSchema.TOMBSTONE_EXPIRY_MS,
              syncedToCloud = true,
              displayName = "Mix Calc: ${goneCalc.name}",
              displayDetail = "${goneCalc.formulaName} · ${goneCalc.mode}",
              displayAmount = "${goneCalc.inputValue} ${goneCalc.unit}",
            )
          )
        }
      allCalcsNow
        .filter { it.isDeleted && !it.syncPending && it.id !in remoteCalcIds && !isTombstoned(tombstones, SarimFirestoreSchema.COL_FORMULAS, it.id) }
        .forEach { goneDeletedCalc ->
          dao.hardDeleteMixCalc(goneDeletedCalc.id)
          uuidRegistry.removeIds(SarimFirestoreSchema.COL_FORMULAS, listOf(goneDeletedCalc.id))
          failedOps.removeForDocs(listOf(SarimFirestoreSchema.COL_FORMULAS to goneDeletedCalc.id))
        }
    }

    healOrphanStoreFormulaLinks(now)
  }

  suspend fun applyRemoteDailyLedgerDoc(doc: Map<String, Any>) {
    val tombstones = getTombstoneKeySet()
    val localLedger = dao.getAllDailyLedger().associateBy { it.id }
    val rows = doc["daily_ledger"] as? List<*> ?: emptyList<Any>()
    val upsertedLedgerPairs = mutableListOf<Pair<String, String>>()
    rows.forEach { raw ->
      val map = raw as? Map<*, *> ?: return@forEach
      val rl = SarimFirestorePullMappers.mapToDailyLedger(map) ?: return@forEach
      if (!isTombstoned(tombstones, SarimFirestoreSchema.COL_DAILY_LEDGER, rl.id)) {
        val local = localLedger[rl.id]
        if (local == null || (!local.syncPending && rl.updatedAt >= local.updatedAt)) {
          dao.upsertLedgerEntry(rl)
          upsertedLedgerPairs += SarimFirestoreSchema.COL_DAILY_LEDGER to rl.id
        }
      }
    }
    if (upsertedLedgerPairs.isNotEmpty()) {
      RecycleBinStateHelper.clearRecycleStateForUpsert(dao, safeReader, upsertedLedgerPairs, enqueueCloudDeletionDelete = false)
    }
  }

  suspend fun applyRemoteCategoryDoc(catCol: String, doc: Map<String, Any>, now: Long = epochMillis()) {
    val excludeCashFlow = catCol == SarimFirestoreSchema.COL_CATEGORIES
    val remoteList = JsonCodecs.extractNamedStrings(doc[catCol] as? List<*>, excludeCashFlowTypes = excludeCashFlow)
    val remoteTs = if (doc["${catCol}_timestamp"] != null) {
      SarimFirestoreSchema.parseEpoch(doc["${catCol}_timestamp"], defaultEpoch = 0L)
    } else {
      0L
    }
    val localKv = safeReader.getKvByUserKeyOnce(catCol)
    val localRaw = JsonCodecs.decodeStrings(localKv?.value ?: "[]")
    val localList = JsonCodecs.decodeNamedStrings(localKv?.value ?: "[]", excludeCashFlowTypes = excludeCashFlow)
    val isDirty = dao.getKvMetaByUserKey("${catCol}_dirty") != null
    val localTs = localKv?.ts ?: 0L

    val merged = when {
      isDirty -> (localList + remoteList).distinctBy { it.lowercase() }
      remoteTs > localTs || (remoteTs == 0L && (localList.isEmpty() || localList == listOf(OperatingCategoriesHelper.DEFAULT_CATEGORY))) -> {
        if (catCol == SarimFirestoreSchema.COL_CATEGORIES) {
          val localActiveDisplayNames = buildList {
            add(OperatingCategoriesHelper.DEFAULT_CATEGORY)
            fun addCleanDisplay(raw: Any?) {
              val clean = JsonCodecs.extractDisplayLabel(raw).trim()
              if (clean.isNotBlank() && !JsonCodecs.isCashFlowCategoryEntry(null, clean)) add(clean)
            }
            val allTxs = dao.getAllPaymentTransactions()
            allTxs.forEach { tx ->
              if (!tx.isDeleted && (tx.type == "EXPENSE" || tx.isExpense)) {
                addCleanDisplay(tx.entityOrExpenseName)
                addCleanDisplay(tx.category)
              }
            }
            OperatingCategoriesHelper.liveExpensesOnly(allTxs, dao.getAllExpenses()).forEach { exp ->
              addCleanDisplay(exp.name)
              val cat = JsonCodecs.extractDisplayLabel(exp.category).trim()
              if (cat.isNotBlank() && !cat.equals("operating", ignoreCase = true) && !JsonCodecs.isCashFlowCategoryEntry(null, cat)) add(cat)
            }
          }
          (remoteList + localActiveDisplayNames).distinctBy { it.lowercase() }
        } else {
          remoteList.distinctBy { it.lowercase() }
        }
      }
      else -> localList
    }

    val filtered = if (catCol == SarimFirestoreSchema.COL_CATEGORIES) {
      val activeLower = OperatingCategoriesHelper.activeNamesLower(dao)
      val deletedOnlyLower = hashSetOf<String>()
      fun addDeletedOnly(raw: Any?) {
        val clean = JsonCodecs.extractDisplayLabel(raw).trim()
        if (clean.isNotBlank() && !JsonCodecs.isCashFlowCategoryEntry(null, clean)) {
          val lower = clean.lowercase()
          if (lower !in activeLower) deletedOnlyLower += lower
        }
      }
      dao.getAllPaymentTransactions().forEach { tx ->
        if (tx.isDeleted && (tx.type == "EXPENSE" || tx.isExpense)) {
          addDeletedOnly(tx.entityOrExpenseName)
          addDeletedOnly(tx.category)
        }
      }
      dao.getAllPaymentEntities().forEach { ent ->
        if (ent.isDeleted && ent.isExpenseEntity) {
          addDeletedOnly(ent.name)
          addDeletedOnly(ent.category)
        }
      }
      dao.getAllExpenses().forEach { exp ->
        if (exp.isDeleted && !exp.category.equals("IN", ignoreCase = true) && !exp.category.equals("OUT", ignoreCase = true)) {
          addDeletedOnly(exp.name)
          val cat = JsonCodecs.extractDisplayLabel(exp.category).trim()
          if (cat.isNotBlank() && !cat.equals("operating", ignoreCase = true) && !JsonCodecs.isCashFlowCategoryEntry(null, cat)) {
            val lower = cat.lowercase()
            if (lower !in activeLower) deletedOnlyLower += lower
          }
        }
      }
      merged
        .filter { !JsonCodecs.isCashFlowCategoryEntry(null, it) && it.trim().lowercase() !in deletedOnlyLower }
        .ifEmpty { listOf(OperatingCategoriesHelper.DEFAULT_CATEGORY) }
    } else if (catCol == SarimFirestoreSchema.COL_FIELD_EXP_CATS || catCol == SarimFirestoreSchema.COL_COMM_CATS) {
      val deletedOnlyLower = OperatingCategoriesHelper.deletedOnlySettlementCategoryNamesLower(
        dao = dao,
        isFieldExpense = (catCol == SarimFirestoreSchema.COL_FIELD_EXP_CATS),
      )
      merged.filter { it.trim().lowercase() !in deletedOnlyLower }
    } else {
      merged
    }

    val listChanged = filtered.size != localRaw.size ||
      !filtered.zip(localRaw).all { (a, b) -> a == b.trim() }
    if (listChanged || !isDirty) {
      dao.upsertKv(
        KvStoreEntity(
          fullKey = catCol,
          userKey = catCol,
          collection = catCol,
          rowType = "settings",
          value = JsonCodecs.encodeStrings(filtered),
          ts = maxOf(remoteTs, localTs),
          createdAt = localKv?.createdAt ?: now,
        )
      )
    }
  }

  suspend fun applyRemoteDeletionsSnapshot(
    upserts: List<Pair<String, Map<String, Any>>>,
    removedIds: List<String>,
    now: Long = epochMillis(),
  ) {
    var touchedPaymentCategories = false
    var touchedSettlementCategories = false
    upserts.forEach { (id, raw) ->
      SarimFirestorePullMappers.mapToDeletionTombstone(id, raw)?.let { d ->
        if (d.expiresAt > now) {
          dao.upsertDeletion(d)
          hardDeleteNonPendingIfNeeded(d.collection, d.recordId, now)
          if (d.collection in setOf(SarimFirestoreSchema.COL_TRANSACTIONS, SarimFirestoreSchema.COL_EXPENSES, SarimFirestoreSchema.COL_ENTITIES)) {
            touchedPaymentCategories = true
          }
          if (d.collection == SarimFirestoreSchema.COL_CALCULATOR) {
            touchedSettlementCategories = true
          }
        } else if (d.expiresAt in 1L..now) {
          dao.deleteDeletion(d.id)
        }
      }
    }
    if (touchedPaymentCategories) {
      OperatingCategoriesHelper.prune(dao, safeReader, uuidRegistry, now = now, markDirty = false)
    }
    if (touchedSettlementCategories) {
      OperatingCategoriesHelper.pruneSettlementCategories(dao, safeReader, uuidRegistry, now = now, markDirty = false)
    }
    val unsyncedDeletionIds = safeReader.getUnsyncedDeletionsOnce().mapTo(hashSetOf()) { it.id }
    val pendingDeleteDocIds = hashSetOf<String>()
    safeReader.getOutboxAllOnce().forEach { op ->
      if (op.action == "delete" && op.docId.isNotBlank()) pendingDeleteDocIds += op.docId
    }
    failedOps.list().forEach { f ->
      if (f.action == "delete" && f.docId.isNotBlank()) pendingDeleteDocIds += f.docId
    }
    removedIds.forEach { id ->
      if (id !in unsyncedDeletionIds && id !in pendingDeleteDocIds) {
        dao.deleteDeletion(id)
      }
    }
  }

  private suspend fun hardDeleteNonPendingIfNeeded(col: String, recordId: String, now: Long = epochMillis()) {
    when (col) {
      SarimFirestoreSchema.COL_STORES ->
        dao.getAllStores().firstOrNull { it.storeKey == recordId && !it.syncPending && !it.isDeleted }?.let {
          dao.softDeleteStore(it.storeKey, now)
        }
      SarimFirestoreSchema.COL_FORMULAS -> {
        dao.getAllFormulas().firstOrNull { it.id == recordId && !it.syncPending && !it.isDeleted }?.let {
          dao.upsertFormula(it.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
        dao.getAllMixCalcs().firstOrNull { it.id == recordId && !it.syncPending && !it.isDeleted }?.let {
          dao.upsertMixCalc(it.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
      }
      SarimFirestoreSchema.COL_DAILY_LEDGER ->
        dao.getAllDailyLedger().firstOrNull { it.id == recordId && !it.syncPending && !it.isDeleted }?.let {
          dao.upsertLedgerEntry(it.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
      SarimFirestoreSchema.COL_PHOTOS ->
        safeReader.getAllPhotosOnce().firstOrNull { (it.docId == recordId || it.photoKey == recordId) && !it.syncPending && !it.deleted }?.let {
          dao.upsertPhoto(it.copy(deleted = true, updatedAt = now, syncPending = false))
        }
      SarimFirestoreSchema.COL_SALES, SarimFirestoreSchema.COL_REP ->
        dao.getAllSales().firstOrNull { it.id == recordId && !it.syncPending && !it.isDeleted }?.let {
          dao.upsertSale(it.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
      SarimFirestoreSchema.COL_PRODUCTION -> {
        dao.getAllProductionEntries().firstOrNull { it.id == recordId && !it.syncPending && !it.isDeleted }?.let {
          dao.upsertProductionEntry(it.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
        dao.getAllStockTransfers().firstOrNull {
          !it.syncPending && !it.isDeleted && (it.outDocId == recordId || it.inDocId == recordId || it.id == recordId)
        }?.let {
          dao.upsertStockTransfer(it.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
      }
      SarimFirestoreSchema.COL_CUSTOMERS, SarimFirestoreSchema.COL_CLIENTS ->
        dao.getAllCustomers().firstOrNull { it.id == recordId && !it.syncPending && !it.isDeleted }?.let {
          dao.upsertCustomer(it.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
      SarimFirestoreSchema.COL_INVENTORY -> {
        dao.getAllRawMaterials().firstOrNull { it.id == recordId && !it.syncPending && !it.isDeleted }?.let {
          dao.upsertRawMaterial(it.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
        dao.getAllPurchases().firstOrNull { it.id == recordId && !it.syncPending && !it.isDeleted }?.let {
          dao.upsertPurchase(it.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
      }
      SarimFirestoreSchema.COL_FACTORY ->
        dao.getAllFactoryBatches().firstOrNull { it.id == recordId && !it.syncPending && !it.isDeleted }?.let {
          dao.upsertFactoryBatch(it.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
      SarimFirestoreSchema.COL_ENTITIES ->
        dao.getAllPaymentEntities().firstOrNull { it.id == recordId && !it.syncPending && !it.isDeleted }?.let {
          dao.upsertPaymentEntity(it.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
      SarimFirestoreSchema.COL_TRANSACTIONS -> {
        dao.getAllPaymentTransactions().firstOrNull { it.id == recordId && !it.syncPending && !it.isDeleted }?.let { tx ->
          dao.upsertPaymentTransaction(tx.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
          dao.getAllExpenses().filter { exp ->
            !exp.isDeleted && !exp.syncPending && (
              (tx.expenseId?.isNotBlank() == true && exp.id == tx.expenseId) ||
                exp.id == tx.id ||
                (!tx.ledgerId.isNullOrBlank() && exp.ledgerId == tx.ledgerId)
              )
          }.forEach { exp ->
            dao.upsertExpense(exp.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
          }
        }
        dao.getAllPaymentTransfers().firstOrNull {
          !it.syncPending && !it.isDeleted && (it.outDocId == recordId || it.inDocId == recordId || it.id == recordId)
        }?.let {
          dao.upsertPaymentTransfer(it.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
      }
      SarimFirestoreSchema.COL_EXPENSES ->
        dao.getAllExpenses().firstOrNull { it.id == recordId && !it.syncPending && !it.isDeleted }?.let {
          dao.upsertExpense(it.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
      SarimFirestoreSchema.COL_RETURNS ->
        dao.getAllReturns().firstOrNull { it.id == recordId && !it.syncPending && !it.isDeleted }?.let {
          dao.upsertReturnLog(it.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
      SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS ->
        dao.getAllDistributions().firstOrNull { it.id == recordId && !it.syncPending && !it.isDeleted }?.let {
          dao.upsertDistribution(it.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
      SarimFirestoreSchema.COL_CALCULATOR ->
        dao.getAllSettlements().firstOrNull { it.id == recordId && !it.syncPending && !it.isDeleted }?.let {
          dao.upsertSettlement(it.copy(isDeleted = true, deletedAt = now, updatedAt = now, syncPending = false))
        }
    }
  }

  suspend fun applyRemotePhotosSnapshot(
    upserts: List<Pair<String, Map<String, Any>>>,
    removedIds: List<String> = emptyList(),
  ) {
    if (upserts.isEmpty() && removedIds.isEmpty()) return
    val tombstones = getTombstoneKeySet()
    val localByDocId = safeReader.getAllPhotosOnce().associateBy { it.docId }
    val restoredRemotePhotoPairs = mutableListOf<Pair<String, String>>()
    upserts.forEach { (docId, m) ->
      if (SarimFirestoreSchema.bool(m["_placeholder"])) return@forEach
      if (isTombstoned(tombstones, SarimFirestoreSchema.COL_PHOTOS, docId)) return@forEach
      val pKey = SarimFirestoreSchema.str(m["key"]).ifBlank { docId }
      val deleted = SarimFirestoreSchema.bool(m["deleted"])
      val updatedAt = SarimFirestoreSchema.parseEpoch(m["updatedAt"])
      val local = localByDocId[docId]
      if (local == null || (!local.syncPending && updatedAt >= local.updatedAt)) {
        val resolvedData = if (deleted) {
          local?.takeIf { it.deleted }?.data
        } else {
          m["data"]?.toString()
        }
        dao.upsertPhoto(
          PhotoRecordEntity(
            photoKey = pKey,
            docId = docId,
            data = resolvedData,
            deleted = deleted,
            updatedAt = updatedAt,
            syncPending = false,
          )
        )
        if (!deleted) restoredRemotePhotoPairs += SarimFirestoreSchema.COL_PHOTOS to docId
        if (pKey.startsWith("entity:")) {
          val entId = pKey.removePrefix("entity:")
          dao.getAllPaymentEntities().firstOrNull { !it.isDeleted && it.id == entId }?.let { ent ->
            if (!ent.syncPending) {
              if (!deleted && ent.photoUri.isBlank() && !resolvedData.isNullOrBlank()) {
                dao.upsertPaymentEntity(ent.copy(photoUri = pKey))
              } else if (deleted && ent.photoUri.isNotBlank()) {
                dao.upsertPaymentEntity(ent.copy(photoUri = ""))
              }
            }
          }
        } else if (pKey.startsWith("cust:") || pKey.startsWith("rep-cust:")) {
          val isRepKey = pKey.startsWith("rep-cust:")
          dao.getAllCustomers().filter { !it.isDeleted && !it.syncPending && it.isRepCustomer == isRepKey }.forEach { cust ->
            val custKey = if (cust.isRepCustomer) {
              "rep-cust:${cust.repName}:${cust.name.trim().lowercase()}"
            } else {
              "cust:${cust.name.trim().lowercase()}"
            }
            if (custKey.equals(pKey, ignoreCase = true)) {
              if (!deleted && cust.photoUri.isBlank() && !resolvedData.isNullOrBlank()) {
                dao.upsertCustomer(cust.copy(photoUri = pKey))
              } else if (deleted && cust.photoUri.isNotBlank()) {
                dao.upsertCustomer(cust.copy(photoUri = ""))
              }
            }
          }
        } else if (pKey.startsWith("expense:")) {
          val refId = pKey.removePrefix("expense:")
          dao.getAllPaymentTransactions().filter { !it.isDeleted && !it.syncPending && (it.id == refId || it.expenseId == refId) }.forEach { tx ->
            if (!deleted && tx.photoUri.isBlank() && !resolvedData.isNullOrBlank()) {
              dao.upsertPaymentTransaction(tx.copy(photoUri = pKey))
            } else if (deleted && tx.photoUri == pKey) {
              dao.upsertPaymentTransaction(tx.copy(photoUri = ""))
            }
          }
          dao.getAllPaymentTransfers().filter { !it.isDeleted && !it.syncPending && (it.id == refId || it.outDocId == refId || it.inDocId == refId) }.forEach { tr ->
            if (!deleted && tr.photoUri.isBlank() && !resolvedData.isNullOrBlank()) {
              dao.upsertPaymentTransfer(tr.copy(photoUri = pKey))
            } else if (deleted && tr.photoUri == pKey) {
              dao.upsertPaymentTransfer(tr.copy(photoUri = ""))
            }
          }
        }
      }
    }
    if (removedIds.isNotEmpty()) {
      val cleanRemoved = removedIds.filter { remDocId ->
        val local = localByDocId[remDocId]
        local != null && !local.syncPending
      }
      cleanRemoved.forEach { remDocId ->
        localByDocId[remDocId]?.let { local ->
          dao.hardDeletePhoto(local.photoKey)
        }
      }
      if (cleanRemoved.isNotEmpty()) {
        uuidRegistry.removeIds(SarimFirestoreSchema.COL_PHOTOS, cleanRemoved)
        failedOps.removeForDocs(cleanRemoved.map { SarimFirestoreSchema.COL_PHOTOS to it })
      }
    }
    if (restoredRemotePhotoPairs.isNotEmpty()) {
      RecycleBinStateHelper.clearRecycleStateForUpsert(dao, safeReader, restoredRemotePhotoPairs, enqueueCloudDeletionDelete = false)
    }
  }

  suspend fun applyRemoteRecordSnapshot(
    collection: String,
    docs: List<Pair<String, Map<String, Any>>>,
    removedIds: List<String>,
    isFullPull: Boolean = false,
  ) = syncMutex.withLock {
    applyRemoteRecordSnapshotLocked(
      collection = collection,
      docs = docs,
      removedIds = removedIds,
      isFullPull = isFullPull,
    )
  }

  private suspend fun applyRemoteRecordSnapshotLocked(
    collection: String,
    docs: List<Pair<String, Map<String, Any>>>,
    removedIds: List<String>,
    isFullPull: Boolean = false,
  ) {
    uuidRegistry.ensureLoaded()
    val tombstones = getTombstoneKeySet()
    val remoteIds = docs.map { it.first }.toSet()
    val downloadedIds = mutableListOf<String>()
    val cleanRemovedIds = mutableListOf<String>()
    val cleanRemovedPhotoIds = mutableListOf<String>()
    val allPhotoMetasForRemove = if (collection in setOf(SarimFirestoreSchema.COL_PRODUCTION, SarimFirestoreSchema.COL_CUSTOMERS, SarimFirestoreSchema.COL_CLIENTS, SarimFirestoreSchema.COL_ENTITIES, SarimFirestoreSchema.COL_EXPENSES)) {
      dao.getPhotoMetaAll()
    } else emptyList()

    suspend fun removePhotosOnRemoteDelete(keys: List<String> = emptyList(), prefix: String? = null) {
      allPhotoMetasForRemove.forEach { meta ->
        val matched = keys.any { meta.photoKey.equals(it, ignoreCase = true) } || (!prefix.isNullOrBlank() && meta.photoKey.startsWith(prefix))
        if (matched && !meta.syncPending) {
          dao.hardDeletePhoto(meta.photoKey)
          cleanRemovedPhotoIds += meta.docId
        }
      }
    }

    when (collection) {
      SarimFirestoreSchema.COL_INVENTORY -> {
        val localMats = dao.getAllRawMaterials().associateBy { it.id }
        val localLots = dao.getAllPurchases().associateBy { it.id }
        docs.forEach { (id, m) ->
          if (!isTombstoned(tombstones, collection, id)) {
            if (SarimFirestoreSchema.bool(m["isPurchaseLot"])) {
              SarimFirestorePullMappers.mapToPurchaseLot(id, m)?.let { remote ->
                val local = localLots[id]
                if (uuidRegistry.shouldApplyCloudForRecord(collection, id, local != null, isFullPull)) {
                  val keepRecentPush = local != null && shouldKeepRecentlyPushedLocal(collection, id, local.updatedAt, remote.updatedAt)
                  val localSnap = local?.let {
                    ConflictRecordSnapshot(it.id, it.updatedAt, it.dateEpoch, it.createdAt, it.syncPending, isDeleted = it.isDeleted, deletedAt = it.deletedAt ?: 0L, supplierId = it.supplierId, paymentStatus = it.paymentStatus)
                  }
                  val remoteSnap = ConflictRecordSnapshot(remote.id, remote.updatedAt, remote.dateEpoch, remote.createdAt, false, supplierId = remote.supplierId, paymentStatus = remote.paymentStatus)
                  if (!keepRecentPush && !SarimUuid.shouldLocalWinConflict(collection, localSnap, remoteSnap)) {
                    if (local != remote) {
                      dao.upsertPurchase(remote)
                      downloadedIds += id
                    }
                  }
                }
              }
            } else {
              SarimFirestorePullMappers.mapToMaterial(id, m)?.let { remote ->
                val local = localMats[id]
                if (uuidRegistry.shouldApplyCloudForRecord(collection, id, local != null, isFullPull)) {
                  val keepRecentPush = local != null && shouldKeepRecentlyPushedLocal(collection, id, local.updatedAt, remote.updatedAt)
                  val localSnap = local?.let {
                    ConflictRecordSnapshot(it.id, it.updatedAt, 0L, it.createdAt, it.syncPending, isDeleted = it.isDeleted, deletedAt = it.deletedAt ?: 0L, supplierId = it.supplierId, paymentStatus = it.paymentStatus)
                  }
                  val remoteSnap = ConflictRecordSnapshot(remote.id, remote.updatedAt, 0L, remote.createdAt, false, supplierId = remote.supplierId, paymentStatus = remote.paymentStatus)
                  if (!keepRecentPush && !SarimUuid.shouldLocalWinConflict(collection, localSnap, remoteSnap)) {
                    if (local != remote) {
                      dao.upsertRawMaterial(remote)
                      downloadedIds += id
                    }
                  }
                }
              }
            }
          }
        }
        val toRemoveLots = if (isFullPull) {
          localLots.values.filter { !it.syncPending && it.id !in remoteIds && (!it.isDeleted || !isTombstoned(tombstones, collection, it.id)) }.map { it.id }
        } else removedIds
        toRemoveLots.forEach { id ->
          localLots[id]?.let {
            if (!it.syncPending && (!it.isDeleted || !isTombstoned(tombstones, collection, id))) {
              dao.hardDeletePurchase(id)
              cleanRemovedIds += id
            }
          }
        }
        val toRemoveMats = if (isFullPull) {
          localMats.values.filter { !it.syncPending && it.id !in remoteIds && (!it.isDeleted || !isTombstoned(tombstones, collection, it.id)) }.map { it.id }
        } else removedIds
        toRemoveMats.forEach { id ->
          localMats[id]?.let {
            if (!it.syncPending && (!it.isDeleted || !isTombstoned(tombstones, collection, id))) {
              dao.hardDeleteRawMaterial(id)
              cleanRemovedIds += id
            }
          }
        }
      }

      SarimFirestoreSchema.COL_FACTORY -> {
        val localMap = dao.getAllFactoryBatches().associateBy { it.id }
        docs.forEach { (id, m) ->
          if (!isTombstoned(tombstones, collection, id)) {
            SarimFirestorePullMappers.mapToFactoryBatch(id, m)?.let { remote ->
              val local = localMap[id]
              if (uuidRegistry.shouldApplyCloudForRecord(collection, id, local != null, isFullPull)) {
                val keepRecentPush = local != null && shouldKeepRecentlyPushedLocal(collection, id, local.updatedAt, remote.updatedAt)
                val localSnap = local?.let { ConflictRecordSnapshot(it.id, it.updatedAt, it.dateEpoch, it.createdAt, it.syncPending, isDeleted = it.isDeleted, deletedAt = it.deletedAt ?: 0L) }
                val remoteSnap = ConflictRecordSnapshot(remote.id, remote.updatedAt, remote.dateEpoch, remote.createdAt, false)
                if (!keepRecentPush && !SarimUuid.shouldLocalWinConflict(collection, localSnap, remoteSnap)) {
                  if (local != remote) {
                    dao.upsertFactoryBatch(remote)
                    downloadedIds += id
                  }
                }
              }
            }
          }
        }
        val toRemove = if (isFullPull) {
          localMap.values.filter { !it.syncPending && it.id !in remoteIds && (!it.isDeleted || !isTombstoned(tombstones, collection, it.id)) }.map { it.id }
        } else removedIds
        toRemove.forEach { id ->
          localMap[id]?.let {
            if (!it.syncPending && (!it.isDeleted || !isTombstoned(tombstones, collection, id))) {
              dao.hardDeleteFactoryBatch(id)
              cleanRemovedIds += id
            }
          }
        }
      }

      SarimFirestoreSchema.COL_PRODUCTION -> {
        val localProd = dao.getAllProductionEntries().associateBy { it.id }
        val localTransfers = dao.getAllStockTransfers().associateBy { it.id }
        docs.forEach { (id, m) ->
          if (!isTombstoned(tombstones, collection, id)) {
            SarimFirestoreSchema.mapToProduction(id, m)?.let { remote ->
              val local = localProd[id]
              if (uuidRegistry.shouldApplyCloudForRecord(collection, id, local != null, isFullPull)) {
                val keepRecentPush = local != null && shouldKeepRecentlyPushedLocal(collection, id, local.updatedAt, remote.updatedAt)
                val localSnap = local?.let {
                  ConflictRecordSnapshot(
                    id = it.id, updatedAt = it.updatedAt, timestamp = it.dateEpoch, createdAt = it.createdAt, syncPending = it.syncPending,
                    isDeleted = it.isDeleted, deletedAt = it.deletedAt ?: 0L,
                    isReturn = it.isReturn, formulaUnitsUsed = it.formulaUnitsUsed, totalFormulaCost = it.totalFormulaCost,
                  )
                }
                val remoteSnap = ConflictRecordSnapshot(
                  id = remote.id, updatedAt = remote.updatedAt, timestamp = remote.dateEpoch, createdAt = remote.createdAt, syncPending = false,
                  isReturn = remote.isReturn, formulaUnitsUsed = remote.formulaUnitsUsed, totalFormulaCost = remote.totalFormulaCost,
                )
                if (!keepRecentPush && !SarimUuid.shouldLocalWinConflict(collection, localSnap, remoteSnap)) {
                  if (local != remote) {
                    dao.upsertProductionEntry(remote)
                    downloadedIds += id
                  }
                }
              }
            }
          }
        }
        SarimFirestorePullMappers.reconstructStockTransfers(docs).forEach { rt ->
          val local = localTransfers[rt.id]
          if (!isTombstoned(tombstones, collection, rt.id) &&
            !isTombstoned(tombstones, collection, rt.outDocId) &&
            !isTombstoned(tombstones, collection, rt.inDocId) &&
            uuidRegistry.shouldApplyCloudForRecord(collection, rt.outDocId, local != null, isFullPull)
          ) {
            val resolved = if (local != null && remoteIds.none { it == rt.inDocId }) {
              rt.copy(inDocId = local.inDocId)
            } else rt
            val remoteEffective = SarimUuid.effectiveRecordTime(resolved.updatedAt, resolved.dateEpoch, resolved.createdAt)
            val apply = when {
              local == null -> true
              local.syncPending -> false
              local.isDeleted -> remoteEffective > maxOf(local.deletedAt ?: 0L, local.updatedAt)
              else -> SarimUuid.compareRecordVersions(
                resolved.id, resolved.updatedAt, resolved.dateEpoch, resolved.createdAt,
                local.id, local.updatedAt, local.dateEpoch, local.createdAt,
              ) >= 0
            }
            if (apply) {
              dao.upsertStockTransfer(resolved)
              downloadedIds += resolved.outDocId
              if (resolved.inDocId in remoteIds) downloadedIds += resolved.inDocId
            }
          }
        }
        val toRemove = if (isFullPull) {
          (localProd.values.filter { !it.syncPending && it.id !in remoteIds && (!it.isDeleted || !isTombstoned(tombstones, collection, it.id)) }.map { it.id } +
            localTransfers.values.filter {
              !it.syncPending && it.outDocId !in remoteIds && it.inDocId !in remoteIds &&
                (!it.isDeleted || (!isTombstoned(tombstones, collection, it.id) && !isTombstoned(tombstones, collection, it.outDocId) && !isTombstoned(tombstones, collection, it.inDocId)))
            }.map { it.outDocId }).distinct()
        } else removedIds
        toRemove.forEach { id ->
          localProd[id]?.let {
            if (!it.syncPending && (!it.isDeleted || !isTombstoned(tombstones, collection, id))) {
              dao.hardDeleteProductionEntry(id)
              removePhotosOnRemoteDelete(prefix = "prod:$id:")
              cleanRemovedIds += id
            }
          }
          localTransfers.values.firstOrNull {
            !it.syncPending && (it.outDocId == id || it.inDocId == id || it.id == id) &&
              (!it.isDeleted || (!isTombstoned(tombstones, collection, it.id) && !isTombstoned(tombstones, collection, it.outDocId) && !isTombstoned(tombstones, collection, it.inDocId)))
          }?.let {
            dao.hardDeleteStockTransfer(it.id)
            cleanRemovedIds += it.outDocId
            cleanRemovedIds += it.inDocId
          }
        }
      }

      SarimFirestoreSchema.COL_CUSTOMERS, SarimFirestoreSchema.COL_CLIENTS -> {
        val isRep = collection == SarimFirestoreSchema.COL_CLIENTS
        val activePhotoKeys = allPhotoMetasForRemove.filter { !it.deleted }.mapTo(hashSetOf()) { it.photoKey.lowercase() }
        val deletedPhotoKeys = allPhotoMetasForRemove.filter { it.deleted }.mapTo(hashSetOf()) { it.photoKey.lowercase() }
        val localMap = dao.getAllCustomers().filter { it.isRepCustomer == isRep }.associateBy { it.id }
        docs.forEach { (id, m) ->
          if (!isTombstoned(tombstones, collection, id)) {
            SarimFirestoreSchema.mapToCustomer(id, m, isRepCustomer = isRep)?.let { remote ->
              val local = localMap[id]
              if (uuidRegistry.shouldApplyCloudForRecord(collection, id, local != null, isFullPull)) {
                val keepRecentPush = local != null && shouldKeepRecentlyPushedLocal(collection, id, local.updatedAt, remote.updatedAt)
                val localSnap = local?.let { ConflictRecordSnapshot(it.id, it.updatedAt, 0L, it.createdAt, it.syncPending, isDeleted = it.isDeleted, deletedAt = it.deletedAt ?: 0L) }
                val remoteSnap = ConflictRecordSnapshot(remote.id, remote.updatedAt, 0L, remote.createdAt, false)
                if (!keepRecentPush && !SarimUuid.shouldLocalWinConflict(collection, localSnap, remoteSnap)) {
                  val pKeyLower = if (isRep) {
                    "rep-cust:${remote.repName}:${remote.name.trim().lowercase()}".lowercase()
                  } else {
                    "cust:${remote.name.trim().lowercase()}".lowercase()
                  }
                  val resolvedPhoto = when {
                    pKeyLower in deletedPhotoKeys -> ""
                    local != null && local.photoUri.isNotBlank() -> local.photoUri
                    pKeyLower in activePhotoKeys -> if (isRep) "rep-cust:${remote.repName}:${remote.name.trim().lowercase()}" else "cust:${remote.name.trim().lowercase()}"
                    else -> ""
                  }
                  val candidate = if (resolvedPhoto.isNotEmpty()) remote.copy(photoUri = resolvedPhoto) else remote
                  if (local != candidate) {
                    dao.upsertCustomer(candidate)
                    downloadedIds += id
                  }
                }
              }
            }
          }
        }
        val toRemove = if (isFullPull) {
          localMap.values.filter { !it.syncPending && it.id !in remoteIds && (!it.isDeleted || !isTombstoned(tombstones, collection, it.id)) }.map { it.id }
        } else removedIds
        toRemove.forEach { id ->
          localMap[id]?.let {
            if (!it.syncPending && (!it.isDeleted || !isTombstoned(tombstones, collection, id))) {
              val clean = it.name.trim().lowercase()
              val pKey = if (it.isRepCustomer) "rep-cust:${it.repName}:$clean" else "cust:$clean"
              removePhotosOnRemoteDelete(keys = listOf(pKey, "cust:$clean"))
              dao.hardDeleteCustomer(id)
              cleanRemovedIds += id
            }
          }
        }
      }

      SarimFirestoreSchema.COL_SALES, SarimFirestoreSchema.COL_REP -> {
        val isRep = collection == SarimFirestoreSchema.COL_REP
        val localMap = dao.getAllSales().filter { it.isRepSale == isRep }.associateBy { it.id }
        docs.forEach { (id, m) ->
          if (!isTombstoned(tombstones, collection, id)) {
            SarimFirestoreSchema.mapToSale(id, m, isRep = isRep)?.let { remote ->
              val local = localMap[id]
              if (uuidRegistry.shouldApplyCloudForRecord(collection, id, local != null, isFullPull)) {
                val keepRecentPush = local != null && shouldKeepRecentlyPushedLocal(collection, id, local.updatedAt, remote.updatedAt)
                val localSnap = local?.let { ConflictRecordSnapshot(it.id, it.updatedAt, it.dateEpoch, it.createdAt, it.syncPending, isDeleted = it.isDeleted, deletedAt = it.deletedAt ?: 0L) }
                val remoteSnap = ConflictRecordSnapshot(remote.id, remote.updatedAt, remote.dateEpoch, remote.createdAt, false)
                if (!keepRecentPush && !SarimUuid.shouldLocalWinConflict(collection, localSnap, remoteSnap)) {
                  if (local != remote) {
                    dao.upsertSale(remote)
                    downloadedIds += id
                  }
                }
              }
            }
          }
        }
        val toRemove = if (isFullPull) {
          localMap.values.filter { !it.syncPending && it.id !in remoteIds && (!it.isDeleted || !isTombstoned(tombstones, collection, it.id)) }.map { it.id }
        } else removedIds
        val affectedCustomers = hashSetOf<String>()
        toRemove.forEach { id ->
          localMap[id]?.let {
            if (!it.syncPending && (!it.isDeleted || !isTombstoned(tombstones, collection, id))) {
              if (!it.isMerged && it.customerName.isNotBlank()) {
                affectedCustomers += SarimLinkEngine.liveKey(it.customerName, isRep)
              }
              dao.hardDeleteSale(id)
              cleanRemovedIds += id
            }
          }
        }
        if (affectedCustomers.isNotEmpty()) {
          val allSalesNow = dao.getAllSales()
          val allSettlementsNow = dao.getAllSettlements()
          val liveDebt = SarimLinkEngine.liveBalances(allSalesNow, allSettlementsNow)
          val aggByCust = hashMapOf<String, Triple<Double, Double, Double>>()
          allSalesNow.forEach { t ->
            if (t.isDeleted || t.isMerged || t.customerName.isBlank()) return@forEach
            val k = SarimLinkEngine.liveKey(t.customerName, t.isRepSale)
            if (k !in affectedCustomers) return@forEach
            val cur = aggByCust[k] ?: Triple(0.0, 0.0, 0.0)
            val addQty = if (t.mode == "SALE") t.quantityKg else 0.0
            val addSale = if (t.mode == "SALE") t.totalValue else 0.0
            val addRec = when {
              t.mode == "SALE" && t.paymentType == "CASH" -> t.totalValue
              t.mode == "COLLECTION" || t.isCollection -> if (t.collectedAmount > 0.0) t.collectedAmount else t.amountReceived
              else -> 0.0
            }
            aggByCust[k] = Triple(cur.first + addQty, cur.second + addSale, cur.third + addRec)
          }
          dao.getAllCustomers()
            .filter { !it.isDeleted && it.isRepCustomer == isRep && SarimLinkEngine.liveKey(it.name, it.isRepCustomer) in affectedCustomers }
            .forEach { cust ->
              val k = SarimLinkEngine.liveKey(cust.name, cust.isRepCustomer)
              val nextDebt = (liveDebt[k] ?: 0.0).coerceAtLeast(0.0)
              val agg = aggByCust[k] ?: Triple(0.0, 0.0, 0.0)
              val q = SarimLinkEngine.round2(agg.first)
              val sVal = SarimLinkEngine.round2(agg.second)
              val rVal = SarimLinkEngine.round2(agg.third)
              if (kotlin.math.abs(cust.currentCredit - nextDebt) > 0.001 ||
                kotlin.math.abs(cust.totalQuantityKg - q) > 0.001 ||
                kotlin.math.abs(cust.totalSaleValue - sVal) > 0.001 ||
                kotlin.math.abs(cust.totalReceived - rVal) > 0.001
              ) {
                dao.upsertCustomer(
                  cust.copy(
                    currentCredit = nextDebt,
                    totalQuantityKg = q,
                    totalSaleValue = sVal,
                    totalReceived = rVal,
                  )
                )
              }
            }
        }
      }

      SarimFirestoreSchema.COL_ENTITIES -> {
        val activePhotoKeys = allPhotoMetasForRemove.filter { !it.deleted }.mapTo(hashSetOf()) { it.photoKey.lowercase() }
        val deletedPhotoKeys = allPhotoMetasForRemove.filter { it.deleted }.mapTo(hashSetOf()) { it.photoKey.lowercase() }
        val localMap = dao.getAllPaymentEntities().associateBy { it.id }
        docs.forEach { (id, m) ->
          if (!isTombstoned(tombstones, collection, id)) {
            SarimFirestoreSchema.mapToEntity(id, m)?.let { remote ->
              val local = localMap[id]
              if (uuidRegistry.shouldApplyCloudForRecord(collection, id, local != null, isFullPull)) {
                val keepRecentPush = local != null && shouldKeepRecentlyPushedLocal(collection, id, local.updatedAt, remote.updatedAt)
                val localSnap = local?.let { ConflictRecordSnapshot(it.id, it.updatedAt, 0L, it.createdAt, it.syncPending, isDeleted = it.isDeleted, deletedAt = it.deletedAt ?: 0L) }
                val remoteSnap = ConflictRecordSnapshot(remote.id, remote.updatedAt, 0L, remote.createdAt, false)
                if (!keepRecentPush && !SarimUuid.shouldLocalWinConflict(collection, localSnap, remoteSnap)) {
                  val pKey = "entity:$id"
                  val resolvedPhoto = when {
                    pKey.lowercase() in deletedPhotoKeys -> ""
                    local != null && local.photoUri.isNotBlank() -> local.photoUri
                    pKey.lowercase() in activePhotoKeys -> pKey
                    else -> ""
                  }
                  val candidate = if (resolvedPhoto.isNotEmpty()) remote.copy(photoUri = resolvedPhoto) else remote
                  if (local != candidate) {
                    dao.upsertPaymentEntity(candidate)
                    downloadedIds += id
                  }
                }
              }
            }
          }
        }
        val toRemove = if (isFullPull) {
          localMap.values.filter { !it.syncPending && it.id !in remoteIds && (!it.isDeleted || !isTombstoned(tombstones, collection, it.id)) }.map { it.id }
        } else removedIds
        var prunedAny = false
        toRemove.forEach { id ->
          localMap[id]?.let {
            if (!it.syncPending && (!it.isDeleted || !isTombstoned(tombstones, collection, id))) {
              removePhotosOnRemoteDelete(keys = listOf("entity:$id"))
              dao.hardDeletePaymentEntity(id)
              cleanRemovedIds += id
              if (it.isExpenseEntity) prunedAny = true
            }
          }
        }
        if (prunedAny && !isFullPull) {
          OperatingCategoriesHelper.prune(dao, safeReader, uuidRegistry, now = epochMillis(), markDirty = false)
        }
      }

      SarimFirestoreSchema.COL_TRANSACTIONS -> {
        val localTx = dao.getAllPaymentTransactions().associateBy { it.id }
        val localTransfers = dao.getAllPaymentTransfers().associateBy { it.id }
        val txPhotoMetas = dao.getPhotoMetaAll()
        val activeTxPhotoKeys = txPhotoMetas.filter { !it.deleted }.mapTo(hashSetOf()) { it.photoKey.lowercase() }
        val deletedTxPhotoKeys = txPhotoMetas.filter { it.deleted }.mapTo(hashSetOf()) { it.photoKey.lowercase() }
        docs.forEach { (id, m) ->
          if (!isTombstoned(tombstones, collection, id)) {
            SarimFirestoreSchema.mapToTransaction(id, m)?.let { remote ->
              val local = localTx[id]
              if (uuidRegistry.shouldApplyCloudForRecord(collection, id, local != null, isFullPull)) {
                val keepRecentPush = local != null && shouldKeepRecentlyPushedLocal(collection, id, local.updatedAt, remote.updatedAt)
                val localSnap = local?.let { ConflictRecordSnapshot(it.id, it.updatedAt, it.dateEpoch, it.createdAt, it.syncPending, isDeleted = it.isDeleted, deletedAt = it.deletedAt ?: 0L) }
                val remoteSnap = ConflictRecordSnapshot(remote.id, remote.updatedAt, remote.dateEpoch, remote.createdAt, false)
                if (!keepRecentPush && !SarimUuid.shouldLocalWinConflict(collection, localSnap, remoteSnap)) {
                  val canonicalKey = "expense:${remote.expenseId?.takeIf { it.isNotBlank() } ?: remote.id}"
                  val resolvedPhoto = when {
                    remote.photoUri.isNotBlank() -> remote.photoUri
                    canonicalKey.lowercase() in activeTxPhotoKeys -> canonicalKey
                    "expense:${remote.id}".lowercase() in activeTxPhotoKeys -> "expense:${remote.id}"
                    local != null && local.photoUri.isNotBlank() && local.photoUri.lowercase() !in deletedTxPhotoKeys && canonicalKey.lowercase() !in deletedTxPhotoKeys -> local.photoUri
                    else -> ""
                  }
                  val candidate = if (resolvedPhoto.isNotEmpty()) remote.copy(photoUri = resolvedPhoto) else remote
                  if (local != candidate) {
                    dao.upsertPaymentTransaction(candidate)
                    downloadedIds += id
                  }
                }
              }
            }
          }
        }
        SarimFirestorePullMappers.reconstructPaymentTransfers(docs).forEach { rt ->
          val local = localTransfers[rt.id]
          if (!isTombstoned(tombstones, collection, rt.id) &&
            !isTombstoned(tombstones, collection, rt.outDocId) &&
            !isTombstoned(tombstones, collection, rt.inDocId) &&
            uuidRegistry.shouldApplyCloudForRecord(collection, rt.outDocId, local != null, isFullPull)
          ) {
            val transferKey = "expense:${rt.id}"
            val resolvedPhoto = when {
              rt.photoUri.isNotBlank() -> rt.photoUri
              transferKey.lowercase() in activeTxPhotoKeys -> transferKey
              "expense:${rt.outDocId}".lowercase() in activeTxPhotoKeys -> "expense:${rt.outDocId}"
              "expense:${rt.inDocId}".lowercase() in activeTxPhotoKeys -> "expense:${rt.inDocId}"
              local != null && local.photoUri.isNotBlank() && transferKey.lowercase() !in deletedTxPhotoKeys -> local.photoUri
              else -> ""
            }
            val resolved = rt.copy(
              inDocId = if (local != null && remoteIds.none { it == rt.inDocId }) local.inDocId else rt.inDocId,
              photoUri = resolvedPhoto,
            )
            val remoteEffective = SarimUuid.effectiveRecordTime(resolved.updatedAt, resolved.dateEpoch, resolved.createdAt)
            val apply = when {
              local == null -> true
              local.syncPending -> false
              local.isDeleted -> remoteEffective > maxOf(local.deletedAt ?: 0L, local.updatedAt)
              else -> SarimUuid.compareRecordVersions(
                resolved.id, resolved.updatedAt, resolved.dateEpoch, resolved.createdAt,
                local.id, local.updatedAt, local.dateEpoch, local.createdAt,
              ) >= 0
            }
            if (apply) {
              dao.upsertPaymentTransfer(resolved)
              downloadedIds += resolved.outDocId
              if (resolved.inDocId in remoteIds) downloadedIds += resolved.inDocId
            }
          }
        }
        val toRemove = if (isFullPull) {
          (localTx.values.filter { !it.syncPending && it.id !in remoteIds && (!it.isDeleted || !isTombstoned(tombstones, collection, it.id)) }.map { it.id } +
            localTransfers.values.filter {
              !it.syncPending && it.outDocId !in remoteIds && it.inDocId !in remoteIds &&
                (!it.isDeleted || (!isTombstoned(tombstones, collection, it.id) && !isTombstoned(tombstones, collection, it.outDocId) && !isTombstoned(tombstones, collection, it.inDocId)))
            }.map { it.outDocId }).distinct()
        } else removedIds
        var prunedAny = false
        val allExpenses = if (toRemove.isNotEmpty()) dao.getAllExpenses() else emptyList()
        val activeRemainingExpIds = localTx.values
          .filter { !it.isDeleted && it.id !in toRemove }
          .mapNotNullTo(hashSetOf()) { it.expenseId?.takeIf { e -> e.isNotBlank() } }
        toRemove.forEach { id ->
          localTx[id]?.let { tx ->
            if (!tx.syncPending && (!tx.isDeleted || !isTombstoned(tombstones, collection, id))) {
              allExpenses.filter { exp ->
                !exp.syncPending && exp.id !in activeRemainingExpIds &&
                  (!exp.isDeleted || !isTombstoned(tombstones, SarimFirestoreSchema.COL_EXPENSES, exp.id)) && (
                  (tx.expenseId?.isNotBlank() == true && exp.id == tx.expenseId) ||
                    exp.id == tx.id ||
                    (!tx.ledgerId.isNullOrBlank() && exp.ledgerId == tx.ledgerId)
                  )
              }.forEach { exp ->
                removePhotosOnRemoteDelete(keys = listOf("expense:${exp.id}"))
                dao.hardDeleteExpense(exp.id)
                cleanRemovedIds += exp.id
                prunedAny = true
              }
              dao.hardDeletePaymentTransaction(id)
              cleanRemovedIds += id
              if (tx.type == "EXPENSE" || tx.isExpense) prunedAny = true
            }
          }
          localTransfers.values.firstOrNull {
            !it.syncPending && (it.outDocId == id || it.inDocId == id || it.id == id) &&
              (!it.isDeleted || (!isTombstoned(tombstones, collection, it.id) && !isTombstoned(tombstones, collection, it.outDocId) && !isTombstoned(tombstones, collection, it.inDocId)))
          }?.let {
            dao.hardDeletePaymentTransfer(it.id)
            cleanRemovedIds += it.outDocId
            cleanRemovedIds += it.inDocId
          }
        }
        if (prunedAny && !isFullPull) {
          OperatingCategoriesHelper.prune(dao, safeReader, uuidRegistry, now = epochMillis(), markDirty = false)
        }
      }

      SarimFirestoreSchema.COL_EXPENSES -> {
        val localMap = dao.getAllExpenses().associateBy { it.id }
        docs.forEach { (id, m) ->
          if (!isTombstoned(tombstones, collection, id)) {
            SarimFirestoreSchema.mapToExpense(id, m)?.let { remote ->
              val local = localMap[id]
              if (uuidRegistry.shouldApplyCloudForRecord(collection, id, local != null, isFullPull)) {
                val keepRecentPush = local != null && shouldKeepRecentlyPushedLocal(collection, id, local.updatedAt, remote.updatedAt)
                val localSnap = local?.let { ConflictRecordSnapshot(it.id, it.updatedAt, it.dateEpoch, it.createdAt, it.syncPending, isDeleted = it.isDeleted, deletedAt = it.deletedAt ?: 0L) }
                val remoteSnap = ConflictRecordSnapshot(remote.id, remote.updatedAt, remote.dateEpoch, remote.createdAt, false)
                if (!keepRecentPush && !SarimUuid.shouldLocalWinConflict(collection, localSnap, remoteSnap)) {
                  if (local != remote) {
                    dao.upsertExpense(remote)
                    downloadedIds += id
                  }
                }
              }
            }
          }
        }
        val toRemove = if (isFullPull) {
          localMap.values.filter { !it.syncPending && it.id !in remoteIds && (!it.isDeleted || !isTombstoned(tombstones, collection, it.id)) }.map { it.id }
        } else removedIds
        var prunedAny = false
        toRemove.forEach { id ->
          localMap[id]?.let {
            if (!it.syncPending && (!it.isDeleted || !isTombstoned(tombstones, collection, id))) {
              removePhotosOnRemoteDelete(keys = listOf("expense:$id"))
              dao.hardDeleteExpense(id)
              cleanRemovedIds += id
              prunedAny = true
            }
          }
        }
        if (prunedAny && !isFullPull) {
          OperatingCategoriesHelper.prune(dao, safeReader, uuidRegistry, now = epochMillis(), markDirty = false)
        }
      }

      SarimFirestoreSchema.COL_RETURNS -> {
        val localMap = dao.getAllReturns().associateBy { it.id }
        docs.forEach { (id, m) ->
          if (!isTombstoned(tombstones, collection, id)) {
            SarimFirestorePullMappers.mapToReturnLog(id, m)?.let { remote ->
              val local = localMap[id]
              if (uuidRegistry.shouldApplyCloudForRecord(collection, id, local != null, isFullPull)) {
                val keepRecentPush = local != null && shouldKeepRecentlyPushedLocal(collection, id, local.updatedAt, remote.updatedAt)
                val localSnap = local?.let { ConflictRecordSnapshot(it.id, it.updatedAt, it.dateEpoch, it.createdAt, it.syncPending, isDeleted = it.isDeleted, deletedAt = it.deletedAt ?: 0L) }
                val remoteSnap = ConflictRecordSnapshot(remote.id, remote.updatedAt, remote.dateEpoch, remote.createdAt, false)
                if (!keepRecentPush && !SarimUuid.shouldLocalWinConflict(collection, localSnap, remoteSnap)) {
                  if (local != remote) {
                    dao.upsertReturnLog(remote)
                    downloadedIds += id
                  }
                }
              }
            }
          }
        }
        val toRemove = if (isFullPull) {
          localMap.values.filter { !it.syncPending && it.id !in remoteIds && (!it.isDeleted || !isTombstoned(tombstones, collection, it.id)) }.map { it.id }
        } else removedIds
        toRemove.forEach { id ->
          localMap[id]?.let {
            if (!it.syncPending && (!it.isDeleted || !isTombstoned(tombstones, collection, id))) {
              dao.hardDeleteReturnLog(id)
              cleanRemovedIds += id
            }
          }
        }
      }

      SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS -> {
        val localMap = dao.getAllDistributions().associateBy { it.id }
        docs.forEach { (id, m) ->
          if (!isTombstoned(tombstones, collection, id)) {
            SarimFirestorePullMappers.mapToDistribution(id, m)?.let { remote ->
              val local = localMap[id]
              if (uuidRegistry.shouldApplyCloudForRecord(collection, id, local != null, isFullPull)) {
                val keepRecentPush = local != null && shouldKeepRecentlyPushedLocal(collection, id, local.updatedAt, remote.updatedAt)
                val localSnap = local?.let { ConflictRecordSnapshot(it.id, it.updatedAt, it.dateEpoch, it.createdAt, it.syncPending, isDeleted = it.isDeleted, deletedAt = it.deletedAt ?: 0L) }
                val remoteSnap = ConflictRecordSnapshot(remote.id, remote.updatedAt, remote.dateEpoch, remote.createdAt, false)
                if (!keepRecentPush && !SarimUuid.shouldLocalWinConflict(collection, localSnap, remoteSnap)) {
                  if (local != remote) {
                    dao.upsertDistribution(remote)
                    downloadedIds += id
                  }
                }
              }
            }
          }
        }
        val toRemove = if (isFullPull) {
          localMap.values.filter { !it.syncPending && it.id !in remoteIds && (!it.isDeleted || !isTombstoned(tombstones, collection, it.id)) }.map { it.id }
        } else removedIds
        toRemove.forEach { id ->
          localMap[id]?.let {
            if (!it.syncPending && (!it.isDeleted || !isTombstoned(tombstones, collection, id))) {
              dao.hardDeleteDistribution(id)
              cleanRemovedIds += id
            }
          }
        }
      }

      SarimFirestoreSchema.COL_CALCULATOR -> {
        val localMap = dao.getAllSettlements().associateBy { it.id }
        docs.forEach { (id, m) ->
          if (!isTombstoned(tombstones, collection, id)) {
            SarimFirestorePullMappers.mapToSettlement(id, m)?.let { remote ->
              val local = localMap[id]
              if (uuidRegistry.shouldApplyCloudForRecord(collection, id, local != null, isFullPull)) {
                val keepRecentPush = local != null && shouldKeepRecentlyPushedLocal(collection, id, local.updatedAt, remote.updatedAt)
                val localSnap = local?.let {
                  ConflictRecordSnapshot(
                    id = it.id, updatedAt = it.updatedAt, timestamp = it.dateEpoch, createdAt = it.createdAt, syncPending = it.syncPending,
                    isDeleted = it.isDeleted, deletedAt = it.deletedAt ?: 0L,
                    totalSoldKg = it.totalSoldKg, grossRevenue = it.grossRevenue,
                  )
                }
                val remoteSnap = ConflictRecordSnapshot(
                  id = remote.id, updatedAt = remote.updatedAt, timestamp = remote.dateEpoch, createdAt = remote.createdAt, syncPending = false,
                  totalSoldKg = remote.totalSoldKg, grossRevenue = remote.grossRevenue,
                )
                if (!keepRecentPush && !SarimUuid.shouldLocalWinConflict(collection, localSnap, remoteSnap)) {
                  if (local != remote) {
                    dao.upsertSettlement(remote)
                    downloadedIds += id
                  }
                }
              }
            }
          }
        }
        val toRemove = if (isFullPull) {
          localMap.values.filter { !it.syncPending && it.id !in remoteIds && (!it.isDeleted || !isTombstoned(tombstones, collection, it.id)) }.map { it.id }
        } else removedIds
        val removedFieldLower = hashSetOf<String>()
        val removedCommLower = hashSetOf<String>()
        toRemove.forEach { id ->
          localMap[id]?.let {
            if (!it.syncPending && (!it.isDeleted || !isTombstoned(tombstones, collection, id))) {
              OperatingCategoriesHelper.settlementCategoryNames(it, isFieldExpense = true).forEach { name -> removedFieldLower += name.lowercase() }
              OperatingCategoriesHelper.settlementCategoryNames(it, isFieldExpense = false).forEach { name -> removedCommLower += name.lowercase() }
              dao.hardDeleteSettlement(id)
              cleanRemovedIds += id
            }
          }
        }
        if (removedFieldLower.isNotEmpty() || removedCommLower.isNotEmpty()) {
          OperatingCategoriesHelper.pruneSettlementCategories(
            dao = dao,
            safeReader = safeReader,
            uuidRegistry = uuidRegistry,
            now = epochMillis(),
            markDirty = false,
            extraRemovedFieldLower = removedFieldLower,
            extraRemovedCommLower = removedCommLower,
          )
        }
      }
    }

    if (cleanRemovedIds.isNotEmpty()) {
      val distinctRem = cleanRemovedIds.distinct()
      uuidRegistry.removeIds(collection, distinctRem)
      failedOps.removeForDocs(distinctRem.map { collection to it })
      distinctRem.forEach { dao.deleteApprovalsForDoc(it) }
    }
    if (cleanRemovedPhotoIds.isNotEmpty()) {
      val distinctPhotoRem = cleanRemovedPhotoIds.distinct()
      uuidRegistry.removeIds(SarimFirestoreSchema.COL_PHOTOS, distinctPhotoRem)
      failedOps.removeForDocs(distinctPhotoRem.map { SarimFirestoreSchema.COL_PHOTOS to it })
    }
    if (downloadedIds.isNotEmpty()) {
      val distinctDownloaded = downloadedIds.distinct()
      uuidRegistry.markDownloadedBatch(collection, distinctDownloaded)
      RecycleBinStateHelper.clearRecycleStateForUpsert(
        dao = dao,
        safeReader = safeReader,
        collectionAndDocIds = distinctDownloaded.map { collection to it },
        enqueueCloudDeletionDelete = false,
      )
    }
    uuidRegistry.updateSyncStats(collection, docs.size, 0)
  }

  suspend fun wipeAllLocalWorkspaceData() {
    dao.clearSales()
    dao.clearProductionEntries()
    dao.clearPaymentTransactions()
    dao.clearExpenses()
    dao.clearReturns()
    dao.clearDailyLedger()
    dao.clearSettlements()
    dao.clearStockTransfers()
    dao.clearPaymentTransfers()
    dao.clearFactoryBatches()
    dao.clearPurchases()
    dao.clearDistributions()
    dao.clearCustomers()
    dao.clearPaymentEntities()
    dao.clearRawMaterials()
    dao.clearFormulas()
    dao.clearStores()
    dao.clearMixCalcs()
    dao.clearApprovals()
    dao.clearAppAccounts()
    dao.clearAllDeletions()
    dao.clearPhotos()
    dao.clearOutbox()
    dao.clearKvStore()
    uuidRegistry.clearAll()
  }


  // =====================================================================
  // Recycle Bin (soft-deleted records within 90 days)
  // =====================================================================

  /** The Recycle Bin: one entry per delete action, with the records deleted together listed under it. */
  suspend fun getRecycleBinItems(): List<RecycleBinRecord> {
    val links = mutableListOf<Pair<String, String>>()
    val flat = loadRecycleBinFlat(links)
    val groupIdOf = dao.getAllDeletions()
      .filter { !it.groupId.isNullOrBlank() }
      .associate { it.recordId.ifBlank { it.id } to it.groupId.orEmpty() }
    return RecycleBinGrouping.groupEntries(flat, groupIdOf, links)
  }

  /** Every deleted record on its own (no merging); [links] receives pairs of ids where one record references the other. */
  private suspend fun loadRecycleBinFlat(links: MutableList<Pair<String, String>>): List<RecycleBinRecord> {
    fun link(a: String, b: String?) { if (a.isNotBlank() && !b.isNullOrBlank()) links += a to b }
    val cutoff = epochMillis() - SarimFirestoreSchema.TOMBSTONE_EXPIRY_MS
    val list = mutableListOf<RecycleBinRecord>()
    fun add(id: String, tab: String, type: String, info: RecycleInfo, deletedAt: Long, createdAt: Long, createdTimeStr: String = "") {
      list += RecycleBinRecord(
        id = id, tabCategory = tab, title = info.title, subtitle = info.subtitle, amountText = info.amountText,
        deletedAt = deletedAt, entityType = type, createdAt = createdAt, createdTimeStr = createdTimeStr,
        occurredOn = info.occurredOn, details = info.details,
      )
    }
    dao.getDeletedSalesSince(cutoff).forEach {
      link(it.id, it.ledgerId); link(it.id, it.relatedSaleId)
      JsonCodecs.decodeAllocations(it.allocationsJson).forEach { a -> link(it.id, a.saleId) }
      add(it.id, if (it.isRepSale) "Rep Tab" else "Sales Tab", "SALE", RecycleBinDetails.sale(it), it.deletedAt ?: it.updatedAt, it.createdAt, it.timeStr)
    }
    dao.getDeletedProductionSince(cutoff).forEach {
      link(it.id, it.returnLogId)
      add(it.id, "Manufacturing Tab", "PRODUCTION", RecycleBinDetails.production(it), it.deletedAt ?: it.updatedAt, it.createdAt, it.timeStr)
    }
    dao.getDeletedSettlementsSince(cutoff).forEach {
      link(it.id, it.returnEntryId); link(it.id, it.returnLogId); link(it.id, it.transferSaleId)
      (JsonCodecs.decodeStrings(it.linkedSalesIdsJson) + JsonCodecs.decodeStrings(it.linkedRepSalesIdsJson) +
        JsonCodecs.decodeStrings(it.linkedRepReturnIdsJson)).forEach { sid -> link(it.id, sid) }
      add(it.id, "Calculator Tab", "SETTLEMENT", RecycleBinDetails.settlement(it), it.deletedAt ?: it.updatedAt, it.createdAt)
    }
    dao.getDeletedFactoryBatchesSince(cutoff).forEach {
      add(it.id, "Factory Tab", "BATCH", RecycleBinDetails.factoryBatch(it), it.deletedAt ?: it.updatedAt, it.createdAt, it.timeStr)
    }
    val deletedPaymentTxs = dao.getDeletedPaymentTransactionsSince(cutoff)
    val deletedPaymentKeys = HashSet<String>(deletedPaymentTxs.size * 2)
    deletedPaymentTxs.forEach {
      deletedPaymentKeys += it.id
      it.expenseId?.takeIf { eid -> eid.isNotBlank() }?.let { eid -> deletedPaymentKeys += eid }
      link(it.id, it.ledgerId); link(it.id, it.expenseId)
      add(it.id, "Payments Tab", "PAYMENT", RecycleBinDetails.payment(it), it.deletedAt ?: it.updatedAt, it.createdAt, it.timeStr)
    }
    dao.getDeletedExpensesSince(cutoff).forEach { exp ->
      val alreadyShownAsPayment = exp.id in deletedPaymentKeys
      link(exp.id, exp.ledgerId)
      if (!alreadyShownAsPayment) {
        add(exp.id, "Payments Tab", "EXPENSE", RecycleBinDetails.expense(exp), exp.deletedAt ?: exp.updatedAt, exp.createdAt)
      }
    }
    dao.getDeletedReturnsSince(cutoff).forEach { ret ->
      add(ret.id, "Calculator Tab", "RETURN", RecycleBinDetails.returnLog(ret), ret.deletedAt ?: ret.updatedAt, ret.createdAt, ret.time)
    }
    dao.getDeletedDistributionsSince(cutoff).forEach { d ->
      add(d.id, "Factory Tab", "DISTRIBUTION", RecycleBinDetails.distribution(d), d.deletedAt ?: d.updatedAt, d.createdAt)
    }
    dao.getDeletedDailyLedgerSince(cutoff).forEach {
      link(it.id, it.sourceId)
      add(it.id, "Daily Ledger", "LEDGER", RecycleBinDetails.ledger(it), it.deletedAt ?: it.updatedAt, it.createdAt)
    }
    dao.getDeletedFormulasSince(cutoff).forEach {
      list += RecycleBinRecord(
        id = it.id,
        tabCategory = "Formula Store",
        title = "Formula: ${it.name}",
        subtitle = "${SarimFormat.formatQty(it.unitsAvailable)} units",
        amountText = SarimFormat.formatRs(it.additionalCostPerUnit),
        deletedAt = it.deletedAt ?: it.updatedAt,
        entityType = "FORMULA",
        createdAt = it.createdAt,
      )
    }
    dao.getDeletedMixCalcsSince(cutoff).forEach {
      list += RecycleBinRecord(
        id = it.id,
        tabCategory = "Formula Store",
        title = "Mix Calc: ${it.name}",
        subtitle = "${it.formulaName} · ${it.mode}",
        amountText = "${SarimFormat.formatQty(it.inputValue)} ${it.unit}",
        deletedAt = it.deletedAt ?: it.updatedAt,
        entityType = "MIX_CALC",
        createdAt = it.createdAt,
      )
    }
    dao.getDeletedStoresSince(cutoff).forEach {
      list += RecycleBinRecord(
        id = it.storeKey,
        tabCategory = "Settings / Stores",
        title = "Store: ${it.name}",
        subtitle = it.storeKey,
        amountText = "${SarimFormat.formatRs(it.salePricePerKg)}/kg",
        deletedAt = it.deletedAt ?: it.updatedAt,
        entityType = "STORE",
        createdAt = it.updatedAt,
      )
    }
    dao.getDeletedRawMaterialsSince(cutoff).forEach { m ->
      list += RecycleBinRecord(
        id = m.id,
        tabCategory = "Factory Tab",
        title = "Material: ${m.name}",
        subtitle = SarimFormat.formatKg(m.stockKg),
        amountText = "${SarimFormat.formatRs(m.avgCostPerKg)}/kg",
        deletedAt = m.deletedAt ?: m.updatedAt,
        entityType = "MATERIAL",
        createdAt = m.createdAt,
      )
    }
    dao.getDeletedPurchasesSince(cutoff).forEach { p ->
      list += RecycleBinRecord(
        id = p.id,
        tabCategory = "Factory Tab",
        title = "Purchase: ${p.materialName}",
        subtitle = "${SarimFormat.formatQty(p.unitsBought)} ${p.unitName} · ${SarimFormat.formatKg(p.totalKg)}",
        amountText = SarimFormat.formatRs(p.totalAmount),
        deletedAt = p.deletedAt ?: p.updatedAt,
        entityType = "PURCHASE_LOT",
        createdAt = p.createdAt,
      )
    }
    dao.getDeletedCustomersSince(cutoff).forEach { c ->
      add(c.id, if (c.isRepCustomer) "Rep Tab" else "Sales Tab", "CUSTOMER", RecycleBinDetails.customer(c), c.deletedAt ?: c.updatedAt, c.createdAt)
    }
    dao.getDeletedPaymentEntitiesSince(cutoff).forEach { e ->
      add(e.id, "Payments Tab", "ENTITY", RecycleBinDetails.paymentEntity(e), e.deletedAt ?: e.updatedAt, e.createdAt)
    }
    dao.getDeletedStockTransfersSince(cutoff).forEach { t ->
      add(t.id, "Manufacturing Tab", "STOCK_TRANSFER", RecycleBinDetails.stockTransfer(t), t.deletedAt ?: t.updatedAt, t.createdAt)
    }
    dao.getDeletedPaymentTransfersSince(cutoff).forEach { t ->
      add(t.id, "Payments Tab", "PAYMENT_TRANSFER", RecycleBinDetails.paymentTransfer(t), t.deletedAt ?: t.updatedAt, t.createdAt)
    }
    return list.sortedByDescending { it.deletedAt }
  }

  private suspend fun removeTombstoneAndEnqueueCloudDelete(docId: String, now: Long) =
    recycleRestoreEngine.removeTombstoneAndEnqueueCloudDelete(docId, now)

  suspend fun previewRecycleRestore(item: RecycleBinRecord): RecycleRestorePreview =
    recycleRestoreEngine.previewRecycleRestore(item)

  suspend fun restoreRecycleItem(item: RecycleBinRecord) {
    recycleRestoreEngine.restoreRecycleItem(item)
    // Records deleted by the same action that the restore did not bring back on its own (already restored ones are skipped).
    item.linked.forEach { l ->
      try { recycleRestoreEngine.restoreRecycleItem(l) } catch (e: CancellationException) { throw e } catch (_: Exception) { }
    }
  }

  suspend fun deleteForeverRecycleItem(item: RecycleBinRecord) {
    val now = epochMillis()
    purgeRecordForever(
      entityType = item.entityType,
      id = item.id,
      now = now,
      tabCategoryHint = item.tabCategory,
      pruneCategories = true,
    )
    item.linked.forEach { l ->
      try {
        purgeRecordForever(entityType = l.entityType, id = l.id, now = now, tabCategoryHint = l.tabCategory, pruneCategories = true)
      } catch (e: CancellationException) { throw e } catch (_: Exception) { }
    }
  }

  suspend fun emptyRecycleBin() {
    loadRecycleBinFlat(mutableListOf()).forEach { deleteForeverRecycleItem(it) }
  }

  suspend fun emptyRecycleBinFiltered(items: List<RecycleBinRecord>) {
    if (items.isEmpty()) return
    val allDeletions = dao.getAllDeletions()
    val groupByRecId = allDeletions.associateBy({ it.recordId.ifBlank { it.id } }, { it.groupId })
    val selectedAll = items.flatMap { listOf(it) + it.linked }
    val selectedIds = selectedAll.map { it.id }.toSet()
    val selectedGroups = selectedIds.mapNotNull { groupByRecId[it] }.filter { it.isNotBlank() }.toSet()
    val allRecycle = loadRecycleBinFlat(mutableListOf())
    val targets = allRecycle.filter { rec ->
      rec.id in selectedIds || (groupByRecId[rec.id] in selectedGroups)
    }
    (targets.ifEmpty { selectedAll }).forEach { deleteForeverRecycleItem(it) }
  }

  private suspend fun recordDedupDeletion(
    collection: String,
    docId: String,
    now: Long,
    title: String? = null,
    subtitle: String? = null,
    amountText: String? = null,
    recordType: String = collection,
  ) {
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
      )
    )
  }

  /** Read-only comparison of stored balances against what the transactions add up to. */
  data class BalanceMismatch(val kind: String, val name: String, val stored: Double, val live: Double)

  private class CloudShapeDocs(
    val tx: List<Pair<String, Map<String, Any>>>,
    val prod: List<Pair<String, Map<String, Any>>>,
    val exp: List<Pair<String, Map<String, Any>>>,
    val ret: List<Pair<String, Map<String, Any>>>,
    val ledgerRows: List<Map<String, Any?>>,
  )

  private suspend fun fetchCloudShapeDocs(): CloudShapeDocs? {
    val tx = syncManager.fetchCollectionDocs(SarimFirestoreSchema.COL_TRANSACTIONS).getOrNull() ?: return null
    val prod = syncManager.fetchCollectionDocs(SarimFirestoreSchema.COL_PRODUCTION).getOrNull() ?: return null
    val exp = syncManager.fetchCollectionDocs(SarimFirestoreSchema.COL_EXPENSES).getOrNull() ?: return null
    val ret = syncManager.fetchCollectionDocs(SarimFirestoreSchema.COL_RETURNS).getOrNull() ?: return null
    val ledgerRes = syncManager.fetchSingletonDoc(SarimFirestoreSchema.COL_DAILY_LEDGER, "entries")
    if (ledgerRes.isFailure) return null
    val rows = (ledgerRes.getOrNull()?.get("daily_ledger") as? List<*>).orEmpty().mapNotNull { r ->
      @Suppress("UNCHECKED_CAST")
      (r as? Map<String, Any?>)
    }
    return CloudShapeDocs(tx, prod, exp, ret, rows)
  }

  /**
   * Read-only: downloads the cloud copies of transactions, stock transfers, expenses, return logs and the daily ledger
   * and counts record shapes the app no longer writes. Changes nothing. Null when any download failed (offline).
   */
  suspend fun scanCloudShape(): com.example.data.remote.CloudShapeScan.Report? {
    val d = fetchCloudShapeDocs() ?: return null
    return com.example.data.remote.CloudShapeScan.analyze(d.tx, d.prod, d.exp, d.ret, d.ledgerRows)
  }

  data class CloudShapeFix(
    val transfersMerged: Int,
    val ledgerRowsRemoved: Int,
    val returnLogsRemoved: Int,
    val invoicesRemoved: Int,
    val expenseCopiesRemoved: Int,
    /** Found but deliberately left alone because this phone still depends on them or could not match them. */
    val keptOnPurpose: Int,
    val failedSteps: Int,
  ) {
    val changed: Int get() = transfersMerged + ledgerRowsRemoved + returnLogsRemoved + invoicesRemoved + expenseCopiesRemoved
  }

  /**
   * Makes the cloud match this phone for every old-shape record [scanCloudShape] reports. This phone is the source of
   * truth, so each step only removes a cloud record when the phone does not need it:
   * - transfers: the single document is rewritten from the phone's transfer and the old IN document is deleted
   *   (an IN document with no matching transfer on this phone is kept),
   * - tab-made ledger rows: the ledger document is rewritten with the phone's manual rows only, and only when every
   *   manual row in the cloud also exists on the phone,
   * - return logs: removed unless a live production entry or settlement on this phone still points at them,
   * - synthetic purchase invoices: removed unless this phone still has that payment,
   * - expense copies: removed only while a live payment on this phone still points at the expense.
   * Returns null when the cloud could not be read.
   */
  suspend fun fixCloudShape(now: Long = epochMillis()): CloudShapeFix? {
    val d = fetchCloudShapeDocs() ?: return null
    val f = com.example.data.remote.CloudShapeScan.find(d.tx, d.prod, d.exp, d.ret, d.ledgerRows)
    var merged = 0; var ledgerRemoved = 0; var returnsRemoved = 0; var invoicesRemoved = 0; var expensesRemoved = 0
    var kept = 0; var failed = 0

    // Transfers
    val payTransfers = dao.getAllPaymentTransfers().filter { !it.isDeleted }
    val payDeletes = mutableListOf<String>()
    val payWrites = mutableListOf<Map<String, Any?>>()
    f.paymentInDocs.forEach { (inId, pairId) ->
      val local = payTransfers.firstOrNull { it.id == pairId || it.inDocId == inId }
      if (local == null) { kept++; return@forEach }
      payDeletes += inId
      payWrites += SarimFirestoreSchema.paymentTransferToOutInMaps(local).first.second
    }
    if (payDeletes.isNotEmpty()) {
      if (syncManager.commitCollectionChanges(SarimFirestoreSchema.COL_TRANSACTIONS, payDeletes, payWrites.distinctBy { it["id"] }).isSuccess) merged += payDeletes.size else failed++
    }
    val stockTransfers = dao.getAllStockTransfers().filter { !it.isDeleted }
    val stockDeletes = mutableListOf<String>()
    val stockWrites = mutableListOf<Map<String, Any?>>()
    f.stockInDocs.forEach { (inId, pairId) ->
      val local = stockTransfers.firstOrNull { it.id == pairId || it.inDocId == inId }
      if (local == null) { kept++; return@forEach }
      stockDeletes += inId
      stockWrites += SarimFirestoreSchema.stockTransferToOutInMaps(local).first.second
    }
    if (stockDeletes.isNotEmpty()) {
      if (syncManager.commitCollectionChanges(SarimFirestoreSchema.COL_PRODUCTION, stockDeletes, stockWrites.distinctBy { it["id"] }).isSuccess) merged += stockDeletes.size else failed++
    }

    // Tab-made ledger rows
    if (f.tabLedgerRowIds.isNotEmpty()) {
      val localLedgerIds = dao.getAllDailyLedger().map { it.id }.toSet()
      if (f.manualLedgerRowIds.all { it in localLedgerIds }) {
        val res = syncManager.pushSingletonDoc(
          SarimFirestoreSchema.COL_DAILY_LEDGER,
          "entries",
          SarimFirestoreSchema.dailyLedgerDocPayload(dao.getAllDailyLedger(), now),
        )
        if (res.isSuccess) ledgerRemoved += f.tabLedgerRowIds.size else failed++
      } else {
        kept += f.tabLedgerRowIds.size
      }
    }

    // Return logs
    if (f.allReturnDocIds.isNotEmpty()) {
      val stillPointedAt = (
        dao.getAllProductionEntries().filter { !it.isDeleted }.mapNotNull { it.returnLogId } +
          dao.getAllSettlements().filter { !it.isDeleted }.mapNotNull { it.returnLogId }
        ).filter { it.isNotBlank() }.toSet()
      val removable = f.allReturnDocIds.filter { it !in stillPointedAt }
      kept += f.allReturnDocIds.size - removable.size
      if (removable.isNotEmpty()) {
        if (syncManager.commitCollectionChanges(SarimFirestoreSchema.COL_RETURNS, removable, emptyList()).isSuccess) returnsRemoved += removable.size else failed++
      }
    }

    // Synthetic purchase invoices and expense copies depend on this phone's payments
    val livePayments = dao.getAllPaymentTransactions().filter { !it.isDeleted }
    if (f.syntheticInvoiceIds.isNotEmpty()) {
      val localIds = livePayments.map { it.id }.toSet()
      val removable = f.syntheticInvoiceIds.filter { it !in localIds }
      kept += f.syntheticInvoiceIds.size - removable.size
      if (removable.isNotEmpty()) {
        if (syncManager.commitCollectionChanges(SarimFirestoreSchema.COL_TRANSACTIONS, removable, emptyList()).isSuccess) invoicesRemoved += removable.size else failed++
      }
    }
    if (f.duplicateExpenseIds.isNotEmpty()) {
      val linkedLocally = livePayments.mapNotNull { it.expenseId?.takeIf { id -> id.isNotBlank() } }.toSet()
      val removable = f.duplicateExpenseIds.filter { it in linkedLocally }
      kept += f.duplicateExpenseIds.size - removable.size
      if (removable.isNotEmpty()) {
        if (syncManager.commitCollectionChanges(SarimFirestoreSchema.COL_EXPENSES, removable, emptyList()).isSuccess) expensesRemoved += removable.size else failed++
      }
    }
    return CloudShapeFix(merged, ledgerRemoved, returnsRemoved, invoicesRemoved, expensesRemoved, kept, failed)
  }

  data class BalanceCheck(val customersChecked: Int, val entitiesChecked: Int, val entitiesSkipped: Int, val mismatches: List<BalanceMismatch>)

  /**
   * Customers: stored debt vs live debt from their transactions. Plain payment entities (not suppliers, no transfers):
   * stored balance vs opening + payments in - payments out. Suppliers and transferred entities depend on purchase
   * payables and transfer rules, so they are skipped rather than guessed.
   */
  suspend fun verifyBalances(): BalanceCheck {
    val sales = dao.getAllSales()
    val live = SarimLinkEngine.liveBalances(sales, dao.getAllSettlements())
    val out = mutableListOf<BalanceMismatch>()
    var custChecked = 0
    dao.getAllCustomers().filter { !it.isDeleted }.forEach { c ->
      val key = SarimLinkEngine.liveKey(c.name, c.isRepCustomer)
      if (key !in live) return@forEach
      custChecked++
      val l = (live[key] ?: 0.0).coerceAtLeast(0.0)
      if (kotlin.math.abs(c.currentCredit - l) > 0.01) out += BalanceMismatch("Customer", c.name, c.currentCredit, l)
    }
    val txs = dao.getAllPaymentTransactions().filter { !it.isDeleted }
    val transferred = dao.getAllPaymentTransfers().filter { !it.isDeleted }.flatMap { listOf(it.fromEntityId, it.toEntityId) }.toSet()
    var entChecked = 0
    var entSkipped = 0
    dao.getAllPaymentEntities().filter { !it.isDeleted && !it.isExpenseEntity }.forEach { e ->
      if (e.isSupplier || e.id in transferred) { entSkipped++; return@forEach }
      entChecked++
      val opening = if (e.openingType == "CREDIT") e.openingAmount else -e.openingAmount
      val net = txs.filter { it.entityId == e.id }.sumOf { if (it.type == "PAYMENT_IN") it.amount else if (it.type == "PAYMENT_OUT") -it.amount else 0.0 }
      val expected = SarimLinkEngine.round2(opening + net)
      if (kotlin.math.abs(e.currentBalance - expected) > 0.01) out += BalanceMismatch("Entity", e.name, e.currentBalance, expected)
    }
    return BalanceCheck(custChecked, entChecked, entSkipped, out)
  }

  /** Per-collection result of [verifyTimestamps]. */
  data class TimestampCheck(val collection: String, val total: Int, val missing: Int, val updatedBeforeCreated: Int, val inFuture: Int) {
    val issues: Int get() = missing + updatedBeforeCreated + inFuture
  }

  /**
   * Read-only timestamp-consistency check. Flags records with no timestamp,
   * an update time earlier than the creation time, or a time more than a day in the future.
   */
  suspend fun verifyTimestamps(now: Long = epochMillis()): List<TimestampCheck> {
    val limit = now + 24L * 60 * 60 * 1000
    fun check(name: String, rows: List<Pair<Long, Long>>) = TimestampCheck(
      collection = name,
      total = rows.size,
      missing = rows.count { (c, u) -> c <= 0L || u <= 0L },
      updatedBeforeCreated = rows.count { (c, u) -> c > 0L && u > 0L && u < c },
      inFuture = rows.count { (c, u) -> c > limit || u > limit },
    )
    return listOf(
      check("Production", dao.getAllProductionEntries().filter { !it.isDeleted }.map { it.createdAt to it.updatedAt }),
      check("Sales", dao.getAllSales().filter { !it.isDeleted && !it.isRepSale }.map { it.createdAt to it.updatedAt }),
      check("Rep sales", dao.getAllSales().filter { !it.isDeleted && it.isRepSale }.map { it.createdAt to it.updatedAt }),
      check("Customers", dao.getAllCustomers().filter { !it.isDeleted }.map { it.createdAt to it.updatedAt }),
      check("Payments", dao.getAllPaymentTransactions().filter { !it.isDeleted }.map { it.createdAt to it.updatedAt }),
      check("Expenses", dao.getAllExpenses().filter { !it.isDeleted }.map { it.createdAt to it.updatedAt }),
      check("Calculator", dao.getAllSettlements().filter { !it.isDeleted }.map { it.createdAt to it.updatedAt }),
    )
  }

  suspend fun deduplicateAllData(): Int {
    val now = epochMillis()
    var removed = 0

    // Deduplicate active customers by normalized (name, isRepCustomer)
    val dupCusts = dao.getAllCustomers().filter { !it.isDeleted }
      .groupBy { "${it.name.trim().lowercase()}|${it.isRepCustomer}" }
    dupCusts.values.filter { it.size > 1 }.forEach { group ->
      val sorted = group.sortedByDescending { it.updatedAt }
      sorted.drop(1).forEach { dup ->
        val col = if (dup.isRepCustomer) SarimFirestoreSchema.COL_CLIENTS else SarimFirestoreSchema.COL_CUSTOMERS
        dao.softDeleteCustomer(dup.id, now)
        recordDedupDeletion(col, dup.id, now)
        enqueueRecordOutboxDelete(col, dup.id, now)
        removed++
      }
    }

    // Deduplicate active payment entities by normalized name
    var dedupedExpenseEntity = false
    val dupEntities = dao.getAllPaymentEntities().filter { !it.isDeleted }
      .groupBy { it.name.trim().lowercase() }
    dupEntities.values.filter { it.size > 1 }.forEach { group ->
      val sorted = group.sortedByDescending { it.updatedAt }
      sorted.drop(1).forEach { dup ->
        dao.softDeletePaymentEntity(dup.id, now)
        recordDedupDeletion(SarimFirestoreSchema.COL_ENTITIES, dup.id, now)
        enqueueRecordOutboxDelete(SarimFirestoreSchema.COL_ENTITIES, dup.id, now)
        if (dup.isExpenseEntity) dedupedExpenseEntity = true
        removed++
      }
    }
    if (dedupedExpenseEntity) {
      OperatingCategoriesHelper.prune(dao, safeReader, uuidRegistry, now = now, markDirty = true)
    }

    // Deduplicate active raw materials by normalized name
    val dupMats = dao.getAllRawMaterials().filter { !it.isDeleted }
      .groupBy { it.name.trim().lowercase() }
    dupMats.values.filter { it.size > 1 }.forEach { group ->
      val sorted = group.sortedByDescending { it.updatedAt }
      sorted.drop(1).forEach { dup ->
        dao.softDeleteRawMaterial(dup.id, now)
        recordDedupDeletion(SarimFirestoreSchema.COL_INVENTORY, dup.id, now)
        enqueueRecordOutboxDelete(SarimFirestoreSchema.COL_INVENTORY, dup.id, now)
        removed++
      }
    }

    // Deduplicate active formulas by normalized name: prefer configured ingredients and live store/record links
    val activeStoresForDedup = dao.getAllStores().filter { !it.isDeleted }
    val activeBatchesForDedup = dao.getAllFactoryBatches().filter { !it.isDeleted }
    val activeProdForDedup = dao.getAllProductionEntries().filter { !it.isDeleted }
    val dupFormulas = dao.getAllFormulas().filter { !it.isDeleted }
      .groupBy { SarimSeedHelper.normalizeFormulaName(it.name) }
    var dedupedFormulas = false
    var migratedStores = false
    dupFormulas.values.filter { it.size > 1 }.forEach { group ->
      val sorted = group.sortedWith(
        compareByDescending<FormulaEntity> { JsonCodecs.decodeIngredients(it.ingredientsJson).isNotEmpty() }
          .thenByDescending { f -> activeStoresForDedup.count { it.formulaId == f.id } }
          .thenByDescending { f -> activeBatchesForDedup.count { it.formulaId == f.id } + activeProdForDedup.count { it.formulaId == f.id } }
          .thenByDescending { f -> if (f.id in SarimSeedHelper.BUILTIN_SEED_FORMULA_IDS) 0 else 1 }
          .thenByDescending { it.updatedAt }
      )
      val winner = sorted.first()
      sorted.drop(1).forEach { dup ->
        if (migrateFormulaReferences(dup.id, winner, now, markMigratedPending = true) > 0) {
          migratedStores = true
        }
        dao.softDeleteFormula(dup.id, now)
        recordDedupDeletion(
          collection = SarimFirestoreSchema.COL_FORMULAS,
          docId = dup.id,
          now = now,
          title = "Formula: ${dup.name}",
          subtitle = "${dup.unitsAvailable} units",
          amountText = "${dup.additionalCostPerUnit}",
        )
        dedupedFormulas = true
        removed++
      }
    }
    if (dedupedFormulas) {
      markSingletonDirty(SarimFirestoreSchema.COL_FORMULAS, "formulas_timestamp", now)
    }
    if (migratedStores) {
      markSingletonDirty(SarimFirestoreSchema.COL_STORES, "stores_timestamp", now)
    }

    return removed
  }

  // =====================================================================
  // JSON Backup Export & Restore (cross-platform compatible schema)
  // =====================================================================

  suspend fun exportBackupJson(): String {
    val mats = dao.getAllRawMaterials()
    val purchases = dao.getAllPurchases()
    val mixCalcs = dao.getAllMixCalcs()
    val calcsByFormula = mixCalcs.filter { !it.isDeleted }.groupBy { it.formulaId }
    val root = SarimJsonObject()
    root.put("version", 2)
    root.put("exportedAt", epochMillis())

    root.put(SarimFirestoreSchema.COL_STORES, SarimJsonArray().apply {
      dao.getAllStores().filter { !it.isDeleted }.forEach { s ->
        put(SarimJsonObject().apply {
          put("key", s.storeKey); put("storeKey", s.storeKey)
          put("name", s.name); put("formulaId", s.formulaId)
          put("salePrice", s.salePricePerKg); put("salePricePerKg", s.salePricePerKg)
        })
      }
    })

    root.put(SarimFirestoreSchema.COL_INVENTORY, SarimJsonArray().apply {
      mats.filter { !it.isDeleted }.forEach { m -> put(SarimJsonObject(SarimFirestoreSchema.materialToMap(m))) }
      purchases.filter { !it.isDeleted }.forEach { p -> put(SarimJsonObject(SarimFirestoreSchema.purchaseLotToMap(p))) }
    })

    // Legacy v1 compatibility key
    root.put("materials", SarimJsonArray().apply {
      mats.filter { !it.isDeleted }.forEach { m ->
        put(SarimJsonObject().apply {
          put("id", m.id); put("name", m.name); put("unitName", m.unitName)
          put("conversionFactorKg", m.conversionFactorKg); put("stockKg", m.stockKg)
          put("collectedKg", m.collectedKg); put("avgCostPerKg", m.avgCostPerKg)
          put("pendingSupplierAmount", m.pendingSupplierAmount)
        })
      }
    })

    // Shape: formulas[] with ingredients/savedCalcs plus the defaults/costs/adjustment/tracking maps.
    val formulaCfg = SarimFirestoreSchema.formulasConfigDocPayload(
      formulas = dao.getAllFormulas().filter { !it.isDeleted },
      savedCalcs = mixCalcs,
      materials = mats.associateBy { it.id },
      ts = epochMillis(),
      factoryBatches = dao.getAllFactoryBatches(),
      production = dao.getAllProductionEntries(),
    )
    root.put(SarimFirestoreSchema.COL_FORMULAS, SarimJsonArray().apply {
      (formulaCfg["formulas"] as? List<*>).orEmpty().forEach { f -> (f as? Map<*, *>)?.let { put(SarimJsonObject(it)) } }
    })
    listOf("defaults", "costs", "adjustment", "tracking").forEach { k ->
      root.put(k, SarimJsonObject((formulaCfg[k] as? Map<*, *>) ?: emptyMap<String, Any?>()))
    }

    root.put(SarimFirestoreSchema.COL_FACTORY, SarimJsonArray().apply {
      dao.getAllFactoryBatches().filter { !it.isDeleted }.forEach { put(SarimJsonObject(SarimFirestoreSchema.factoryBatchToMap(it))) }
    })

    root.put(SarimFirestoreSchema.COL_PRODUCTION, SarimJsonArray().apply {
      dao.getAllProductionEntries().filter { !it.isDeleted }.forEach { put(SarimJsonObject(SarimFirestoreSchema.productionToMap(it))) }
      dao.getAllStockTransfers().filter { !it.isDeleted }.forEach { tr ->
        val (_, singleMap) = SarimFirestoreSchema.stockTransferToSingleMap(tr)
        put(SarimJsonObject(singleMap))
      }
    })

    val allCust = dao.getAllCustomers().filter { !it.isDeleted }
    root.put(SarimFirestoreSchema.COL_CUSTOMERS, SarimJsonArray().apply {
      allCust.filter { !it.isRepCustomer }.forEach { put(SarimJsonObject(SarimFirestoreSchema.customerToMap(it))) }
    })
    root.put(SarimFirestoreSchema.COL_CLIENTS, SarimJsonArray().apply {
      allCust.filter { it.isRepCustomer }.forEach { put(SarimJsonObject(SarimFirestoreSchema.customerToMap(it))) }
    })

    val allSales = dao.getAllSales().filter { !it.isDeleted }
    root.put(SarimFirestoreSchema.COL_SALES, SarimJsonArray().apply {
      allSales.filter { !it.isRepSale }.forEach { put(SarimJsonObject(SarimFirestoreSchema.saleToMap(it))) }
    })
    root.put(SarimFirestoreSchema.COL_REP, SarimJsonArray().apply {
      allSales.filter { it.isRepSale }.forEach { put(SarimJsonObject(SarimFirestoreSchema.saleToMap(it))) }
    })

    root.put(SarimFirestoreSchema.COL_ENTITIES, SarimJsonArray().apply {
      dao.getAllPaymentEntities().filter { !it.isDeleted }.forEach { put(SarimJsonObject(SarimFirestoreSchema.entityToMap(it))) }
    })
    root.put(SarimFirestoreSchema.COL_TRANSACTIONS, SarimJsonArray().apply {
      dao.getAllPaymentTransactions().filter { !it.isDeleted && !it.isMaterialSale }.forEach { put(SarimJsonObject(SarimFirestoreSchema.transactionToMap(it))) }
      dao.getAllPaymentTransfers().filter { !it.isDeleted }.forEach { tr ->
        val (_, singleMap) = SarimFirestoreSchema.paymentTransferToSingleMap(tr)
        put(SarimJsonObject(singleMap))
      }
    })
    root.put(SarimFirestoreSchema.COL_EXPENSES, SarimJsonArray().apply {
      dao.getAllExpenses().filter { !it.isDeleted }.forEach { put(SarimJsonObject(SarimFirestoreSchema.expenseToMap(it))) }
    })
    root.put(SarimFirestoreSchema.COL_RETURNS, SarimJsonArray().apply {
      dao.getAllReturns().filter { !it.isDeleted }.forEach { put(SarimJsonObject(SarimFirestoreSchema.returnLogToMap(it))) }
    })
    root.put(SarimFirestoreSchema.COL_CALCULATOR, SarimJsonArray().apply {
      dao.getAllSettlements().filter { !it.isDeleted }.forEach { put(SarimJsonObject(SarimFirestoreSchema.settlementToMap(it))) }
    })

    val ledgerRows = dao.getAllDailyLedger().filter { !it.isDeleted }
    root.put(SarimFirestoreSchema.COL_DAILY_LEDGER, SarimJsonArray().apply {
      ledgerRows.forEach { l ->
        put(SarimJsonObject().apply {
          put("id", l.id); put("date", l.dateStr); put("dateEpoch", l.dateEpoch)
          put("type", l.type); put("amount", l.amount); put("mode", l.mode)
          put("toMode", l.toMode); put("party", l.party); put("ref", l.refNo)
          put("note", l.note); put("category", l.category); put("scope", l.scope)
          put("sourceType", l.sourceType); put("sourceId", l.sourceId)
          JsonCodecs.decodeLedgerLink(l.linkJson)?.takeIf { it.isNotEmpty() }?.let { put("link", SarimJsonObject(it)) }
          put("timestamp", l.dateEpoch); put("createdAt", l.createdAt); put("updatedAt", l.updatedAt)
        })
      }
    })
    // Legacy v1 compatibility key
    root.put("ledger", root.getJSONArray(SarimFirestoreSchema.COL_DAILY_LEDGER))

    // Aux backup fields: category lists, rep names and the (device-local) photo maps.
    for (k in BACKUP_STRING_LISTS) {
      root.put(
        k,
        SarimJsonArray(
          JsonCodecs.decodeNamedStrings(
            dao.getKvByUserKey(k)?.value ?: "[]",
            excludeCashFlowTypes = (k == SarimFirestoreSchema.COL_CATEGORIES),
          )
        ),
      )
    }
    val photosObj = SarimJsonObject()
    val photoStampsObj = SarimJsonObject()
    dao.getAllActivePhotos().forEach { ph ->
      if (ph.photoKey.isNotBlank() && !ph.data.isNullOrBlank()) {
        photosObj.put(ph.photoKey, ph.data)
        photoStampsObj.put(ph.photoKey, ph.updatedAt)
      }
    }
    root.put("photos", photosObj)
    root.put("photostamps", photoStampsObj)

    root.put(SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS, SarimJsonArray().apply {
      dao.getAllDistributions().filter { !it.isDeleted }.forEach { put(SarimJsonObject(SarimFirestoreSchema.distributionToMap(it))) }
    })

    return root.toString(2)
  }

  private val BACKUP_CATEGORY_KEYS = listOf("categories", "field_expense_categories", "commission_categories")
  private val BACKUP_STRING_LISTS = BACKUP_CATEGORY_KEYS + "reps"

  private fun jsonStrings(arr: SarimJsonArray, excludeCashFlowTypes: Boolean = false): List<String> {
    val rawItems = (0 until arr.length()).map { idx ->
      when (val v = arr.opt(idx)) {
        is SarimJsonObject -> SarimFirestoreSchema.jsonObjectToMap(v)
        else -> v
      }
    }
    return JsonCodecs.extractNamedStrings(rawItems, excludeCashFlowTypes = excludeCashFlowTypes)
  }

  /** Union of the stored list and [incoming] (case-insensitive), flagged for sync like any local edit. */
  private suspend fun mergeKvStrings(userKey: String, incoming: List<String>) {
    val excludeCashFlow = userKey == SarimFirestoreSchema.COL_CATEGORIES
    val existing = dao.getKvByUserKey(userKey)
    val localRaw = JsonCodecs.decodeStrings(existing?.value ?: "[]")
    val local = JsonCodecs.decodeNamedStrings(existing?.value ?: "[]", excludeCashFlowTypes = excludeCashFlow)
    val merged = JsonCodecs.extractNamedStrings(local + incoming, excludeCashFlowTypes = excludeCashFlow)
    if (merged == localRaw) return
    val now = epochMillis()
    dao.upsertKv(
      KvStoreEntity(
        fullKey = userKey, userKey = userKey, collection = SarimFirestoreSchema.COL_SETTINGS.takeIf { userKey == "reps" } ?: userKey,
        rowType = "settings", value = JsonCodecs.encodeStrings(merged), ts = now, createdAt = existing?.createdAt ?: now,
      )
    )
    dao.upsertKv(KvStoreEntity(fullKey = "${userKey}_timestamp", userKey = "${userKey}_timestamp", collection = userKey, rowType = "meta", value = now.toString(), ts = now, createdAt = now))
    dao.upsertKv(KvStoreEntity(fullKey = "${userKey}_dirty", userKey = "${userKey}_dirty", collection = userKey, rowType = "meta", value = "1", ts = now, createdAt = now))
  }

  /** Replace stored list (case-insensitive dedup) for year-close restore parity. */
  suspend fun replaceKvStringList(userKey: String, incoming: List<String>) {
    val excludeCashFlow = userKey == SarimFirestoreSchema.COL_CATEGORIES
    val existing = dao.getKvByUserKey(userKey)
    val next = JsonCodecs.extractNamedStrings(incoming, excludeCashFlowTypes = excludeCashFlow)
    val now = epochMillis()
    dao.upsertKv(
      KvStoreEntity(
        fullKey = userKey,
        userKey = userKey,
        collection = if (userKey == "reps") SarimFirestoreSchema.COL_SETTINGS else userKey,
        rowType = "settings",
        value = JsonCodecs.encodeStrings(next),
        ts = now,
        createdAt = existing?.createdAt ?: now,
      )
    )
    dao.upsertKv(KvStoreEntity(fullKey = "${userKey}_timestamp", userKey = "${userKey}_timestamp", collection = userKey, rowType = "meta", value = now.toString(), ts = now, createdAt = now))
    dao.upsertKv(KvStoreEntity(fullKey = "${userKey}_dirty", userKey = "${userKey}_dirty", collection = userKey, rowType = "meta", value = "1", ts = now, createdAt = now))
  }

  /** Merge backup `photos` & `photostamps` into Room so backup/restore preserves transaction photos. */
  suspend fun mergeBackupPhotos(
    root: SarimJsonObject,
    markPending: Boolean = true,
    respectTombstones: Boolean = true,
  ): Int {
    val photosObj = root.optJSONObject("photos") ?: return 0
    val stampsObj = root.optJSONObject("photostamps")
    val existing = dao.getAllPhotos().associateBy { it.photoKey }
    val tombstones = if (respectTombstones) getTombstoneKeySet() else emptySet()
    val now = epochMillis()
    var count = 0
    val restoredPhotoPairs = mutableListOf<Pair<String, String>>()
    val keys = photosObj.keys()
    while (keys.hasNext()) {
      val k = keys.next()
      val data = photosObj.optString(k, "")
      if (k.isBlank() || data.isBlank()) continue
      val docId = SarimFirestoreSchema.photoDocId(k)
      if (respectTombstones && isTombstoned(tombstones, SarimFirestoreSchema.COL_PHOTOS, docId)) continue
      val stamp = stampsObj?.optLong(k, now)?.takeIf { it > 0L } ?: now
      val cur = existing[k]
      if (respectTombstones && cur != null && cur.deleted) continue
      if (cur == null || (!respectTombstones && cur.deleted) || stamp >= cur.updatedAt) {
        dao.upsertPhoto(
          PhotoRecordEntity(
            photoKey = k,
            docId = docId,
            data = data,
            deleted = false,
            updatedAt = stamp,
            syncPending = markPending,
          )
        )
        restoredPhotoPairs += SarimFirestoreSchema.COL_PHOTOS to docId
        count++
      }
    }
    if (restoredPhotoPairs.isNotEmpty()) {
      RecycleBinStateHelper.clearRecycleStateForUpsert(
        dao = dao,
        safeReader = safeReader,
        collectionAndDocIds = restoredPhotoPairs,
        enqueueCloudDeletionDelete = markPending,
        now = now,
      )
    }
    return count
  }

  /**
   * One `savedCalcs[]` record -> [SavedMixCalcEntity]. With [onlyIfNewer] an existing local calc is
   * kept unless the backup copy is newer.
   */
  private suspend fun upsertSavedCalc(
    sc: Map<*, *>,
    formulaId: String,
    formulaName: String,
    onlyIfNewer: Boolean,
    respectTombstones: Boolean = false,
    tombstones: Set<String> = emptySet(),
    markPending: Boolean = true,
  ): Boolean {
    val remote = LinkedHashMap<String, Any?>(sc.entries.associate { it.key.toString() to it.value })
    val scId = SarimFirestoreSchema.str(remote["id"]).trim()
    val scName = SarimFirestoreSchema.str(remote["name"]).trim()
    if (scId.isBlank() || scName.isBlank()) return false
    if (SarimFirestoreSchema.bool(remote["isDeleted"])) return false
    if (respectTombstones && isTombstoned(tombstones, SarimFirestoreSchema.COL_FORMULAS, scId)) return false
    if (onlyIfNewer || respectTombstones) {
      val existing = dao.getAllMixCalcs().firstOrNull { it.id == scId }
      if (existing != null && existing.isDeleted && respectTombstones) return false
      if (onlyIfNewer) {
        val incomingTs = SarimFirestoreSchema.parseEpoch(remote["updatedAt"] ?: remote["createdAt"] ?: 0L)
        if (existing != null && !existing.isDeleted && incomingTs <= existing.updatedAt) return false
      }
    }
    val kindRaw = SarimFirestoreSchema.str(remote["kind"])
    val isFix = kindRaw == "fix" || kindRaw == SarimMixCalcRecords.KIND_FIX
    remote["kind"] = if (isFix) "fix" else "batch"
    if (isFix && remote["remaining"] == null) remote["remaining"] = remote["inputValue"]
    if (!isFix && remote["totalWeight"] == null) remote["totalWeight"] = remote["inputValue"]
    dao.upsertMixCalc(
      SavedMixCalcEntity(
        id = scId,
        kind = if (isFix) SarimMixCalcRecords.KIND_FIX else SarimMixCalcRecords.KIND_BATCH,
        name = scName,
        formulaId = formulaId,
        formulaName = formulaName,
        unit = SarimFirestoreSchema.str(remote["unit"]).ifBlank { if (isFix) "g" else "kg" },
        mode = if (isFix) "CORRECTION" else SarimFormulaEngine.normalizeMode(SarimFirestoreSchema.str(remote["mode"])),
        inputValue = SarimMixCalcRecords.inputValueOf(remote),
        summaryText = SarimFirestoreSchema.str(remote["summaryText"]),
        detailsJson = SarimMixCalcRecords.detailsJsonOf(remote),
        syncPending = markPending,
        createdAt = SarimFirestoreSchema.parseEpoch(remote["createdAt"] ?: epochMillis()),
        updatedAt = SarimFirestoreSchema.parseEpoch(remote["updatedAt"] ?: epochMillis()),
      )
    )
    RecycleBinStateHelper.clearRecycleStateForUpsert(
      dao = dao,
      safeReader = safeReader,
      collectionAndDocIds = listOf(SarimFirestoreSchema.COL_FORMULAS to scId),
      enqueueCloudDeletionDelete = markPending,
    )
    return true
  }

  /** Merge-restore for formulas this device already has: add/refresh their saved calculations. */
  suspend fun mergeSavedCalcs(
    formulaId: String,
    formulaName: String,
    calcs: List<*>,
    respectTombstones: Boolean = true,
  ): Int {
    val tombstones = if (respectTombstones) getTombstoneKeySet() else emptySet()
    return calcs.count {
      (it as? Map<*, *>)?.let { m ->
        upsertSavedCalc(m, formulaId, formulaName, onlyIfNewer = true, respectTombstones = respectTombstones, tombstones = tombstones)
      } == true
    }
  }

  /**
   * The backup restores `costs` / `adjustment` / `tracking` from the backup. Android keeps those values on the
   * formula itself, so apply them to formulas that already exist here.
   */
  suspend fun applyFactoryFeeds(root: SarimJsonObject): Int {
    val costs = root.optJSONObject("costs"); val adj = root.optJSONObject("adjustment"); val tracking = root.optJSONObject("tracking")
    if (costs == null && adj == null && tracking == null) return 0
    val now = epochMillis()
    var changed = 0
    val reconciledIds = mutableListOf<Pair<String, String>>()
    dao.getAllFormulas().filter { !it.isDeleted }.forEach { f ->
      var next = f
      if (costs != null && costs.has(f.id)) next = next.copy(additionalCostPerUnit = costs.optDouble(f.id, f.additionalCostPerUnit))
      if (adj != null && adj.has(f.id)) next = next.copy(costAdjustmentFactor = adj.optDouble(f.id, f.costAdjustmentFactor))
      tracking?.optJSONObject(f.id)?.let { t ->
        next = next.copy(unitsAvailable = t.optDouble("available", f.unitsAvailable), unitsUsed = t.optDouble("consumed", t.optDouble("used", f.unitsUsed)))
      }
      if (next != f) {
        dao.upsertFormula(next.copy(syncPending = true, updatedAt = now))
        reconciledIds += SarimFirestoreSchema.COL_FORMULAS to f.id
        changed++
      }
    }
    if (reconciledIds.isNotEmpty()) {
      RecycleBinStateHelper.clearRecycleStateForUpsert(
        dao = dao,
        safeReader = safeReader,
        collectionAndDocIds = reconciledIds,
        enqueueCloudDeletionDelete = true,
        now = now,
      )
    }
    return changed
  }

  suspend fun restoreBackupJson(
    raw: String,
    markPending: Boolean = true,
    respectTombstones: Boolean = false,
  ): Result<Int> {
    return try {
      val root = SarimJsonObject(raw)
      val tombstones = if (respectTombstones) getTombstoneKeySet() else emptySet()
      fun isBlockedByTombstone(col: String, id: String): Boolean =
        respectTombstones && id.isNotBlank() && isTombstoned(tombstones, col, id)
      var restoredCount = 0
      val restoredRecyclePairs = mutableListOf<Pair<String, String>>()

      // Stores (v1 storeKey/salePricePerKg OR key/salePrice)
      SarimFirestorePullMappers.jsonObjectToMapList(root.optJSONArray(SarimFirestoreSchema.COL_STORES)).forEach { m ->
        if (SarimFirestoreSchema.bool(m["isDeleted"])) return@forEach
        SarimFirestorePullMappers.mapToStore(m)?.let { s ->
          if (!s.isDeleted && !isBlockedByTombstone(SarimFirestoreSchema.COL_STORES, s.storeKey)) {
            dao.upsertStore(s.copy(syncPending = markPending))
            restoredRecyclePairs += SarimFirestoreSchema.COL_STORES to s.storeKey
            restoredCount++
          }
        }
      }

      // Raw material distributions (stock/receivable effects are already in the restored materials/entities).
      SarimFirestorePullMappers.jsonObjectToMapList(root.optJSONArray(SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS)).forEach { m ->
        if (SarimFirestoreSchema.bool(m["isDeleted"])) return@forEach
        val id = SarimFirestoreSchema.str(m["id"]).ifBlank { SarimUuid.generateUUID("dst") }
        if (isBlockedByTombstone(SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS, id)) return@forEach
        SarimFirestorePullMappers.mapToDistribution(id, m)?.let {
          if (!it.isDeleted) {
            dao.upsertDistribution(it.copy(syncPending = markPending))
            restoredRecyclePairs += SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS to it.id
            restoredCount++
          }
        }
      }

      // Inventory (remote) + fallback legacy materials (v1)
      val invArr = root.optJSONArray(SarimFirestoreSchema.COL_INVENTORY)
      if (invArr != null) {
        SarimFirestorePullMappers.jsonObjectToMapList(invArr).forEach { m ->
          if (SarimFirestoreSchema.bool(m["isDeleted"])) return@forEach
          val isLot = SarimFirestoreSchema.bool(m["isPurchaseLot"])
          val id = SarimFirestoreSchema.str(m["id"]).ifBlank {
            SarimUuid.generateUUID(if (isLot) SarimUuid.PREFIX_LOT else SarimUuid.PREFIX_MAT)
          }
          if (isBlockedByTombstone(SarimFirestoreSchema.COL_INVENTORY, id)) return@forEach
          if (isLot) {
            SarimFirestorePullMappers.mapToPurchaseLot(id, m)?.let {
              if (!it.isDeleted) {
                dao.upsertPurchase(it.copy(syncPending = markPending))
                restoredRecyclePairs += SarimFirestoreSchema.COL_INVENTORY to it.id
                restoredCount++
              }
            }
          } else {
            SarimFirestorePullMappers.mapToMaterial(id, m)?.let {
              if (!it.isDeleted) {
                dao.upsertRawMaterial(it.copy(syncPending = markPending))
                restoredRecyclePairs += SarimFirestoreSchema.COL_INVENTORY to it.id
                restoredCount++
              }
            }
          }
        }
      } else {
        root.optJSONArray("materials")?.let { matsArr ->
          for (i in 0 until matsArr.length()) {
            val o = matsArr.getJSONObject(i)
            if (o.optBoolean("isDeleted", false)) continue
            val id = o.optString("id").ifBlank { SarimUuid.generateUUID(SarimUuid.PREFIX_MAT) }
            if (isBlockedByTombstone(SarimFirestoreSchema.COL_INVENTORY, id)) continue
            dao.upsertRawMaterial(
              RawMaterialEntity(
                id = id,
                name = o.getString("name"),
                unitName = o.optString("unitName", "kg"),
                conversionFactorKg = o.optDouble("conversionFactorKg", 1.0),
                stockKg = o.optDouble("stockKg", 0.0),
                collectedKg = o.optDouble("collectedKg", 0.0),
                avgCostPerKg = o.optDouble("avgCostPerKg", 0.0),
                pendingSupplierAmount = o.optDouble("pendingSupplierAmount", 0.0),
                syncPending = markPending,
              )
            )
            restoredRecyclePairs += SarimFirestoreSchema.COL_INVENTORY to id
            restoredCount++
          }
        }
      }

      // Formulas
      root.optJSONArray(SarimFirestoreSchema.COL_FORMULAS)?.let { formArr ->
        val nowRestore = epochMillis()
        val defaultsObj = root.optJSONObject("defaults")
        val trackingObj = root.optJSONObject("tracking")
        val costsObj = root.optJSONObject("costs")
        val adjObj = root.optJSONObject("adjustment")
        for (i in 0 until formArr.length()) {
          val o = formArr.getJSONObject(i)
          if (o.optBoolean("isDeleted", false)) continue
          val id = o.optString("id").ifBlank { SarimUuid.generateUUID(SarimUuid.PREFIX_FORMULA) }
          if (isBlockedByTombstone(SarimFirestoreSchema.COL_FORMULAS, id)) continue
          val name = o.getString("name")
          val objMap = SarimFirestoreSchema.jsonObjectToMap(o)
          val ingJson = when {
            o.has("ingredientsJson") -> o.optString("ingredientsJson", "[]")
            o.has("ingredients") -> JsonCodecs.encodeIngredients(
              SarimFirestoreSchema.mapIngredientsFromRemote(objMap["ingredients"])
            )
            else -> "[]"
          }.let { primary ->
            if (JsonCodecs.decodeIngredients(primary).isNotEmpty()) {
              primary
            } else {
              val defList = defaultsObj?.let { SarimFirestoreSchema.jsonObjectToMap(it)[id] }
              val fallback = SarimFirestoreSchema.mapIngredientsFromRemote(defList)
              if (fallback.isNotEmpty()) JsonCodecs.encodeIngredients(fallback) else primary
            }
          }
          val tr = trackingObj?.optJSONObject(id)
          val restoredFormula = FormulaEntity(
            id = id,
            name = name.trim().uppercase(),
            additionalCostPerUnit = o.optDouble("additionalCostPerUnit", o.optDouble("additionalCost", costsObj?.optDouble(id, 0.0) ?: 0.0)),
            costAdjustmentFactor = o.optDouble("costAdjustmentFactor", o.optDouble("factor", adjObj?.optDouble(id, 1.0) ?: 1.0)),
            ingredientsJson = ingJson,
            // Units available / used in the separate `tracking` map.
            unitsAvailable = if (o.has("unitsAvailable")) o.optDouble("unitsAvailable", 0.0) else tr?.optDouble("available", 0.0) ?: 0.0,
            unitsUsed = if (o.has("unitsUsed")) o.optDouble("unitsUsed", 0.0) else tr?.optDouble("consumed", tr.optDouble("used", 0.0)) ?: 0.0,
            syncPending = markPending,
          )
          dao.upsertFormula(restoredFormula)
          restoredRecyclePairs += SarimFirestoreSchema.COL_FORMULAS to restoredFormula.id
          val normName = SarimSeedHelper.normalizeFormulaName(restoredFormula.name)
          dao.getAllFormulas()
            .filter {
              !it.isDeleted &&
                it.id != restoredFormula.id &&
                SarimSeedHelper.normalizeFormulaName(it.name) == normName &&
                (it.id in SarimSeedHelper.BUILTIN_SEED_FORMULA_IDS ||
                  JsonCodecs.decodeIngredients(it.ingredientsJson).isEmpty())
            }
            .forEach { dupSeed ->
              migrateFormulaReferences(dupSeed.id, restoredFormula, nowRestore, markMigratedPending = markPending)
              dao.hardDeleteFormula(dupSeed.id)
            }
          (objMap["savedCalcs"] as? List<*>).orEmpty().forEach { rawCal ->
            (rawCal as? Map<*, *>)?.let { sc ->
              if (!SarimFirestoreSchema.bool(sc["isDeleted"])) {
                upsertSavedCalc(
                  sc,
                  id,
                  restoredFormula.name,
                  onlyIfNewer = false,
                  respectTombstones = respectTombstones,
                  tombstones = tombstones,
                  markPending = markPending,
                )
              }
            }
          }
          restoredCount++
        }
      }

      // Factory batches
      SarimFirestorePullMappers.jsonObjectToMapList(root.optJSONArray(SarimFirestoreSchema.COL_FACTORY)).forEach { m ->
        if (SarimFirestoreSchema.bool(m["isDeleted"])) return@forEach
        val id = SarimFirestoreSchema.str(m["id"]).ifBlank { SarimUuid.generateUUID(SarimUuid.PREFIX_FPROD) }
        if (isBlockedByTombstone(SarimFirestoreSchema.COL_FACTORY, id)) return@forEach
        SarimFirestorePullMappers.mapToFactoryBatch(id, m)?.let {
          if (!it.isDeleted) {
            dao.upsertFactoryBatch(it.copy(syncPending = markPending))
            restoredRecyclePairs += SarimFirestoreSchema.COL_FACTORY to it.id
            restoredCount++
          }
        }
      }

      // Production & stock transfers
      val prodDocs = SarimFirestorePullMappers.jsonObjectToMapList(root.optJSONArray(SarimFirestoreSchema.COL_PRODUCTION))
        .filter { !SarimFirestoreSchema.bool(it["isDeleted"]) }
        .map { m -> (SarimFirestoreSchema.str(m["id"]).ifBlank { SarimUuid.generateUUID(SarimUuid.PREFIX_PROD) }) to m }
        .filter { (id, _) -> !isBlockedByTombstone(SarimFirestoreSchema.COL_PRODUCTION, id) }
      prodDocs.forEach { (id, m) ->
        SarimFirestoreSchema.mapToProduction(id, m)?.let {
          if (!it.isDeleted) {
            dao.upsertProductionEntry(it.copy(syncPending = markPending))
            restoredRecyclePairs += SarimFirestoreSchema.COL_PRODUCTION to it.id
            restoredCount++
          }
        }
      }
      @Suppress("UNCHECKED_CAST")
      SarimFirestorePullMappers.reconstructStockTransfers(prodDocs as List<Pair<String, Map<String, Any>>>).forEach {
        if (!it.isDeleted &&
          !isBlockedByTombstone(SarimFirestoreSchema.COL_PRODUCTION, it.id) &&
          !isBlockedByTombstone(SarimFirestoreSchema.COL_PRODUCTION, it.outDocId) &&
          !isBlockedByTombstone(SarimFirestoreSchema.COL_PRODUCTION, it.inDocId)
        ) {
          dao.upsertStockTransfer(it.copy(syncPending = markPending))
          restoredRecyclePairs += SarimFirestoreSchema.COL_PRODUCTION to it.id
          restoredRecyclePairs += SarimFirestoreSchema.COL_PRODUCTION to it.outDocId
          restoredRecyclePairs += SarimFirestoreSchema.COL_PRODUCTION to it.inDocId
          restoredCount++
        }
      }

      // Customers & Clients
      SarimFirestorePullMappers.jsonObjectToMapList(root.optJSONArray(SarimFirestoreSchema.COL_CUSTOMERS)).forEach { m ->
        if (SarimFirestoreSchema.bool(m["isDeleted"])) return@forEach
        val id = SarimFirestoreSchema.str(m["id"]).ifBlank { SarimUuid.generateUUID(SarimUuid.PREFIX_CUST) }
        val isRep = SarimFirestoreSchema.bool(m["isRepCustomer"])
        val custCol = if (isRep) SarimFirestoreSchema.COL_CLIENTS else SarimFirestoreSchema.COL_CUSTOMERS
        if (isBlockedByTombstone(custCol, id)) return@forEach
        SarimFirestoreSchema.mapToCustomer(id, m, isRepCustomer = isRep)?.let {
          if (!it.isDeleted) {
            dao.upsertCustomer(it.copy(syncPending = markPending))
            restoredRecyclePairs += custCol to it.id
            restoredCount++
          }
        }
      }
      SarimFirestorePullMappers.jsonObjectToMapList(root.optJSONArray(SarimFirestoreSchema.COL_CLIENTS)).forEach { m ->
        if (SarimFirestoreSchema.bool(m["isDeleted"])) return@forEach
        val id = SarimFirestoreSchema.str(m["id"]).ifBlank { SarimUuid.generateUUID(SarimUuid.PREFIX_REP_CUST) }
        if (isBlockedByTombstone(SarimFirestoreSchema.COL_CLIENTS, id)) return@forEach
        SarimFirestoreSchema.mapToCustomer(id, m, isRepCustomer = true)?.let {
          if (!it.isDeleted) {
            dao.upsertCustomer(it.copy(syncPending = markPending))
            restoredRecyclePairs += SarimFirestoreSchema.COL_CLIENTS to it.id
            restoredCount++
          }
        }
      }

      // Sales & Rep
      SarimFirestorePullMappers.jsonObjectToMapList(root.optJSONArray(SarimFirestoreSchema.COL_SALES)).forEach { m ->
        if (SarimFirestoreSchema.bool(m["isDeleted"])) return@forEach
        val id = SarimFirestoreSchema.str(m["id"]).ifBlank { SarimUuid.generateUUID(SarimUuid.PREFIX_SALE) }
        if (isBlockedByTombstone(SarimFirestoreSchema.COL_SALES, id)) return@forEach
        SarimFirestoreSchema.mapToSale(id, m, isRep = false)?.let {
          if (!it.isDeleted) {
            dao.upsertSale(it.copy(syncPending = markPending))
            restoredRecyclePairs += SarimFirestoreSchema.COL_SALES to it.id
            restoredCount++
          }
        }
      }
      SarimFirestorePullMappers.jsonObjectToMapList(root.optJSONArray(SarimFirestoreSchema.COL_REP)).forEach { m ->
        if (SarimFirestoreSchema.bool(m["isDeleted"])) return@forEach
        val id = SarimFirestoreSchema.str(m["id"]).ifBlank { SarimUuid.generateUUID(SarimUuid.PREFIX_SALE) }
        if (isBlockedByTombstone(SarimFirestoreSchema.COL_REP, id)) return@forEach
        SarimFirestoreSchema.mapToSale(id, m, isRep = true)?.let {
          if (!it.isDeleted) {
            dao.upsertSale(it.copy(syncPending = markPending))
            restoredRecyclePairs += SarimFirestoreSchema.COL_REP to it.id
            restoredCount++
          }
        }
      }

      // Entities, Transactions, Expenses, Returns, Calculator
      SarimFirestorePullMappers.jsonObjectToMapList(root.optJSONArray(SarimFirestoreSchema.COL_ENTITIES)).forEach { m ->
        if (SarimFirestoreSchema.bool(m["isDeleted"])) return@forEach
        val id = SarimFirestoreSchema.str(m["id"]).ifBlank { SarimUuid.generateUUID(SarimUuid.PREFIX_ENT) }
        if (isBlockedByTombstone(SarimFirestoreSchema.COL_ENTITIES, id)) return@forEach
        SarimFirestoreSchema.mapToEntity(id, m)?.let {
          if (!it.isDeleted) {
            dao.upsertPaymentEntity(it.copy(syncPending = markPending))
            restoredRecyclePairs += SarimFirestoreSchema.COL_ENTITIES to it.id
            restoredCount++
          }
        }
      }
      val txDocs = SarimFirestorePullMappers.jsonObjectToMapList(root.optJSONArray(SarimFirestoreSchema.COL_TRANSACTIONS))
        .filter { !SarimFirestoreSchema.bool(it["isDeleted"]) }
        .map { m -> (SarimFirestoreSchema.str(m["id"]).ifBlank { SarimUuid.generateUUID(SarimUuid.PREFIX_PAY) }) to m }
        .filter { (id, _) -> !isBlockedByTombstone(SarimFirestoreSchema.COL_TRANSACTIONS, id) }
      txDocs.forEach { (id, m) ->
        SarimFirestoreSchema.mapToTransaction(id, m)?.let {
          if (!it.isDeleted) {
            dao.upsertPaymentTransaction(it.copy(syncPending = markPending))
            restoredRecyclePairs += SarimFirestoreSchema.COL_TRANSACTIONS to it.id
            restoredCount++
          }
        }
      }
      @Suppress("UNCHECKED_CAST")
      SarimFirestorePullMappers.reconstructPaymentTransfers(txDocs as List<Pair<String, Map<String, Any>>>).forEach {
        if (!it.isDeleted &&
          !isBlockedByTombstone(SarimFirestoreSchema.COL_TRANSACTIONS, it.id) &&
          !isBlockedByTombstone(SarimFirestoreSchema.COL_TRANSACTIONS, it.outDocId) &&
          !isBlockedByTombstone(SarimFirestoreSchema.COL_TRANSACTIONS, it.inDocId)
        ) {
          dao.upsertPaymentTransfer(it.copy(syncPending = markPending))
          restoredRecyclePairs += SarimFirestoreSchema.COL_TRANSACTIONS to it.id
          restoredRecyclePairs += SarimFirestoreSchema.COL_TRANSACTIONS to it.outDocId
          restoredRecyclePairs += SarimFirestoreSchema.COL_TRANSACTIONS to it.inDocId
          restoredCount++
        }
      }
      SarimFirestorePullMappers.jsonObjectToMapList(root.optJSONArray(SarimFirestoreSchema.COL_EXPENSES)).forEach { m ->
        if (SarimFirestoreSchema.bool(m["isDeleted"])) return@forEach
        val id = SarimFirestoreSchema.str(m["id"]).ifBlank { SarimUuid.generateUUID(SarimUuid.PREFIX_EXP) }
        if (isBlockedByTombstone(SarimFirestoreSchema.COL_EXPENSES, id)) return@forEach
        SarimFirestoreSchema.mapToExpense(id, m)?.let {
          if (!it.isDeleted) {
            dao.upsertExpense(it.copy(syncPending = markPending))
            restoredRecyclePairs += SarimFirestoreSchema.COL_EXPENSES to it.id
            restoredCount++
          }
        }
      }
      SarimFirestorePullMappers.jsonObjectToMapList(root.optJSONArray(SarimFirestoreSchema.COL_RETURNS)).forEach { m ->
        if (SarimFirestoreSchema.bool(m["isDeleted"])) return@forEach
        val id = SarimFirestoreSchema.str(m["id"]).ifBlank { SarimUuid.generateUUID(SarimUuid.PREFIX_RETLOG) }
        if (isBlockedByTombstone(SarimFirestoreSchema.COL_RETURNS, id)) return@forEach
        SarimFirestorePullMappers.mapToReturnLog(id, m)?.let {
          if (!it.isDeleted) {
            dao.upsertReturnLog(it.copy(syncPending = markPending))
            restoredRecyclePairs += SarimFirestoreSchema.COL_RETURNS to it.id
            restoredCount++
          }
        }
      }
      SarimFirestorePullMappers.jsonObjectToMapList(root.optJSONArray(SarimFirestoreSchema.COL_CALCULATOR)).forEach { m ->
        if (SarimFirestoreSchema.bool(m["isDeleted"])) return@forEach
        val id = SarimFirestoreSchema.str(m["id"]).ifBlank { SarimUuid.generateUUID(SarimUuid.PREFIX_CALC) }
        if (isBlockedByTombstone(SarimFirestoreSchema.COL_CALCULATOR, id)) return@forEach
        SarimFirestorePullMappers.mapToSettlement(id, m)?.let {
          if (!it.isDeleted) {
            dao.upsertSettlement(it.copy(syncPending = markPending))
            restoredRecyclePairs += SarimFirestoreSchema.COL_CALCULATOR to it.id
            restoredCount++
          }
        }
      }

      // Daily Ledger (v2 `daily_ledger` or v1 `ledger`)
      val ledgerArr = root.optJSONArray(SarimFirestoreSchema.COL_DAILY_LEDGER) ?: root.optJSONArray("ledger")
      SarimFirestorePullMappers.jsonObjectToMapList(ledgerArr).forEach { m ->
        if (SarimFirestoreSchema.bool(m["isDeleted"])) return@forEach
        SarimFirestorePullMappers.mapToDailyLedger(m)?.let {
          if (!it.isDeleted && !isBlockedByTombstone(SarimFirestoreSchema.COL_DAILY_LEDGER, it.id)) {
            dao.upsertLedgerEntry(it.copy(syncPending = markPending))
            restoredRecyclePairs += SarimFirestoreSchema.COL_DAILY_LEDGER to it.id
            restoredCount++
          }
        }
      }

      if (restoredRecyclePairs.isNotEmpty()) {
        RecycleBinStateHelper.clearRecycleStateForUpsert(
          dao = dao,
          safeReader = safeReader,
          collectionAndDocIds = restoredRecyclePairs,
          enqueueCloudDeletionDelete = markPending,
        )
      }

      // Category lists: union with what this device already has.
      for (k in BACKUP_CATEGORY_KEYS) {
        root.optJSONArray(k)?.let { arr -> mergeKvStrings(k, jsonStrings(arr, excludeCashFlowTypes = (k == SarimFirestoreSchema.COL_CATEGORIES))) }
      }
      // Rep names: only filled in when this device has none yet.
      root.optJSONArray("reps")?.let { arr ->
        val incoming = jsonStrings(arr)
        if (incoming.isNotEmpty() && JsonCodecs.decodeNamedStrings(dao.getKvByUserKey("reps")?.value ?: "[]").isEmpty()) {
          mergeKvStrings("reps", incoming)
        }
      }

      healOrphanStoreFormulaLinks()

      Result.success(restoredCount)
    } catch (e: Exception) {
      Result.failure(e)
    }
  }
}
