package com.example.data.remote

import com.example.data.local.DailyLedgerEntity
import com.example.data.local.SarimDao
import com.example.util.SarimFormat

/**
 * Pure-Kotlin port of the web app's `modules/remote-activity.js`.
 * Diffs a baseline snapshot of known record IDs against newly arrived cloud records
 * and generates user-friendly local notifications (skipping own device shard,
 * merged year-end records, placeholders, and entries older than 24 hours).
 */
data class RemoteActivityRecord(
  val id: String,
  val collection: String,
  val createdAt: Long = 0L,
  val timestamp: Long = 0L,
  val isMerged: Boolean = false,
  val isDeleted: Boolean = false,
  val author: String = "",
  val salesRep: String = "",
  val isCollection: Boolean = false,
  val isTransfer: Boolean = false,
  val transferDirection: String = "",
  val isReturn: Boolean = false,
  val isExpense: Boolean = false,
  val customerName: String = "",
  val name: String = "",
  val entityName: String = "",
  val description: String = "",
  val category: String = "",
  val party: String = "",
  val formulaName: String = "",
  val type: String = "",
  val mode: String = "",
  val toMode: String = "",
  val seller: String = "",
  val amount: Double = 0.0,
  val totalValue: Double = 0.0,
  val netKg: Double = 0.0,
  val units: Double = 0.0,
  val revenue: Double = 0.0,
)

data class RemoteActivityAlert(
  val title: String,
  val body: String,
  val targetKey: String,
  val targetId: String,
  val tag: String,
  val category: String = "Team Activity",
  val colorHex: Int = 0xFF10B981.toInt(),
)

object RemoteActivityPlanner {
  const val REMOTE_WINDOW_MS: Long = 24L * 60L * 60L * 1000L
  const val REMOTE_MAX_NOTIFICATIONS: Int = 5

  private const val COLOR_GREEN = 0xFF10B981.toInt()
  private const val COLOR_CYAN = 0xFF06B6D4.toInt()
  private const val COLOR_AMBER = 0xFFF59E0B.toInt()

  val REMOTE_KEYS = listOf(
    "rep",
    "sales",
    "transactions",
    "expenses",
    "production",
    "factory",
    "clients",
    "calculator",
    "daily_ledger",
  )

  val OPENABLE_KEYS = setOf(
    "sales",
    "rep",
    "transactions",
    "expenses",
    "production",
    "factory",
    "clients",
    "calculator",
    "daily_ledger",
  )

