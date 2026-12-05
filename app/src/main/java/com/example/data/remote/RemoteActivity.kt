package com.example.data.remote

import com.example.data.model.MainTab
import com.example.data.model.StandaloneScreen
import com.example.util.SarimFormat
import org.json.JSONObject
import kotlin.math.abs

data class RemoteActivityTarget(
  val k: String,
  val id: String,
) {
  fun serialize(): String = "$k:$id"
}

data class RemoteActivityEvent(
  val title: String,
  val body: String,
  val k: String,
  val id: String,
)

data class PlannedRemoteNotification(
  val title: String,
  val body: String,
  val tag: String,
  val target: RemoteActivityTarget?,
)

sealed interface ResolvedNotificationDestination {
  data class Tab(val tab: MainTab) : ResolvedNotificationDestination
  data class Standalone(val screen: StandaloneScreen) : ResolvedNotificationDestination
}

object NotificationTargetParser {
  val TARGET_KEYS = setOf(
    "sales", "rep", "transactions", "expenses", "production",
    "factory", "clients", "calculator", "daily_ledger",
  )

  val VIEW_IDS = setOf(
    "approvals", "recycle-bin", "store-manager", "formula-store", "daily-ledger",
    "tab:sales", "tab:rep", "tab:prod", "tab:calc", "tab:factory", "tab:payments",
  )

  fun parse(raw: String?): RemoteActivityTarget? {
    if (raw.isNullOrBlank()) return null
    val idx = raw.indexOf(':')
    if (idx < 1) return null
    return parse(raw.substring(0, idx), raw.substring(idx + 1))
  }

  fun parse(k: String?, id: String?): RemoteActivityTarget? {
    val cleanK = k?.trim().orEmpty()
    val cleanId = id?.trim().orEmpty()
    if (cleanK.isEmpty() || cleanId.isEmpty()) return null
    if (cleanK == "view") {
      return if (cleanId in VIEW_IDS) RemoteActivityTarget(cleanK, cleanId) else null
    }
    return if (cleanK in TARGET_KEYS) RemoteActivityTarget(cleanK, cleanId) else null
  }

  fun tabForKey(key: String): MainTab = when (key) {
    "sales" -> MainTab.SALES
    "rep", "clients" -> MainTab.REP_SALES
    "transactions", "expenses" -> MainTab.PAYMENTS
    "production" -> MainTab.PRODUCTION
    "factory" -> MainTab.FACTORY
    "calculator" -> MainTab.CALCULATOR
    else -> MainTab.SALES
  }

