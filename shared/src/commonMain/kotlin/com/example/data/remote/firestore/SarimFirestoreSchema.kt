package com.example.data.remote.firestore

import kotlin.concurrent.Volatile

import com.example.platform.epochMillis

import com.example.data.local.*
import com.example.data.model.EditHistoryEntry
import com.example.data.model.FormulaIngredient
import com.example.data.repository.SarimLinkEngine
import com.example.data.repository.summary.SarimMixCalcRecords
import com.example.util.format.SarimFormat
import com.example.platform.PlatformTime
import com.example.platform.SarimJsonArray
import com.example.platform.SarimJsonObject
import com.example.data.local.codec.*
/**
 * Exact Firestore collection paths, singleton document paths, SQLite/KV key names,
 * and bidirectional serialization contracts.
 */
object SarimFirestoreSchema {
  const val COL_PRODUCTION = "production"
  const val COL_SALES = "sales"
  const val COL_REP = "rep"
  const val COL_CLIENTS = "clients"
  const val COL_CUSTOMERS = "customers"
  const val COL_TRANSACTIONS = "transactions"
  const val COL_ENTITIES = "entities"
  const val COL_INVENTORY = "inventory"
  const val COL_FACTORY = "factory"
  const val COL_RETURNS = "returns"
  /** Raw material distributions (stock out + buyer receivable): users/{uid}/vendor_distributions/{id}. */
  const val COL_VENDOR_DISTRIBUTIONS = "vendor_distributions"
  const val COL_EXPENSES = "expenses"
  const val COL_CALCULATOR = "calculator"
  const val COL_PENDING = "pending"
  const val COL_DELETIONS = "deletions"
  const val COL_PHOTOS = "photos"
  const val COL_STORES = "stores"
  const val COL_FORMULAS = "formulas"
  const val COL_DAILY_LEDGER = "daily_ledger"
  const val COL_CATEGORIES = "categories"
  const val COL_FIELD_EXP_CATS = "field_expense_categories"
  const val COL_COMM_CATS = "commission_categories"
  const val COL_SETTINGS = "settings"

  val RECORD_COLLECTIONS = listOf(
    COL_PRODUCTION, COL_SALES, COL_CALCULATOR, COL_REP,
    COL_CLIENTS, COL_CUSTOMERS, COL_TRANSACTIONS, COL_ENTITIES,
    COL_INVENTORY, COL_FACTORY, COL_RETURNS, COL_EXPENSES, COL_VENDOR_DISTRIBUTIONS,
  )

  val GATED_COLLECTIONS = setOf(
    COL_PRODUCTION, COL_SALES, COL_REP, COL_CLIENTS, COL_CUSTOMERS, COL_CALCULATOR,
    COL_INVENTORY, COL_FACTORY, COL_ENTITIES, COL_TRANSACTIONS, COL_EXPENSES, COL_RETURNS, COL_VENDOR_DISTRIBUTIONS,
  )

  fun isGatedCollection(col: String): Boolean = col in GATED_COLLECTIONS

  fun pendingId(collection: String, docId: String): String =
    "${collection}__${docId.replace("/", "_")}"

  private val PENDING_LABELS = mapOf(
    COL_REP to "Sale",
    COL_SALES to "Sale",
    COL_TRANSACTIONS to "Payment",
    COL_EXPENSES to "Expense",
    COL_PRODUCTION to "Production entry",
    COL_FACTORY to "Factory entry",
    COL_CLIENTS to "Customer",
    COL_CUSTOMERS to "Customer",
    COL_INVENTORY to "Raw material",
    COL_ENTITIES to "Entity",
    COL_RETURNS to "Return",
    COL_VENDOR_DISTRIBUTIONS to "Material Sale",
    COL_CALCULATOR to "Calculation",
  )

  fun labelForPending(collection: String): String = PENDING_LABELS[collection] ?: "Record"

  fun categoryForPending(collection: String): String = when (collection.lowercase()) {
    COL_SALES, COL_REP, COL_CALCULATOR -> "Sales"
    COL_TRANSACTIONS, COL_ENTITIES -> "Payments"
    COL_EXPENSES -> "Expenses"
    COL_PRODUCTION -> "Production"
    COL_FACTORY -> "Factory"
    COL_INVENTORY -> "Stock"
    COL_CUSTOMERS, COL_CLIENTS -> "Customers"
    else -> "Other"
  }

  private fun pendingAmountText(d: Map<String, Any?>): String {
    val amtRaw = d["totalValue"] ?: d["amount"]
    if (amtRaw != null) {
      val v = amtRaw.toString().toDoubleOrNull()
      if (v != null && v.isFinite()) return SarimFormat.formatRs(v)
    }
    val netRaw = d["net"]
    if (netRaw != null) {
      val v = netRaw.toString().toDoubleOrNull()
      if (v != null && v.isFinite()) return "${kotlin.math.abs(v)} kg"
    }
    val unitsRaw = d["units"]
    if (unitsRaw != null) {
      val v = unitsRaw.toString().toDoubleOrNull()
      if (v != null && v != 0.0 && v.isFinite()) return "$v units"
    }
    return ""
  }

  fun summarizePending(
    collection: String,
    docId: String,
    action: String,
    isEdit: Boolean,
    data: Map<String, Any?>?,
  ): Map<String, String> {
    val label = labelForPending(collection)
    if (action == "delete") {
      return linkedMapOf(
        "title" to "Delete ${label.lowercase()}",
        "body" to "Remove ${label.lowercase()} ${docId.take(8)}",
      )
    }
    val d = data.orEmpty()
    val explicitWho = listOf("customerName", "entityName", "name", "description", "formulaName", "seller", "store")
      .firstNotNullOfOrNull { k -> d[k]?.toString()?.trim()?.takeIf { it.isNotEmpty() } }
    val historySummary = (d["editHistory"] as? List<*>)
      ?.firstOrNull()
      ?.let { it as? Map<*, *> }
      ?.get("summary")
      ?.toString()
      ?.trim()
      ?.takeIf { it.isNotEmpty() }
    val changedLabels = (d["editHistory"] as? List<*>)
      ?.firstOrNull()
      ?.let { it as? Map<*, *> }
      ?.let { it["changes"] as? List<*> }
      ?.mapNotNull { ch -> (ch as? Map<*, *>)?.get("label")?.toString()?.trim()?.takeIf { it.isNotEmpty() } }
      ?.distinct()
      ?.joinToString(", ")
      ?.takeIf { it.isNotEmpty() }
      ?: d.keys.filter { it !in setOf("id", "updatedAt", "syncedAt", "editHistory", "createdAt", "timestamp", "locationConfirmed") }
        .joinToString(", ")
        .takeIf { it.isNotEmpty() && isEdit }
    val who = explicitWho ?: historySummary.orEmpty()
    val amtText = pendingAmountText(d)
    val detailText = if (explicitWho == null && isEdit && !changedLabels.isNullOrBlank()) changedLabels else amtText
    val parts = listOf(who, detailText).filter { it.isNotBlank() }
    return linkedMapOf(
      "title" to "${if (isEdit) "Change" else "New"} ${label.lowercase()}",
      "body" to (parts.joinToString(" — ").ifBlank { label }),
    )
  }

  fun buildPendingDocMap(
    collection: String,
    docId: String,
    action: String,
    data: Map<String, Any?>?,
    whoUid: String,
    whoName: String,
    whoEmail: String,
    nowMs: Long = epochMillis(),
    isEdit: Boolean = false,
  ): Map<String, Any?> {
    val cleanAction = if (action == "delete") "delete" else "set"
    val cleanData = if (cleanAction == "delete") null else data?.toMap()
    val pid = pendingId(collection, docId)
    val summary = summarizePending(collection, docId, cleanAction, isEdit, cleanData)
    val doc = linkedMapOf<String, Any?>(
      "id" to pid,
      "collection" to collection,
      "docId" to docId,
      "action" to cleanAction,
      "data" to cleanData,
      "isEdit" to isEdit,
      "status" to "pending",
      "submittedBy" to linkedMapOf(
        "uid" to whoUid,
        "name" to whoName,
        "email" to whoEmail,
      ),
      "submittedAt" to nowMs,
      "summary" to summary,
    )
    return doc
  }

  fun settingsConfigDocPayload(
    fyCloseCount: Int,
    lastYearClosedAt: Long?,
    lastYearClosedDate: String?,
    settingsTs: Long,
    reps: List<String>,
    repsTs: Long,
    repProfile: String? = null,
    defaultStoreKey: String? = null,
    defaultStoreTs: Long = 0L,
    now: Long = epochMillis(),
  ): Map<String, Any?> {
    val settingsObj = linkedMapOf<String, Any?>(
      "fyCloseCount" to fyCloseCount,
      "lastYearClosedAt" to lastYearClosedAt,
      "lastYearClosedDate" to lastYearClosedDate,
    ).filterValues { it != null }
    val payload = linkedMapOf<String, Any?>(
      "settings" to settingsObj,
      "settings_timestamp" to settingsTs,
      "reps" to reps,
      "reps_timestamp" to repsTs,
      "repProfile" to (repProfile ?: reps.firstOrNull() ?: ""),
      "repProfile_timestamp" to now,
      "synced" to isoUtc(now),
    )
    // Default store for Calculator / Rep Sales pricing (blank string = cleared). Only sent once the user has chosen one.
    if (defaultStoreKey != null) {
      payload["defaultStoreKey"] = defaultStoreKey
      payload["defaultStoreKey_timestamp"] = defaultStoreTs
    }
    return payload
  }

  fun teamDocPayload(reps: List<String>, now: Long = epochMillis()): Map<String, Any?> = linkedMapOf(
    "reps" to reps,
    "updated" to now,
    "synced" to isoUtc(now),
  )

