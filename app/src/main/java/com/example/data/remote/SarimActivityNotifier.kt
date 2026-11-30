package com.example.data.remote

import android.content.Context
import com.example.data.local.DailyLedgerEntity
import com.example.util.SarimFormat
import kotlin.math.abs

/**
 * Port of web `modules/remote-activity.js`.
 * Inspects newly arrived remote records (within 24h, non-merged, excluding self-authored entries)
 * and posts up to 5 individual notifications plus a summary notice when more arrive.
 */
object SarimActivityNotifier {
  const val REMOTE_WINDOW_MS = 24L * 60L * 60L * 1000L
  const val REMOTE_MAX_NOTIFICATIONS = 5

  val REMOTE_COLLECTIONS = setOf(
    SarimWebSchema.COL_REP,
    SarimWebSchema.COL_SALES,
    SarimWebSchema.COL_TRANSACTIONS,
    SarimWebSchema.COL_EXPENSES,
    SarimWebSchema.COL_PRODUCTION,
    SarimWebSchema.COL_FACTORY,
    SarimWebSchema.COL_CLIENTS,
    SarimWebSchema.COL_CALCULATOR,
  )

  data class RemoteDocCandidate(
    val collection: String,
    val id: String,
    val raw: Map<String, Any>,
  )

  data class PlannedActivityNotification(
    val tag: String,
    val title: String,
    val body: String,
    val collection: String?,
    val recordId: String?,
  )

  private val seenKeys = linkedSetOf<String>()

  @Synchronized
  fun clearSessionHistory() {
    seenKeys.clear()
  }

  private fun authorOf(m: Map<String, Any>): String {
    val mb = m["managedBy"]?.toString()?.trim().orEmpty()
    if (mb.isNotBlank()) return mb
    val cb = m["createdBy"]?.toString()?.trim().orEmpty()
    return cb
  }

  private fun isSelfAuthor(who: String, selfIdentifiers: Set<String>): Boolean {
    if (who.isBlank()) return false
    val norm = who.trim().lowercase()
    return selfIdentifiers.any { it.isNotBlank() && it.trim().lowercase() == norm }
  }

