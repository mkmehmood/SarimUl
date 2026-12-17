package com.example.util

import kotlin.math.abs

/** One device notification for a transaction saved on this device (web `_notifyLocalTransactions`). */
data class SarimLocalTxEvent(
  val key: String,
  val id: String,
  val title: String,
  val body: String,
  val edited: Boolean,
)

/**
 * Port of the web `sync.js` local-transaction notifications: "Sale recorded — customer — amount" for a new record,
 * "Sale updated — Details were changed: …" when a watched field changed on an edit. Works on the web-schema maps.
 */
object SarimLocalTxNotes {
  /** Collections the web app announces ('rep', 'sales', 'transactions', 'expenses', 'production'). */
  val KEYS = setOf("rep", "sales", "transactions", "expenses", "production")

  // Web `_EDIT_FIELDS`: an edit only notifies when one of these changed.
  private val EDIT_FIELDS = listOf(
    "totalValue", "amount", "quantityKg", "quantity", "net", "customerName", "entityName", "name",
    "description", "date", "type", "paymentType", "pricePerKg",
  )

  private fun str(v: Any?): String = (v as? String)?.trim().orEmpty()
  private fun num(v: Any?): Double = (v as? Number)?.toDouble() ?: str(v).toDoubleOrNull() ?: 0.0
  private fun flag(v: Any?): Boolean = v == true || str(v).equals("true", true)

  /** Web `_describeLocalTx`: (title, body) or null when this record is never announced. */
  fun describe(key: String, r: Map<String, Any?>, fmt: (Double) -> String = { SarimFormat.formatRs(it) }): Pair<String, String>? {
    if (str(r["id"]).isEmpty() || flag(r["isMerged"]) || str(r["id"]).startsWith("_placeholder")) return null
    val who = str(r["customerName"]).ifEmpty { "customer" }
    return when (key) {
      "rep" ->
        if (flag(r["isCollection"])) "Collection" to "Collected ${fmt(num(r["totalValue"]))} from $who"
        else "Sale" to "Sold to $who — ${fmt(num(r["totalValue"]))}"
      "sales" -> "Sale" to "$who — ${fmt(num(r["totalValue"]))}"
      "transactions" -> {
        if (flag(r["isExpense"])) return null
        val entity = str(r["entityName"]).ifEmpty { "entity" }
        if (flag(r["isTransfer"])) {
          if (str(r["type"]) != "OUT") return null
          val peer = str(r["transferPeerEntityName"]).ifEmpty { "entity" }
          "Transfer" to "$entity → $peer — ${fmt(num(r["amount"]))}"
        } else {
          val inbound = str(r["type"]) == "IN"
          "Payment" to "${if (inbound) "Received from" else "Paid to"} $entity — ${fmt(num(r["amount"]))}"
        }
      }
      "expenses" -> {
        val label = str(r["name"]).ifEmpty { str(r["description"]) }.ifEmpty { "Expense" }
        "Expense" to "$label — ${fmt(num(r["amount"]))}"
      }
      "production" -> {
        val kg = SarimFormat.formatQty(abs(num(r["net"])), 2)
        when {
          flag(r["isTransfer"]) -> if (str(r["transferDirection"]) == "out") "Stock transfer" to "$kg kg transferred" else null
          flag(r["isReturn"]) -> "Stock return" to "$kg kg returned"
          else -> "Production" to "$kg kg produced"
        }
      }
      else -> null
    }
  }

  /** Web `_txChanged`. */
  fun changed(before: Map<String, Any?>, after: Map<String, Any?>): Boolean =
    EDIT_FIELDS.any { f -> str(before[f]) != str(after[f]) || num(before[f]) != num(after[f]) }

  /**
   * Event for a save: [before] == null means a new record ("… recorded"); otherwise an edit that changed a watched
   * field ("… updated"). Null when there is nothing to announce.
   */
  fun event(
    key: String,
    id: String,
    before: Map<String, Any?>?,
    after: Map<String, Any?>,
    fmt: (Double) -> String = { SarimFormat.formatRs(it) },
  ): SarimLocalTxEvent? {
    if (key !in KEYS) return null
    val (title, body) = describe(key, after, fmt) ?: return null
    if (before == null) return SarimLocalTxEvent(key, id, "$title recorded", body, edited = false)
    if (!changed(before, after)) return null
    return SarimLocalTxEvent(key, id, "$title updated", "Details were changed: $body", edited = true)
  }
}
