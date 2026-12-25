package com.example.data.model

import com.example.platform.epochMillis

import com.example.data.local.ApprovalRequestEntity
import com.example.data.remote.firestore.SarimFirestoreSchema
import com.example.util.format.SarimFormat
import com.example.platform.SarimJsonObject
import kotlin.math.abs

data class ApprovalGroup(
  val id: String,
  val main: ApprovalRequestEntity,
  val children: List<ApprovalRequestEntity> = emptyList(),
) {
  val members: List<ApprovalRequestEntity> get() = listOf(main) + children
}

data class ApprovalRowDisplay(
  val group: ApprovalGroup,
  val dayKey: String,
  val submittedMs: Long,
  val title: String,
  val subtitle: String,
  val amountText: String,
  val isMoneyIn: Boolean,
  val isCredit: Boolean,
  val actionBadge: String,
  val byline: String,
  val submitter: String,
)

data class ApprovalDayBucket(
  val dayKey: String,
  val dayNumber: String,
  val weekday: String,
  val rows: List<ApprovalRowDisplay>,
  val submittersText: String,
)

data class ApprovalSheetDisplay(
  val group: ApprovalGroup,
  val title: String,
  val amountText: String,
  val isMoneyIn: Boolean,
  val lines: List<String>,
  val typeLine: String,
  val sectionTitle: String,
  val sectionLines: List<String>,
  val stripLabel: String,
  val stripText: String,
  val note: String,
)

data class BulkApprovalPrompt(
  val title: String,
  val body: String,
  val confirmLabel: String,
  val members: List<ApprovalRequestEntity>,
)

/**
 * Pure presentation and grouping logic for ApprovalsScreen,
 * for the approvals list.
 */
object ApprovalGrouping {

  private fun parsePayload(req: ApprovalRequestEntity): SarimJsonObject =
    runCatching { SarimJsonObject(req.payloadJson.ifBlank { "{}" }) }.getOrDefault(SarimJsonObject())

  private fun materialIdsOf(req: ApprovalRequestEntity): List<String> {
    val obj = parsePayload(req)
    val list = obj.optJSONArray("materialsUsed") ?: return emptyList()
    val ids = mutableListOf<String>()
    for (i in 0 until list.length()) {
      val item = list.optJSONObject(i) ?: continue
      val id = item.optString("id", "").trim()
      if (id.isNotEmpty() && id != "null") ids += id
    }
    return ids
  }

  fun groupPending(items: List<ApprovalRequestEntity>): List<ApprovalGroup> {
    if (items.isEmpty()) return emptyList()
    val byDocKey = items.associateBy { "${it.targetCollection}:${it.docId}" }
    val claimed = hashSetOf<String>()
    val groups = mutableListOf<ApprovalGroup>()

    items.filter { it.targetCollection == SarimFirestoreSchema.COL_FACTORY }.forEach { main ->
      claimed += main.id
      val children = mutableListOf<ApprovalRequestEntity>()
      materialIdsOf(main).forEach { matId ->
        val kid = byDocKey["${SarimFirestoreSchema.COL_INVENTORY}:$matId"]
        if (kid != null && kid.id !in claimed) {
          claimed += kid.id
          children += kid
        }
      }
      groups += ApprovalGroup(id = main.id, main = main, children = children)
    }

    items.forEach { req ->
      if (req.id !in claimed) {
        groups += ApprovalGroup(id = req.id, main = req, children = emptyList())
      }
    }

    val order = items.withIndex().associate { it.value.id to it.index }
    return groups.sortedBy { order[it.main.id] ?: Int.MAX_VALUE }
  }

  private fun num(obj: SarimJsonObject, key: String): Double =
    if (obj.has(key) && !obj.isNull(key)) obj.optDouble(key, 0.0).takeIf { it.isFinite() } ?: 0.0 else 0.0

  private fun str(obj: SarimJsonObject, key: String): String =
    obj.optString(key, "").trim().takeUnless { it == "null" }.orEmpty()