  fun yearCloseSignalPayload(
    type: String,
    triggeredAt: Long,
    triggeredBy: String,
    fyCloseCount: Int,
  ): Map<String, Any?> = linkedMapOf(
    "type" to type,
    "triggeredAt" to triggeredAt,
    "triggeredBy" to triggeredBy,
    "fyCloseCount" to fyCloseCount,
  )

  const val TOMBSTONE_EXPIRY_MS = 90L * 24L * 60L * 60L * 1000L

  fun isoUtc(ms: Long = epochMillis()): String = PlatformTime.utcIsoString(ms)

  /** Lets a platform layer (Firestore) convert its own timestamp type to epoch millis. */
  @Volatile var externalEpochReader: ((Any) -> Long?)? = null

  fun parseEpoch(
    value: Any?,
    fallbackDateStr: String? = null,
    defaultEpoch: Long = epochMillis(),
  ): Long {
    if (value != null) externalEpochReader?.invoke(value)?.let { return it }
    when (value) {
      is Number -> return value.toLong()
      is String -> {
        value.toLongOrNull()?.let { return it }
        PlatformTime.parseIsoInstant(value)?.let { return it }
        PlatformTime.parsePattern(value, "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", utc = true)?.let { return it }
        PlatformTime.parsePattern(value, "yyyy-MM-dd'T'HH:mm:ss'Z'", utc = true)?.let { return it }
      }
    }
    if (!fallbackDateStr.isNullOrBlank()) {
      PlatformTime.parsePattern(fallbackDateStr, "yyyy-MM-dd")?.let { return it }
    }
    return defaultEpoch
  }

  fun num(value: Any?, default: Double = 0.0): Double = when (value) {
    is Number -> value.toDouble().takeIf { it.isFinite() } ?: default
    is String -> value.toDoubleOrNull()?.takeIf { it.isFinite() } ?: default
    else -> default
  }

  fun str(value: Any?, default: String = ""): String = value?.toString() ?: default

  fun bool(value: Any?, default: Boolean = false): Boolean = when (value) {
    is Boolean -> value
    is String -> value.equals("true", ignoreCase = true)
    is Number -> value.toInt() != 0
    else -> default
  }

  /** Base64 of the UTF-8 key with `+`, `/` and `=` replaced. */
  @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
  fun photoDocId(photoKey: String): String =
    kotlin.io.encoding.Base64.UrlSafe.withPadding(kotlin.io.encoding.Base64.PaddingOption.ABSENT)
      .encode(photoKey.encodeToByteArray())

  fun editHistoryToMaps(rawJson: String): List<Map<String, Any?>> =
    JsonCodecs.decodeEditHistory(rawJson).map { item ->
      linkedMapOf<String, Any?>(
        "timestamp" to item.timestamp,
        "at" to isoUtc(item.timestamp),
        "by" to item.by.ifBlank { "Admin" },
        "summary" to item.summary,
        "changes" to item.changes.map { ch ->
          linkedMapOf<String, Any?>(
            "f" to ch.fieldKey,
            "label" to ch.label,
            "from" to ch.from,
            "to" to ch.to,
          )
        },
      )
    }

  fun mapEditHistoryFromRemote(raw: Any?): String {
    val arr = raw as? List<*> ?: return "[]"
    val parsed = arr.mapNotNull { entry ->
      val m = entry as? Map<*, *> ?: return@mapNotNull null
      val changesRaw = m["changes"] as? List<*>
      val changes = changesRaw.orEmpty().mapNotNull { ch ->
        val cm = ch as? Map<*, *> ?: return@mapNotNull null
        com.example.data.model.EditHistoryChange(
          fieldKey = str(cm["f"]).ifBlank { str(cm["fieldKey"]) },
          label = str(cm["label"]).ifBlank { str(cm["f"]) },
          from = cm["from"]?.toString().orEmpty(),
          to = cm["to"]?.toString().orEmpty(),
        )
      }
      val by = str(m["by"])
      val fallbackSummary = if (changes.isNotEmpty()) {
        changes.joinToString(" · ") { c ->
          val fDisp = c.from.ifBlank { "—" }
          val tDisp = c.to.ifBlank { "—" }
          "${c.label.ifBlank { c.fieldKey }}: $fDisp to $tDisp"
        }
      } else ""
      val summary = str(m["summary"]).ifBlank { str(m["note"]) }.ifBlank { fallbackSummary }
      if (summary.isBlank() && changes.isEmpty()) return@mapNotNull null
      EditHistoryEntry(
        timestamp = parseEpoch(m["timestamp"] ?: m["at"]),
        summary = summary,
        by = by,
        changes = changes,
      )
    }
    return JsonCodecs.encodeEditHistory(parsed)
  }

  fun categoriesDocPayload(colKey: String, categories: List<String>, ts: Long): Map<String, Any?> = linkedMapOf(
    colKey to categories,
    "${colKey}_timestamp" to ts,
    "synced" to isoUtc(ts),
  )

  // ---------- PRODUCTION (users/{uid}/production/{id}) ----------

  fun productionToMap(e: ProductionEntryEntity): Map<String, Any?> {
    val formulaMats = JsonCodecs.decodeFormulaMaterialsUsed(e.formulaMaterialsJson).map {
      linkedMapOf<String, Any?>(
        "id" to it.id,
        "name" to it.name,
        "quantity" to it.quantity,
        "cost" to it.cost,
      )
    }
    val out = linkedMapOf<String, Any?>(
      "id" to e.id,
      "date" to e.dateStr.ifBlank { SarimFormat.dateInput(e.dateEpoch) },
      "time" to e.timeStr.ifBlank { SarimFormat.formatTime(e.dateEpoch) },
      "store" to e.storeKey,
      "storeName" to e.storeName,
      "net" to e.netWeightKg,
      "cp" to e.costPerKg,
      "sp" to e.salePricePerKg,
      "totalCost" to e.totalFormulaCost,
      "totalSale" to e.totalValue,
      "profit" to e.totalProfit,
      "formulaUnits" to e.formulaUnitsUsed,
      "formulaId" to e.formulaId,
      "formulaName" to e.formulaName,
      "formulaCost" to e.totalFormulaCost,
      "formulaMaterials" to formulaMats,
      "grossWt" to e.grossWeightKg,
      "contWt" to e.containerWeightKg,
      "paymentStatus" to e.paymentStatus,
      "photoKeys" to JsonCodecs.decodeStrings(e.photoUrisJson).mapIndexed { idx, raw ->
        if (raw.startsWith("data:", ignoreCase = true) || raw.length > 512) "prod:${e.id}:$idx" else raw
      },
      "editHistory" to editHistoryToMaps(e.editHistoryJson),
      "createdBy" to e.createdBy,
      "recordDate" to e.dateEpoch,
      "timestamp" to e.createdAt,
      "createdAt" to e.createdAt,
      "isEdited" to e.isEdited,
      "editedAt" to e.editedAt,
      "isMerged" to e.isMerged,
      "managedBy" to e.managedBy,
      "updatedAt" to e.updatedAt,
      "syncedAt" to isoUtc(e.updatedAt),
    )
    if (e.isReturn) {
      out["isReturn"] = true
      out["returnedBy"] = e.returnedBy
      out["returnNote"] = e.returnNote
      out["returnLogId"] = e.returnLogId
    }
    return out
  }

  fun mapToProduction(id: String, m: Map<String, Any?>): ProductionEntryEntity? {
    if (bool(m["_placeholder"]) || bool(m["isTransfer"])) return null
    val dateStr = str(m["date"], SarimFormat.dateInput(epochMillis()))
    val epoch = parseEpoch(m["recordDate"] ?: m["timestamp"], dateStr)
    val net = num(m["net"])
    val gross = num(m["grossWt"], net)
    val cont = num(m["contWt"])
    val cp = num(m["cp"])
    val sp = num(m["sp"])
    val units = num(m["formulaUnits"])
    val fCost = num(m["formulaCost"], num(m["totalCost"]))
    val totalSale = num(m["totalSale"], net * sp)
    val profit = num(m["profit"], totalSale - fCost)
    val photosRaw = (m["photoKeys"] as? List<*>)?.mapNotNull { it?.toString() }.orEmpty()
    val fMats = (m["formulaMaterials"] as? List<*>)?.mapNotNull { item ->
      val obj = item as? Map<*, *> ?: return@mapNotNull null
      JsonCodecs.FormulaMaterialUsed(
        id = str(obj["id"]),
        name = str(obj["name"]),
        quantity = num(obj["quantity"]),
        cost = num(obj["cost"]),
      )
    }.orEmpty()
    val isDel = bool(m["isDeleted"])
    return ProductionEntryEntity(
      id = id,
      dateEpoch = epoch,
      storeKey = str(m["store"]),
      storeName = str(m["storeName"], str(m["store"]).uppercase()),
      formulaId = str(m["formulaId"]),
      formulaName = str(m["formulaName"], "Formula"),
      grossWeightKg = gross,
      containerWeightKg = cont,
      netWeightKg = net,
      formulaUnitsUsed = units,
      formulaUnitCost = if (units > 0.0001) fCost / units else 0.0,
      totalFormulaCost = fCost,
      costPerKg = cp,
      salePricePerKg = sp,
      profitPerKg = sp - cp,
      totalValue = totalSale,
      totalProfit = profit,
      photoUrisJson = JsonCodecs.encodeStrings(photosRaw),
      dateStr = dateStr,
      timeStr = str(m["time"]),
      paymentStatus = str(m["paymentStatus"], "CASH"),
      formulaMaterialsJson = JsonCodecs.encodeFormulaMaterialsUsed(fMats),
      isReturn = bool(m["isReturn"]),
      returnedBy = m["returnedBy"]?.toString(),
      returnNote = m["returnNote"]?.toString(),
      returnLogId = m["returnLogId"]?.toString(),
      editHistoryJson = mapEditHistoryFromRemote(m["editHistory"]),
      createdBy = m["createdBy"]?.toString(),
      isDeleted = isDel,
      deletedAt = if (isDel) parseEpoch(m["deletedAt"] ?: m["updatedAt"] ?: epoch) else null,
      isEdited = bool(m["isEdited"]),
      editedAt = m["editedAt"]?.toString(),
      isMerged = bool(m["isMerged"]),
      managedBy = m["managedBy"]?.toString(),
      syncPending = false,
      createdAt = parseEpoch(m["createdAt"] ?: epoch),
      updatedAt = parseEpoch(m["updatedAt"] ?: epoch),
    )
  }