  fun describeRemote(
    record: RemoteActivityRecord,
    formatMoney: (Double) -> String = { SarimFormat.formatRs(it) },
    nowMs: Long = System.currentTimeMillis(),
  ): RemoteActivityAlert? {
    if (record.isDeleted || record.id.isBlank() || record.isMerged || record.id == "_placeholder_") {
      return null
    }
    val key = record.collection
    val created = record.createdAt.takeIf { it > 0L } ?: record.timestamp
    if (created <= 0L || (nowMs - created) > REMOTE_WINDOW_MS) {
      return null
    }

    val targetKey = if (key in OPENABLE_KEYS) key else ""
    val targetId = if (targetKey.isNotEmpty()) record.id else ""
    val tag = "tx-${record.id}"

    if (key == "rep") {
      val rep = record.salesRep.trim()
      if (rep.isEmpty() || rep.equals("NONE", ignoreCase = true) || rep.equals("admin", ignoreCase = true)) {
        return null
      }
      val cust = record.customerName.ifBlank { "customer" }
      return if (record.isCollection) {
        RemoteActivityAlert(
          title = "Rep Collection Recorded",
          body = "$rep collected ${formatMoney(record.totalValue)} from $cust",
          targetKey = targetKey,
          targetId = targetId,
          tag = tag,
          category = "Rep Sales",
          colorHex = COLOR_GREEN,
        )
      } else {
        RemoteActivityAlert(
          title = "Rep Sale Recorded",
          body = "$rep sold ${formatMoney(record.totalValue)} to $cust",
          targetKey = targetKey,
          targetId = targetId,
          tag = tag,
          category = "Rep Sales",
          colorHex = COLOR_GREEN,
        )
      }
    }

    if (key == "clients") {
      val rep = record.salesRep.trim()
      if (rep.isEmpty() || rep.equals("NONE", ignoreCase = true) || rep.equals("admin", ignoreCase = true) || record.name.isBlank()) {
        return null
      }
      return RemoteActivityAlert(
        title = "Rep Customer Added",
        body = "$rep added new customer ${record.name}",
        targetKey = targetKey,
        targetId = targetId,
        tag = tag,
        category = "Rep Sales",
        colorHex = COLOR_CYAN,
      )
    }

    if (key == "daily_ledger") {
      val who = record.author.trim().ifBlank { "A teammate" }
      val amtStr = formatMoney(record.amount)
      return when {
        record.type.equals("TRANSFER", ignoreCase = true) -> RemoteActivityAlert(
          title = "Ledger Transfer Recorded",
          body = "$who moved $amtStr from ${record.mode} to ${record.toMode}",
          targetKey = targetKey,
          targetId = targetId,
          tag = tag,
          category = "Daily Ledger",
          colorHex = COLOR_CYAN,
        )
        record.type.equals("OUT", ignoreCase = true) -> {
          val catPart = if (record.category.isNotBlank()) " — ${record.category}" else ""
          val partyPart = if (record.party.isNotBlank()) " (${record.party})" else ""
          RemoteActivityAlert(
            title = "Ledger Cash Out Recorded",
            body = "$who paid out $amtStr$catPart$partyPart",
            targetKey = targetKey,
            targetId = targetId,
            tag = tag,
            category = "Daily Ledger",
            colorHex = COLOR_AMBER,
          )
        }
        else -> {
          val catPart = if (record.category.isNotBlank()) " — ${record.category}" else ""
          val partyPart = if (record.party.isNotBlank()) " (${record.party})" else ""
          RemoteActivityAlert(
            title = "Ledger Cash In Recorded",
            body = "$who received $amtStr$catPart$partyPart",
            targetKey = targetKey,
            targetId = targetId,
            tag = tag,
            category = "Daily Ledger",
            colorHex = COLOR_GREEN,
          )
        }
      }
    }

    val who = record.author.trim()
    if (who.isBlank()) return null

    return when (key) {
      "sales" -> RemoteActivityAlert(
        title = "Direct Sale Recorded",
        body = "$who recorded a sale to ${record.customerName.ifBlank { "customer" }} for ${formatMoney(record.totalValue)}",
        targetKey = targetKey,
        targetId = targetId,
        tag = tag,
        category = "Sales",
        colorHex = COLOR_GREEN,
      )
      "transactions" -> {
        if (record.isExpense) null
        else {
          val isIn = record.type.equals("IN", ignoreCase = true) || record.type.equals("PAYMENT_IN", ignoreCase = true)
          val entity = record.entityName.ifBlank { "entity" }
          RemoteActivityAlert(
            title = if (isIn) "Payment Received Recorded" else "Payment Sent Recorded",
            body = if (isIn) "$who received ${formatMoney(record.amount)} from $entity" else "$who paid ${formatMoney(record.amount)} to $entity",
            targetKey = targetKey,
            targetId = targetId,
            tag = tag,
            category = "Payments",
            colorHex = if (isIn) COLOR_GREEN else COLOR_AMBER,
          )
        }
      }
      "expenses" -> RemoteActivityAlert(
        title = "Expense Recorded",
        body = "$who logged ${record.name.ifBlank { record.description }.ifBlank { "expense" }} — ${formatMoney(record.amount)}",
        targetKey = targetKey,
        targetId = targetId,
        tag = tag,
        category = "Expenses",
        colorHex = COLOR_AMBER,
      )
      "production" -> {
        val kg = kotlin.math.abs(record.netKg)
        val kgFmt = SarimFormat.formatQty(kg, 2)
        when {
          record.isTransfer -> {
            if (record.transferDirection.equals("out", ignoreCase = true)) {
              RemoteActivityAlert(
                title = "Stock Transfer Recorded",
                body = "$who transferred $kgFmt kg between stores",
                targetKey = targetKey,
                targetId = targetId,
                tag = tag,
                category = "Production",
                colorHex = COLOR_CYAN,
              )
            } else {
              null
            }
          }
          record.isReturn -> RemoteActivityAlert(
            title = "Stock Return Recorded",
            body = "$who recorded a $kgFmt kg stock return",
            targetKey = targetKey,
            targetId = targetId,
            tag = tag,
            category = "Production",
            colorHex = COLOR_AMBER,
          )
          else -> RemoteActivityAlert(
            title = "Production Recorded",
            body = "$who weighed $kgFmt kg into stock",
            targetKey = targetKey,
            targetId = targetId,
            tag = tag,
            category = "Production",
            colorHex = COLOR_GREEN,
          )
        }
      }
      "calculator" -> RemoteActivityAlert(
        title = "Calculator Settlement Saved",
        body = "$who saved a settlement${if (record.seller.isNotBlank()) " for ${record.seller}" else ""} — ${formatMoney(record.revenue)}",
        targetKey = targetKey,
        targetId = targetId,
        tag = tag,
        category = "Calculator",
        colorHex = COLOR_CYAN,
      )
      "factory" -> {
        val unitsStr = if (record.units > 0.0) " — ${SarimFormat.formatQty(record.units, 1)} units" else ""
        val fStr = if (record.formulaName.isNotBlank()) " (${record.formulaName})" else ""
        RemoteActivityAlert(
          title = "Factory Batch Recorded",
          body = "$who recorded a factory batch$unitsStr$fStr",
          targetKey = targetKey,
          targetId = targetId,
          tag = tag,
          category = "Factory",
          colorHex = COLOR_GREEN,
        )
      }
      else -> null
    }
  }