  private fun saleTitle(d: SarimJsonObject): String = when {
    str(d, "paymentType") == "COLLECTION" -> "Collection"
    str(d, "paymentType") == "PARTIAL_PAYMENT" -> "Partial payment"
    str(d, "paymentType") == "MONEY_OUT" -> "Money out"
    str(d, "paymentType") == "CREDIT" -> "Credit sale"
    d.optBoolean("isRepReturn", false) || num(d, "returnedQty") > 0.0 -> "Return"
    else -> "Cash sale"
  }

  fun recordTitle(collection: String, d: SarimJsonObject): String = when (collection) {
    SarimFirestoreSchema.COL_REP, SarimFirestoreSchema.COL_SALES -> saleTitle(d)
    SarimFirestoreSchema.COL_TRANSACTIONS -> if (str(d, "type").equals("IN", true)) "Payment received" else "Payment made"
    SarimFirestoreSchema.COL_PRODUCTION -> when {
      d.optBoolean("isReturn", false) -> "Stock return"
      d.optBoolean("isTransfer", false) -> "Stock transfer"
      else -> "Production"
    }
    SarimFirestoreSchema.COL_FACTORY -> "Factory production"
    else -> SarimFirestoreSchema.labelForPending(collection)
  }

  private fun isMoneyIn(collection: String, d: SarimJsonObject): Boolean = when (collection) {
    SarimFirestoreSchema.COL_REP, SarimFirestoreSchema.COL_SALES -> {
      val pt = str(d, "paymentType")
      pt == "COLLECTION" || pt == "PARTIAL_PAYMENT"
    }
    SarimFirestoreSchema.COL_TRANSACTIONS -> str(d, "type").equals("IN", true)
    else -> false
  }

  private fun whoOf(d: SarimJsonObject): String =
    str(d, "customerName").ifBlank { str(d, "entityName") }.ifBlank { str(d, "name") }

  private fun storeLabel(storeKey: String, storeNames: Map<String, String>): String =
    storeNames[storeKey]?.takeIf { it.isNotBlank() } ?: storeKey.ifBlank { "Store" }

  private fun recordAmount(collection: String, d: SarimJsonObject, fallbackAmount: Double, hideMoney: Boolean): String {
    val fmt: (Double) -> String = { SarimFormat.formatRs(it, privacyHidden = hideMoney) }
    return when (collection) {
      SarimFirestoreSchema.COL_REP, SarimFirestoreSchema.COL_SALES -> {
        val pt = str(d, "paymentType")
        val v = if (pt == "COLLECTION" && d.has("collectedAmount") && !d.isNull("collectedAmount")) {
          num(d, "collectedAmount")
        } else {
          num(d, "totalValue").takeIf { it > 0.0 } ?: fallbackAmount
        }
        fmt(v)
      }
      SarimFirestoreSchema.COL_TRANSACTIONS, SarimFirestoreSchema.COL_EXPENSES ->
        fmt(num(d, "amount").takeIf { it > 0.0 } ?: fallbackAmount)
      SarimFirestoreSchema.COL_PRODUCTION -> "${SarimFormat.formatQty(abs(num(d, "net")))} kg"
      SarimFirestoreSchema.COL_FACTORY -> "${SarimFormat.formatQty(num(d, "units"))} units"
      SarimFirestoreSchema.COL_INVENTORY -> {
        if (d.has("totalPayable") && !d.isNull("totalPayable")) fmt(num(d, "totalPayable")) else ""
      }
      SarimFirestoreSchema.COL_CALCULATOR -> fmt(num(d, "received").takeIf { it > 0.0 } ?: num(d, "revenue").takeIf { it > 0.0 } ?: fallbackAmount)
      else -> if (fallbackAmount > 0.0) fmt(fallbackAmount) else ""
    }
  }