  fun stockTransferToOutInMaps(e: StockTransferEntity): Pair<Pair<String, Map<String, Any?>>, Pair<String, Map<String, Any?>>> {
    val date = e.dateStr.ifBlank { SarimFormat.dateInput(e.dateEpoch) }
    val outMap = linkedMapOf<String, Any?>(
      "id" to e.outDocId,
      "date" to date,
      "store" to e.fromStoreKey,
      "net" to e.quantityKg,
      "isTransfer" to true,
      "transferDirection" to "out",
      "transferPairId" to e.id,
      "transferPeerStore" to e.toStoreKey,
      "transferNote" to e.note,
      "timestamp" to e.dateEpoch,
      "createdAt" to e.createdAt,
      "updatedAt" to e.updatedAt,
      "syncedAt" to isoUtc(e.updatedAt),
    )
    val inMap = linkedMapOf<String, Any?>(
      "id" to e.inDocId,
      "date" to date,
      "store" to e.toStoreKey,
      "net" to e.quantityKg,
      "isTransfer" to true,
      "transferDirection" to "in",
      "transferPairId" to e.id,
      "transferPeerStore" to e.fromStoreKey,
      "transferNote" to e.note,
      "timestamp" to e.dateEpoch,
      "createdAt" to e.createdAt,
      "updatedAt" to e.updatedAt,
      "syncedAt" to isoUtc(e.updatedAt),
    )
    return (e.outDocId to outMap) to (e.inDocId to inMap)
  }

  /**
   * Light single-document representation of a stock transfer (`COL_PRODUCTION/{transfer.id}`).
   * Pull mappers reconstruct both this format and legacy split OUT/IN pairs transparently.
   */
  fun stockTransferToSingleMap(e: StockTransferEntity): Pair<String, Map<String, Any?>> {
    val date = e.dateStr.ifBlank { SarimFormat.dateInput(e.dateEpoch) }
    val map = linkedMapOf<String, Any?>(
      "id" to e.id,
      "date" to date,
      "store" to e.fromStoreKey,
      "fromStoreKey" to e.fromStoreKey,
      "fromStoreName" to e.fromStoreName,
      "toStoreKey" to e.toStoreKey,
      "toStoreName" to e.toStoreName,
      "transferPeerStore" to e.toStoreKey,
      "net" to e.quantityKg,
      "quantityKg" to e.quantityKg,
      "isTransfer" to true,
      "transferDirection" to "pair",
      "transferPairId" to e.id,
      "transferNote" to e.note,
      "timestamp" to e.dateEpoch,
      "createdAt" to e.createdAt,
      "updatedAt" to e.updatedAt,
      "syncedAt" to isoUtc(e.updatedAt),
    )
    return e.id to map
  }

  // ---------- SALES & REP (users/{uid}/sales/{id} & users/{uid}/rep/{id}) ----------

  fun saleToMap(e: SaleTransactionEntity): Map<String, Any?> {
    val isOldDebt = e.transactionType == "OLD_DEBT" || e.mode == "OLD_DEBT"
    val remotePayType = when {
      isOldDebt -> "CREDIT"
      e.paymentType == "REP_RETURN" || e.isRepReturn -> "REP_RETURN"
      e.mode == "COLLECTION" -> if (!e.relatedSaleId.isNullOrBlank()) "PARTIAL_PAYMENT" else "COLLECTION"
      e.mode == "MONEY_OUT" || e.isMoneyOut -> "MONEY_OUT"
      else -> e.paymentType
    }
    val allocs = JsonCodecs.decodeAllocations(e.allocationsJson).map {
      linkedMapOf<String, Any?>("saleId" to it.saleId, "amount" to it.amount, "full" to it.full)
    }
    val collAllocs = JsonCodecs.decodeCollectionAllocs(e.collectionAllocsJson).map {
      linkedMapOf<String, Any?>("cid" to it.cid, "amount" to it.amount, "full" to it.full)
    }
    val remoteSalesRep = when {
      e.isRepSale -> e.repName
      isOldDebt -> "ADMIN"
      e.repName.isNotBlank() && !e.repName.equals("Direct", true) && !e.repName.equals("NONE", true) -> e.repName
      else -> "NONE"
    }
    val effectiveSupplyDate = e.supplyDate.ifBlank { e.dateStr.ifBlank { SarimFormat.dateInput(e.dateEpoch) } }
    val out = linkedMapOf<String, Any?>(
      "id" to e.id,
      "date" to e.dateStr.ifBlank { SarimFormat.dateInput(e.dateEpoch) },
      "supplyDate" to effectiveSupplyDate,
      "time" to e.timeStr.ifBlank { SarimFormat.formatTime(e.dateEpoch) },
      "customerName" to e.customerName,
      "customerPhone" to e.customerPhone,
      "quantity" to e.quantityKg,
      "supplyStore" to e.storeKey.ifBlank { null },
      "paymentType" to remotePayType,
      "salesRep" to remoteSalesRep,
      "currentRepProfile" to if (e.isRepSale) e.repName else "admin",
      "totalCost" to e.totalCost,
      "costSource" to e.costSource,
      "totalValue" to e.totalValue,
      "profit" to e.profit,
      "unitPrice" to e.pricePerKg,
      "creditReceived" to (e.creditReceived || (!isOldDebt && (remotePayType == "CASH" || remotePayType == "COLLECTION" || remotePayType == "PARTIAL_PAYMENT" || remotePayType == "REP_RETURN"))),
      "creditReceivedDate" to e.creditReceivedDate?.takeIf { it.isNotBlank() },
      "creditReceivedTime" to e.creditReceivedTime?.takeIf { it.isNotBlank() },
      "creditReceivedManually" to e.creditReceivedManually.takeIf { it },
      "isCollection" to (e.mode == "COLLECTION" || e.isCollection),
      "expiredQty" to e.expiredQtyKg,
      "expiredValue" to e.expiredValue.takeIf { it > 0.0 },
      "expiredUnitPrice" to e.expiredUnitPrice.takeIf { it > 0.0 },
      "expiredAllocated" to e.expiredAllocated.takeIf { it > 0.0 },
      "returnedQty" to e.returnedQtyKg,
      "returnValue" to e.returnValue.takeIf { it > 0.0 },
      "returnUnitPrice" to e.returnUnitPrice.takeIf { it > 0.0 },
      "affectsInventory" to e.affectsInventory,
      "isMoneyOut" to (e.isMoneyOut || remotePayType == "MONEY_OUT"),
      "isRepReturn" to (e.isRepReturn || remotePayType == "REP_RETURN"),
      "isRepTransfer" to true.takeIf { e.isRepTransfer },
      "repTransferFrom" to e.repTransferFrom?.takeIf { it.isNotBlank() },
      "notes" to e.notes.ifBlank { null },
      "transactionType" to e.transactionType,
      "usedInCalcId" to e.usedInCalcId,
      "relatedSaleId" to e.relatedSaleId,
      "ledgerId" to e.ledgerId,
      "collectedAmount" to e.collectedAmount.takeIf { it > 0.0 },
      "allocations" to allocs.takeIf { it.isNotEmpty() },
      "partialPaymentReceived" to e.partialPaymentReceived.takeIf { it > 0.0 || isOldDebt },
      "collectionAllocs" to collAllocs.takeIf { it.isNotEmpty() },
      "editHistory" to editHistoryToMaps(e.editHistoryJson),
      "createdBy" to e.createdBy,
      "gps" to if (e.latitude != null && e.longitude != null) mapOf("lat" to e.latitude, "lng" to e.longitude) else null,
      "timestamp" to e.dateEpoch,
      "createdAt" to e.createdAt,
      "isEdited" to e.isEdited,
      "editedAt" to e.editedAt,
      "isMerged" to e.isMerged,
      "mergedSummary" to JsonCodecs.decodeLedgerLink(e.mergedSummaryJson),
      "transferFrom" to e.transferFrom,
      "updatedAt" to e.updatedAt,
      "syncedAt" to isoUtc(e.updatedAt),
    )
    return out
  }