  fun resolve(
    target: RemoteActivityTarget,
    customerIdByName: (name: String, isRep: Boolean) -> String? = { _, _ -> null },
    saleCustomerInfo: (saleId: String, isRep: Boolean) -> Pair<String?, String?> = { _, _ -> null to null },
    transactionRouteInfo: (txId: String) -> Pair<Boolean, String?> = { _ -> false to null },
    clientNameById: (clientId: String) -> String? = { null },
    productionIsTransfer: (prodId: String) -> Boolean = { false },
  ): ResolvedNotificationDestination? {
    val k = target.k
    val id = target.id
    if (k == "view") {
      if (id.startsWith("tab:")) {
        val tab = when (id.removePrefix("tab:")) {
          "sales" -> MainTab.SALES
          "rep" -> MainTab.REP_SALES
          "prod" -> MainTab.PRODUCTION
          "calc" -> MainTab.CALCULATOR
          "factory" -> MainTab.FACTORY
          "payments" -> MainTab.PAYMENTS
          else -> MainTab.OVERVIEW
        }
        return ResolvedNotificationDestination.Tab(tab)
      }
      val screen = when (id) {
        "approvals" -> StandaloneScreen.Approvals
        "recycle-bin" -> StandaloneScreen.RecycleBin
        "store-manager" -> StandaloneScreen.StoreManager
        "formula-store" -> StandaloneScreen.FormulaStore
        "daily-ledger" -> StandaloneScreen.DailyLedger
        else -> null
      }
      return screen?.let { ResolvedNotificationDestination.Standalone(it) }
    }

    return when (k) {
      "sales", "rep" -> {
        val isRep = k == "rep"
        val (cid, cname) = saleCustomerInfo(id, isRep)
        val resolvedCid = cid?.takeIf { it.isNotBlank() }
          ?: cname?.let { customerIdByName(it, isRep) }
        if (!resolvedCid.isNullOrBlank()) {
          ResolvedNotificationDestination.Standalone(
            if (isRep) StandaloneScreen.RepCustomerDetails(resolvedCid)
            else StandaloneScreen.CustomerDetails(resolvedCid)
          )
        } else {
          ResolvedNotificationDestination.Tab(if (isRep) MainTab.REP_SALES else MainTab.SALES)
        }
      }
      "clients" -> {
        val name = clientNameById(id)
        val cid = if (!name.isNullOrBlank()) id else null
        if (!cid.isNullOrBlank()) {
          ResolvedNotificationDestination.Standalone(StandaloneScreen.RepCustomerDetails(cid))
        } else {
          ResolvedNotificationDestination.Tab(MainTab.REP_SALES)
        }
      }
      "transactions" -> {
        val (isTransfer, entityId) = transactionRouteInfo(id)
        when {
          isTransfer -> ResolvedNotificationDestination.Standalone(StandaloneScreen.PaymentTransfer)
          !entityId.isNullOrBlank() -> ResolvedNotificationDestination.Standalone(StandaloneScreen.EntityDetails(entityId))
          else -> ResolvedNotificationDestination.Tab(MainTab.PAYMENTS)
        }
      }
      "expenses" -> ResolvedNotificationDestination.Tab(MainTab.PAYMENTS)
      "production" -> {
        if (productionIsTransfer(id)) ResolvedNotificationDestination.Standalone(StandaloneScreen.StockTransfer)
        else ResolvedNotificationDestination.Tab(MainTab.PRODUCTION)
      }
      "factory" -> ResolvedNotificationDestination.Tab(MainTab.FACTORY)
      "calculator" -> ResolvedNotificationDestination.Tab(MainTab.CALCULATOR)
      "daily_ledger" -> ResolvedNotificationDestination.Standalone(StandaloneScreen.DailyLedger)
      else -> null
    }
  }
}

object RemoteActivityDetector {
  val REMOTE_KEYS = listOf(
    SarimWebSchema.COL_REP,
    SarimWebSchema.COL_SALES,
    SarimWebSchema.COL_TRANSACTIONS,
    SarimWebSchema.COL_EXPENSES,
    SarimWebSchema.COL_PRODUCTION,
    SarimWebSchema.COL_FACTORY,
    SarimWebSchema.COL_CLIENTS,
    SarimWebSchema.COL_CALCULATOR,
  )

  private val OPENABLE_KEYS = setOf(
    "sales", "rep", "transactions", "expenses", "production",
    "factory", "clients", "calculator", "daily_ledger",
  )

  const val REMOTE_WINDOW_MS = 24L * 60L * 60L * 1000L
  const val REMOTE_MAX_NOTIFICATIONS = 5

  private fun authorOf(r: Map<String, Any?>): String {
    val managed = r["managedBy"]?.toString()?.trim().orEmpty()
    if (managed.isNotEmpty() && managed != "null") return managed
    val createdBy = r["createdBy"]?.toString()?.trim().orEmpty()
    return if (createdBy != "null") createdBy else ""
  }

  private fun num(v: Any?): Double = when (v) {
    is Number -> v.toDouble()
    is String -> v.trim().toDoubleOrNull() ?: 0.0
    else -> 0.0
  }.let { if (it.isFinite()) it else 0.0 }

  private fun bool(v: Any?): Boolean = when (v) {
    is Boolean -> v
    is Number -> v.toInt() != 0
    is String -> v.equals("true", ignoreCase = true) || v == "1"
    else -> false
  }

  private fun str(v: Any?): String = v?.toString()?.trim().takeUnless { it == "null" }.orEmpty()