  private fun rowDetail(collection: String, d: SarimJsonObject, storeNames: Map<String, String>, hideMoney: Boolean): String {
    val fmt: (Double) -> String = { SarimFormat.formatRs(it, privacyHidden = hideMoney) }
    return when (collection) {
      SarimFirestoreSchema.COL_REP, SarimFirestoreSchema.COL_SALES -> {
        val pt = str(d, "paymentType")
        if (pt == "COLLECTION" || pt == "PARTIAL_PAYMENT" || pt == "MONEY_OUT") {
          listOfNotNull(
            str(d, "notes").takeIf { it.isNotEmpty() },
            str(d, "salesRep").takeIf { it.isNotEmpty() && !it.equals("NONE", true) },
          ).joinToString(" · ")
        } else {
          val qty = num(d, "quantity")
          val up = num(d, "unitPrice").takeIf { it > 0.0 } ?: if (qty > 0.0) num(d, "totalValue") / qty else 0.0
          buildList {
            if (qty > 0.0) add("${SarimFormat.formatQty(qty)} kg @ ${fmt(up)}")
            str(d, "supplyStore").takeIf { it.isNotEmpty() }?.let { add(storeLabel(it, storeNames)) }
            str(d, "salesRep").takeIf { it.isNotEmpty() && !it.equals("NONE", true) }?.let { add(it) }
          }.joinToString(" · ")
        }
      }
      SarimFirestoreSchema.COL_TRANSACTIONS -> str(d, "description").ifBlank { str(d, "notes") }
      SarimFirestoreSchema.COL_EXPENSES -> str(d, "category")
      SarimFirestoreSchema.COL_PRODUCTION -> buildList {
        add("${SarimFormat.formatQty(abs(num(d, "net")))} kg")
        str(d, "store").takeIf { it.isNotEmpty() }?.let { add(storeLabel(it, storeNames)) }
      }.joinToString(" · ")
      SarimFirestoreSchema.COL_FACTORY -> "${SarimFormat.formatQty(num(d, "units"))} units" +
        str(d, "formulaName").let { if (it.isNotEmpty()) " · $it" else "" }
      SarimFirestoreSchema.COL_INVENTORY -> "${SarimFormat.formatQty(num(d, "quantity"))} kg in stock"
      else -> str(d, "salesRep").takeIf { it.isNotEmpty() && !it.equals("NONE", true) } ?: ""
    }
  }

  fun dayKeyOf(req: ApprovalRequestEntity): String {
    val d = parsePayload(req)
    val ds = str(d, "date")
    if (ds.length >= 10 && Regex("^\\d{4}-\\d{2}-\\d{2}").containsMatchIn(ds)) {
      return ds.substring(0, 10)
    }
    return SarimFormat.dateInput(req.createdAt.takeIf { it > 0L } ?: epochMillis())
  }

  fun toRowDisplay(
    group: ApprovalGroup,
    storeNames: Map<String, String> = emptyMap(),
    hideMoney: Boolean = false,
  ): ApprovalRowDisplay {
    val p = group.main
    val d = parsePayload(p)
    val hasData = d.length() > 0
    val typeTitle = if (hasData) recordTitle(p.targetCollection, d) else p.category
    val who = if (hasData) whoOf(d) else ""
    val extra = if (p.targetCollection == SarimFirestoreSchema.COL_FACTORY && group.children.isNotEmpty()) {
      " · ${group.children.size} materials"
    } else ""
    val detail = if (hasData) rowDetail(p.targetCollection, d, storeNames, hideMoney) else p.targetSummary
    val timeText = if (p.createdAt > 0L) SarimFormat.formatTime(p.createdAt) else ""
    val subLine = listOf(if (who.isNotEmpty()) typeTitle else "", detail)
      .filter { it.isNotBlank() }
      .joinToString(" · ") + extra
    return ApprovalRowDisplay(
      group = group,
      dayKey = dayKeyOf(p),
      submittedMs = p.createdAt,
      title = who.ifBlank { typeTitle }.ifBlank { p.targetSummary.ifBlank { p.category } },
      subtitle = subLine.ifBlank { p.targetSummary },
      amountText = if (hasData) recordAmount(p.targetCollection, d, p.amount, hideMoney)
      else if (p.amount > 0.0) SarimFormat.formatRs(p.amount, privacyHidden = hideMoney) else "",
      isMoneyIn = hasData && isMoneyIn(p.targetCollection, d),
      isCredit = hasData && (p.targetCollection == SarimFirestoreSchema.COL_REP || p.targetCollection == SarimFirestoreSchema.COL_SALES) &&
        str(d, "paymentType") == "CREDIT",
      actionBadge = when {
        p.action == "delete" -> "Delete"
        p.isEdit -> "Change"
        else -> ""
      },
      byline = listOf(p.submittedBy, timeText).filter { it.isNotBlank() }.joinToString(" · "),
      submitter = p.submittedBy.ifBlank { "Team Member" },
    )
  }