  fun mapToSale(id: String, m: Map<String, Any?>, isRep: Boolean): SaleTransactionEntity? {
    if (bool(m["_placeholder"])) return null
    val dateStr = str(m["date"], SarimFormat.dateInput(epochMillis()))
    val supplyDateStr = str(m["supplyDate"], dateStr)
    val epoch = parseEpoch(m["timestamp"] ?: m["createdAt"], dateStr)
    val payType = str(m["paymentType"], "CREDIT")
    val txType = m["transactionType"]?.toString()?.takeIf { it.isNotBlank() }
    val isColl = bool(m["isCollection"]) || payType == "COLLECTION" || payType == "PARTIAL_PAYMENT"
    val isMoneyOut = bool(m["isMoneyOut"]) || payType == "MONEY_OUT"
    val isRepReturn = bool(m["isRepReturn"]) || payType == "REP_RETURN"
    val isRepTransfer = bool(m["isRepTransfer"])
    val mode = when {
      txType == "OLD_DEBT" -> "OLD_DEBT"
      isRepReturn -> "REP_RETURN"
      isMoneyOut -> "MONEY_OUT"
      isColl -> "COLLECTION"
      else -> "SALE"
    }
    @Suppress("UNCHECKED_CAST")
    val gps = m["gps"] as? Map<String, Any?>
    val qty = num(m["quantity"])
    val totalVal = num(m["totalValue"])
    val collAmt = num(m["collectedAmount"], if (mode == "COLLECTION" || mode == "MONEY_OUT") totalVal else 0.0)
    val allocs = (m["allocations"] as? List<*>)?.mapNotNull { item ->
      val o = item as? Map<*, *> ?: return@mapNotNull null
      JsonCodecs.AllocationItem(str(o["saleId"]), num(o["amount"]), bool(o["full"]))
    }.orEmpty()
    val collAllocs = (m["collectionAllocs"] as? List<*>)?.mapNotNull { item ->
      val o = item as? Map<*, *> ?: return@mapNotNull null
      JsonCodecs.CollectionAllocItem(str(o["cid"]), num(o["amount"]), bool(o["full"]))
    }.orEmpty()
    val rawRep = str(m["salesRep"])
    val mappedRep = rawRep.takeIf { it.isNotBlank() && !it.equals("NONE", true) && !it.equals("ADMIN", true) } ?: "Direct"
    val isDel = bool(m["isDeleted"])
    return SaleTransactionEntity(
      id = id,
      dateEpoch = epoch,
      mode = mode,
      customerId = "",
      customerName = str(m["customerName"]),
      repName = mappedRep,
      // Cloud documents carry "N/A" for records with no store (transfers); keep that out of local data.
      storeKey = str(m["supplyStore"]).takeUnless { it.equals("N/A", true) } ?: "",
      storeName = str(m["supplyStore"]).takeUnless { it.equals("N/A", true) }?.uppercase() ?: "",
      quantityKg = qty,
      pricePerKg = num(m["unitPrice"], if (qty > 0) totalVal / qty else 0.0),
      totalValue = totalVal,
      totalCost = num(m["totalCost"]),
      profit = num(m["profit"]),
      paymentType = if (payType == "CASH") "CASH" else if (isRepReturn) "REP_RETURN" else "CREDIT",
      amountReceived = if (mode == "COLLECTION") collAmt else if (mode == "MONEY_OUT") totalVal else if (payType == "CASH") totalVal else 0.0,
      expiredQtyKg = num(m["expiredQty"]),
      returnedQtyKg = num(m["returnedQty"]),
      addToLedger = !m["ledgerId"]?.toString().isNullOrBlank(),
      isRepSale = isRep,
      latitude = gps?.get("lat")?.let { num(it) },
      longitude = gps?.get("lng")?.let { num(it) },
      dateStr = dateStr,
      timeStr = str(m["time"]),
      customerPhone = str(m["customerPhone"]),
      creditReceived = bool(m["creditReceived"]),
      creditReceivedDate = m["creditReceivedDate"]?.toString()?.takeIf { it.isNotBlank() },
      creditReceivedTime = m["creditReceivedTime"]?.toString()?.takeIf { it.isNotBlank() },
      creditReceivedManually = bool(m["creditReceivedManually"], false),
      isCollection = isColl,
      usedInCalcId = m["usedInCalcId"]?.toString(),
      relatedSaleId = m["relatedSaleId"]?.toString(),
      ledgerId = m["ledgerId"]?.toString(),
      notes = str(m["notes"]),
      transactionType = txType,
      costSource = m["costSource"]?.toString(),
      affectsInventory = if (m.containsKey("affectsInventory")) bool(m["affectsInventory"], true) else (!isRep && !isRepReturn && !isRepTransfer),
      isMoneyOut = isMoneyOut,
      isRepReturn = isRepReturn,
      returnValue = num(m["returnValue"]),
      returnUnitPrice = num(m["returnUnitPrice"]),
      isRepTransfer = isRepTransfer,
      repTransferFrom = m["repTransferFrom"]?.toString()?.takeIf { it.isNotBlank() },
      supplyDate = supplyDateStr,
      expiredValue = num(m["expiredValue"]),
      expiredUnitPrice = num(m["expiredUnitPrice"]),
      expiredAllocated = num(m["expiredAllocated"]),
      collectedAmount = collAmt,
      allocationsJson = JsonCodecs.encodeAllocations(allocs),
      partialPaymentReceived = num(m["partialPaymentReceived"]),
      collectionAllocsJson = JsonCodecs.encodeCollectionAllocs(collAllocs),
      editHistoryJson = mapEditHistoryFromRemote(m["editHistory"]),
      createdBy = m["createdBy"]?.toString(),
      isDeleted = isDel,
      deletedAt = if (isDel) parseEpoch(m["deletedAt"] ?: m["updatedAt"] ?: epoch) else null,
      isEdited = bool(m["isEdited"]),
      editedAt = m["editedAt"]?.toString(),
      isMerged = bool(m["isMerged"]),
      mergedSummaryJson = (m["mergedSummary"] as? Map<*, *>)?.let { JsonCodecs.encodeMap(it) } ?: "",
      transferFrom = m["transferFrom"]?.toString(),
      syncPending = false,
      createdAt = parseEpoch(m["createdAt"] ?: epoch),
      updatedAt = parseEpoch(m["updatedAt"] ?: epoch),
    )
  }

  // ---------- CUSTOMERS & CLIENTS (customers/{id} & clients/{id}) ----------

  fun customerToMap(e: CustomerEntity): Map<String, Any?> = linkedMapOf(
    "id" to e.id,
    "name" to e.name,
    "phone" to e.phone,
    "address" to e.address,
    "oldDebit" to e.oldDebit,
    "customSalePrice" to (e.customSalePrice ?: 0.0),
    "ledgerPage" to e.ledgerPage,
    "salesRep" to if (e.isRepCustomer) e.repName else null,
    "locationConfirmed" to e.locationConfirmed,
    "currentCredit" to e.currentCredit,
    "totalQuantityKg" to e.totalQuantityKg,
    "totalSaleValue" to e.totalSaleValue,
    "totalReceived" to e.totalReceived,
    "editHistory" to editHistoryToMaps(e.editHistoryJson),
    "createdAt" to e.createdAt,
    "updatedAt" to e.updatedAt,
    "timestamp" to e.createdAt,
    "syncedAt" to isoUtc(e.updatedAt),
  )

  fun mapToCustomer(id: String, m: Map<String, Any?>, isRepCustomer: Boolean): CustomerEntity? {
    if (bool(m["_placeholder"])) return null
    val customPrice = num(m["customSalePrice"]).takeIf { it > 0.0 }
    val oldDebit = num(m["oldDebit"])
    val isDel = bool(m["isDeleted"])
    return CustomerEntity(
      id = id,
      name = str(m["name"]),
      phone = str(m["phone"]),
      address = str(m["address"]),
      oldDebit = oldDebit,
      customSalePrice = customPrice,
      ledgerPage = str(m["ledgerPage"]),
      isRepCustomer = isRepCustomer,
      repName = str(m["salesRep"]),
      locationConfirmed = bool(m["locationConfirmed"], false),
      currentCredit = num(m["currentCredit"], oldDebit),
      totalQuantityKg = num(m["totalQuantityKg"]),
      totalSaleValue = num(m["totalSaleValue"]),
      totalReceived = num(m["totalReceived"]),
      editHistoryJson = mapEditHistoryFromRemote(m["editHistory"]),
      isDeleted = isDel,
      deletedAt = if (isDel) parseEpoch(m["deletedAt"] ?: m["updatedAt"] ?: m["createdAt"] ?: m["timestamp"], defaultEpoch = epochMillis()) else null,
      syncPending = false,
      createdAt = parseEpoch(m["createdAt"] ?: m["timestamp"], defaultEpoch = 0L),
      updatedAt = parseEpoch(m["updatedAt"] ?: m["createdAt"] ?: m["timestamp"], defaultEpoch = 0L),
    )
  }

  fun customerPartialPatchMap(
    id: String,
    updatedAt: Long,
    name: String? = null,
    phone: String? = null,
    address: String? = null,
    oldDebit: Double? = null,
    currentCredit: Double? = null,
    includeCustomSalePrice: Boolean = false,
    customSalePrice: Double? = null,
    ledgerPage: String? = null,
    includeSalesRep: Boolean = false,
    salesRep: String? = null,
    locationConfirmed: Boolean? = null,
    editHistoryJson: String? = null,
  ): Map<String, Any?> {
    val out = linkedMapOf<String, Any?>(
      "id" to id,
      "updatedAt" to updatedAt,
      "syncedAt" to isoUtc(updatedAt),
    )
    if (name != null) out["name"] = name
    if (phone != null) out["phone"] = phone
    if (address != null) out["address"] = address
    if (oldDebit != null) out["oldDebit"] = oldDebit
    if (currentCredit != null) out["currentCredit"] = currentCredit
    if (includeCustomSalePrice) out["customSalePrice"] = (customSalePrice ?: 0.0)
    if (ledgerPage != null) out["ledgerPage"] = ledgerPage
    if (includeSalesRep) out["salesRep"] = salesRep
    if (locationConfirmed != null) out["locationConfirmed"] = locationConfirmed
    if (editHistoryJson != null) out["editHistory"] = editHistoryToMaps(editHistoryJson)
    return out
  }