  fun describeRemote(
    key: String,
    docId: String,
    r: Map<String, Any?>,
    selfAuthors: Set<String> = emptySet(),
    hideMoney: Boolean = false,
    now: Long = System.currentTimeMillis(),
  ): RemoteActivityEvent? {
    if (docId.isBlank() || docId == "_placeholder_" || bool(r["_placeholder"]) || bool(r["isMerged"])) return null
    val created = (r["createdAt"] ?: r["timestamp"])?.let { SarimWebSchema.parseEpoch(it) } ?: 0L
    if (created <= 0L || now - created > REMOTE_WINDOW_MS) return null
    val fmt: (Double) -> String = { amount -> SarimFormat.formatRs(amount, privacyHidden = hideMoney) }

    if (key == SarimWebSchema.COL_REP) {
      val rep = str(r["salesRep"])
      if (rep.isEmpty() || rep.equals("NONE", ignoreCase = true) || rep.equals("admin", ignoreCase = true)) return null
      val author = authorOf(r).ifBlank { rep }
      if (author.isNotEmpty() && selfAuthors.any { it.equals(author, ignoreCase = true) }) return null
      val title = if (bool(r["isCollection"])) "New collection" else "New sale"
      val cust = str(r["customerName"]).ifBlank { "customer" }
      val body = if (bool(r["isCollection"])) {
        "$rep collected ${fmt(num(r["totalValue"]))} from $cust"
      } else {
        "$rep sold to $cust — ${fmt(num(r["totalValue"]))}"
      }
      return RemoteActivityEvent(title, body, key, docId)
    }

    if (key == SarimWebSchema.COL_CLIENTS) {
      val rep = str(r["salesRep"])
      val name = str(r["name"])
      if (rep.isEmpty() || rep.equals("NONE", ignoreCase = true) || rep.equals("admin", ignoreCase = true) || name.isEmpty()) return null
      val author = authorOf(r).ifBlank { rep }
      if (author.isNotEmpty() && selfAuthors.any { it.equals(author, ignoreCase = true) }) return null
      return RemoteActivityEvent("New customer", "$rep added customer $name", key, docId)
    }

    val who = authorOf(r)
    if (who.isEmpty()) return null
    if (selfAuthors.any { it.equals(who, ignoreCase = true) }) return null

    return when (key) {
      SarimWebSchema.COL_SALES -> RemoteActivityEvent(
        title = "New sale",
        body = "$who added a sale: ${str(r["customerName"]).ifBlank { "customer" }} — ${fmt(num(r["totalValue"]))}",
        k = key,
        id = docId,
      )
      SarimWebSchema.COL_TRANSACTIONS -> {
        if (bool(r["isExpense"])) return null
        val dir = if (str(r["type"]).equals("IN", ignoreCase = true)) "received from" else "paid to"
        val ent = str(r["entityName"]).ifBlank { "entity" }
        RemoteActivityEvent("New payment", "$who recorded a payment $dir $ent — ${fmt(num(r["amount"]))}", key, docId)
      }
      SarimWebSchema.COL_EXPENSES -> {
        val label = str(r["name"]).ifBlank { str(r["description"]) }.ifBlank { "expense" }
        RemoteActivityEvent("New expense", "$who added an expense: $label — ${fmt(num(r["amount"]))}", key, docId)
      }
      SarimWebSchema.COL_PRODUCTION -> {
        val kg = SarimFormat.formatQty(abs(num(r["net"])))
        when {
          bool(r["isTransfer"]) -> {
            if (str(r["transferDirection"]).equals("out", ignoreCase = true)) {
              RemoteActivityEvent("Stock transfer", "$who transferred $kg kg", key, docId)
            } else null
          }
          bool(r["isReturn"]) -> RemoteActivityEvent("Stock return", "$who returned $kg kg", key, docId)
          else -> RemoteActivityEvent("New production", "$who recorded $kg kg produced", key, docId)
        }
      }
      SarimWebSchema.COL_CALCULATOR -> {
        val seller = str(r["seller"])
        val sellerPart = if (seller.isNotEmpty()) " for $seller" else ""
        RemoteActivityEvent("New calculator entry", "$who saved a calculator entry$sellerPart — ${fmt(num(r["revenue"]))}", key, docId)
      }
      SarimWebSchema.COL_FACTORY -> {
        val units = num(r["units"])
        val formulaName = str(r["formulaName"])
        val unitPart = if (units != 0.0) " — ${SarimFormat.formatQty(units)} units" else ""
        val formPart = if (formulaName.isNotEmpty()) " ($formulaName)" else ""
        RemoteActivityEvent("New factory entry", "$who added a factory entry$unitPart$formPart", key, docId)
      }
      else -> null
    }
  }