  fun bucketByDay(rows: List<ApprovalRowDisplay>): List<ApprovalDayBucket> {
    if (rows.isEmpty()) return emptyList()
    val grouped = rows
      .sortedWith(compareByDescending<ApprovalRowDisplay> { it.dayKey }.thenByDescending { it.submittedMs })
      .groupBy { it.dayKey }
    return grouped.entries.map { (dayKey, items) ->
      val epoch = items.firstOrNull()?.submittedMs?.takeIf { it > 0L } ?: epochMillis()
      val submitters = items.map { it.submitter }.distinct().joinToString(", ")
      ApprovalDayBucket(
        dayKey = dayKey,
        dayNumber = dayKey.takeLast(2).trimStart('0').ifBlank { SarimFormat.formatDayNumber(epoch) },
        weekday = SarimFormat.formatWeekday(epoch),
        rows = items,
        submittersText = submitters,
      )
    }
  }

  fun buildSheetModel(
    group: ApprovalGroup,
    storeNames: Map<String, String> = emptyMap(),
    hideMoney: Boolean = false,
  ): ApprovalSheetDisplay {
    val p = group.main
    val d = parsePayload(p)
    val hasData = d.length() > 0
    val who = if (hasData) whoOf(d) else ""
    val typeTitle = if (hasData) recordTitle(p.targetCollection, d) else p.category
    val kind = when {
      p.action == "delete" -> "Delete"
      p.isEdit -> "Change"
      else -> "New"
    }
    val fmt: (Double) -> String = { SarimFormat.formatRs(it, privacyHidden = hideMoney) }

    val rawLines = if (!hasData) {
      listOf("Record ${p.docId.take(8)}")
    } else {
      buildList {
        val whenStr = listOf(str(d, "date"), SarimFormat.formatDisplayTime(str(d, "time"))).filter { it.isNotEmpty() }.joinToString(" ")
        if (whenStr.isNotEmpty()) add(whenStr)
        when (p.targetCollection) {
          SarimFirestoreSchema.COL_REP, SarimFirestoreSchema.COL_SALES -> {
            str(d, "customerName").takeIf { it.isNotEmpty() }?.let { add(it) }
            val pt = str(d, "paymentType")
            if (pt !in setOf("COLLECTION", "PARTIAL_PAYMENT", "MONEY_OUT")) {
              val qty = num(d, "quantity")
              val tv = num(d, "totalValue")
              val up = num(d, "unitPrice").takeIf { it > 0.0 } ?: if (qty > 0.0) tv / qty else 0.0
              add("${SarimFormat.formatQty(qty)} kg @ ${fmt(up)} = ${fmt(tv)}")
              str(d, "supplyStore").takeIf { it.isNotEmpty() }?.let { add("Supply: ${storeLabel(it, storeNames)}") }
            }
            str(d, "salesRep").takeIf { it.isNotEmpty() && !it.equals("NONE", true) }?.let { add("Sales rep: $it") }
          }
          SarimFirestoreSchema.COL_TRANSACTIONS -> {
            str(d, "entityName").takeIf { it.isNotEmpty() }?.let { add(it) }
            str(d, "description").ifBlank { str(d, "notes") }.takeIf { it.isNotEmpty() }?.let { add(it) }
          }
          SarimFirestoreSchema.COL_EXPENSES -> {
            str(d, "name").ifBlank { str(d, "description") }.takeIf { it.isNotEmpty() }?.let { add(it) }
            str(d, "category").takeIf { it.isNotEmpty() }?.let { add("Category: $it") }
          }
          SarimFirestoreSchema.COL_PRODUCTION -> {
            add("Net ${SarimFormat.formatQty(abs(num(d, "net")))} kg")
            str(d, "store").takeIf { it.isNotEmpty() }?.let { add("Store: ${storeLabel(it, storeNames)}") }
          }
          SarimFirestoreSchema.COL_FACTORY -> {
            val fn = str(d, "formulaName")
            add("${SarimFormat.formatQty(num(d, "units"))} units${if (fn.isNotEmpty()) " · $fn" else ""}")
            str(d, "store").takeIf { it.isNotEmpty() }?.let { add("Store: ${storeLabel(it, storeNames)}") }
            num(d, "totalCost").takeIf { it > 0.0 }?.let { add("Total cost ${fmt(it)}") }
          }
          SarimFirestoreSchema.COL_INVENTORY -> {
            str(d, "name").takeIf { it.isNotEmpty() }?.let { add(it) }
            val costPart = num(d, "cost").takeIf { it > 0.0 }?.let { " @ ${fmt(it)}" } ?: ""
            add("${SarimFormat.formatQty(num(d, "quantity"))} kg in stock$costPart")
            str(d, "supplierName").takeIf { it.isNotEmpty() }?.let { add("Supplier: $it") }
          }
          else -> {
            val w = who.ifBlank { str(d, "description") }
            if (w.isNotEmpty()) add(w)
          }
        }
        if (p.targetCollection != SarimFirestoreSchema.COL_TRANSACTIONS) {
          str(d, "notes").takeIf { it.isNotEmpty() }?.let { add(it) }
        }
      }
    }

    val lines = rawLines.filter { it != who }
    val mats = if (p.targetCollection == SarimFirestoreSchema.COL_FACTORY) {
      val arr = d.optJSONArray("materialsUsed")
      if (arr != null && arr.length() > 0) {
        buildList {
          for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val mName = item.optString("name", "Material").ifBlank { "Material" }
            val q = item.optDouble("quantity", 0.0).takeIf { it.isFinite() } ?: 0.0
            add("$mName — ${SarimFormat.formatQty(q)} kg")
          }
        }
      } else {
        group.children.map { kid ->
          str(parsePayload(kid), "name").ifBlank { "Material" }
        }
      }
    } else emptyList()