  fun mergeCustomerPatch(
    existing: CustomerEntity?,
    id: String,
    m: Map<String, Any?>,
    isRepCustomer: Boolean,
    preservedPhotoUri: String = "",
  ): CustomerEntity? {
    if (bool(m["_placeholder"])) return null
    if (existing == null) {
      return mapToCustomer(id, m, isRepCustomer)?.let { mapped ->
        if (preservedPhotoUri.isNotBlank() && mapped.photoUri.isBlank()) {
          mapped.copy(photoUri = preservedPhotoUri)
        } else {
          mapped
        }
      }
    }
    val nextOldDebit = if (m.containsKey("oldDebit")) num(m["oldDebit"]) else existing.oldDebit
    val nextCurrentCredit = when {
      m.containsKey("currentCredit") -> num(m["currentCredit"], nextOldDebit)
      m.containsKey("oldDebit") -> (existing.currentCredit + (nextOldDebit - existing.oldDebit))
      else -> existing.currentCredit
    }
    val nextCustomPrice = if (m.containsKey("customSalePrice")) {
      num(m["customSalePrice"]).takeIf { it > 0.0 }
    } else {
      existing.customSalePrice
    }
    val nextIsDel = if (m.containsKey("isDeleted")) bool(m["isDeleted"]) else existing.isDeleted
    val nextUpdatedAt = if (m.containsKey("updatedAt") || m.containsKey("createdAt") || m.containsKey("timestamp")) {
      parseEpoch(m["updatedAt"] ?: m["createdAt"] ?: m["timestamp"], defaultEpoch = existing.updatedAt)
    } else existing.updatedAt
    val nextCreatedAt = if (m.containsKey("createdAt") || m.containsKey("timestamp")) {
      parseEpoch(m["createdAt"] ?: m["timestamp"], defaultEpoch = existing.createdAt)
    } else existing.createdAt
    val nextDeletedAt = when {
      !nextIsDel -> null
      m.containsKey("deletedAt") -> parseEpoch(m["deletedAt"], defaultEpoch = existing.deletedAt ?: nextUpdatedAt)
      existing.deletedAt != null -> existing.deletedAt
      else -> nextUpdatedAt
    }
    val nextPhotoUri = preservedPhotoUri.ifBlank { existing.photoUri }
    return existing.copy(
      name = if (m.containsKey("name")) str(m["name"]) else existing.name,
      phone = if (m.containsKey("phone")) str(m["phone"]) else existing.phone,
      address = if (m.containsKey("address")) str(m["address"]) else existing.address,
      oldDebit = nextOldDebit,
      customSalePrice = nextCustomPrice,
      ledgerPage = if (m.containsKey("ledgerPage")) str(m["ledgerPage"]) else existing.ledgerPage,
      photoUri = nextPhotoUri,
      isRepCustomer = isRepCustomer,
      repName = if (m.containsKey("salesRep")) str(m["salesRep"]) else existing.repName,
      locationConfirmed = if (m.containsKey("locationConfirmed")) bool(m["locationConfirmed"], existing.locationConfirmed) else existing.locationConfirmed,
      currentCredit = nextCurrentCredit,
      totalQuantityKg = if (m.containsKey("totalQuantityKg")) num(m["totalQuantityKg"]) else existing.totalQuantityKg,
      totalSaleValue = if (m.containsKey("totalSaleValue")) num(m["totalSaleValue"]) else existing.totalSaleValue,
      totalReceived = if (m.containsKey("totalReceived")) num(m["totalReceived"]) else existing.totalReceived,
      editHistoryJson = if (m.containsKey("editHistory")) mapEditHistoryFromRemote(m["editHistory"]) else existing.editHistoryJson,
      isDeleted = nextIsDel,
      deletedAt = nextDeletedAt,
      syncPending = false,
      createdAt = nextCreatedAt,
      updatedAt = nextUpdatedAt,
    )
  }

  // ---------- ENTITIES & TRANSACTIONS & EXPENSES ----------

  fun entityToMap(e: PaymentEntityRecord): Map<String, Any?> {
    val signedOpening = if (e.openingType == "DEBIT") -kotlin.math.abs(e.openingAmount) else kotlin.math.abs(e.openingAmount)
    return linkedMapOf(
      "id" to e.id,
      "name" to e.name,
      "type" to (e.type.ifBlank { if (e.openingType == "DEBIT") "payor" else "payee" }),
      "phone" to e.phone,
      "wallet" to e.wallet,
      "address" to e.address,
      "openingBalance" to signedOpening,
      "currentBalance" to e.currentBalance,
      "ledgerPage" to e.ledgerPage,
      "isSupplier" to e.isSupplier,
      // Raw-material suppliers are stamped with supplierCategory = "raw_materials".
      "supplierCategory" to if (e.isSupplier && !e.isExpenseEntity) "raw_materials" else null,
      "isExpenseEntity" to e.isExpenseEntity,
      "category" to e.category.ifBlank { null },
      "notes" to e.notes,
      "editHistory" to editHistoryToMaps(e.editHistoryJson),
      "createdAt" to e.createdAt,
      "updatedAt" to e.updatedAt,
      "syncedAt" to isoUtc(e.updatedAt),
    )
  }

  fun entityPartialPatchMap(
    id: String,
    updatedAt: Long,
    name: String? = null,
    type: String? = null,
    phone: String? = null,
    wallet: String? = null,
    address: String? = null,
    openingBalance: Double? = null,
    currentBalance: Double? = null,
    ledgerPage: String? = null,
    includeCategory: Boolean = false,
    category: String? = null,
    notes: String? = null,
    editHistoryJson: String? = null,
  ): Map<String, Any?> {
    val out = linkedMapOf<String, Any?>(
      "id" to id,
      "updatedAt" to updatedAt,
      "syncedAt" to isoUtc(updatedAt),
    )
    if (name != null) out["name"] = name
    if (type != null) out["type"] = type
    if (phone != null) out["phone"] = phone
    if (wallet != null) out["wallet"] = wallet
    if (address != null) out["address"] = address
    if (openingBalance != null) out["openingBalance"] = openingBalance
    if (currentBalance != null) out["currentBalance"] = currentBalance
    if (ledgerPage != null) out["ledgerPage"] = ledgerPage
    if (includeCategory) out["category"] = category?.ifBlank { null }
    if (notes != null) out["notes"] = notes
    if (editHistoryJson != null) out["editHistory"] = editHistoryToMaps(editHistoryJson)
    return out
  }

  fun editHistoryPatchMap(id: String, editHistoryJson: String, updatedAt: Long): Map<String, Any?> = linkedMapOf(
    "id" to id,
    "editHistory" to editHistoryToMaps(editHistoryJson),
    "updatedAt" to updatedAt,
    "syncedAt" to isoUtc(updatedAt),
  )

  fun salePartyPatchMap(
    id: String,
    updatedAt: Long,
    customerName: String? = null,
    customerPhone: String? = null,
  ): Map<String, Any?> {
    val out = linkedMapOf<String, Any?>(
      "id" to id,
      "updatedAt" to updatedAt,
      "syncedAt" to isoUtc(updatedAt),
    )
    if (customerName != null) out["customerName"] = customerName
    if (customerPhone != null) out["customerPhone"] = customerPhone
    return out
  }

  fun mapToEntity(id: String, m: Map<String, Any?>): PaymentEntityRecord? {
    if (bool(m["_placeholder"])) return null
    val opening = num(m["openingBalance"])
    val isDel = bool(m["isDeleted"])
    return PaymentEntityRecord(
      id = id,
      name = str(m["name"]),
      phone = str(m["phone"]),
      wallet = str(m["wallet"]),
      ledgerPage = str(m["ledgerPage"]),
      openingType = if (opening < 0) "DEBIT" else "CREDIT",
      openingAmount = kotlin.math.abs(opening),
      currentBalance = num(m["currentBalance"], opening),
      type = str(m["type"], if (opening < 0) "payor" else "payee"),
      address = str(m["address"]),
      isSupplier = bool(m["isSupplier"]),
      isExpenseEntity = bool(m["isExpenseEntity"]),
      category = JsonCodecs.extractDisplayLabel(m["category"]),
      notes = str(m["notes"]),
      editHistoryJson = mapEditHistoryFromRemote(m["editHistory"]),
      isDeleted = isDel,
      deletedAt = if (isDel) parseEpoch(m["deletedAt"] ?: m["updatedAt"] ?: m["createdAt"], defaultEpoch = epochMillis()) else null,
      syncPending = false,
      createdAt = parseEpoch(m["createdAt"] ?: m["updatedAt"], defaultEpoch = 0L),
      updatedAt = parseEpoch(m["updatedAt"] ?: m["createdAt"], defaultEpoch = 0L),
    )
  }

