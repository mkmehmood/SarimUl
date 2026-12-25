package com.example.data.repository.recycle

import com.example.platform.epochMillis

import com.example.data.local.*
import com.example.data.model.SarimUuid
import com.example.data.remote.firestore.SarimFirestoreSchema
import com.example.data.remote.sync.UuidSyncRegistry
import com.example.util.format.SarimFormat
import com.example.platform.SarimJsonArray
import com.example.platform.SarimJsonObject
import com.example.data.repository.RecycleBinRecord
import com.example.data.repository.SarimLinkEngine
import com.example.data.repository.summary.OperatingCategoriesHelper
import com.example.data.repository.summary.SarimStockCheck
import com.example.data.local.codec.*
data class RecycleRestorePreview(
  val blockedReason: String? = null,
  val groupSize: Int = 1,
  val notes: List<String> = emptyList(),
)

class SarimRecycleRestoreEngine(
  private val dao: SarimDao,
  private val uuidRegistry: UuidSyncRegistry,
  private val safeReader: SafeSqliteCacheReader = SafeSqliteCacheReader(dao),
) {

  private data class RestoreState(
    var touchedLedger: Boolean = false,
    var touchedFormulas: Boolean = false,
    val repricingDays: LinkedHashSet<Pair<String, String>> = linkedSetOf(),
  )

  suspend fun previewRecycleRestore(item: RecycleBinRecord): RecycleRestorePreview {
    val targets = collectRestoreTargets(item)
    val ordered = targets.entries.sortedWith(
      compareBy<Map.Entry<Pair<String, String>, Boolean>> { SarimLinkEngine.restoreSortOrder(it.key.first, it.value) }
        .thenBy { it.key.second }
    ).map { it.key }
    try {
      assertPrimaryInRecycleBin(item)
      preValidateRestoreTargets(ordered, targets.keys)
    } catch (e: Exception) {
      return RecycleRestorePreview(
        blockedReason = e.message ?: "Restore is blocked.",
        groupSize = ordered.size.coerceAtLeast(1),
      )
    }
    val notes = mutableListOf<String>()
    if (ordered.size > 1) {
      notes += "This will also restore ${ordered.size - 1} linked record(s) deleted together."
    }
    when (item.entityType) {
      "STOCK_TRANSFER" -> notes += "Restores both Stock OUT and Stock IN transfer entries together."
      "PAYMENT_TRANSFER" -> notes += "Restores both Payment OUT and Payment IN entries and updates entity balances."
      "SETTLEMENT" -> {
        dao.getAllSettlements().firstOrNull { it.id == item.id }?.let { s ->
          if (s.expiredKg > 0.0 && s.expiredApplied) {
            notes += "Re-adds ${SarimFormat.formatKg(s.expiredKg)} to CHORA raw material stock."
          }
          val linkedTotal = JsonCodecs.decodeStrings(s.linkedSalesIdsJson).size +
            JsonCodecs.decodeStrings(s.linkedRepSalesIdsJson).size
          if (linkedTotal > 0) {
            notes += "Re-links $linkedTotal sales transaction(s) and return entries to this settlement."
          }
          if (s.addToLedger) {
            notes += "Restores linked Daily Ledger entries."
          }
        }
      }
      "FORMULA" -> notes += "Saved Batching / Correction calculations deleted with this formula will also be restored."
      "MIX_CALC" -> notes += "Restores this saved Mix / Correction calculation."
    }
    return RecycleRestorePreview(
      blockedReason = null,
      groupSize = ordered.size.coerceAtLeast(1),
      notes = notes,
    )
  }

  suspend fun removeTombstoneAndEnqueueCloudDelete(docId: String, now: Long) =
    RecycleBinStateHelper.removeTombstoneAndEnqueueCloudDelete(dao, docId, now, enqueueCloudDelete = true)

  private fun mapValToJson(v: Any?): Any = when (v) {
    null -> com.example.platform.SarimJsonNull
    is Map<*, *> -> SarimJsonObject().apply {
      v.forEach { (k, inner) -> if (k != null && inner != null) put(k.toString(), mapValToJson(inner)) }
    }
    is Iterable<*> -> SarimJsonArray().apply { v.forEach { put(mapValToJson(it)) } }
    else -> v
  }

  private fun mapToJson(map: Map<String, Any?>): String {
    val obj = SarimJsonObject()
    map.forEach { (k, v) -> if (v != null) obj.put(k, mapValToJson(v)) }
    return obj.toString()
  }

  private suspend fun enqueueOutboxSet(collection: String, docId: String, payloadMap: Map<String, Any?>, now: Long) {
    dao.removeOutboxForDoc(collection, docId)
    dao.insertOutbox(
      NdappOutboxEntity(
        id = SarimUuid.generateUUID(SarimUuid.PREFIX_OB, tsMs = now),
        action = "set",
        collection = collection,
        docId = docId,
        payload = mapToJson(payloadMap),
        createdAt = now,
      )
    )
    uuidRegistry.markLocalModified(collection, docId, now)
  }

  private suspend fun touchTimestampKey(userKey: String, collection: String, now: Long) {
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
    if (collection in setOf(SarimFirestoreSchema.COL_STORES, SarimFirestoreSchema.COL_FORMULAS, SarimFirestoreSchema.COL_DAILY_LEDGER)) {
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
    }
    uuidRegistry.markLocalModified(collection, null, now)
  }

  private suspend fun clearHardDeletedGuards(pairs: List<Pair<String, String>>, now: Long) {
    RecycleBinStateHelper.clearHardDeletedGuards(dao, safeReader, pairs, now)
  }

  private suspend fun restorePhotosMatching(keys: List<String> = emptyList(), prefix: String? = null, now: Long) {
    if (keys.isEmpty() && prefix.isNullOrBlank()) return
    val allPhotos = safeReader.getAllPhotosOnce()
    val cleared = mutableListOf<Pair<String, String>>()
    allPhotos.forEach { p ->
      val matchedKey = keys.any { p.photoKey.equals(it, ignoreCase = true) }
      val matchedPrefix = !prefix.isNullOrBlank() && p.photoKey.startsWith(prefix)
      if ((matchedKey || matchedPrefix) && p.deleted && !p.data.isNullOrBlank()) {
        dao.upsertPhoto(p.copy(deleted = false, updatedAt = now, syncPending = true))
        dao.removeOutboxForDoc(SarimFirestoreSchema.COL_PHOTOS, p.docId)
        cleared += SarimFirestoreSchema.COL_PHOTOS to p.docId
      }
    }
    clearHardDeletedGuards(cleared, now)
  }

  private fun entityTypeForTombstone(t: DeletionTombstoneEntity): String? {
    val rt = t.recordType.trim().lowercase()
    return when {
      rt == "purchase_lot" -> "PURCHASE_LOT"
      rt == "vendor_distribution" -> "DISTRIBUTION"
      rt == "stock_transfer" -> "STOCK_TRANSFER"
      rt == "payment_transfer" -> "PAYMENT_TRANSFER"
      rt == "saved_mix_calcs" -> "MIX_CALC"
      t.collection == SarimFirestoreSchema.COL_SALES || t.collection == SarimFirestoreSchema.COL_REP -> "SALE"
      t.collection == SarimFirestoreSchema.COL_PRODUCTION -> "PRODUCTION"
      t.collection == SarimFirestoreSchema.COL_CALCULATOR -> "SETTLEMENT"
      t.collection == SarimFirestoreSchema.COL_FACTORY -> "BATCH"
      t.collection == SarimFirestoreSchema.COL_TRANSACTIONS -> "PAYMENT"
      t.collection == SarimFirestoreSchema.COL_EXPENSES -> "EXPENSE"
      t.collection == SarimFirestoreSchema.COL_RETURNS -> "RETURN"
      t.collection == SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS -> "DISTRIBUTION"
      t.collection == SarimFirestoreSchema.COL_DAILY_LEDGER -> "LEDGER"
      t.collection == SarimFirestoreSchema.COL_FORMULAS -> "FORMULA"
      t.collection == SarimFirestoreSchema.COL_INVENTORY -> "MATERIAL"
      t.collection == SarimFirestoreSchema.COL_CUSTOMERS || t.collection == SarimFirestoreSchema.COL_CLIENTS -> "CUSTOMER"
      t.collection == SarimFirestoreSchema.COL_ENTITIES -> "ENTITY"
      t.collection == SarimFirestoreSchema.COL_STORES -> "STORE"
      else -> null
    }
  }

  private fun guardCollectionsForType(type: String): List<String> = when (type) {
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
    "SALE" -> listOf(SarimFirestoreSchema.COL_SALES, SarimFirestoreSchema.COL_REP)
    "PAYMENT", "PAYMENT_TRANSFER" -> listOf(SarimFirestoreSchema.COL_TRANSACTIONS)
    "LEDGER" -> listOf(SarimFirestoreSchema.COL_DAILY_LEDGER)
    "SETTLEMENT" -> listOf(SarimFirestoreSchema.COL_CALCULATOR)
    else -> emptyList()
  }

  private suspend fun assertPrimaryInRecycleBin(item: RecycleBinRecord) {
    val (activeExists, deletedExists) = when (item.entityType) {
      "STORE" -> {
        val row = dao.getAllStores().firstOrNull { it.storeKey == item.id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "CUSTOMER" -> {
        val row = dao.getAllCustomers().firstOrNull { it.id == item.id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "ENTITY" -> {
        val row = dao.getAllPaymentEntities().firstOrNull { it.id == item.id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "MATERIAL" -> {
        val row = dao.getAllRawMaterials().firstOrNull { it.id == item.id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "PURCHASE_LOT" -> {
        val row = dao.getAllPurchases().firstOrNull { it.id == item.id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "FORMULA" -> {
        val row = dao.getAllFormulas().firstOrNull { it.id == item.id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "MIX_CALC" -> {
        val row = dao.getAllMixCalcs().firstOrNull { it.id == item.id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "BATCH" -> {
        val row = dao.getAllFactoryBatches().firstOrNull { it.id == item.id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "PRODUCTION" -> {
        val row = dao.getAllProductionEntries().firstOrNull { it.id == item.id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "RETURN" -> {
        val row = dao.getAllReturns().firstOrNull { it.id == item.id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "EXPENSE" -> {
        val row = dao.getAllExpenses().firstOrNull { it.id == item.id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "SALE" -> {
        val row = dao.getAllSales().firstOrNull { it.id == item.id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "PAYMENT" -> {
        val row = dao.getAllPaymentTransactions().firstOrNull { it.id == item.id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "LEDGER" -> {
        val row = dao.getAllDailyLedger().firstOrNull { it.id == item.id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "STOCK_TRANSFER" -> {
        val row = dao.getAllStockTransfers().firstOrNull { it.id == item.id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "PAYMENT_TRANSFER" -> {
        val row = dao.getAllPaymentTransfers().firstOrNull { it.id == item.id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "SETTLEMENT" -> {
        val row = dao.getAllSettlements().firstOrNull { it.id == item.id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      "DISTRIBUTION" -> {
        val row = dao.getAllDistributions().firstOrNull { it.id == item.id }
        (row != null && !row.isDeleted) to (row?.isDeleted == true)
      }
      else -> false to false
    }
    if (activeExists) {
      throw IllegalStateException("Record must be in the Recycle Bin before restoring.")
    }
    if (!deletedExists) {
      throw IllegalStateException("Deleted record was not found in the Recycle Bin.")
    }
  }

  suspend fun restoreRecycleItem(item: RecycleBinRecord) {
    assertPrimaryInRecycleBin(item)
    val now = epochMillis()
    val targets = collectRestoreTargets(item)
    val targetIdsSet = targets.keys.map { it.second }.toSet()
    val ordered = targets.entries.sortedWith(
      compareBy<Map.Entry<Pair<String, String>, Boolean>> { SarimLinkEngine.restoreSortOrder(it.key.first, it.value) }
        .thenBy { it.key.second }
    ).map { it.key }

    preValidateRestoreTargets(ordered, targets.keys)

    val state = RestoreState()
    val guardClears = mutableListOf<Pair<String, String>>()
    for ((type, id) in ordered) {
      restoreSingleRecycleTarget(type, id, targetIdsSet, now, state)
      removeTombstoneAndEnqueueCloudDelete(id, now)
      guardCollectionsForType(type).forEach { col -> guardClears += col to id }
    }
    clearHardDeletedGuards(guardClears, now)

    if (state.touchedFormulas) {
      touchTimestampKey("formulas_timestamp", SarimFirestoreSchema.COL_FORMULAS, now)
    }
    if (state.touchedLedger) {
      touchTimestampKey("daily_ledger_timestamp", SarimFirestoreSchema.COL_DAILY_LEDGER, now)
    }
    if (state.repricingDays.isNotEmpty()) {
      repriceRestoredProductionDays(state.repricingDays, now)
    }
  }

  private suspend fun collectRestoreTargets(item: RecycleBinRecord): LinkedHashMap<Pair<String, String>, Boolean> {
    val allDeletions = dao.getAllDeletions()
    val primaryTombstone = allDeletions.firstOrNull { it.id == item.id || it.recordId == item.id }
    val groupId = primaryTombstone?.groupId?.takeIf { it.isNotBlank() }

    val targets = linkedMapOf<Pair<String, String>, Boolean>()
    suspend fun addTarget(type: String, id: String) {
      val isCol = if (type == "SALE") {
        dao.getAllSales().firstOrNull { it.id == id }?.let { it.mode == "COLLECTION" || it.isCollection } == true
      } else false
      targets[type to id] = isCol
    }
    addTarget(item.entityType, item.id)

    if (groupId != null) {
      allDeletions.filter { it.groupId == groupId }.forEach { t ->
        val recId = t.recordId.ifBlank { t.id }
        when (t.recordType.trim().lowercase()) {
          "stock_transfer" -> dao.getAllStockTransfers().firstOrNull { it.id == recId || it.outDocId == recId || it.inDocId == recId }?.let {
            addTarget("STOCK_TRANSFER", it.id)
          }
          "payment_transfer" -> dao.getAllPaymentTransfers().firstOrNull { it.id == recId || it.outDocId == recId || it.inDocId == recId }?.let {
            addTarget("PAYMENT_TRANSFER", it.id)
          }
          else -> entityTypeForTombstone(t)?.let { et -> addTarget(et, recId) }
        }
      }
    }

    // Deleted parents travel with the record, so recovering a
    // sale also recovers its deleted customer, a collection its deleted sales, a payment its deleted entity, and a
    // material its deleted supplier (instead of making the user hunt for them in the Recycle Bin).
    val allSalesX = dao.getAllSales()
    val customersX = dao.getAllCustomers()
    val entitiesX = dao.getAllPaymentEntities()
    val paymentsX = dao.getAllPaymentTransactions()
    val materialsX = dao.getAllRawMaterials()
    val purchasesX = dao.getAllPurchases()
    var grew = true
    while (grew) {
      grew = false
      for ((type, id) in targets.keys.toList()) {
        suspend fun pull(t: String, i: String?, deleted: Boolean) {
          if (i.isNullOrBlank() || !deleted || (t to i) in targets) return
          addTarget(t, i)
          grew = true
        }
        when (type) {
          "SALE" -> {
            val sale = allSalesX.firstOrNull { it.id == id } ?: continue
            sale.relatedSaleId?.let { rid -> pull("SALE", rid, allSalesX.firstOrNull { it.id == rid }?.isDeleted == true) }
            JsonCodecs.decodeAllocations(sale.allocationsJson).forEach { a ->
              pull("SALE", a.saleId, allSalesX.firstOrNull { it.id == a.saleId }?.isDeleted == true)
            }
            val directOnly = sale.isRepSale || sale.repName.isBlank() || sale.repName.equals("Direct", true)
            if (!sale.isRepTransfer && directOnly && sale.customerName.isNotBlank()) {
              customersX.firstOrNull {
                it.isRepCustomer == sale.isRepSale && (it.id == sale.customerId || it.name.equals(sale.customerName.trim(), true))
              }?.let { c -> pull("CUSTOMER", c.id, c.isDeleted) }
            }
          }
          "PAYMENT" -> {
            val tx = paymentsX.firstOrNull { it.id == id } ?: continue
            tx.entityId?.let { eid -> pull("ENTITY", eid, entitiesX.firstOrNull { it.id == eid }?.isDeleted == true) }
          }
          "MATERIAL" -> {
            val m = materialsX.firstOrNull { it.id == id } ?: continue
            m.supplierId?.let { sid -> pull("ENTITY", sid, entitiesX.firstOrNull { it.id == sid }?.isDeleted == true) }
          }
          "PURCHASE_LOT" -> {
            val lot = purchasesX.firstOrNull { it.id == id } ?: continue
            pull("MATERIAL", lot.materialId, materialsX.firstOrNull { it.id == lot.materialId }?.isDeleted == true)
            lot.supplierId?.let { sid -> pull("ENTITY", sid, entitiesX.firstOrNull { it.id == sid }?.isDeleted == true) }
          }
        }
      }
    }
    return targets
  }

  private suspend fun preValidateRestoreTargets(
    ordered: List<Pair<String, String>>,
    targetKeys: Set<Pair<String, String>>,
  ) {
    val allSettlementsPre = dao.getAllSettlements()
    val allSalesPre = dao.getAllSales()
    val allProdPre = dao.getAllProductionEntries()
    val allBatchesPre = dao.getAllFactoryBatches()
    val activeFormulasPre = dao.getAllFormulas().filter { !it.isDeleted }.toMutableList()
    val restoredFormulaIds = ordered.filter { it.first == "FORMULA" }.map { it.second }.toSet()
    val allMatsPre = dao.getAllRawMaterials().filter { !it.isDeleted }.associateBy { it.id }.toMutableMap()
    dao.getAllRawMaterials().filter { it.isDeleted && ("MATERIAL" to it.id) in targetKeys }.forEach {
      allMatsPre[it.id] = it.copy(isDeleted = false)
    }
    dao.getAllFormulas().filter { it.isDeleted && it.id in restoredFormulaIds }.forEach {
      activeFormulasPre += it.copy(isDeleted = false)
    }

    val restoringSaleIds = ordered.filter { it.first == "SALE" }.map { it.second }.toSet()
    val restoringEntityIds = ordered.filter { it.first == "ENTITY" }.map { it.second }.toSet()
    val allPaymentsPre = dao.getAllPaymentTransactions()
    val liveEntityIds = dao.getAllPaymentEntities().filter { !it.isDeleted }.map { it.id }.toSet()
    val liveExpenseIds = dao.getAllExpenses().filter { !it.isDeleted }.map { it.id }.toSet()
    val allMatsRaw = dao.getAllRawMaterials()
    // Cash already promised to payments restored earlier in this same batch.
    var cashUsed = 0.0
    val allTransfersPre = dao.getAllStockTransfers()
    val stockUsed = HashMap<String, Double>()
    val cashAvailable: Double by lazy {
      SarimLinkEngine.computeCashInHandBreakdown(
        sales = allSalesPre.filter { !it.isDeleted },
        settlements = allSettlementsPre.filter { !it.isDeleted },
        payments = allPaymentsPre.filter { !it.isDeleted },
        factoryBatches = allBatchesPre.filter { !it.isDeleted },
        productions = allProdPre.filter { !it.isDeleted },
      ).netCash
    }

    val nowCheck = epochMillis()
    val expiryCutoff = nowCheck - SarimFirestoreSchema.TOMBSTONE_EXPIRY_MS
    val allDeletionsPre = dao.getAllDeletions()
    val expiredMsg = "This deleted item has expired past 90 days and can no longer be restored."
    fun ensureNotExpired(deleted: Boolean, deletedAt: Long?, updatedAt: Long) {
      if (deleted && (deletedAt ?: updatedAt) in 1L until expiryCutoff) {
        throw IllegalStateException(expiredMsg)
      }
    }
    for ((_, id) in ordered) {
      val expTomb = allDeletionsPre.firstOrNull { (it.id == id || it.recordId == id) && it.expiresAt <= nowCheck }
      if (expTomb != null) throw IllegalStateException(expiredMsg)
    }

    val allMixCalcsPre = dao.getAllMixCalcs()
    val allStoresPre = dao.getAllStores()
    val allCustomersPre = dao.getAllCustomers()
    val allEntitiesPre = dao.getAllPaymentEntities()
    val allExpensesPre = dao.getAllExpenses()
    val allPurchasesPre = dao.getAllPurchases()
    val allReturnsPre = dao.getAllReturns()
    val allDistributionsPre = dao.getAllDistributions()
    val allLedgerPre = dao.getAllDailyLedger()
    val allPayTransfersPre = dao.getAllPaymentTransfers()
    val allFormulasRawPre = dao.getAllFormulas()

    for ((type, id) in ordered) {
      when (type) {
        "STORE" -> allStoresPre.firstOrNull { it.storeKey == id }?.let { ensureNotExpired(it.isDeleted, it.deletedAt, it.updatedAt) }
        "CUSTOMER" -> allCustomersPre.firstOrNull { it.id == id }?.let { ensureNotExpired(it.isDeleted, it.deletedAt, it.updatedAt) }
        "ENTITY" -> allEntitiesPre.firstOrNull { it.id == id }?.let { ensureNotExpired(it.isDeleted, it.deletedAt, it.updatedAt) }
        "FORMULA" -> allFormulasRawPre.firstOrNull { it.id == id }?.let { ensureNotExpired(it.isDeleted, it.deletedAt, it.updatedAt) }
        "EXPENSE" -> allExpensesPre.firstOrNull { it.id == id }?.let { ensureNotExpired(it.isDeleted, it.deletedAt, it.updatedAt) }
        "PURCHASE_LOT" -> {
          val lot = allPurchasesPre.firstOrNull { it.id == id } ?: continue
          ensureNotExpired(lot.isDeleted, lot.deletedAt, lot.updatedAt)
          if (lot.materialId !in allMatsPre) {
            throw IllegalStateException("Cannot restore purchase: parent material (${lot.materialName}) is missing or deleted.")
          }
          val sid = lot.supplierId
          if (!sid.isNullOrBlank() && sid !in liveEntityIds && sid !in restoringEntityIds) {
            throw IllegalStateException("Cannot restore purchase: supplier (${lot.supplierName ?: sid}) is missing or deleted.")
          }
        }
        "RETURN" -> allReturnsPre.firstOrNull { it.id == id }?.let { ensureNotExpired(it.isDeleted, it.deletedAt, it.updatedAt) }
        "DISTRIBUTION" -> {
          val d = allDistributionsPre.firstOrNull { it.id == id } ?: continue
          ensureNotExpired(d.isDeleted, d.deletedAt, d.updatedAt)
          if (d.materialId !in allMatsPre) {
            throw IllegalStateException("Cannot restore distribution: material (${d.materialName}) is missing or deleted.")
          }
          val bid = d.buyerId
          if (!bid.isNullOrBlank() && bid !in liveEntityIds && bid !in restoringEntityIds) {
            throw IllegalStateException("Cannot restore distribution: buyer (${d.buyerName ?: bid}) is missing or deleted.")
          }
        }
        "LEDGER" -> allLedgerPre.firstOrNull { it.id == id }?.let { ensureNotExpired(it.isDeleted, it.deletedAt, it.updatedAt) }
        "SETTLEMENT" -> allSettlementsPre.firstOrNull { it.id == id }?.let { ensureNotExpired(it.isDeleted, it.deletedAt, it.updatedAt) }
        "PAYMENT_TRANSFER" -> allPayTransfersPre.firstOrNull { it.id == id }?.let { ensureNotExpired(it.isDeleted, it.deletedAt, it.updatedAt) }
        "MIX_CALC" -> {
          val mc = allMixCalcsPre.firstOrNull { it.id == id } ?: continue
          ensureNotExpired(mc.isDeleted, mc.deletedAt, mc.updatedAt)
          if (activeFormulasPre.none { it.id == mc.formulaId }) {
            throw IllegalStateException("Cannot restore calculation: parent formula (${mc.formulaName}) is missing or deleted.")
          }
        }
        "PAYMENT" -> {
          val tx = allPaymentsPre.firstOrNull { it.id == id } ?: continue
          ensureNotExpired(tx.isDeleted, tx.deletedAt, tx.updatedAt)
          val entId = tx.entityId
          if (!entId.isNullOrBlank() && entId !in liveEntityIds && entId !in restoringEntityIds) {
            throw IllegalStateException("The entity this payment belongs to no longer exists. Recover that entity first.")
          }
          val expId = tx.expenseId
          if (!expId.isNullOrBlank() && expId !in liveExpenseIds && ("EXPENSE" to expId) !in targetKeys) {
            // Expense is restored together with its payment (see restorePaymentItem), so only a hard-missing one blocks.
            if (allExpensesPre.none { it.id == expId }) {
              throw IllegalStateException("The expense this payment is linked to no longer exists.")
            }
          }
          if (tx.isPayable && tx.type == "PAYMENT_OUT") {
            SarimLinkEngine.getSupplierCreditReconsumeIssue(tx, allPaymentsPre)?.let { throw IllegalStateException(it) }
          }
          if (tx.isPayable) {
            // A supplier payment/invoice must still have at least one material or purchase lot.
            val matIds = SarimLinkEngine.txMaterialIds(tx)
            if (matIds.isNotEmpty() && matIds.none { mid ->
                allMatsRaw.any { it.id == mid && !it.isDeleted } ||
                  allPurchasesPre.any { it.id == mid && !it.isDeleted } ||
                  ("MATERIAL" to mid) in targetKeys ||
                  ("PURCHASE_LOT" to mid) in targetKeys
              }
            ) {
              throw IllegalStateException("None of the materials this supplier payment settles exist anymore.")
            }
          }
          val need = SarimLinkEngine.getRestoreCashNeed(tx)
          if (need > 0.0) {
            SarimLinkEngine.getCashShortIssue(need + cashUsed, cashAvailable, "Recovering this payment")?.let { throw IllegalStateException(it) }
            cashUsed += need
          }
        }
        "STOCK_TRANSFER" -> {
          val tr = allTransfersPre.firstOrNull { it.id == id } ?: continue
          ensureNotExpired(tr.isDeleted, tr.deletedAt, tr.updatedAt)
          val key = "${tr.fromStoreKey}|${tr.dateStr}"
          val used = stockUsed[key] ?: 0.0
          val snap = SarimStockCheck.snapshot(tr.fromStoreKey, tr.dateStr, allProdPre, allSalesPre, allSettlementsPre, allTransfersPre)
          val issue = SarimLinkEngine.getStockOverdrawIssue(tr.fromStoreName.ifBlank { tr.fromStoreKey }, tr.quantityKg + used, snap.availableKg)
          if (issue != null) throw IllegalStateException(issue)
          stockUsed[key] = used + tr.quantityKg
        }
        "MATERIAL" -> {
          val m = allMatsRaw.firstOrNull { it.id == id } ?: continue
          ensureNotExpired(m.isDeleted, m.deletedAt, m.updatedAt)
          val sid = m.supplierId
          if (!sid.isNullOrBlank() && sid !in liveEntityIds && sid !in restoringEntityIds) {
            throw IllegalStateException(
              "This material was linked to ${m.supplierName?.takeIf { it.isNotBlank() } ?: "a supplier"} who is no longer in your payments. Recover that supplier first, then recover the material."
            )
          }
        }
        "SALE" -> {
          val s = allSalesPre.firstOrNull { it.id == id } ?: continue
          ensureNotExpired(s.isDeleted, s.deletedAt, s.updatedAt)
          if ((s.mode == "COLLECTION" || s.isCollection) && !s.isRepReturn) {
            SarimLinkEngine.getCollectionReapplyIssue(s, allSalesPre, restoringSaleIds)?.let { throw IllegalStateException(it) }
          }
          if ((s.mode == "COLLECTION" || s.isCollection) && !s.relatedSaleId.isNullOrBlank() &&
            JsonCodecs.decodeAllocations(s.allocationsJson).isEmpty() && s.relatedSaleId !in restoringSaleIds
          ) {
            SarimLinkEngine.getChildReattachIssue(s, allSalesPre.firstOrNull { it.id == s.relatedSaleId })?.let { throw IllegalStateException(it) }
          }
          if (s.mode == "SALE" && s.quantityKg > 0.0 && s.storeKey.isNotBlank() && !s.isRepReturn && !s.isRepTransfer) {
            val day = s.supplyDate.ifBlank { SarimFormat.dateInput(s.dateEpoch) }
            val key = "${s.storeKey}|$day"
            val used = stockUsed[key] ?: 0.0
            val snap = SarimStockCheck.snapshot(s.storeKey, day, allProdPre, allSalesPre, allSettlementsPre, allTransfersPre)
            val issue = SarimLinkEngine.getStockOverdrawIssue(s.storeName.ifBlank { s.storeKey }, s.quantityKg + used, snap.availableKg)
            if (issue != null) throw IllegalStateException(issue)
            stockUsed[key] = used + s.quantityKg
          }
          val calcOwner = allSettlementsPre.firstOrNull { it.transferSaleId == s.id }
          if (calcOwner != null && ("SETTLEMENT" to calcOwner.id) !in targetKeys) {
            throw IllegalStateException("This rep transfer belongs to Calculator settlement for ${calcOwner.repName}. Restore that settlement instead.")
          }
        }
        "PRODUCTION" -> {
          val prod = allProdPre.firstOrNull { it.id == id } ?: continue
          ensureNotExpired(prod.isDeleted, prod.deletedAt, prod.updatedAt)
          val calcOwner = allSettlementsPre.firstOrNull { it.returnEntryId == prod.id }
          if (calcOwner != null && ("SETTLEMENT" to calcOwner.id) !in targetKeys) {
            throw IllegalStateException("This return entry belongs to Calculator settlement for ${calcOwner.repName}. Restore that settlement instead.")
          }
          if (!prod.isReturn && prod.formulaUnitsUsed > 0.0 && prod.formulaId.isNotBlank()) {
            val f = activeFormulasPre.firstOrNull { it.id == prod.formulaId }
              ?: throw IllegalStateException("Cannot restore production: linked formula (${prod.formulaName}) is missing or deleted.")
            if (f.unitsAvailable + 1e-6 < prod.formulaUnitsUsed) {
              throw IllegalStateException(
                "Cannot restore production: ${SarimLinkEngine.round2(prod.formulaUnitsUsed)} units of ${f.name} required, only ${SarimLinkEngine.round2(f.unitsAvailable)} available."
              )
            }
          }
        }
        "BATCH" -> {
          val b = allBatchesPre.firstOrNull { it.id == id } ?: continue
          ensureNotExpired(b.isDeleted, b.deletedAt, b.updatedAt)
          val matsUsed = JsonCodecs.decodeFormulaMaterialsUsed(b.materialsUsedJson)
          matsUsed.forEach { used ->
            val mat = allMatsPre[used.id]
              ?: throw IllegalStateException("Cannot restore batch: raw material ${used.name} is missing or deleted.")
            if (mat.stockKg + 1e-6 < used.quantity) {
              throw IllegalStateException(
                "Cannot restore batch: insufficient ${mat.name} stock (need ${SarimLinkEngine.round2(used.quantity)} kg, available ${SarimLinkEngine.round2(mat.stockKg)} kg)."
              )
            }
          }
        }
      }
    }
  }

  private suspend fun restoreSingleRecycleTarget(
    type: String,
    id: String,
    targetIdsSet: Set<String>,
    now: Long,
    state: RestoreState,
  ) {
    when (type) {
      "STORE" -> {
        dao.restoreStore(id, now)
        touchTimestampKey("stores_timestamp", SarimFirestoreSchema.COL_STORES, now)
      }
      "CUSTOMER" -> {
        dao.restoreCustomer(id, now)
        dao.getAllCustomers().firstOrNull { it.id == id }?.let { c ->
          val col = if (c.isRepCustomer) SarimFirestoreSchema.COL_CLIENTS else SarimFirestoreSchema.COL_CUSTOMERS
          val cleanName = c.name.trim().lowercase()
          val pKey = if (c.isRepCustomer) "rep-cust:${c.repName}:$cleanName" else "cust:$cleanName"
          restorePhotosMatching(keys = listOf(pKey, "cust:$cleanName"), now = now)
          enqueueOutboxSet(col, c.id, SarimFirestoreSchema.customerToMap(c.copy(updatedAt = now)), now)
        }
      }
      "ENTITY" -> {
        dao.restorePaymentEntity(id, now)
        dao.getAllPaymentEntities().firstOrNull { it.id == id }?.let { e ->
          if (e.isExpenseEntity) {
            OperatingCategoriesHelper.append(dao, safeReader, uuidRegistry, e.name, now)
          }
          restorePhotosMatching(keys = listOf("entity:${e.id}"), now = now)
          enqueueOutboxSet(SarimFirestoreSchema.COL_ENTITIES, e.id, SarimFirestoreSchema.entityToMap(e.copy(updatedAt = now)), now)
        }
      }
      "MATERIAL" -> {
        dao.restoreRawMaterial(id, now)
        dao.getAllRawMaterials().firstOrNull { it.id == id }?.let { m ->
          enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, m.id, SarimFirestoreSchema.materialToMap(m.copy(updatedAt = now)), now)
        }
      }
      "FORMULA" -> {
        dao.restoreFormula(id, now)
        state.touchedFormulas = true
      }
      "MIX_CALC" -> {
        dao.restoreMixCalc(id, now)
        state.touchedFormulas = true
      }
      "PURCHASE_LOT" -> restorePurchaseLotItem(id, now)
      "DISTRIBUTION" -> restoreDistributionItem(id, now)
      "BATCH" -> {
        if (restoreBatchItem(id, now)) state.touchedFormulas = true
      }
      "PRODUCTION" -> restoreProductionItem(id, now, state)
      "RETURN" -> {
        dao.restoreReturnLog(id, now)
        dao.getAllReturns().firstOrNull { it.id == id }?.let { ret ->
          enqueueOutboxSet(SarimFirestoreSchema.COL_RETURNS, ret.id, SarimFirestoreSchema.returnLogToMap(ret.copy(updatedAt = now)), now)
        }
      }
      "EXPENSE" -> {
        dao.restoreExpense(id, now)
        dao.getAllExpenses().firstOrNull { it.id == id }?.let { exp ->
          if (!exp.category.equals("IN", ignoreCase = true) && !exp.category.equals("OUT", ignoreCase = true)) {
            val catName = exp.category.takeIf { it.isNotBlank() && !it.equals("operating", ignoreCase = true) } ?: exp.name
            OperatingCategoriesHelper.append(dao, safeReader, uuidRegistry, catName, now)
          }
          restorePhotosMatching(keys = listOf("expense:${exp.id}"), now = now)
          enqueueOutboxSet(SarimFirestoreSchema.COL_EXPENSES, exp.id, SarimFirestoreSchema.expenseToMap(exp.copy(updatedAt = now)), now)
        }
      }
      "SALE" -> restoreSaleItem(id, now, state)
      "PAYMENT" -> restorePaymentItem(id, targetIdsSet, now, state)
      "LEDGER" -> {
        dao.restoreLedgerEntry(id, now)
        state.touchedLedger = true
      }
      "STOCK_TRANSFER" -> restoreStockTransferItem(id, now)
      "PAYMENT_TRANSFER" -> restorePaymentTransferItem(id, now)
      "SETTLEMENT" -> restoreSettlementItem(id, targetIdsSet, now, state)
    }
  }

  private suspend fun restorePurchaseLotItem(id: String, now: Long) {
    val lot = dao.getAllPurchases().firstOrNull { it.id == id }
    dao.restorePurchase(id, now)
    if (lot == null) return
    dao.getAllRawMaterials().firstOrNull { !it.isDeleted && it.id == lot.materialId }?.let { mat ->
      val newStock = mat.stockKg + lot.totalKg
      val newCollected = mat.collectedKg + lot.totalKg
      val newAvg = if (newStock > 0.0001) ((mat.stockKg * mat.avgCostPerKg) + lot.totalAmount) / newStock else mat.avgCostPerKg
      val newPending = mat.pendingSupplierAmount + lot.totalPayable
      val updatedMat = mat.copy(
        stockKg = newStock,
        collectedKg = newCollected,
        avgCostPerKg = newAvg,
        pendingSupplierAmount = newPending,
        paymentStatus = if (newPending > 0.001) "pending" else "paid",
        syncPending = true,
        updatedAt = now,
      )
      dao.upsertRawMaterial(updatedMat)
      enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, updatedMat.id, SarimFirestoreSchema.materialToMap(updatedMat), now)
    }
    if (!lot.supplierId.isNullOrBlank() && lot.totalPayable > 0.0) {
      dao.getAllPaymentEntities().firstOrNull { !it.isDeleted && it.id == lot.supplierId }?.let { sup ->
        val updatedSup = sup.copy(currentBalance = sup.currentBalance + lot.totalPayable, syncPending = true, updatedAt = now)
        dao.upsertPaymentEntity(updatedSup)
        enqueueOutboxSet(SarimFirestoreSchema.COL_ENTITIES, updatedSup.id, SarimFirestoreSchema.entityToMap(updatedSup), now)
      }
    }
    enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, lot.id, SarimFirestoreSchema.purchaseLotToMap(lot.copy(isDeleted = false, deletedAt = null, updatedAt = now)), now)
  }

  private suspend fun restoreDistributionItem(id: String, now: Long) {
    val d = dao.getAllDistributions().firstOrNull { it.id == id } ?: return
    val mat = dao.getAllRawMaterials().firstOrNull { !it.isDeleted && it.id == d.materialId }
      ?: throw IllegalStateException("Cannot restore distribution: material (${d.materialName}) is missing or deleted.")
    if (mat.stockKg + 0.0005 < d.totalKg) {
      throw IllegalStateException("Cannot restore distribution: only ${mat.stockKg} kg of ${mat.name} is in stock (needs ${d.totalKg} kg).")
    }
    dao.restoreDistribution(id, now)
    val updatedMat = mat.copy(stockKg = (mat.stockKg - d.totalKg).coerceAtLeast(0.0), syncPending = true, updatedAt = now)
    dao.upsertRawMaterial(updatedMat)
    enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, updatedMat.id, SarimFirestoreSchema.materialToMap(updatedMat), now)
    if (!d.buyerId.isNullOrBlank()) {
      dao.getAllPaymentEntities().firstOrNull { !it.isDeleted && it.id == d.buyerId }?.let { buyer ->
        val updatedBuyer = buyer.copy(currentBalance = buyer.currentBalance - d.totalAmount, syncPending = true, updatedAt = now)
        dao.upsertPaymentEntity(updatedBuyer)
        enqueueOutboxSet(SarimFirestoreSchema.COL_ENTITIES, updatedBuyer.id, SarimFirestoreSchema.entityToMap(updatedBuyer), now)
      }
    }
    enqueueOutboxSet(SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS, d.id, SarimFirestoreSchema.distributionToMap(d.copy(isDeleted = false, deletedAt = null, updatedAt = now)), now)
    // Bring back the buyer-ledger "Credit sale" row that was removed together with the distribution.
    if (!d.buyerId.isNullOrBlank()) {
      dao.getAllPaymentTransactions()
        .firstOrNull { it.isDeleted && it.category == MATERIAL_SALE_CATEGORY && it.materialId == d.id }
        ?.let { old ->
          dao.restorePaymentTransaction(old.id, now)
          val live = old.copy(isDeleted = false, deletedAt = null, updatedAt = now, syncPending = true)
          enqueueOutboxSet(SarimFirestoreSchema.COL_TRANSACTIONS, live.id, SarimFirestoreSchema.transactionToMap(live), now)
        }
    }
  }

  private suspend fun restoreBatchItem(id: String, now: Long): Boolean {
    val batch = dao.getAllFactoryBatches().firstOrNull { it.id == id }
    dao.restoreFactoryBatch(id, now)
    if (batch == null) return false
    var touchedFormula = false
    val allMatsNow = dao.getAllRawMaterials().filter { !it.isDeleted }.associateBy { it.id }
    val matsUsed = JsonCodecs.decodeFormulaMaterialsUsed(batch.materialsUsedJson)
    matsUsed.forEach { used ->
      allMatsNow[used.id]?.let { mat ->
        val updatedMat = mat.copy(
          stockKg = (mat.stockKg - used.quantity).coerceAtLeast(0.0),
          syncPending = true,
          updatedAt = now,
        )
        dao.upsertRawMaterial(updatedMat)
        enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, updatedMat.id, SarimFirestoreSchema.materialToMap(updatedMat), now)
      }
    }
    dao.getAllFormulas().firstOrNull { !it.isDeleted && it.id == batch.formulaId }?.let { f ->
      dao.upsertFormula(f.copy(unitsAvailable = f.unitsAvailable + batch.unitsProduced, syncPending = true, updatedAt = now))
      touchedFormula = true
    }
    enqueueOutboxSet(SarimFirestoreSchema.COL_FACTORY, batch.id, SarimFirestoreSchema.factoryBatchToMap(batch.copy(isDeleted = false, deletedAt = null, updatedAt = now)), now)
    return touchedFormula
  }

  private suspend fun restoreProductionItem(id: String, now: Long, state: RestoreState) {
    val prod = dao.getAllProductionEntries().firstOrNull { it.id == id }
    dao.restoreProductionEntry(id, now)
    if (prod == null) return
    if (!prod.isReturn && prod.formulaUnitsUsed > 0.0 && prod.formulaId.isNotBlank()) {
      dao.getAllFormulas().firstOrNull { !it.isDeleted && it.id == prod.formulaId }?.let { f ->
        dao.upsertFormula(
          f.copy(
            unitsAvailable = (f.unitsAvailable - prod.formulaUnitsUsed).coerceAtLeast(0.0),
            unitsUsed = f.unitsUsed + prod.formulaUnitsUsed,
            syncPending = true,
            updatedAt = now,
          )
        )
        state.touchedFormulas = true
      }
    }
    if (!prod.isReturn) {
      state.repricingDays += prod.storeKey to prod.dateStr.ifBlank { SarimFormat.dateInput(prod.dateEpoch) }
    }
    restorePhotosMatching(prefix = "prod:$id:", now = now)
    enqueueOutboxSet(SarimFirestoreSchema.COL_PRODUCTION, prod.id, SarimFirestoreSchema.productionToMap(prod.copy(isDeleted = false, deletedAt = null, updatedAt = now)), now)
  }

  private suspend fun restoreSaleItem(id: String, now: Long, state: RestoreState) {
    val sale = dao.getAllSales().firstOrNull { it.id == id }
    dao.restoreSale(id, now)
    if (sale == null) return
    val saleCol = if (sale.isRepSale) SarimFirestoreSchema.COL_REP else SarimFirestoreSchema.COL_SALES
    var finalSale = sale.copy(isDeleted = false, deletedAt = null, syncPending = true, updatedAt = now)

    // If the customer was renamed after this record was deleted, it comes back under the
    // customer's current name (matched by id) instead of reappearing as an orphan under the old one.
    if (sale.customerId.isNotBlank()) {
      dao.getAllCustomers().firstOrNull { !it.isDeleted && it.isRepCustomer == sale.isRepSale && it.id == sale.customerId }
        ?.takeIf { !it.name.equals(sale.customerName, ignoreCase = true) && sale.customerName.isNotBlank() }
        ?.let { liveCust ->
          finalSale = finalSale.copy(customerName = liveCust.name)
          dao.upsertSale(finalSale)
        }
    }

    // A restored part-payment goes back onto its credit sale's paid-so-far total.
    if ((sale.mode == "COLLECTION" || sale.isCollection) && !sale.relatedSaleId.isNullOrBlank() &&
      JsonCodecs.decodeAllocations(sale.allocationsJson).isEmpty()
    ) {
      dao.getAllSales().firstOrNull { it.id == sale.relatedSaleId && !it.isDeleted }?.let { parent ->
        val next = SarimLinkEngine.round2(parent.partialPaymentReceived + sale.totalValue)
        val updParent = parent.copy(partialPaymentReceived = next, syncPending = true, updatedAt = now)
        dao.upsertSale(updParent)
        enqueueOutboxSet(saleCol, updParent.id, SarimFirestoreSchema.saleToMap(updParent), now)
      }
    }

    if (sale.mode == "COLLECTION" || sale.isCollection) {
      val origAllocs = JsonCodecs.decodeAllocations(sale.allocationsJson)
      if (origAllocs.isNotEmpty()) {
        val activeSalesMap = dao.getAllSales().filter { !it.isDeleted }.associateBy { it.id }
        val validAllocs = mutableListOf<JsonCodecs.AllocationItem>()
        origAllocs.forEach { alloc ->
          val parent = activeSalesMap[alloc.saleId]
          if (parent != null && (parent.mode == "OLD_DEBT" || parent.transactionType == "OLD_DEBT" || (parent.mode == "SALE" && parent.paymentType == "CREDIT"))) {
            val parentAllocs = JsonCodecs.decodeCollectionAllocs(parent.collectionAllocsJson).toMutableList()
            if (parentAllocs.none { it.cid == sale.id }) {
              val newPartial = SarimLinkEngine.round2((parent.partialPaymentReceived + alloc.amount).coerceAtMost(parent.totalValue))
              val full = newPartial >= parent.totalValue - 0.01
              parentAllocs += JsonCodecs.CollectionAllocItem(cid = sale.id, amount = alloc.amount, full = full)
              val updParent = parent.copy(
                partialPaymentReceived = newPartial,
                creditReceived = full,
                collectionAllocsJson = JsonCodecs.encodeCollectionAllocs(parentAllocs),
                syncPending = true,
                updatedAt = now,
              )
              dao.upsertSale(updParent)
              enqueueOutboxSet(saleCol, updParent.id, SarimFirestoreSchema.saleToMap(updParent), now)
            }
            validAllocs += alloc
          }
        }
        if (validAllocs.size != origAllocs.size) {
          val cashCollected = sale.collectedAmount.takeIf { it > 0.0 } ?: sale.amountReceived
          val totalAlloc = validAllocs.sumOf { it.amount }
          val cashPaid = minOf(cashCollected, totalAlloc)
          val cashLeft = SarimLinkEngine.round2((cashCollected - cashPaid).coerceAtLeast(0.0))
          finalSale = finalSale.copy(
            allocationsJson = JsonCodecs.encodeAllocations(validAllocs),
            totalValue = if (validAllocs.isNotEmpty()) cashLeft else cashCollected,
            expiredAllocated = SarimLinkEngine.round2((totalAlloc - cashPaid).coerceAtLeast(0.0)),
          )
          dao.upsertSale(finalSale)
        }
      }
      if (sale.expiredQtyKg > 0.0 && !sale.isRepReturn) {
        dao.getAllRawMaterials().firstOrNull { !it.isDeleted && it.name.equals("CHORA", ignoreCase = true) }?.let { chora ->
          val updChora = chora.copy(
            stockKg = chora.stockKg + sale.expiredQtyKg,
            collectedKg = chora.collectedKg + sale.expiredQtyKg,
            syncPending = true,
            updatedAt = now,
          )
          dao.upsertRawMaterial(updChora)
          enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, updChora.id, SarimFirestoreSchema.materialToMap(updChora), now)
        }
      }
    }

    if (!SarimLinkEngine.isRepLinkedAdminSale(finalSale) && !finalSale.isRepReturn) {
      val cashCollected = if (finalSale.collectedAmount > 0.0) finalSale.collectedAmount else finalSale.amountReceived
      dao.getAllCustomers().firstOrNull {
        !it.isDeleted && it.isRepCustomer == finalSale.isRepSale &&
          (it.id == finalSale.customerId || it.name.equals(finalSale.customerName, ignoreCase = true))
      }?.let { cust ->
        val creditDelta = when (finalSale.mode) {
          "SALE" -> if (finalSale.paymentType == "CREDIT") finalSale.totalValue else 0.0
          "COLLECTION" -> -(cashCollected + finalSale.expiredValue)
          "MONEY_OUT" -> finalSale.totalValue.takeIf { it > 0.0 } ?: cashCollected
          "OLD_DEBT" -> finalSale.totalValue
          else -> 0.0
        }
        val qtyDelta = if (finalSale.mode == "SALE") finalSale.quantityKg else 0.0
        val valDelta = if (finalSale.mode == "SALE") finalSale.totalValue else 0.0
        val recDelta = when {
          finalSale.mode == "COLLECTION" -> cashCollected + finalSale.expiredValue
          finalSale.mode == "SALE" && finalSale.paymentType == "CASH" -> finalSale.totalValue
          else -> 0.0
        }
        val updatedCust = cust.copy(
          currentCredit = cust.currentCredit + creditDelta,
          totalQuantityKg = cust.totalQuantityKg + qtyDelta,
          totalSaleValue = cust.totalSaleValue + valDelta,
          totalReceived = cust.totalReceived + recDelta,
          syncPending = true,
          updatedAt = now,
        )
        dao.upsertCustomer(updatedCust)
        val custCol = if (updatedCust.isRepCustomer) SarimFirestoreSchema.COL_CLIENTS else SarimFirestoreSchema.COL_CUSTOMERS
        enqueueOutboxSet(custCol, updatedCust.id, SarimFirestoreSchema.customerToMap(updatedCust), now)
      }
    }

    finalSale.ledgerId?.takeIf { it.isNotBlank() && finalSale.addToLedger }?.let { lid ->
      if (dao.getAllDailyLedger().any { it.id == lid && it.isDeleted }) {
        dao.restoreLedgerEntry(lid, now)
        removeTombstoneAndEnqueueCloudDelete(lid, now)
        clearHardDeletedGuards(listOf(SarimFirestoreSchema.COL_DAILY_LEDGER to lid), now)
        state.touchedLedger = true
      }
    }
    enqueueOutboxSet(saleCol, finalSale.id, SarimFirestoreSchema.saleToMap(finalSale), now)
  }

  private suspend fun restorePaymentItem(
    id: String,
    targetIdsSet: Set<String>,
    now: Long,
    state: RestoreState,
  ) {
    val tx = dao.getAllPaymentTransactions().firstOrNull { it.id == id }
    dao.restorePaymentTransaction(id, now)
    if (tx == null) return
    if (tx.type == "EXPENSE" || tx.isExpense) {
      val catName = tx.category?.takeIf { it.isNotBlank() } ?: tx.entityOrExpenseName
      OperatingCategoriesHelper.append(dao, safeReader, uuidRegistry, catName, now)
    }
    restorePhotosMatching(
      keys = listOfNotNull("expense:$id", tx.expenseId?.takeIf { it.isNotBlank() }?.let { "expense:$it" }),
      now = now,
    )
    tx.expenseId?.let { expId ->
      dao.restoreExpense(expId, now)
      dao.getAllExpenses().firstOrNull { it.id == expId }?.let { exp ->
        enqueueOutboxSet(SarimFirestoreSchema.COL_EXPENSES, exp.id, SarimFirestoreSchema.expenseToMap(exp.copy(updatedAt = now)), now)
      }
      removeTombstoneAndEnqueueCloudDelete(expId, now)
      clearHardDeletedGuards(listOf(SarimFirestoreSchema.COL_EXPENSES to expId), now)
    }

    val txTargets = SarimLinkEngine.txMaterialIds(tx)
    val restoredLotOrMatTogether = tx.isPayable && tx.type == "PAYMENT_IN" && txTargets.any { it in targetIdsSet }
    val liveEntity = tx.entityId?.takeIf { it.isNotBlank() }?.let { eid ->
      dao.getAllPaymentEntities().firstOrNull { !it.isDeleted && it.id == eid }
    }
    if (liveEntity != null && !restoredLotOrMatTogether && tx.type != SarimLinkEngine.OPENING_ROW_TYPE) {
      val balDelta = if (tx.type == "PAYMENT_IN") tx.amount else -tx.amount
      val updEnt = liveEntity.copy(currentBalance = liveEntity.currentBalance + balDelta, syncPending = true, updatedAt = now)
      dao.upsertPaymentEntity(updEnt)
      enqueueOutboxSet(SarimFirestoreSchema.COL_ENTITIES, updEnt.id, SarimFirestoreSchema.entityToMap(updEnt), now)
    }
    // Same rename rule for payments: follow the entity's current name.
    if (liveEntity != null && !liveEntity.name.equals(tx.entityOrExpenseName, ignoreCase = true) && tx.type != "EXPENSE") {
      val renamed = tx.copy(isDeleted = false, deletedAt = null, entityOrExpenseName = liveEntity.name, syncPending = true, updatedAt = now)
      dao.upsertPaymentTransaction(renamed)
      enqueueOutboxSet(SarimFirestoreSchema.COL_TRANSACTIONS, renamed.id, SarimFirestoreSchema.transactionToMap(renamed), now)
    }

    // If recovering a standalone payable PAYMENT_IN invoice,
    // re-link any matching unlinked purchase lot / material back to this supplier.
    if (tx.isPayable && tx.type == "PAYMENT_IN" && liveEntity != null && !restoredLotOrMatTogether && txTargets.isNotEmpty()) {
      val affectedParentMatIds = linkedSetOf<String>()
      dao.getAllPurchases().filter { !it.isDeleted && it.id in txTargets && it.supplierId.isNullOrBlank() }.forEach { lot ->
        val payableAmt = if (txTargets.size <= 1 && tx.amount > 0.001) tx.amount else lot.totalAmount
        val relinked = lot.copy(
          supplierMode = "EXISTING",
          supplierId = liveEntity.id,
          supplierName = liveEntity.name,
          totalPayable = payableAmt,
          paymentStatus = if (payableAmt > 0.001) "pending" else "paid",
          syncPending = true,
          updatedAt = now,
        )
        dao.upsertPurchase(relinked)
        enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, relinked.id, SarimFirestoreSchema.purchaseLotToMap(relinked), now)
        affectedParentMatIds += relinked.materialId
      }
      dao.getAllRawMaterials().filter { !it.isDeleted && !it.purchasesTracked && it.id in txTargets && it.supplierId.isNullOrBlank() }.forEach { mat ->
        val relinked = mat.copy(
          supplierId = liveEntity.id,
          supplierName = liveEntity.name,
          pendingSupplierAmount = if (txTargets.size <= 1 && tx.amount > 0.001) tx.amount else mat.pendingSupplierAmount,
          paymentStatus = "pending",
          syncPending = true,
          updatedAt = now,
        )
        dao.upsertRawMaterial(relinked)
        enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, relinked.id, SarimFirestoreSchema.materialToMap(relinked), now)
      }
      if (affectedParentMatIds.isNotEmpty()) {
        val allLiveLots = dao.getAllPurchases().filter { !it.isDeleted }
        affectedParentMatIds.forEach { mId ->
          dao.getAllRawMaterials().firstOrNull { !it.isDeleted && it.id == mId }?.let { mat ->
            val newPending = allLiveLots.filter { it.materialId == mId }.sumOf { it.totalPayable.coerceAtLeast(0.0) }
            val updMat = mat.copy(
              pendingSupplierAmount = newPending,
              paymentStatus = if (newPending > 0.001) "pending" else "paid",
              supplierId = liveEntity.id,
              supplierName = liveEntity.name,
              syncPending = true,
              updatedAt = now,
            )
            dao.upsertRawMaterial(updMat)
            enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, updMat.id, SarimFirestoreSchema.materialToMap(updMat), now)
          }
        }
      }
    }

    val consumed = JsonCodecs.decodeConsumedCredits(tx.consumedCreditsJson)
    var consumedTotal = 0.0
    if (consumed.isNotEmpty()) {
      val allPay = dao.getAllPaymentTransactions()
      consumed.forEach { cItem ->
        allPay.firstOrNull { !it.isDeleted && it.id == cItem.id }?.let { inTx ->
          val take = if (cItem.amount > 0.0) cItem.amount else tx.amount
          consumedTotal += take
          val updIn = inTx.copy(
            supplierCreditAmount = (inTx.supplierCreditAmount - take).coerceAtLeast(0.0),
            syncPending = true,
            updatedAt = now,
          )
          dao.upsertPaymentTransaction(updIn)
          enqueueOutboxSet(SarimFirestoreSchema.COL_TRANSACTIONS, updIn.id, SarimFirestoreSchema.transactionToMap(updIn), now)
        }
      }
    }
    val payableAmt = (tx.amount - consumedTotal).coerceAtLeast(0.0)
    if (tx.isPayable && tx.type == "PAYMENT_OUT" && payableAmt > 0.001) {
      var rem = payableAmt
      val matIds = txTargets.toList()
      val lots = dao.getAllPurchases()
        .filter {
          !it.isDeleted && it.totalPayable > 0.001 && if (matIds.isNotEmpty()) {
            it.id in matIds || it.materialId in matIds
          } else {
            !tx.entityId.isNullOrBlank() && it.supplierId == tx.entityId
          }
        }
        .sortedBy { it.dateEpoch }
      val matDeltas = linkedMapOf<String, Double>()
      for (lot in lots) {
        if (rem <= 0.001) break
        val take = minOf(rem, lot.totalPayable)
        rem -= take
        val left = (lot.totalPayable - take).coerceAtLeast(0.0)
        val updLot = lot.copy(
          totalPayable = left,
          paymentStatus = if (left <= 0.001) "paid" else "pending",
          syncPending = true,
          updatedAt = now,
        )
        dao.upsertPurchase(updLot)
        enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, updLot.id, SarimFirestoreSchema.purchaseLotToMap(updLot), now)
        matDeltas[lot.materialId] = (matDeltas[lot.materialId] ?: 0.0) + take
      }
      if (rem > 0.001 && matIds.isNotEmpty()) {
        matIds.firstOrNull { mId -> dao.getAllRawMaterials().any { !it.isDeleted && it.id == mId } }?.let { mId ->
          matDeltas[mId] = (matDeltas[mId] ?: 0.0) + rem
        }
      }
      matDeltas.forEach { (matId, delta) ->
        if (delta <= 0.001) return@forEach
        dao.getAllRawMaterials().firstOrNull { !it.isDeleted && it.id == matId }?.let { mat ->
          val left = (mat.pendingSupplierAmount - delta).coerceAtLeast(0.0)
          val updMat = mat.copy(
            pendingSupplierAmount = left,
            paymentStatus = if (left <= 0.001) "paid" else "pending",
            syncPending = true,
            updatedAt = now,
          )
          dao.upsertRawMaterial(updMat)
          enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, updMat.id, SarimFirestoreSchema.materialToMap(updMat), now)
        }
      }
    }
    tx.ledgerId?.takeIf { it.isNotBlank() && tx.addToLedger }?.let { lid ->
      if (dao.getAllDailyLedger().any { it.id == lid && it.isDeleted }) {
        dao.restoreLedgerEntry(lid, now)
        removeTombstoneAndEnqueueCloudDelete(lid, now)
        clearHardDeletedGuards(listOf(SarimFirestoreSchema.COL_DAILY_LEDGER to lid), now)
        state.touchedLedger = true
      }
    }
    enqueueOutboxSet(SarimFirestoreSchema.COL_TRANSACTIONS, tx.id, SarimFirestoreSchema.transactionToMap(tx.copy(isDeleted = false, deletedAt = null, updatedAt = now)), now)
  }

  private suspend fun restoreStockTransferItem(id: String, now: Long) {
    dao.restoreStockTransfer(id, now)
    dao.getAllStockTransfers().firstOrNull { it.id == id }?.let { tr ->
      removeTombstoneAndEnqueueCloudDelete(tr.id, now)
      removeTombstoneAndEnqueueCloudDelete(tr.outDocId, now)
      removeTombstoneAndEnqueueCloudDelete(tr.inDocId, now)
      clearHardDeletedGuards(
        listOf(
          SarimFirestoreSchema.COL_PRODUCTION to tr.id,
          SarimFirestoreSchema.COL_PRODUCTION to tr.outDocId,
          SarimFirestoreSchema.COL_PRODUCTION to tr.inDocId,
        ),
        now,
      )
      val (singleId, singleMap) = SarimFirestoreSchema.stockTransferToSingleMap(tr.copy(isDeleted = false, deletedAt = null, updatedAt = now))
      enqueueOutboxSet(SarimFirestoreSchema.COL_PRODUCTION, singleId, singleMap, now)
    }
  }

  private suspend fun restorePaymentTransferItem(id: String, now: Long) {
    dao.restorePaymentTransfer(id, now)
    dao.getAllPaymentTransfers().firstOrNull { it.id == id }?.let { tr ->
      removeTombstoneAndEnqueueCloudDelete(tr.id, now)
      removeTombstoneAndEnqueueCloudDelete(tr.outDocId, now)
      removeTombstoneAndEnqueueCloudDelete(tr.inDocId, now)
      dao.getAllPaymentEntities().firstOrNull { !it.isDeleted && it.id == tr.fromEntityId }?.let { fromEnt ->
        val upd = fromEnt.copy(currentBalance = fromEnt.currentBalance - tr.amount, syncPending = fromEnt.syncPending, updatedAt = now)
        dao.upsertPaymentEntity(upd)
      }
      dao.getAllPaymentEntities().firstOrNull { !it.isDeleted && it.id == tr.toEntityId }?.let { toEnt ->
        val upd = toEnt.copy(currentBalance = toEnt.currentBalance + tr.amount, syncPending = toEnt.syncPending, updatedAt = now)
        dao.upsertPaymentEntity(upd)
      }
      restorePhotosMatching(keys = listOf("expense:${tr.id}", "expense:${tr.outDocId}", "expense:${tr.inDocId}"), now = now)
      clearHardDeletedGuards(
        listOf(
          SarimFirestoreSchema.COL_TRANSACTIONS to tr.id,
          SarimFirestoreSchema.COL_TRANSACTIONS to tr.outDocId,
          SarimFirestoreSchema.COL_TRANSACTIONS to tr.inDocId,
        ),
        now,
      )
      val (singleId, singleMap) = SarimFirestoreSchema.paymentTransferToSingleMap(tr.copy(isDeleted = false, deletedAt = null, updatedAt = now))
      enqueueOutboxSet(SarimFirestoreSchema.COL_TRANSACTIONS, singleId, singleMap, now)
    }
  }

  private suspend fun restoreSettlementItem(
    id: String,
    targetIdsSet: Set<String>,
    now: Long,
    state: RestoreState,
  ) {
    val s = dao.getAllSettlements().firstOrNull { it.id == id }
    dao.restoreSettlement(id, now)
    if (s == null) return
    s.returnLogId?.takeIf { it.isNotBlank() && it !in targetIdsSet }?.let { rLogId ->
      dao.restoreReturnLog(rLogId, now)
      dao.getAllReturns().firstOrNull { it.id == rLogId }?.let { log ->
        enqueueOutboxSet(SarimFirestoreSchema.COL_RETURNS, log.id, SarimFirestoreSchema.returnLogToMap(log.copy(updatedAt = now)), now)
      }
      removeTombstoneAndEnqueueCloudDelete(rLogId, now)
      clearHardDeletedGuards(listOf(SarimFirestoreSchema.COL_RETURNS to rLogId), now)
    }
    s.returnEntryId?.takeIf { it.isNotBlank() && it !in targetIdsSet }?.let { rEntryId ->
      dao.restoreProductionEntry(rEntryId, now)
      dao.getAllProductionEntries().firstOrNull { it.id == rEntryId }?.let { prod ->
        enqueueOutboxSet(SarimFirestoreSchema.COL_PRODUCTION, prod.id, SarimFirestoreSchema.productionToMap(prod.copy(updatedAt = now)), now)
      }
      removeTombstoneAndEnqueueCloudDelete(rEntryId, now)
      clearHardDeletedGuards(listOf(SarimFirestoreSchema.COL_PRODUCTION to rEntryId), now)
    }
    s.transferSaleId?.takeIf { it.isNotBlank() && it !in targetIdsSet }?.let { tSaleId ->
      dao.restoreSale(tSaleId, now)
      dao.getAllSales().firstOrNull { it.id == tSaleId }?.let { trSale ->
        enqueueOutboxSet(SarimFirestoreSchema.COL_SALES, trSale.id, SarimFirestoreSchema.saleToMap(trSale.copy(updatedAt = now)), now)
      }
      removeTombstoneAndEnqueueCloudDelete(tSaleId, now)
      clearHardDeletedGuards(listOf(SarimFirestoreSchema.COL_SALES to tSaleId), now)
    }

    val linkedSalesIds = JsonCodecs.decodeStrings(s.linkedSalesIdsJson).toSet()
    val linkedRepSalesIds = JsonCodecs.decodeStrings(s.linkedRepSalesIdsJson).toSet()
    val linkedRepReturnIds = JsonCodecs.decodeStrings(s.linkedRepReturnIdsJson).toSet()
    val settleDate = SarimFormat.dateInput(now)
    val settleTime = SarimFormat.formatTime(now)
    dao.getAllSales().filter { !it.isDeleted }.forEach { sale ->
      if (!sale.isRepSale && sale.id in linkedSalesIds) {
        val isDeliverySale = sale.mode == "SALE" && sale.transactionType != "OLD_DEBT"
        val relinked = sale.copy(
          paymentType = if (isDeliverySale) "CASH" else sale.paymentType,
          amountReceived = if (isDeliverySale) sale.totalValue else sale.amountReceived,
          creditReceived = true,
          creditReceivedDate = sale.creditReceivedDate ?: settleDate,
          creditReceivedTime = sale.creditReceivedTime ?: settleTime,
          creditReceivedManually = true,
          usedInCalcId = s.id,
          syncPending = true,
          updatedAt = now,
        )
        dao.upsertSale(relinked)
        enqueueOutboxSet(SarimFirestoreSchema.COL_SALES, relinked.id, SarimFirestoreSchema.saleToMap(relinked), now)
      } else if (sale.isRepSale && sale.id in linkedRepSalesIds) {
        val markPaid = SarimLinkEngine.isRepCreditSale(sale)
        val relinked = sale.copy(
          usedInCalcId = s.id,
          creditReceived = if (markPaid) true else sale.creditReceived,
          creditReceivedDate = if (markPaid) (sale.creditReceivedDate ?: settleDate) else sale.creditReceivedDate,
          creditReceivedTime = if (markPaid) (sale.creditReceivedTime ?: settleTime) else sale.creditReceivedTime,
          creditReceivedManually = if (markPaid) true else sale.creditReceivedManually,
          syncPending = true,
          updatedAt = now,
        )
        dao.upsertSale(relinked)
        enqueueOutboxSet(SarimFirestoreSchema.COL_REP, relinked.id, SarimFirestoreSchema.saleToMap(relinked), now)
      } else if (!sale.isRepSale && sale.isRepReturn && sale.id in linkedRepReturnIds) {
        val relinked = sale.copy(usedInCalcId = s.id, syncPending = true, updatedAt = now)
        dao.upsertSale(relinked)
        enqueueOutboxSet(SarimFirestoreSchema.COL_SALES, relinked.id, SarimFirestoreSchema.saleToMap(relinked), now)
      }
    }

    if (s.expiredKg > 0.0 && s.expiredApplied) {
      dao.getAllRawMaterials().firstOrNull { !it.isDeleted && it.name.equals("CHORA", ignoreCase = true) }?.let { chora ->
        val updChora = chora.copy(
          stockKg = chora.stockKg + s.expiredKg,
          collectedKg = chora.collectedKg + s.expiredKg,
          syncPending = true,
          updatedAt = now,
        )
        dao.upsertRawMaterial(updChora)
        enqueueOutboxSet(SarimFirestoreSchema.COL_INVENTORY, updChora.id, SarimFirestoreSchema.materialToMap(updChora), now)
      }
    }

    if (s.addToLedger) {
      dao.getAllDailyLedger().filter { it.isDeleted && it.sourceType == "CALCULATOR" && it.sourceId == s.id }.forEach { l ->
        dao.restoreLedgerEntry(l.id, now)
        removeTombstoneAndEnqueueCloudDelete(l.id, now)
        clearHardDeletedGuards(listOf(SarimFirestoreSchema.COL_DAILY_LEDGER to l.id), now)
        state.touchedLedger = true
      }
    }
    JsonCodecs.decodeLineItems(s.expenseItemsJson).forEach {
      OperatingCategoriesHelper.appendSettlementCategory(dao, safeReader, uuidRegistry, SarimFirestoreSchema.COL_FIELD_EXP_CATS, it.category, now)
    }
    JsonCodecs.decodeLineItems(s.commissionItemsJson).forEach {
      OperatingCategoriesHelper.appendSettlementCategory(dao, safeReader, uuidRegistry, SarimFirestoreSchema.COL_COMM_CATS, it.category, now)
    }
    enqueueOutboxSet(SarimFirestoreSchema.COL_CALCULATOR, s.id, SarimFirestoreSchema.settlementToMap(s.copy(isDeleted = false, deletedAt = null, updatedAt = now)), now)
  }

  private suspend fun repriceRestoredProductionDays(
    repricingDays: Set<Pair<String, String>>,
    now: Long,
  ) {
    val allProd = dao.getAllProductionEntries().filter { !it.isDeleted && !it.isReturn }
    val allSales = dao.getAllSales().filter { !it.isDeleted && !it.isRepSale && it.mode == "SALE" }
    repricingDays.forEach { (storeKey, dateStr) ->
      val dayProd = allProd.filter {
        it.storeKey == storeKey && (it.dateStr.ifBlank { SarimFormat.dateInput(it.dateEpoch) } == dateStr)
      }
      val totalKg = dayProd.sumOf { it.netWeightKg }
      val totalCost = dayProd.sumOf { it.totalFormulaCost }
      if (totalKg > 0.0001) {
        val avgCostPerKg = SarimLinkEngine.round2(totalCost / totalKg)
        allSales.filter { s ->
          s.storeKey == storeKey && (s.dateStr.ifBlank { SarimFormat.dateInput(s.dateEpoch) } == dateStr) && !s.isRepTransfer
        }.forEach { sale ->
          val newCost = SarimLinkEngine.round2(sale.quantityKg * avgCostPerKg)
          val newProfit = SarimLinkEngine.round2(sale.totalValue - newCost)
          if (kotlin.math.abs(sale.totalCost - newCost) > 0.05 || kotlin.math.abs(sale.profit - newProfit) > 0.05) {
            val upd = sale.copy(totalCost = newCost, profit = newProfit, syncPending = true, updatedAt = now)
            dao.upsertSale(upd)
            enqueueOutboxSet(SarimFirestoreSchema.COL_SALES, upd.id, SarimFirestoreSchema.saleToMap(upd), now)
          }
        }
      }
    }
  }
}
