package com.example.data.repository

import com.example.data.local.KvStoreEntity
import com.example.data.local.MATERIAL_SALE_CATEGORY
import com.example.data.local.PaymentTransferEntity
import com.example.data.local.PhotoRecordEntity
import com.example.data.local.SafeSqliteCacheReader
import com.example.data.local.SarimDao
import com.example.data.local.StockTransferEntity
import com.example.data.remote.SarimFirestorePullMappers
import com.example.data.remote.SarimFirestoreSchema
import com.example.data.remote.SyncRemote
import com.example.data.remote.UuidSyncRegistry
import com.example.platform.SarimJsonObject
import com.example.platform.epochMillis
import com.example.util.SarimFormat
import kotlinx.coroutines.CancellationException

data class LegacyCloudMigrationStatus(
  val done: Boolean,
  val completedAt: Long = 0L,
  val summary: String = "",
)

data class LegacyCloudMigrationReport(
  val splitStockTransfers: Int = 0,
  val splitPaymentTransfers: Int = 0,
  val syntheticPurchaseInvoices: Int = 0,
  val mirrorExpenses: Int = 0,
  val syntheticDistributionRows: Int = 0,
  val duplicateReturnLogs: Int = 0,
  val tabOwnedLedgerRows: Int = 0,
  val photosMigrated: Int = 0,
  val docsCreated: Int = 0,
  val docsUpdated: Int = 0,
  val docsDeleted: Int = 0,
  val alreadyMigrated: Boolean = false,
  val dryRun: Boolean = false,
  val completedAt: Long = 0L,
) {
  val totalLegacyItems: Int
    get() = splitStockTransfers +
      splitPaymentTransfers +
      syntheticPurchaseInvoices +
      mirrorExpenses +
      syntheticDistributionRows +
      duplicateReturnLogs +
      tabOwnedLedgerRows

  val isClean: Boolean
    get() = totalLegacyItems == 0

  fun formatSummary(): String {
    if (alreadyMigrated) {
      val whenText = if (completedAt > 0L) " on ${SarimFormat.formatDate(completedAt)} ${SarimFormat.formatTime(completedAt)}" else ""
      return "One-time legacy cloud migration already completed$whenText."
    }
    if (isClean) {
      return if (dryRun) {
        "Cloud data is already in the single-record format. No legacy items were found."
      } else {
        "No legacy multi-record items were found. Cloud data is already clean and marked complete."
      }
    }
    val lines = buildList {
      if (splitStockTransfers > 0) add("• $splitStockTransfers split stock transfer(s) consolidated to single records")
      if (splitPaymentTransfers > 0) add("• $splitPaymentTransfers split payment transfer(s) consolidated to single records")
      if (syntheticPurchaseInvoices > 0) add("• $syntheticPurchaseInvoices derived purchase invoice(s) removed")
      if (mirrorExpenses > 0) add("• $mirrorExpenses duplicate mirror expense(s) removed")
      if (syntheticDistributionRows > 0) add("• $syntheticDistributionRows derived distribution buyer row(s) moved local-only")
      if (duplicateReturnLogs > 0) add("• $duplicateReturnLogs duplicate calculator return log(s) removed")
      if (tabOwnedLedgerRows > 0) add("• $tabOwnedLedgerRows tab-owned daily ledger row(s) kept local-only")
      if (photosMigrated > 0) add("• $photosMigrated receipt photo link(s) preserved under canonical records")
    }
    val footer = if (dryRun) {
      "\nStandalone expenses, non-lot supplier invoices, and manual ledger entries stay untouched."
    } else {
      "\nCloud updated: $docsCreated created, $docsUpdated updated, $docsDeleted removed."
    }
    return lines.joinToString("\n") + "\n" + footer
  }
}

/**
 * One-time, idempotent migration converting legacy multi-document cloud records into the
 * single-canonical-record sync format.
 *
 * Crash-safety ordering:
 * 1. Canonical single transfer docs and parent unlinks (`expenseId`, `returnLogId`) are written FIRST.
 * 2. Legacy split/mirror/derived docs are deleted ONLY after replacements succeed.
 * 3. Completion is tracked both locally (`kv_store`) and across the workspace (`settings/migrations`).
 */