  fun mergeEntityPatch(
    existing: PaymentEntityRecord?,
    id: String,
    m: Map<String, Any?>,
    preservedPhotoUri: String = "",
  ): PaymentEntityRecord? {
    if (bool(m["_placeholder"])) return null
    if (existing == null) {
      return mapToEntity(id, m)?.let { mapped ->
        if (preservedPhotoUri.isNotBlank() && mapped.photoUri.isBlank()) {
          mapped.copy(photoUri = preservedPhotoUri)
        } else {
          mapped
        }
      }
    }
    val hasOpening = m.containsKey("openingBalance")
    val nextOpeningSigned = if (hasOpening) num(m["openingBalance"]) else {
      if (existing.openingType == "DEBIT") -kotlin.math.abs(existing.openingAmount) else kotlin.math.abs(existing.openingAmount)
    }
    val prevOpeningSigned = if (existing.openingType == "DEBIT") -kotlin.math.abs(existing.openingAmount) else kotlin.math.abs(existing.openingAmount)
    val nextOpeningType = if (hasOpening) {
      if (nextOpeningSigned < 0) "DEBIT" else "CREDIT"
    } else existing.openingType
    val nextOpeningAmount = if (hasOpening) kotlin.math.abs(nextOpeningSigned) else existing.openingAmount
    val nextCurrentBalance = when {
      m.containsKey("currentBalance") -> num(m["currentBalance"], nextOpeningSigned)
      hasOpening -> existing.currentBalance + (nextOpeningSigned - prevOpeningSigned)
      else -> existing.currentBalance
    }
    val nextIsDel = if (m.containsKey("isDeleted")) bool(m["isDeleted"]) else existing.isDeleted
    val nextUpdatedAt = if (m.containsKey("updatedAt") || m.containsKey("createdAt")) {
      parseEpoch(m["updatedAt"] ?: m["createdAt"], defaultEpoch = existing.updatedAt)
    } else existing.updatedAt
    val nextCreatedAt = if (m.containsKey("createdAt")) {
      parseEpoch(m["createdAt"], defaultEpoch = existing.createdAt)
    } else existing.createdAt
    val nextDeletedAt = when {
      !nextIsDel -> null
      m.containsKey("deletedAt") -> parseEpoch(m["deletedAt"], defaultEpoch = existing.deletedAt ?: nextUpdatedAt)
      existing.deletedAt != null -> existing.deletedAt
      else -> nextUpdatedAt
    }
    return existing.copy(
      name = if (m.containsKey("name")) str(m["name"]) else existing.name,
      phone = if (m.containsKey("phone")) str(m["phone"]) else existing.phone,
      wallet = if (m.containsKey("wallet")) str(m["wallet"]) else existing.wallet,
      ledgerPage = if (m.containsKey("ledgerPage")) str(m["ledgerPage"]) else existing.ledgerPage,
      openingType = nextOpeningType,
      openingAmount = nextOpeningAmount,
      currentBalance = nextCurrentBalance,
      type = if (m.containsKey("type")) str(m["type"], existing.type) else if (hasOpening) (if (nextOpeningSigned < 0) "payor" else "payee") else existing.type,
      photoUri = preservedPhotoUri.ifBlank { existing.photoUri },
      address = if (m.containsKey("address")) str(m["address"]) else existing.address,
      isSupplier = if (m.containsKey("isSupplier")) bool(m["isSupplier"]) else existing.isSupplier,
      isExpenseEntity = if (m.containsKey("isExpenseEntity")) bool(m["isExpenseEntity"]) else existing.isExpenseEntity,
      category = if (m.containsKey("category")) JsonCodecs.extractDisplayLabel(m["category"]) else existing.category,
      notes = if (m.containsKey("notes")) str(m["notes"]) else existing.notes,
      editHistoryJson = if (m.containsKey("editHistory")) mapEditHistoryFromRemote(m["editHistory"]) else existing.editHistoryJson,
      isDeleted = nextIsDel,
      deletedAt = nextDeletedAt,
      syncPending = false,
      createdAt = nextCreatedAt,
      updatedAt = nextUpdatedAt,
    )
  }

  fun transactionToMap(e: PaymentTransactionEntity): Map<String, Any?> {
    val matIds = JsonCodecs.decodeStrings(e.materialIdsJson)
    val consumed = JsonCodecs.decodeConsumedCredits(e.consumedCreditsJson).map {
      linkedMapOf<String, Any?>("id" to it.id, "amount" to it.amount)
    }
    return linkedMapOf(
      "id" to e.id,
      "entityId" to (e.entityId ?: ""),
      "entityName" to e.entityOrExpenseName,
      "entityType" to e.entityType.ifBlank { null },
      "amount" to e.amount,
      "type" to when (e.type) {
        "PAYMENT_IN" -> "IN"
        SarimLinkEngine.OPENING_ROW_TYPE -> "OPENING"
        else -> "OUT"
      },
      "date" to e.dateStr.ifBlank { SarimFormat.dateInput(e.dateEpoch) },
      "time" to e.timeStr.ifBlank { SarimFormat.formatTime(e.dateEpoch) },
      "description" to e.description,
      "isPayable" to e.isPayable,
      "materialId" to e.materialId,
      "materialIds" to matIds.takeIf { it.isNotEmpty() },
      "consumedCredits" to consumed.takeIf { it.isNotEmpty() },
      "isExpense" to (e.type == "EXPENSE" || e.isExpense),
      "category" to e.category,
      "expenseId" to e.expenseId,
      "supplierCreditAmount" to e.supplierCreditAmount.takeIf { it > 0.0 },
      "ledgerId" to e.ledgerId,
      "editHistory" to editHistoryToMaps(e.editHistoryJson),
      "createdAt" to e.createdAt,
      "isEdited" to e.isEdited,
      "editedAt" to e.editedAt,
      "isMerged" to e.isMerged,
      "createdBy" to e.createdBy,
      "updatedAt" to e.updatedAt,
      "timestamp" to e.dateEpoch,
      "syncedAt" to isoUtc(e.updatedAt),
    )
  }

  fun mapToTransaction(id: String, m: Map<String, Any?>): PaymentTransactionEntity? {
    if (bool(m["_placeholder"]) || bool(m["isTransfer"])) return null
    val dateStr = str(m["date"], SarimFormat.dateInput(epochMillis()))
    val epoch = parseEpoch(m["timestamp"] ?: m["createdAt"], dateStr)
    val rawType = str(m["type"], "OUT")
    val isExp = bool(m["isExpense"])
    val domainType = when {
      isExp -> "EXPENSE"
      rawType.equals("OPENING", true) -> SarimLinkEngine.OPENING_ROW_TYPE
      rawType.equals("IN", true) -> "PAYMENT_IN"
      else -> "PAYMENT_OUT"
    }
    val matIds = (m["materialIds"] as? List<*>)?.mapNotNull { it?.toString() }.orEmpty()
    val consumed = (m["consumedCredits"] as? List<*>)?.mapNotNull { item ->
      when (item) {
        is Map<*, *> -> {
          val cid = str(item["id"]).trim()
          if (cid.isNotBlank()) JsonCodecs.ConsumedCreditItem(id = cid, amount = num(item["amount"])) else null
        }
        else -> item?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let {
          JsonCodecs.ConsumedCreditItem(id = it, amount = 0.0)
        }
      }
    }.orEmpty()
    val isDel = bool(m["isDeleted"])
    return PaymentTransactionEntity(
      id = id,
      dateEpoch = epoch,
      type = domainType,
      entityOrExpenseName = str(m["entityName"]),
      entityId = m["entityId"]?.toString()?.takeIf { it.isNotBlank() },
      amount = num(m["amount"]),
      description = str(m["description"]),
      dateStr = dateStr,
      timeStr = str(m["time"]),
      isExpense = isExp,
      expenseId = m["expenseId"]?.toString(),
      isPayable = bool(m["isPayable"]),
      ledgerId = m["ledgerId"]?.toString(),
      entityType = str(m["entityType"]),
      materialId = m["materialId"]?.toString(),
      materialIdsJson = JsonCodecs.encodeStrings(matIds),
      consumedCreditsJson = JsonCodecs.encodeConsumedCredits(consumed),
      category = m["category"]?.let { JsonCodecs.extractDisplayLabel(it).takeIf { s -> s.isNotBlank() } },
      supplierCreditAmount = num(m["supplierCreditAmount"]),
      editHistoryJson = mapEditHistoryFromRemote(m["editHistory"]),
      isDeleted = isDel,
      deletedAt = if (isDel) parseEpoch(m["deletedAt"] ?: m["updatedAt"] ?: epoch) else null,
      isEdited = bool(m["isEdited"]),
      editedAt = m["editedAt"]?.toString(),
      isMerged = bool(m["isMerged"]),
      createdBy = m["createdBy"]?.toString(),
      syncPending = false,
      createdAt = parseEpoch(m["createdAt"] ?: epoch),
      updatedAt = parseEpoch(m["updatedAt"] ?: epoch),
    )
  }

  fun expenseToMap(e: ExpenseRecordEntity): Map<String, Any?> = linkedMapOf(
    "id" to e.id,
    "name" to e.name,
    "amount" to e.amount,
    "date" to e.date,
    "description" to e.description,
    "category" to e.category,
    "ledgerId" to e.ledgerId,
    "createdAt" to e.createdAt,
    "isEdited" to e.isEdited,
    "editedAt" to e.editedAt,
    "isMerged" to e.isMerged,
    "createdBy" to e.createdBy,
    "updatedAt" to e.updatedAt,
    "timestamp" to e.dateEpoch,
    "syncedAt" to isoUtc(e.updatedAt),
  )

  fun mapToExpense(id: String, m: Map<String, Any?>): ExpenseRecordEntity? {
    if (bool(m["_placeholder"])) return null
    val dateStr = str(m["date"], SarimFormat.dateInput(epochMillis()))
    val epoch = parseEpoch(m["timestamp"] ?: m["createdAt"], dateStr)
    val isDel = bool(m["isDeleted"])
    return ExpenseRecordEntity(
      id = id,
      name = str(m["name"]),
      amount = num(m["amount"]),
      date = dateStr,
      dateEpoch = epoch,
      description = str(m["description"]),
      category = JsonCodecs.extractDisplayLabel(m["category"], "operating"),
      ledgerId = m["ledgerId"]?.toString(),
      isDeleted = isDel,
      deletedAt = if (isDel) parseEpoch(m["deletedAt"] ?: m["updatedAt"] ?: epoch) else null,
      isEdited = bool(m["isEdited"]),
      editedAt = m["editedAt"]?.toString(),
      isMerged = bool(m["isMerged"]),
      createdBy = m["createdBy"]?.toString(),
      syncPending = false,
      createdAt = parseEpoch(m["createdAt"] ?: epoch),
      updatedAt = parseEpoch(m["updatedAt"] ?: epoch),
    )
  }

  // ---------- INVENTORY & FACTORY & RETURNS ----------