  fun describeRemoteMap(
    collection: String,
    id: String,
    m: Map<String, Any>,
    selfIdentifiers: Set<String>,
    privacyHidden: Boolean,
    now: Long = System.currentTimeMillis(),
  ): PlannedActivityNotification? {
    if (id.isBlank() || id == "_placeholder_") return null
    if (SarimWebSchema.bool(m["isMerged"]) || SarimWebSchema.bool(m["isDeleted"])) return null
    if (SarimWebSchema.bool(m["_placeholder"])) return null

    val rawCreated = m["createdAt"] ?: m["timestamp"] ?: m["ts"] ?: return null
    val created = SarimWebSchema.parseEpoch(rawCreated, null)
    if (created <= 0L || now - created > REMOTE_WINDOW_MS) return null

    fun fmtMoney(v: Double): String = SarimFormat.formatRs(v, showSymbol = false, privacyHidden = privacyHidden)

    return when (collection) {
      SarimWebSchema.COL_REP -> {
        val rep = m["salesRep"]?.toString()?.trim().orEmpty()
        if (rep.isBlank() || rep.equals("NONE", true) || rep.equals("admin", true)) return null
        if (isSelfAuthor(rep, selfIdentifiers) || isSelfAuthor(authorOf(m), selfIdentifiers)) return null
        val isColl = SarimWebSchema.bool(m["isCollection"]) || m["type"]?.toString().equals("COLLECTION", true)
        val cust = m["customerName"]?.toString()?.trim().orEmpty().ifBlank { "customer" }
        val amt = SarimWebSchema.num(m["totalValue"]).let { if (it > 0.0) it else SarimWebSchema.num(m["amountReceived"]) }
        val title = if (isColl) "New collection" else "New sale"
        val body = if (isColl) {
          "$rep collected ${fmtMoney(amt)} from $cust"
        } else {
          "$rep sold to $cust — ${fmtMoney(amt)}"
        }
        PlannedActivityNotification("tx-$id", title, body, collection, id)
      }

      SarimWebSchema.COL_CLIENTS -> {
        val rep = m["salesRep"]?.toString()?.trim().orEmpty()
        val name = m["name"]?.toString()?.trim().orEmpty()
        if (rep.isBlank() || rep.equals("NONE", true) || rep.equals("admin", true) || name.isBlank()) return null
        if (isSelfAuthor(rep, selfIdentifiers) || isSelfAuthor(authorOf(m), selfIdentifiers)) return null
        PlannedActivityNotification(
          tag = "tx-$id",
          title = "New customer",
          body = "$rep added customer $name",
          collection = collection,
          recordId = id,
        )
      }

      SarimWebSchema.COL_SALES -> {
        val who = authorOf(m).takeIf { it.isNotBlank() } ?: return null
        if (isSelfAuthor(who, selfIdentifiers)) return null
        val cust = m["customerName"]?.toString()?.trim().orEmpty().ifBlank { "customer" }
        val amt = SarimWebSchema.num(m["totalValue"]).let { if (it > 0.0) it else SarimWebSchema.num(m["amountReceived"]) }
        PlannedActivityNotification(
          tag = "tx-$id",
          title = "New sale",
          body = "$who added a sale: $cust — ${fmtMoney(amt)}",
          collection = collection,
          recordId = id,
        )
      }

      SarimWebSchema.COL_TRANSACTIONS -> {
        if (SarimWebSchema.bool(m["isExpense"])) return null
        val who = authorOf(m).takeIf { it.isNotBlank() } ?: return null
        if (isSelfAuthor(who, selfIdentifiers)) return null
        val entity = m["entityName"]?.toString()?.trim().orEmpty().ifBlank { "entity" }
        val isIn = m["type"]?.toString().equals("IN", true) || m["type"]?.toString().equals("PAYMENT_IN", true)
        val amt = SarimWebSchema.num(m["amount"])
        PlannedActivityNotification(
          tag = "tx-$id",
          title = "New payment",
          body = "$who recorded a payment ${if (isIn) "received from" else "paid to"} $entity — ${fmtMoney(amt)}",
          collection = collection,
          recordId = id,
        )
      }

      SarimWebSchema.COL_EXPENSES -> {
        val who = authorOf(m).takeIf { it.isNotBlank() } ?: return null
        if (isSelfAuthor(who, selfIdentifiers)) return null
        val label = m["name"]?.toString()?.trim()?.ifBlank { null }
          ?: m["description"]?.toString()?.trim()?.ifBlank { null }
          ?: "expense"
        val amt = SarimWebSchema.num(m["amount"])
        PlannedActivityNotification(
          tag = "tx-$id",
          title = "New expense",
          body = "$who added an expense: $label — ${fmtMoney(amt)}",
          collection = collection,
          recordId = id,
        )
      }

      SarimWebSchema.COL_PRODUCTION -> {
        val who = authorOf(m).takeIf { it.isNotBlank() } ?: return null
        if (isSelfAuthor(who, selfIdentifiers)) return null
        val kg = abs(SarimWebSchema.num(m["net"]))
        val isTransfer = SarimWebSchema.bool(m["isTransfer"])
        val transferDir = m["transferDirection"]?.toString().orEmpty()
        if (isTransfer) {
          if (!transferDir.equals("out", true)) return null
          return PlannedActivityNotification(
            tag = "tx-$id",
            title = "Stock transfer",
            body = "$who transferred ${SarimFormat.formatKg(kg)}",
            collection = collection,
            recordId = id,
          )
        }
        val isReturn = SarimWebSchema.bool(m["isReturn"])
        if (isReturn) {
          return PlannedActivityNotification(
            tag = "tx-$id",
            title = "Stock return",
            body = "$who returned ${SarimFormat.formatKg(kg)}",
            collection = collection,
            recordId = id,
          )
        }
        PlannedActivityNotification(
          tag = "tx-$id",
          title = "New production",
          body = "$who recorded ${SarimFormat.formatKg(kg)} produced",
          collection = collection,
          recordId = id,
        )
      }

      SarimWebSchema.COL_CALCULATOR -> {
        val who = authorOf(m).takeIf { it.isNotBlank() } ?: return null
        if (isSelfAuthor(who, selfIdentifiers)) return null
        val seller = m["seller"]?.toString()?.trim().orEmpty()
        val rev = SarimWebSchema.num(m["revenue"])
        PlannedActivityNotification(
          tag = "tx-$id",
          title = "New calculator entry",
          body = "$who saved a calculator entry${if (seller.isNotBlank()) " for $seller" else ""} — ${fmtMoney(rev)}",
          collection = collection,
          recordId = id,
        )
      }

      SarimWebSchema.COL_FACTORY -> {
        val who = authorOf(m).takeIf { it.isNotBlank() } ?: return null
        if (isSelfAuthor(who, selfIdentifiers)) return null
        val units = SarimWebSchema.num(m["units"])
        val fName = m["formulaName"]?.toString()?.trim().orEmpty()
        val unitText = if (units > 0.0) " — ${SarimFormat.formatQty(units, 1)} units" else ""
        val formulaText = if (fName.isNotBlank()) " ($fName)" else ""
        PlannedActivityNotification(
          tag = "tx-$id",
          title = "New factory entry",
          body = "$who added a factory entry$unitText$formulaText",
          collection = collection,
          recordId = id,
        )
      }

      else -> null
    }
  }