class SarimLegacyCloudMigration(
  private val dao: SarimDao,
  private val syncManager: SyncRemote,
  private val safeReader: SafeSqliteCacheReader,
  private val uuidRegistry: UuidSyncRegistry,
) {
  companion object {
    const val MIGRATION_KV_KEY = "legacy_single_record_migration_v1"
    const val MIGRATION_DOC_ID = "migrations"
  }

  suspend fun localStatus(): LegacyCloudMigrationStatus? {
    val raw = safeReader.getKvByUserKeyOnce(MIGRATION_KV_KEY)?.value?.takeIf { it.isNotBlank() }
      ?: safeReader.getKvOnce(MIGRATION_KV_KEY)?.value?.takeIf { it.isNotBlank() }
      ?: return null
    return parseStatusJson(raw)
  }

  suspend fun isDone(): Boolean = localStatus()?.done == true

  suspend fun run(
    dryRun: Boolean,
    force: Boolean = false,
    now: Long = epochMillis(),
  ): Result<LegacyCloudMigrationReport> {
    return try {
      if (!force) {
        val local = localStatus()
        if (local?.done == true) {
          return Result.success(
            LegacyCloudMigrationReport(
              alreadyMigrated = true,
              dryRun = dryRun,
              completedAt = local.completedAt,
            )
          )
        }
        val remoteMeta = syncManager.fetchSingletonDoc(SarimFirestoreSchema.COL_SETTINGS, MIGRATION_DOC_ID)
          .getOrNull()
        val remoteStatus = parseStatusMap(remoteMeta?.get(MIGRATION_KV_KEY))
        if (remoteStatus?.done == true) {
          persistLocalMarker(remoteStatus.completedAt.takeIf { it > 0L } ?: now, remoteStatus.summary, emptyMap())
          return Result.success(
            LegacyCloudMigrationReport(
              alreadyMigrated = true,
              dryRun = dryRun,
              completedAt = remoteStatus.completedAt,
            )
          )
        }
      }

      // Fetch all required cloud collections before planning any write.
      val prodDocs = fetchOrThrow(SarimFirestoreSchema.COL_PRODUCTION)
      val txDocs = fetchOrThrow(SarimFirestoreSchema.COL_TRANSACTIONS)
      val expenseDocs = fetchOrThrow(SarimFirestoreSchema.COL_EXPENSES)
      val inventoryDocs = fetchOrThrow(SarimFirestoreSchema.COL_INVENTORY)
      val distDocs = fetchOrThrow(SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS)
      val returnDocs = fetchOrThrow(SarimFirestoreSchema.COL_RETURNS)
      val calcDocs = fetchOrThrow(SarimFirestoreSchema.COL_CALCULATOR)
      val ledgerDoc = syncManager.fetchSingletonDoc(SarimFirestoreSchema.COL_DAILY_LEDGER, "entries").getOrThrow()

      val localActiveLots = dao.getAllPurchases().filter { !it.isDeleted }.map { it.id }
      val activeLotIds = buildSet {
        addAll(localActiveLots)
        inventoryDocs.forEach { (id, m) ->
          if (SarimFirestoreSchema.bool(m["isPurchaseLot"]) && !isInactiveDoc(m)) add(id)
        }
      }

      val localActiveDists = dao.getAllDistributions().filter { !it.isDeleted }.map { it.id }
      val liveDistIds = buildSet {
        addAll(localActiveDists)
        distDocs.forEach { (id, m) ->
          if (!isInactiveDoc(m)) add(id)
        }
      }

      val liveExpenseIds = expenseDocs
        .filter { !isInactiveDoc(it.second) }
        .map { it.first }
        .toSet()

      val liveReturnIds = returnDocs
        .filter { !isInactiveDoc(it.second) }
        .map { it.first }
        .toSet()

      val prodWrites = mutableListOf<Map<String, Any?>>()
      val prodDeletes = linkedSetOf<String>()
      val canonicalStockTransfers = mutableListOf<StockTransferEntity>()
      var splitStockTransfers = 0

      val txWrites = mutableListOf<Map<String, Any?>>()
      val txDeletes = linkedSetOf<String>()
      val canonicalPaymentTransfers = mutableListOf<PaymentTransferEntity>()
      var splitPaymentTransfers = 0

      val calcWrites = mutableListOf<Map<String, Any?>>()
      val expenseDeletes = linkedSetOf<String>()
      val returnDeletes = linkedSetOf<String>()
      val photoCopies = mutableListOf<Pair<String, String>>() // srcKey -> dstKey
      val clearedTxExpenseIds = linkedSetOf<String>()
      val clearedCalcReturnIds = linkedSetOf<String>()

      // 1. Split stock transfers in COL_PRODUCTION
      val stockTransferGroups = prodDocs
        .filter { SarimFirestoreSchema.bool(it.second["isTransfer"]) && !isInactiveDoc(it.second) }
        .groupBy { (docId, m) -> SarimFirestoreSchema.str(m["transferPairId"]).ifBlank { docId } }

      stockTransferGroups.forEach { (pairId, items) ->
        if (pairId.isBlank()) return@forEach
        val existingSingle = items.firstOrNull { isSingleStockTransfer(it.second) }
        if (existingSingle != null) {
          val leftovers = items.filter { it.first != existingSingle.first && isLegacySplitStockTransfer(it.second) }
          if (leftovers.isNotEmpty()) {
            splitStockTransfers++
            leftovers.forEach { prodDeletes += it.first }
          }
        } else {
          val reconstructed = SarimFirestorePullMappers.reconstructStockTransfers(items).firstOrNull()
          if (reconstructed != null) {
            val (singleId, singleMap) = SarimFirestoreSchema.stockTransferToSingleMap(reconstructed)
            val normalized = LinkedHashMap(singleMap).apply {
              put("id", singleId)
              put("syncedAt", SarimFirestoreSchema.isoUtc(now))
            }
            prodWrites += normalized
            canonicalStockTransfers += reconstructed.copy(
              id = singleId,
              outDocId = singleId,
              inDocId = singleId,
              syncPending = false,
            )
            items.forEach { (docId, _) ->
              if (docId != singleId) prodDeletes += docId
            }
            splitStockTransfers++
          }
        }
      }

      // 2. Split payment transfers in COL_TRANSACTIONS
      val paymentTransferGroups = txDocs
        .filter { SarimFirestoreSchema.bool(it.second["isTransfer"]) && !isInactiveDoc(it.second) }
        .groupBy { (docId, m) -> SarimFirestoreSchema.str(m["transferPairId"]).ifBlank { docId } }

      paymentTransferGroups.forEach { (pairId, items) ->
        if (pairId.isBlank()) return@forEach
        val existingSingle = items.firstOrNull { isSinglePaymentTransfer(it.second) }
        if (existingSingle != null) {
          val leftovers = items.filter { it.first != existingSingle.first && !isSinglePaymentTransfer(it.second) }
          if (leftovers.isNotEmpty()) {
            splitPaymentTransfers++
            leftovers.forEach { (docId, _) ->
              txDeletes += docId
              photoCopies += "expense:$docId" to "expense:${existingSingle.first}"
            }
          }
        } else {
          val reconstructed = SarimFirestorePullMappers.reconstructPaymentTransfers(items).firstOrNull()
          if (reconstructed != null) {
            val (singleId, singleMap) = SarimFirestoreSchema.paymentTransferToSingleMap(reconstructed)
            val normalized = LinkedHashMap(singleMap).apply {
              put("id", singleId)
              put("syncedAt", SarimFirestoreSchema.isoUtc(now))
            }
            txWrites += normalized
            canonicalPaymentTransfers += reconstructed.copy(
              id = singleId,
              outDocId = singleId,
              inDocId = singleId,
              syncPending = false,
            )
            items.forEach { (docId, _) ->
              if (docId != singleId) {
                txDeletes += docId
                photoCopies += "expense:$docId" to "expense:$singleId"
              }
            }
            splitPaymentTransfers++
          }
        }
      }

      // Non-transfer active transaction docs
      val activeNonTransferTxs = txDocs.filter {
        !SarimFirestoreSchema.bool(it.second["isTransfer"]) && !isInactiveDoc(it.second)
      }

      // 3. Pure lot-backed synthetic payable PAYMENT_IN invoices
      val syntheticInvoiceIds = linkedSetOf<String>()
      activeNonTransferTxs.forEach { (docId, m) ->
        val isPayable = SarimFirestoreSchema.bool(m["isPayable"])
        val typ = SarimFirestoreSchema.str(m["type"])
        val isIn = typ.equals("IN", true) || typ.equals("PAYMENT_IN", true)
        if (!isPayable || !isIn) return@forEach
        val matIds = extractStringList(m["materialIds"])
        if (matIds.isNotEmpty() && matIds.all { it in activeLotIds }) {
          syntheticInvoiceIds += docId
          txDeletes += docId
        }
      }

      // 5. Synthetic vendor distribution buyer rows (keep local-only display rows)
      val syntheticDistIds = linkedSetOf<String>()
      activeNonTransferTxs.forEach { (docId, m) ->
        if (docId in syntheticInvoiceIds) return@forEach
        val isPayable = SarimFirestoreSchema.bool(m["isPayable"])
        val typ = SarimFirestoreSchema.str(m["type"])
        val isOut = typ.equals("OUT", true) || typ.equals("PAYMENT_OUT", true)
        val cat = SarimFirestoreSchema.str(m["category"])
        if (isPayable || !isOut || cat != MATERIAL_SALE_CATEGORY) return@forEach
        val matId = SarimFirestoreSchema.str(m["materialId"]).trim()
        val matchesDist = (matId.isNotBlank() && matId in liveDistIds) ||
          (docId.startsWith("ms_") && docId.removePrefix("ms_") in liveDistIds)
        if (matchesDist) {
          syntheticDistIds += docId
          txDeletes += docId
        }
      }

      // 4. Mirror expenses referenced by transactions
      activeNonTransferTxs.forEach { (docId, m) ->
        val expId = SarimFirestoreSchema.str(m["expenseId"]).trim()
        if (expId.isBlank() || expId !in liveExpenseIds) return@forEach
        expenseDeletes += expId
        if (docId !in syntheticInvoiceIds && docId !in syntheticDistIds) {
          val updated = LinkedHashMap<String, Any?>(m).apply {
            put("id", docId)
            put("expenseId", null)
            put("updatedAt", now)
            put("syncedAt", SarimFirestoreSchema.isoUtc(now))
          }
          txWrites += updated
          clearedTxExpenseIds += docId
          photoCopies += "expense:$expId" to "expense:$docId"
        }
      }

      // 6. Duplicate return logs referenced by calculator settlements
      calcDocs
        .filter { !isInactiveDoc(it.second) }
        .forEach { (calcId, m) ->
          val retId = SarimFirestoreSchema.str(m["returnLogId"]).trim()
          if (retId.isBlank() || retId !in liveReturnIds) return@forEach
          returnDeletes += retId
          val updated = LinkedHashMap<String, Any?>(m).apply {
            put("id", calcId)
            put("returnLogId", null)
            put("updatedAt", now)
            put("syncedAt", SarimFirestoreSchema.isoUtc(now))
          }
          calcWrites += updated
          clearedCalcReturnIds += calcId
        }

      // 7. Tab-owned daily ledger entries in COL_DAILY_LEDGER/entries
      val rawLedgerList = extractLedgerList(ledgerDoc)
      val keptManualLedgerMaps = mutableListOf<Map<String, Any?>>()
      var tabOwnedLedgerRows = 0
      rawLedgerList.forEach { entryMap ->
        val parsed = SarimFirestorePullMappers.mapToDailyLedger(entryMap)
        if (parsed != null && SarimLinkEngine.isTabOwnedLedgerRow(parsed)) {
          tabOwnedLedgerRows++
        } else {
          keptManualLedgerMaps += entryMap
        }
      }

      // Plan photo migrations (copy only when source exists & target missing)
      val allPhotos = safeReader.getAllPhotosOnce()
      val photoByKey = allPhotos.associateBy { it.photoKey }
      val plannedPhotoCopies = linkedMapOf<String, String>() // dstKey -> srcKey
      photoCopies.forEach { (srcKey, dstKey) ->
        if (srcKey == dstKey || dstKey in plannedPhotoCopies) return@forEach
        val src = photoByKey[srcKey]
        val dst = photoByKey[dstKey]
        val hasSrc = src != null && !src.deleted && !src.data.isNullOrBlank()
        val hasDst = dst != null && !dst.deleted && !dst.data.isNullOrBlank()
        if (hasSrc && !hasDst) {
          plannedPhotoCopies[dstKey] = srcKey
        }
      }

      val docsCreated = countCreatedTransferDocs(prodWrites, txWrites, canonicalStockTransfers, canonicalPaymentTransfers)
      val docsUpdated = clearedTxExpenseIds.size + clearedCalcReturnIds.size + (if (tabOwnedLedgerRows > 0) 1 else 0)
      val docsDeleted = prodDeletes.size + txDeletes.size + expenseDeletes.size + returnDeletes.size

      val report = LegacyCloudMigrationReport(
        splitStockTransfers = splitStockTransfers,
        splitPaymentTransfers = splitPaymentTransfers,
        syntheticPurchaseInvoices = syntheticInvoiceIds.size,
        mirrorExpenses = expenseDeletes.size,
        syntheticDistributionRows = syntheticDistIds.size,
        duplicateReturnLogs = returnDeletes.size,
        tabOwnedLedgerRows = tabOwnedLedgerRows,
        photosMigrated = plannedPhotoCopies.size,
        docsCreated = docsCreated,
        docsUpdated = docsUpdated,
        docsDeleted = docsDeleted,
        alreadyMigrated = false,
        dryRun = dryRun,
        completedAt = if (dryRun) 0L else now,
      )

      if (dryRun) {
        return Result.success(report)
      }

      val touchedCols = linkedSetOf<String>()

      // Phase A: Write canonical transfer replacements and unlink parent references FIRST.
      if (prodWrites.isNotEmpty()) {
        syncManager.commitCollectionChanges(SarimFirestoreSchema.COL_PRODUCTION, emptyList(), prodWrites).getOrThrow()
        touchedCols += SarimFirestoreSchema.COL_PRODUCTION
      }
      if (txWrites.isNotEmpty()) {
        syncManager.commitCollectionChanges(SarimFirestoreSchema.COL_TRANSACTIONS, emptyList(), txWrites).getOrThrow()
        touchedCols += SarimFirestoreSchema.COL_TRANSACTIONS
      }
      if (calcWrites.isNotEmpty()) {
        syncManager.commitCollectionChanges(SarimFirestoreSchema.COL_CALCULATOR, emptyList(), calcWrites).getOrThrow()
        touchedCols += SarimFirestoreSchema.COL_CALCULATOR
      }

      // Phase B: Delete legacy split, mirror, and derived docs ONLY after Phase A succeeded.
      if (prodDeletes.isNotEmpty()) {
        syncManager.commitCollectionChanges(SarimFirestoreSchema.COL_PRODUCTION, prodDeletes.toList(), emptyList()).getOrThrow()
        touchedCols += SarimFirestoreSchema.COL_PRODUCTION
      }
      if (txDeletes.isNotEmpty()) {
        syncManager.commitCollectionChanges(SarimFirestoreSchema.COL_TRANSACTIONS, txDeletes.toList(), emptyList()).getOrThrow()
        touchedCols += SarimFirestoreSchema.COL_TRANSACTIONS
      }
      if (expenseDeletes.isNotEmpty()) {
        syncManager.commitCollectionChanges(SarimFirestoreSchema.COL_EXPENSES, expenseDeletes.toList(), emptyList()).getOrThrow()
        touchedCols += SarimFirestoreSchema.COL_EXPENSES
      }
      if (returnDeletes.isNotEmpty()) {
        syncManager.commitCollectionChanges(SarimFirestoreSchema.COL_RETURNS, returnDeletes.toList(), emptyList()).getOrThrow()
        touchedCols += SarimFirestoreSchema.COL_RETURNS
      }

      // Phase C: Push cleaned daily_ledger singleton doc containing manual rows only.
      if (tabOwnedLedgerRows > 0) {
        val cleanedLedgerPayload = linkedMapOf<String, Any?>(
          "daily_ledger" to keptManualLedgerMaps,
          "daily_ledger_timestamp" to now,
          "synced" to SarimFirestoreSchema.isoUtc(now),
        )
        syncManager.pushSingletonDoc(SarimFirestoreSchema.COL_DAILY_LEDGER, "entries", cleanedLedgerPayload).getOrThrow()
        touchedCols += SarimFirestoreSchema.COL_DAILY_LEDGER
      }

      // Phase D: Copy receipt photos locally to canonical keys so normal sync uploads them.
      plannedPhotoCopies.forEach { (dstKey, srcKey) ->
        val src = photoByKey[srcKey] ?: return@forEach
        dao.upsertPhoto(
          PhotoRecordEntity(
            photoKey = dstKey,
            docId = SarimFirestoreSchema.photoDocId(dstKey),
            data = src.data,
            deleted = false,
            updatedAt = now,
            syncPending = true,
          )
        )
      }

      // Phase E: Align local Room DB cleanly without re-enqueueing cloud deletes.
      canonicalStockTransfers.forEach { dao.upsertStockTransfer(it) }
      canonicalPaymentTransfers.forEach { dao.upsertPaymentTransfer(it) }

      if (syntheticInvoiceIds.isNotEmpty() || syntheticDistIds.isNotEmpty() || clearedTxExpenseIds.isNotEmpty()) {
        dao.getAllPaymentTransactions().forEach { tx ->
          when {
            tx.id in syntheticInvoiceIds -> {
              if (!tx.isDeleted) {
                dao.upsertPaymentTransaction(tx.copy(isDeleted = true, deletedAt = now, syncPending = false, updatedAt = now))
              } else if (tx.syncPending) {
                dao.upsertPaymentTransaction(tx.copy(syncPending = false))
              }
            }
            tx.id in syntheticDistIds -> {
              if (tx.syncPending) dao.upsertPaymentTransaction(tx.copy(syncPending = false))
            }
            tx.id in clearedTxExpenseIds -> {
              dao.upsertPaymentTransaction(tx.copy(expenseId = null, syncPending = false, updatedAt = now))
            }
          }
        }
      }

      if (expenseDeletes.isNotEmpty()) {
        dao.getAllExpenses().forEach { exp ->
          if (exp.id in expenseDeletes) {
            dao.upsertExpense(exp.copy(isDeleted = true, deletedAt = now, syncPending = false, updatedAt = now))
          }
        }
      }

      if (returnDeletes.isNotEmpty()) {
        dao.getAllReturns().forEach { ret ->
          if (ret.id in returnDeletes) {
            dao.upsertReturnLog(ret.copy(isDeleted = true, deletedAt = now, syncPending = false, updatedAt = now))
          }
        }
      }

      if (clearedCalcReturnIds.isNotEmpty()) {
        dao.getAllSettlements().forEach { s ->
          if (s.id in clearedCalcReturnIds) {
            dao.upsertSettlement(s.copy(returnLogId = null, syncPending = false, updatedAt = now))
          }
        }
      }

      if (tabOwnedLedgerRows > 0) {
        dao.getAllDailyLedger().forEach { row ->
          if (row.syncPending && SarimLinkEngine.isTabOwnedLedgerRow(row)) {
            dao.upsertLedgerEntry(row.copy(syncPending = false))
          }
        }
      }

      // Clear stale outbox entries & UUID registry entries for removed legacy doc IDs.
      clearOutboxAndRegistry(SarimFirestoreSchema.COL_PRODUCTION, prodDeletes, now)
      clearOutboxAndRegistry(SarimFirestoreSchema.COL_TRANSACTIONS, txDeletes, now)
      clearOutboxAndRegistry(SarimFirestoreSchema.COL_EXPENSES, expenseDeletes, now)
      clearOutboxAndRegistry(SarimFirestoreSchema.COL_RETURNS, returnDeletes, now)

      // Recompute all derived local state deterministically.
      SarimLocalReconciler.reconcileAllLocal(dao, now)

      // Phase F: Broadcast updates & persist one-time completion markers.
      if (touchedCols.isNotEmpty()) {
        runCatching { syncManager.emitSyncUpdate(touchedCols) }
      }

      val summary = report.formatSummary()
      val markerCounts = linkedMapOf<String, Any?>(
        "splitStockTransfers" to report.splitStockTransfers,
        "splitPaymentTransfers" to report.splitPaymentTransfers,
        "syntheticPurchaseInvoices" to report.syntheticPurchaseInvoices,
        "mirrorExpenses" to report.mirrorExpenses,
        "syntheticDistributionRows" to report.syntheticDistributionRows,
        "duplicateReturnLogs" to report.duplicateReturnLogs,
        "tabOwnedLedgerRows" to report.tabOwnedLedgerRows,
        "photosMigrated" to report.photosMigrated,
        "docsCreated" to report.docsCreated,
        "docsUpdated" to report.docsUpdated,
        "docsDeleted" to report.docsDeleted,
      )
      persistLocalMarker(now, summary, markerCounts)
      runCatching {
        val markerPayload = linkedMapOf<String, Any?>(
          MIGRATION_KV_KEY to linkedMapOf<String, Any?>(
            "done" to true,
            "completedAt" to now,
            "summary" to summary,
            "counts" to markerCounts,
          ),
          "updatedAt" to now,
        )
        syncManager.pushSingletonDoc(SarimFirestoreSchema.COL_SETTINGS, MIGRATION_DOC_ID, markerPayload)
      }

      Result.success(report)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  private suspend fun fetchOrThrow(collection: String): List<Pair<String, Map<String, Any>>> =
    syncManager.fetchCollectionDocs(collection).getOrThrow()

  private suspend fun clearOutboxAndRegistry(collection: String, ids: Set<String>, now: Long) {
    if (ids.isEmpty()) return
    ids.forEach { id -> dao.removeOutboxForDoc(collection, id) }
    uuidRegistry.removeIds(collection, ids, now)
  }

  private suspend fun persistLocalMarker(now: Long, summary: String, counts: Map<String, Any?>) {
    val json = SarimJsonObject().apply {
      put("done", true)
      put("completedAt", now)
      put("summary", summary)
      put("counts", SarimJsonObject(counts))
    }.toString()
    dao.upsertKv(
      KvStoreEntity(
        fullKey = MIGRATION_KV_KEY,
        userKey = MIGRATION_KV_KEY,
        collection = "meta",
        rowType = "meta",
        value = json,
        ts = now,
        createdAt = now,
      )
    )
  }

  private fun parseStatusJson(raw: String): LegacyCloudMigrationStatus? = runCatching {
    val obj = SarimJsonObject(raw)
    val done = obj.optBoolean("done", false)
    val completedAt = obj.optLong("completedAt", 0L)
    val summary = obj.optString("summary", "")
    LegacyCloudMigrationStatus(done = done, completedAt = completedAt, summary = summary)
  }.getOrNull()

  private fun parseStatusMap(raw: Any?): LegacyCloudMigrationStatus? {
    val m = raw as? Map<*, *> ?: return null
    val done = SarimFirestoreSchema.bool(m["done"])
    val completedAt = SarimFirestoreSchema.parseEpoch(m["completedAt"], defaultEpoch = 0L)
    val summary = SarimFirestoreSchema.str(m["summary"])
    return LegacyCloudMigrationStatus(done = done, completedAt = completedAt, summary = summary)
  }

  private fun isInactiveDoc(m: Map<String, Any>): Boolean =
    SarimFirestoreSchema.bool(m["_placeholder"]) || SarimFirestoreSchema.bool(m["isDeleted"])

  private fun isSingleStockTransfer(m: Map<String, Any>): Boolean {
    val dir = SarimFirestoreSchema.str(m["transferDirection"])
    return dir.equals("pair", true) ||
      dir.equals("single", true) ||
      (m.containsKey("fromStoreKey") && m.containsKey("toStoreKey"))
  }

  private fun isLegacySplitStockTransfer(m: Map<String, Any>): Boolean {
    val dir = SarimFirestoreSchema.str(m["transferDirection"]).lowercase()
    return dir == "out" || dir == "in"
  }

  private fun isSinglePaymentTransfer(m: Map<String, Any>): Boolean {
    val dir = SarimFirestoreSchema.str(m["transferDirection"])
    val typ = SarimFirestoreSchema.str(m["type"])
    return dir.equals("pair", true) ||
      dir.equals("single", true) ||
      typ.equals("TRANSFER", true) ||
      m.containsKey("toEntityId")
  }

  private fun extractStringList(raw: Any?): List<String> =
    (raw as? List<*>)?.mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }.orEmpty()

  private fun extractLedgerList(doc: Map<String, Any>?): List<Map<String, Any?>> {
    if (doc == null) return emptyList()
    val raw = doc["daily_ledger"] ?: doc["entries"] ?: return emptyList()
    val list = raw as? List<*> ?: return emptyList()
    return list.mapNotNull { item ->
      @Suppress("UNCHECKED_CAST")
      item as? Map<String, Any?>
    }
  }

  private fun countCreatedTransferDocs(
    prodWrites: List<Map<String, Any?>>,
    txWrites: List<Map<String, Any?>>,
    stockTransfers: List<StockTransferEntity>,
    paymentTransfers: List<PaymentTransferEntity>,
  ): Int = stockTransfers.size.coerceAtMost(prodWrites.size) +
    paymentTransfers.size.coerceAtMost(txWrites.size)
}