  fun materialToMap(e: RawMaterialEntity): Map<String, Any?> = linkedMapOf(
    "id" to e.id,
    "name" to e.name,
    "quantity" to e.stockKg,
    "unit" to e.unit,
    "cost" to e.avgCostPerKg,
    "totalValue" to (e.stockKg * e.avgCostPerKg),
    "conversionFactor" to e.conversionFactorKg,
    "purchaseUnitName" to e.unitName,
    "collectedKg" to e.collectedKg,
    "paymentStatus" to e.paymentStatus,
    "supplierId" to e.supplierId,
    "supplierName" to e.supplierName,
    "totalPayable" to e.pendingSupplierAmount,
    "purchasesTracked" to e.purchasesTracked,
    "createdAt" to e.createdAt,
    "updatedAt" to e.updatedAt,
    "syncedAt" to isoUtc(e.updatedAt),
  )

  fun purchaseLotToMap(e: RawMaterialPurchaseEntity): Map<String, Any?> = linkedMapOf(
    "id" to e.id,
    "name" to "${e.materialName} · ${e.purchaseDate}",
    "isPurchaseLot" to true,
    "materialRefId" to e.materialId,
    "materialName" to e.materialName,
    "quantity" to 0.0,
    "unit" to "kg",
    "cost" to if (e.weightPerUnitKg > 0.0) e.costPerUnit / e.weightPerUnitKg else e.costPerUnit,
    "totalValue" to e.totalAmount,
    "purchaseKg" to e.totalKg,
    "purchaseQuantity" to e.unitsBought,
    "purchaseUnitName" to e.unitName,
    "conversionFactor" to e.weightPerUnitKg,
    "purchaseCost" to e.costPerUnit,
    "purchaseDate" to e.purchaseDate,
    "paymentStatus" to e.paymentStatus,
    "supplierId" to e.supplierId,
    "supplierName" to e.supplierName,
    "totalPayable" to e.totalPayable,
    "createdAt" to e.createdAt,
    "updatedAt" to e.updatedAt,
    "timestamp" to e.dateEpoch,
    "syncedAt" to isoUtc(e.updatedAt),
  )

  fun factoryBatchToMap(e: FactoryBatchEntity): Map<String, Any?> = linkedMapOf(
    "id" to e.id,
    "date" to e.dateStr.ifBlank { SarimFormat.dateInput(e.dateEpoch) },
    "time" to e.timeStr.ifBlank { SarimFormat.formatTime(e.dateEpoch) },
    "store" to e.store,
    "formulaId" to e.formulaId,
    "formulaName" to e.formulaName,
    "units" to e.unitsProduced,
    "outputKg" to e.outputKg,
    "costPerUnit" to e.costPerUnit,
    "totalCost" to e.totalCost,
    "materialsCost" to e.materialsCost,
    "additionalCost" to e.additionalCost,
    "rawMaterialsUsed" to e.rawUsedKg,
    "materialsUsed" to JsonCodecs.decodeFormulaMaterialsUsed(e.materialsUsedJson).map {
      linkedMapOf<String, Any?>("id" to it.id, "name" to it.name, "quantity" to it.quantity, "cost" to it.cost)
    },
    "createdAt" to e.createdAt,
    "updatedAt" to e.updatedAt,
    "timestamp" to e.dateEpoch,
    "syncedAt" to isoUtc(e.updatedAt),
  )

  fun returnLogToMap(e: ReturnLogEntity): Map<String, Any?> = linkedMapOf(
    "id" to e.id,
    "date" to e.date,
    "time" to e.time,
    "store" to e.store,
    "quantity" to e.quantity,
    "seller" to e.seller,
    "createdAt" to e.createdAt,
    "updatedAt" to e.updatedAt,
    "timestamp" to e.dateEpoch,
    "syncedAt" to isoUtc(e.updatedAt),
  )

  // ---------- VENDOR DISTRIBUTIONS (users/{uid}/vendor_distributions/{id}) ----------

  fun distributionToMap(e: RawMaterialDistributionEntity): Map<String, Any?> = linkedMapOf(
    "id" to e.id,
    "materialId" to e.materialId,
    "materialName" to e.materialName,
    "date" to e.dateStr.ifBlank { SarimFormat.dateInput(e.dateEpoch) },
    "timestamp" to e.dateEpoch,
    "unitName" to e.unitName,
    "unitsSold" to e.unitsSold,
    "weightPerUnitKg" to e.weightPerUnitKg,
    "pricePerUnit" to e.pricePerUnit,
    "totalKg" to e.totalKg,
    "totalAmount" to e.totalAmount,
    "buyerMode" to e.buyerMode,
    "buyerId" to (e.buyerId ?: ""),
    "buyerName" to (e.buyerName ?: ""),
    "createdAt" to e.createdAt,
    "updatedAt" to e.updatedAt,
    "syncedAt" to isoUtc(e.updatedAt),
  )

  // ---------- CALCULATOR (users/{uid}/calculator/{id}) ----------

  fun settlementToMap(e: CalculatorSettlementEntity): Map<String, Any?> = linkedMapOf(
    "id" to e.id,
    "seller" to e.repName,
    "date" to e.dateStr.ifBlank { SarimFormat.dateInput(e.dateEpoch) },
    "fromDateEpoch" to e.fromDateEpoch,
    "toDateEpoch" to e.toDateEpoch,
    "unitPrice" to if (e.netSoldKg > 0.0) e.grossRevenue / e.netSoldKg else 0.0,
    "costPrice" to if (e.netSoldKg > 0.0) e.totalCost / e.netSoldKg else 0.0,
    "revenue" to e.grossRevenue,
    "profit" to e.netProfit,
    "totalCost" to e.totalCost,
    "totalSold" to e.totalSoldKg,
    "returned" to e.returnedKg,
    "returnStore" to e.returnStoreKey.ifBlank { null },
    "returnRep" to e.returnRep,
    "returnType" to e.returnType,
    "returnEntryId" to e.returnEntryId,
    "returnLogId" to e.returnLogId,
    "transferSaleId" to e.transferSaleId,
    "expired" to e.expiredKg,
    "expiredApplied" to e.expiredApplied,
    "shared" to e.sharedDeductionKg,
    "creditQty" to e.creditSalesQty,
    "cashQty" to (e.netSoldKg - e.creditSalesQty).coerceAtLeast(0.0),
    "creditValue" to e.creditIssuedValue,
    "prevColl" to e.recoveredCredit,
    "fieldExpenses" to e.fieldExpenses,
    "fieldExpenseItems" to JsonCodecs.decodeLineItems(e.expenseItemsJson).map { mapOf("category" to it.category, "amount" to it.amount) },
    "commissionPaidItems" to JsonCodecs.decodeLineItems(e.commissionItemsJson).map { mapOf("category" to it.category, "amount" to it.amount) },
    "totalExpected" to e.expectedCash,
    "received" to e.receivedCash,
    "commissionPerUnit" to e.commissionPerUnit,
    "commissionPaid" to e.commissionPaid,
    "grossCommission" to e.grossCommission,
    "commissionPayable" to e.commissionPayable,
    "statusText" to e.status,
    "statusClass" to e.statusClass,
    "linkedSalesIds" to JsonCodecs.decodeStrings(e.linkedSalesIdsJson),
    "linkedRepSalesIds" to JsonCodecs.decodeStrings(e.linkedRepSalesIdsJson),
    "linkedRepReturnIds" to JsonCodecs.decodeStrings(e.linkedRepReturnIdsJson),
    "editHistory" to editHistoryToMaps(e.editHistoryJson),
    "createdAt" to e.createdAt,
    "isEdited" to e.isEdited,
    "editedAt" to e.editedAt,
    "isMerged" to e.isMerged,
    "updatedAt" to e.updatedAt,
    "timestamp" to e.dateEpoch,
    "syncedAt" to isoUtc(e.updatedAt),
  )

  // ---------- SINGLETON DOCS: STORES, FORMULAS, DAILY_LEDGER ----------

  fun storesListDocPayload(stores: List<StoreEntity>, ts: Long): Map<String, Any?> = linkedMapOf(
    "stores" to stores.filter { !it.isDeleted }.map { s ->
      linkedMapOf(
        "key" to s.storeKey,
        "name" to s.name,
        "formulaId" to s.formulaId,
        "salePrice" to s.salePricePerKg,
      )
    },
    "stores_timestamp" to ts,
    "synced" to isoUtc(ts),
  )