  fun describeRemoteLedger(
    entry: DailyLedgerEntity,
    selfIdentifiers: Set<String>,
    privacyHidden: Boolean,
    now: Long = System.currentTimeMillis(),
  ): PlannedActivityNotification? {
    if (entry.id.isBlank() || entry.isDeleted) return null
    val created = entry.createdAt.takeIf { it > 0L } ?: entry.dateEpoch
    if (created <= 0L || now - created > REMOTE_WINDOW_MS) return null
    val amt = SarimFormat.formatRs(entry.amount, showSymbol = false, privacyHidden = privacyHidden)
    val body = when (entry.type) {
      "TRANSFER" -> "Teammate moved $amt from ${entry.mode} to ${entry.toMode}"
      else -> buildString {
        append("Teammate recorded ${if (entry.type == "OUT") "cash out" else "cash in"} $amt")
        if (entry.category.isNotBlank()) append(" — ${entry.category}")
        if (entry.party.isNotBlank()) append(" (${entry.party})")
      }
    }
    return PlannedActivityNotification(
      tag = "tx-${entry.id}",
      title = "New ledger entry",
      body = body,
      collection = SarimWebSchema.COL_DAILY_LEDGER,
      recordId = entry.id,
    )
  }

  fun planNotifications(items: List<PlannedActivityNotification>): List<PlannedActivityNotification> {
    if (items.isEmpty()) return emptyList()
    val shown = items.take(REMOTE_MAX_NOTIFICATIONS).toMutableList()
    if (items.size > REMOTE_MAX_NOTIFICATIONS) {
      val rem = items.size - REMOTE_MAX_NOTIFICATIONS
      shown += PlannedActivityNotification(
        tag = "tx-more-remote",
        title = "More new activity",
        body = "$rem more records arrived from your team. Open the app to see them all.",
        collection = items.first().collection,
        recordId = items.first().recordId,
      )
    }
    return shown
  }

  fun notifyNewDocs(
    context: Context,
    candidates: List<RemoteDocCandidate>,
    selfIdentifiers: Set<String>,
    privacyHidden: Boolean,
    now: Long = System.currentTimeMillis(),
  ) {
    if (candidates.isEmpty() || !SarimPush.canPostNotifications(context)) return
    val planned = synchronized(this) {
      candidates.mapNotNull { cand ->
        val dedupeKey = "${cand.collection}:${cand.id}"
        if (dedupeKey in seenKeys) return@mapNotNull null
        val n = describeRemoteMap(cand.collection, cand.id, cand.raw, selfIdentifiers, privacyHidden, now)
        if (n != null) seenKeys += dedupeKey
        n
      }
    }
    planNotifications(planned).forEach { n ->
      SarimPush.showActivityNotification(context, n.tag, n.title, n.body, n.collection, n.recordId)
    }
  }

  fun notifyNewLedgerEntries(
    context: Context,
    entries: List<DailyLedgerEntity>,
    selfIdentifiers: Set<String>,
    privacyHidden: Boolean,
    now: Long = System.currentTimeMillis(),
  ) {
    if (entries.isEmpty() || !SarimPush.canPostNotifications(context)) return
    val planned = synchronized(this) {
      entries.mapNotNull { e ->
        val dedupeKey = "${SarimWebSchema.COL_DAILY_LEDGER}:${e.id}"
        if (dedupeKey in seenKeys) return@mapNotNull null
        val n = describeRemoteLedger(e, selfIdentifiers, privacyHidden, now)
        if (n != null) seenKeys += dedupeKey
        n
      }
    }
    planNotifications(planned).forEach { n ->
      SarimPush.showActivityNotification(context, n.tag, n.title, n.body, n.collection, n.recordId)
    }
  }
}