  fun describeLedgerEntry(
    r: Map<String, Any?>,
    selfAuthors: Set<String> = emptySet(),
    hideMoney: Boolean = false,
    now: Long = System.currentTimeMillis(),
  ): RemoteActivityEvent? {
    val id = str(r["id"])
    if (id.isEmpty()) return null
    val created = (r["timestamp"] ?: r["createdAt"])?.let { SarimWebSchema.parseEpoch(it) } ?: 0L
    if (created <= 0L || now - created > REMOTE_WINDOW_MS) return null
    val author = authorOf(r)
    if (author.isNotEmpty() && selfAuthors.any { it.equals(author, ignoreCase = true) }) return null
    val who = author.ifBlank { "A teammate" }
    val amount = SarimFormat.formatRs(num(r["amount"]), privacyHidden = hideMoney)
    val type = str(r["type"]).uppercase()
    val body = if (type == "TRANSFER") {
      "$who moved $amount from ${str(r["mode"]).ifBlank { "Cash" }} to ${str(r["toMode"]).ifBlank { "Bank" }}"
    } else {
      val cat = str(r["category"])
      val party = str(r["party"])
      val catPart = if (cat.isNotEmpty()) " — $cat" else ""
      val partyPart = if (party.isNotEmpty()) " ($party)" else ""
      val verb = if (type == "OUT") "cash out" else "cash in"
      "$who recorded $verb $amount$catPart$partyPart"
    }
    return RemoteActivityEvent("New ledger entry", body, SarimWebSchema.COL_DAILY_LEDGER, id)
  }

  fun findNewRemoteActivity(
    collection: String,
    knownLocalIds: Set<String>,
    remoteDocs: List<Pair<String, Map<String, Any?>>>,
    selfAuthors: Set<String> = emptySet(),
    hideMoney: Boolean = false,
    now: Long = System.currentTimeMillis(),
  ): List<RemoteActivityEvent> {
    if (knownLocalIds.isEmpty()) return emptyList()
    if (collection !in REMOTE_KEYS) return emptyList()
    val out = mutableListOf<RemoteActivityEvent>()
    remoteDocs.forEach { (id, doc) ->
      if (id !in knownLocalIds) {
        describeRemote(collection, id, doc, selfAuthors, hideMoney, now)?.let { out += it }
      }
    }
    return out
  }

  fun findNewLedgerActivity(
    knownLocalIds: Set<String>,
    doc: Map<String, Any?>,
    selfAuthors: Set<String> = emptySet(),
    hideMoney: Boolean = false,
    now: Long = System.currentTimeMillis(),
  ): List<RemoteActivityEvent> {
    if (knownLocalIds.isEmpty()) return emptyList()
    val rawList = doc["daily_ledger"] as? List<*> ?: return emptyList()
    val out = mutableListOf<RemoteActivityEvent>()
    rawList.forEach { entry ->
      val m = entry as? Map<*, *> ?: return@forEach
      val stringKeyed = LinkedHashMap<String, Any?>(m.size)
      m.forEach { (k, v) -> if (k != null) stringKeyed[k.toString()] = v }
      val id = stringKeyed["id"]?.toString()?.trim().orEmpty()
      if (id.isNotEmpty() && id !in knownLocalIds) {
        describeLedgerEntry(stringKeyed, selfAuthors, hideMoney, now)?.let { out += it }
      }
    }
    return out
  }

  fun planNotifications(items: List<RemoteActivityEvent>): List<PlannedRemoteNotification> {
    if (items.isEmpty()) return emptyList()
    val shown = items.take(REMOTE_MAX_NOTIFICATIONS).map { item ->
      PlannedRemoteNotification(
        title = item.title,
        body = item.body,
        tag = "tx-${item.id}",
        target = if (item.k in OPENABLE_KEYS) RemoteActivityTarget(item.k, item.id) else null,
      )
    }.toMutableList()
    if (items.size > REMOTE_MAX_NOTIFICATIONS) {
      val extra = items.size - REMOTE_MAX_NOTIFICATIONS
      shown += PlannedRemoteNotification(
        title = "More new activity",
        body = "$extra more records arrived from your team. Open the app to see them all.",
        tag = "tx-more-remote",
        target = null,
      )
    }
    return shown
  }
}

fun extractJsonObjectMap(json: String): Map<String, Any?> {
  if (json.isBlank() || json == "{}") return emptyMap()
  val obj = runCatching { JSONObject(json) }.getOrNull() ?: return emptyMap()
  val out = LinkedHashMap<String, Any?>()
  val keys = obj.keys()
  while (keys.hasNext()) {
    val k = keys.next()
    out[k] = obj.opt(k)
  }
  return out
}