  fun formulasConfigDocPayload(
    formulas: List<FormulaEntity>,
    savedCalcs: List<SavedMixCalcEntity>,
    materials: Map<String, RawMaterialEntity>,
    ts: Long,
    factoryBatches: List<FactoryBatchEntity>? = null,
    production: List<ProductionEntryEntity>? = null,
  ): Map<String, Any?> {
    val pools = if (factoryBatches != null && production != null) SarimLinkEngine.computeUnitPools(factoryBatches, production) else null
    val calcsByFormula = savedCalcs.filter { !it.isDeleted }.groupBy { it.formulaId }
    val formulasList = formulas.filter { !it.isDeleted }.map { f ->
      val ings = JsonCodecs.decodeIngredients(f.ingredientsJson).map { ing ->
        val isLink = ing.refType.equals("FORMULA", ignoreCase = true)
        if (isLink) {
          // Linked ingredient: id "formula:<id>", kind "formula", cost 0.
          linkedMapOf<String, Any?>(
            "id" to "formula:${ing.refId}",
            "kind" to "formula",
            "formulaId" to ing.refId,
            "name" to ing.refName,
            "cost" to 0.0,
            "quantity" to ing.qtyKg,
          )
        } else {
          linkedMapOf<String, Any?>(
            "id" to ing.refId,
            "name" to ing.refName,
            "quantity" to ing.qtyKg,
            "cost" to (materials[ing.refId]?.avgCostPerKg ?: 0.0),
          ).also { if (ing.refId.startsWith("custom_")) it["custom"] = true }
        }
      }
      val calcs = calcsByFormula[f.id].orEmpty()
        .sortedByDescending { it.createdAt }
        .map { c -> SarimMixCalcRecords.toRemoteRecord(c) }
      linkedMapOf(
        "id" to f.id,
        "name" to f.name,
        "additionalCost" to f.additionalCostPerUnit,
        "factor" to f.costAdjustmentFactor,
        "ingredients" to ings,
        "editHistory" to editHistoryToMaps(f.editHistoryJson),
        "savedCalcs" to calcs,
      )
    }
    val defaults = linkedMapOf<String, Any?>()
    val costs = linkedMapOf<String, Double>()
    val adjustment = linkedMapOf<String, Double>()
    val tracking = linkedMapOf<String, Map<String, Any?>>()
    formulas.filter { !it.isDeleted }.forEach { f ->
      defaults[f.id] = JsonCodecs.decodeIngredients(f.ingredientsJson).map { ing ->
        mapOf("id" to ing.refId, "name" to ing.refName, "quantity" to ing.qtyKg)
      }
      costs[f.id] = f.additionalCostPerUnit
      adjustment[f.id] = f.costAdjustmentFactor
      // Unit pools: produced / consumed / available / unitCostHistory.
      val pool = pools?.get(f.id)
      tracking[f.id] = if (pool != null) {
        mapOf(
          "produced" to pool.produced, "consumed" to pool.consumed, "available" to pool.available,
          "unitCostHistory" to pool.costHistory.map { (d, c, u) -> mapOf("date" to d, "costPerUnit" to c, "units" to u) },
        )
      } else {
        mapOf("produced" to f.unitsAvailable + f.unitsUsed, "consumed" to f.unitsUsed, "available" to f.unitsAvailable, "unitCostHistory" to emptyList<Any>())
      }
    }
    return linkedMapOf(
      "formulas" to formulasList,
      "defaults" to defaults,
      "costs" to costs,
      "adjustment" to adjustment,
      "tracking" to tracking,
      "formulas_timestamp" to ts,
      "defaults_timestamp" to ts,
      "costs_timestamp" to ts,
      "adjustment_timestamp" to ts,
      "tracking_timestamp" to ts,
      "synced" to isoUtc(ts),
    )
  }

  fun dailyLedgerEntryToMap(l: DailyLedgerEntity): Map<String, Any?> = linkedMapOf(
    "id" to l.id,
    "type" to l.type,
    "amount" to l.amount,
    "category" to l.category,
    "scope" to l.scope,
    "mode" to l.mode,
    "toMode" to l.toMode,
    "party" to l.party,
    "note" to l.note,
    "ref" to l.refNo,
    "date" to l.dateStr.ifBlank { SarimFormat.dateInput(l.dateEpoch) },
    "sourceType" to l.sourceType,
    "sourceId" to l.sourceId,
    "link" to JsonCodecs.decodeLedgerLink(l.linkJson),
    "createdAt" to l.createdAt,
    "timestamp" to l.dateEpoch,
    "updatedAt" to l.updatedAt,
  )

  fun dailyLedgerDocPayload(rows: List<DailyLedgerEntity>, ts: Long): Map<String, Any?> = linkedMapOf(
    "daily_ledger" to rows
      .filter { !it.isDeleted && !com.example.data.repository.SarimLinkEngine.isTabOwnedLedgerRow(it) }
      .map { dailyLedgerEntryToMap(it) },
    "daily_ledger_timestamp" to ts,
    "synced" to isoUtc(ts),
  )

  fun mapIngredientsFromRemote(raw: Any?): List<FormulaIngredient> {
    val arr = raw as? List<*> ?: return emptyList()
    return arr.mapNotNull { item ->
      val obj = item as? Map<*, *> ?: return@mapNotNull null
      val rawId = str(obj["id"]).trim()
      val explicitRefType = str(obj["refType"]).trim()
      val kindStr = str(obj["kind"]).trim()
      val explicitFormulaId = obj["formulaId"]?.toString()?.trim()?.takeIf { it.isNotBlank() }
      val prefixedFormulaId = if (rawId.startsWith("formula:", ignoreCase = true)) {
        rawId.substringAfter(":").trim().takeIf { it.isNotBlank() }
      } else null
      val explicitRefId = str(obj["refId"]).trim()
      val isFormula = explicitFormulaId != null ||
        prefixedFormulaId != null ||
        kindStr.equals("formula", ignoreCase = true) ||
        explicitRefType.equals("FORMULA", ignoreCase = true)
      val refId = when {
        explicitFormulaId != null -> explicitFormulaId
        prefixedFormulaId != null -> prefixedFormulaId
        explicitRefId.isNotBlank() -> explicitRefId
        else -> rawId
      }
      if (refId.isBlank()) return@mapNotNull null
      val refName = str(obj["name"]).ifBlank { str(obj["refName"]) }
      val qty = if (obj.containsKey("quantity")) num(obj["quantity"]) else num(obj["qtyKg"])
      FormulaIngredient(
        refType = if (isFormula) "FORMULA" else "MATERIAL",
        refId = refId,
        refName = refName,
        qtyKg = qty,
      )
    }
  }

  /** A transfer is written as "Transfer to X" or "Transfer to X: note". */
  fun transferDescription(prefix: String, note: String): String =
    if (note.isBlank()) prefix else "$prefix: ${note.trim()}"

  /**
   * Inverse of [transferDescription]: recovers the user's note from a stored description. Only an exact
   * "<prefix>" or "<prefix>: " match is stripped, so older Android-written bare notes are left untouched.
   */
  fun transferNoteFromDescription(description: String, prefix: String): String {
    if (description == prefix) return ""
    val p = "$prefix: "
    return if (description.startsWith(p)) description.removePrefix(p).trim() else description
  }

  fun paymentTransferToOutInMaps(e: PaymentTransferEntity): Pair<Pair<String, Map<String, Any?>>, Pair<String, Map<String, Any?>>> {
    val date = e.dateStr.ifBlank { SarimFormat.dateInput(e.dateEpoch) }
    val outMap = linkedMapOf<String, Any?>(
      "id" to e.outDocId,
      "entityId" to e.fromEntityId,
      "entityName" to e.fromEntityName,
      "type" to "OUT",
      "amount" to e.amount,
      "date" to date,
      "description" to transferDescription("Transfer to ${e.toEntityName}", e.note),
      "isPayable" to false,
      "isExpense" to false,
      "isTransfer" to true,
      "transferPairId" to e.id,
      "transferPeerEntityId" to e.toEntityId,
      "transferPeerEntityName" to e.toEntityName,
      "createdAt" to e.createdAt,
      "updatedAt" to e.updatedAt,
      "timestamp" to e.dateEpoch,
      "syncedAt" to isoUtc(e.updatedAt),
    )
    val inMap = linkedMapOf<String, Any?>(
      "id" to e.inDocId,
      "entityId" to e.toEntityId,
      "entityName" to e.toEntityName,
      "type" to "IN",
      "amount" to e.amount,
      "date" to date,
      "description" to transferDescription("Transfer from ${e.fromEntityName}", e.note),
      "isPayable" to false,
      "isExpense" to false,
      "isTransfer" to true,
      "transferPairId" to e.id,
      "transferPeerEntityId" to e.fromEntityId,
      "transferPeerEntityName" to e.fromEntityName,
      "createdAt" to e.createdAt,
      "updatedAt" to e.updatedAt,
      "timestamp" to e.dateEpoch,
      "syncedAt" to isoUtc(e.updatedAt),
    )
    return (e.outDocId to outMap) to (e.inDocId to inMap)
  }

  /**
   * Light single-document representation of a payment transfer (`COL_TRANSACTIONS/{transfer.id}`).
   * Pull mappers reconstruct both this format and legacy split OUT/IN pairs transparently.
   */
  fun paymentTransferToSingleMap(e: PaymentTransferEntity): Pair<String, Map<String, Any?>> {
    val date = e.dateStr.ifBlank { SarimFormat.dateInput(e.dateEpoch) }
    val map = linkedMapOf<String, Any?>(
      "id" to e.id,
      "entityId" to e.fromEntityId,
      "entityName" to e.fromEntityName,
      "fromEntityId" to e.fromEntityId,
      "fromEntityName" to e.fromEntityName,
      "toEntityId" to e.toEntityId,
      "toEntityName" to e.toEntityName,
      "transferPeerEntityId" to e.toEntityId,
      "transferPeerEntityName" to e.toEntityName,
      "type" to "TRANSFER",
      "amount" to e.amount,
      "date" to date,
      "description" to transferDescription("Transfer to ${e.toEntityName}", e.note),
      "note" to e.note,
      "isPayable" to false,
      "isExpense" to false,
      "isTransfer" to true,
      "transferDirection" to "pair",
      "transferPairId" to e.id,
      "createdAt" to e.createdAt,
      "updatedAt" to e.updatedAt,
      "timestamp" to e.dateEpoch,
      "syncedAt" to isoUtc(e.updatedAt),
    )
    return e.id to map
  }

  fun jsonObjectToMap(obj: SarimJsonObject): Map<String, Any?> {
    val out = linkedMapOf<String, Any?>()
    val keys = obj.keys()
    while (keys.hasNext()) {
      val k = keys.next()
      out[k] = when (val v = obj.opt(k)) {
        null, com.example.platform.SarimJsonNull -> null
        is SarimJsonObject -> jsonObjectToMap(v)
        is SarimJsonArray -> jsonArrayToList(v)
        else -> v
      }
    }
    return out
  }

  private fun jsonArrayToList(arr: SarimJsonArray): List<Any?> {
    return (0 until arr.length()).map { idx ->
      when (val v = arr.opt(idx)) {
        null, com.example.platform.SarimJsonNull -> null
        is SarimJsonObject -> jsonObjectToMap(v)
        is SarimJsonArray -> jsonArrayToList(v)
        else -> v
      }
    }
  }
}