    var note = if (p.action == "delete") {
      "Approving removes this record for everyone."
    } else {
      "Approving adds it to the shared records for everyone."
    }
    if (p.targetCollection == SarimFirestoreSchema.COL_FACTORY && group.children.isNotEmpty()) {
      val n = group.children.size
      note += " The $n stock update${if (n == 1) "" else "s"} above ${if (n == 1) "is" else "are"} included."
    }

    return ApprovalSheetDisplay(
      group = group,
      title = who.ifBlank { "${if (kind == "Delete") "Delete " else ""}$typeTitle" },
      amountText = if (hasData) recordAmount(p.targetCollection, d, p.amount, hideMoney)
      else if (p.amount > 0.0) fmt(p.amount) else "",
      isMoneyIn = hasData && isMoneyIn(p.targetCollection, d),
      lines = lines,
      typeLine = if (who.isNotEmpty()) typeTitle else "",
      sectionTitle = if (mats.isNotEmpty()) "Raw materials used (${mats.size})" else "",
      sectionLines = mats,
      stripLabel = "Waiting for approval",
      stripText = "$kind · ${p.submittedBy}",
      note = note,
    )
  }

  fun buildBulkPrompt(
    approve: Boolean,
    groups: List<ApprovalGroup>,
    storeNames: Map<String, String> = emptyMap(),
    hideMoney: Boolean = false,
  ): BulkApprovalPrompt {
    val members = groups.flatMap { it.members }
    val people = groups.map { it.main.submittedBy.ifBlank { "Team Member" } }.distinct().joinToString(", ")
    val preview = groups.take(8).map { g ->
      val r = toRowDisplay(g, storeNames, hideMoney)
      "• ${r.title}${if (r.amountText.isNotEmpty()) " — ${r.amountText}" else ""}"
    } + if (groups.size > 8) listOf("${groups.size - 8} more") else emptyList()
    val body = buildString {
      if (people.isNotEmpty()) append("From $people\n\n")
      append(preview.joinToString("\n"))
      append("\n\n")
      if (approve) {
        append("${members.size} record${if (members.size == 1) "" else "s"} become part of the shared records for everyone.")
      } else {
        append("Their devices will undo ${members.size} record${if (members.size == 1) "" else "s"}. This cannot be reversed.")
      }
    }
    return BulkApprovalPrompt(
      title = if (approve) "Approve all (${groups.size})?" else "Discard all (${groups.size})?",
      body = body,
      confirmLabel = if (approve) "Approve all" else "Discard all",
      members = members,
    )
  }
}