  fun planNotifications(rawAlerts: List<RemoteActivityAlert>): List<RemoteActivityAlert> {
    if (rawAlerts.isEmpty()) return emptyList()
    val shown = rawAlerts.take(REMOTE_MAX_NOTIFICATIONS).toMutableList()
    if (rawAlerts.size > REMOTE_MAX_NOTIFICATIONS) {
      val extra = rawAlerts.size - REMOTE_MAX_NOTIFICATIONS
      shown += RemoteActivityAlert(
        title = "More new activity",
        body = "$extra more records arrived from your team. Open the app to see them all.",
        targetKey = "",
        targetId = "",
        tag = "tx-more-remote",
        category = "Team Activity",
        colorHex = COLOR_CYAN,
      )
    }
    return shown
  }

  fun diffSnapshots(
    beforeKnownIdsByCollection: Map<String, Set<String>>,
    afterRecordsByCollection: Map<String, List<RemoteActivityRecord>>,
    isOwnRecord: (String) -> Boolean,
    formatMoney: (Double) -> String = { SarimFormat.formatRs(it) },
    nowMs: Long = System.currentTimeMillis(),
  ): List<RemoteActivityAlert> {
    val discovered = mutableListOf<RemoteActivityAlert>()
    for (col in REMOTE_KEYS) {
      val known = beforeKnownIdsByCollection[col] ?: continue
      if (known.isEmpty()) continue
      val incoming = afterRecordsByCollection[col].orEmpty()
      for (rec in incoming) {
        if (rec.id in known) continue
        if (isOwnRecord(rec.id)) continue
        describeRemote(rec, formatMoney, nowMs)?.let { discovered += it }
      }
    }
    return planNotifications(discovered)
  }

