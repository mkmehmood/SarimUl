package com.example.data.repository

import kotlin.math.abs

/** One named amount in the itemised Zakat report: a material, customer, supplier or cash movement. Text is Urdu, for the Urdu PDF. */
data class ZakatDetailLine(
  val title: String,
  val note: String = "",
  val amount: Double,
)

/**
 * Every figure behind the Zakat totals, listed item by item. Each list adds up to the matching total in
 * [ZakatAppBreakdown]; anything the items do not explain (rounding, floors, year-end unwinding) is shown as its own
 * balancing line, so no rupee is left unaccounted for.
 */
data class ZakatDetail(
  val cash: List<ZakatDetailLine> = emptyList(),
  val rawMaterials: List<ZakatDetailLine> = emptyList(),
  val formulaUnits: List<ZakatDetailLine> = emptyList(),
  val customerCredits: List<ZakatDetailLine> = emptyList(),
  val repCredits: List<ZakatDetailLine> = emptyList(),
  /** Memo only: rep customers' own balances. Already inside the rep credit above, never added twice. */
  val repCustomerMemo: List<ZakatDetailLine> = emptyList(),
  val entityReceivables: List<ZakatDetailLine> = emptyList(),
  val supplierPayables: List<ZakatDetailLine> = emptyList(),
  val entityPayables: List<ZakatDetailLine> = emptyList(),
  val commissionPayables: List<ZakatDetailLine> = emptyList(),
  val bridge: ZakatBridgeDetail = ZakatBridgeDetail(),
) {
  companion object {
    /** Adds a balancing line when [lines] do not add up to [total] (to the paisa). */
    fun balanced(lines: List<ZakatDetailLine>, total: Double, label: String, note: String = ""): List<ZakatDetailLine> {
      val diff = total - lines.sumOf { it.amount }
      return if (abs(diff) >= 0.005) lines + ZakatDetailLine(label, note, diff) else lines
    }
  }
}

/**
 * The Production → Cash Bridge, each line split by category (English, for the on-screen bridge). Amounts carry the
 * bridge's own sign: money in is positive, money out is negative. Each list adds up to its bridge line.
 */
data class ZakatBridgeDetail(
  /** Production Tab output by formula / product. */
  val production: List<ZakatDetailLine> = emptyList(),
  val returns: List<ZakatDetailLine> = emptyList(),
  /** Stock sold through the Sales tab, by customer. */
  val soldStock: List<ZakatDetailLine> = emptyList(),
  /** Cash taken in through sales, collections and money-out, net, by customer. */
  val customerCash: List<ZakatDetailLine> = emptyList(),
  /** Cash received on rep settlements, by rep. */
  val repCash: List<ZakatDetailLine> = emptyList(),
  val paymentsIn: List<ZakatDetailLine> = emptyList(),
  val paymentsOut: List<ZakatDetailLine> = emptyList(),
  /** Operating expenses by category. */
  val expenses: List<ZakatDetailLine> = emptyList(),
  /** Factory additional cost by formula. */
  val factoryCost: List<ZakatDetailLine> = emptyList(),
)