  fun mapRawDoc(collection: String, docId: String, m: Map<String, Any?>): RemoteActivityRecord {
    val managed = m["managedBy"]?.toString()?.trim().orEmpty()
    val createdBy = m["createdBy"]?.toString()?.trim().orEmpty()
    val author = managed.ifBlank { createdBy }
    val createdAt = SarimWebSchema.parseEpoch(m["createdAt"], null)
    val timestamp = SarimWebSchema.parseEpoch(m["timestamp"], null)
    return RemoteActivityRecord(
      id = docId,
      collection = collection,
      createdAt = createdAt,
      timestamp = timestamp,
      isMerged = SarimWebSchema.bool(m["isMerged"]),
      isDeleted = SarimWebSchema.bool(m["deleted"]) || SarimWebSchema.bool(m["isDeleted"]),
      author = author,
      salesRep = m["salesRep"]?.toString()?.trim().orEmpty(),
      isCollection = SarimWebSchema.bool(m["isCollection"]),
      isTransfer = SarimWebSchema.bool(m["isTransfer"]),
      transferDirection = m["transferDirection"]?.toString()?.trim().orEmpty(),
      isReturn = SarimWebSchema.bool(m["isReturn"]),
      isExpense = SarimWebSchema.bool(m["isExpense"]),
      customerName = m["customerName"]?.toString()?.trim().orEmpty(),
      name = m["name"]?.toString()?.trim().orEmpty(),
      entityName = m["entityName"]?.toString()?.trim().orEmpty(),
      description = m["description"]?.toString()?.trim().orEmpty(),
      category = m["category"]?.toString()?.trim().orEmpty(),
      party = m["party"]?.toString()?.trim().orEmpty(),
      formulaName = m["formulaName"]?.toString()?.trim().orEmpty(),
      type = m["type"]?.toString()?.trim().orEmpty(),
      mode = m["mode"]?.toString()?.trim().orEmpty(),
      toMode = m["toMode"]?.toString()?.trim().orEmpty(),
      seller = m["seller"]?.toString()?.trim().orEmpty(),
      amount = SarimWebSchema.num(m["amount"]),
      totalValue = SarimWebSchema.num(m["totalValue"]),
      netKg = SarimWebSchema.num(m["net"]),
      units = SarimWebSchema.num(m["units"]),
      revenue = SarimWebSchema.num(m["revenue"]),
    )
  }

  fun mapLedgerDocEntries(doc: Map<String, Any?>): List<RemoteActivityRecord> {
    @Suppress("UNCHECKED_CAST")
    val entries = doc["entries"] as? List<Map<String, Any?>> ?: return emptyList()
    return entries.mapNotNull { m ->
      val id = m["id"]?.toString()?.trim().orEmpty()
      if (id.isEmpty()) return@mapNotNull null
      val created = SarimWebSchema.parseEpoch(m["timestamp"] ?: m["createdAt"], null)
      val author = m["managedBy"]?.toString()?.trim().orEmpty()
        .ifBlank { m["createdBy"]?.toString()?.trim().orEmpty() }
      RemoteActivityRecord(
        id = id,
        collection = "daily_ledger",
        createdAt = created,
        timestamp = created,
        isMerged = SarimWebSchema.bool(m["isMerged"]),
        isDeleted = SarimWebSchema.bool(m["deleted"]),
        author = author,
        type = m["type"]?.toString()?.trim().orEmpty(),
        mode = m["mode"]?.toString()?.trim().orEmpty(),
        toMode = m["toMode"]?.toString()?.trim().orEmpty(),
        category = m["category"]?.toString()?.trim().orEmpty(),
        party = m["party"]?.toString()?.trim().orEmpty(),
        amount = SarimWebSchema.num(m["amount"]),
      )
    }
  }

  suspend fun captureKnownIdsSnapshot(dao: SarimDao): Map<String, Set<String>> {
    val salesAll = dao.getAllSales()
    val custAll = dao.getAllCustomers()
    val prodIds = dao.getAllProductionEntries().map { it.id }.toSet() +
      dao.getAllStockTransfers().flatMap { listOf(it.id, it.outDocId, it.inDocId) }.filter { it.isNotBlank() }
    val txIds = dao.getAllPaymentTransactions().map { it.id }.toSet() +
      dao.getAllPaymentTransfers().flatMap { listOf(it.id, it.outDocId, it.inDocId) }.filter { it.isNotBlank() }
    return mapOf(
      "sales" to salesAll.filter { !it.isRepSale }.map { it.id }.toSet(),
      "rep" to salesAll.filter { it.isRepSale }.map { it.id }.toSet(),
      "clients" to custAll.filter { it.isRepCustomer }.map { it.id }.toSet(),
      "transactions" to txIds,
      "expenses" to dao.getAllExpenses().map { it.id }.toSet(),
      "production" to prodIds,
      "factory" to dao.getAllFactoryBatches().map { it.id }.toSet(),
      "calculator" to dao.getAllSettlements().map { it.id }.toSet(),
      "daily_ledger" to dao.getAllDailyLedger().map(DailyLedgerEntity::id).toSet(),
    )
  }
}
