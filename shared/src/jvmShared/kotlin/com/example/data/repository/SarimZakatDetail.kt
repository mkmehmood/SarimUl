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
) {
  companion object {
    /** Adds a balancing line when [lines] do not add up to [total] (to the paisa). */
    fun balanced(lines: List<ZakatDetailLine>, total: Double, label: String, note: String = ""): List<ZakatDetailLine> {
      val diff = total - lines.sumOf { it.amount }
      return if (abs(diff) >= 0.005) lines + ZakatDetailLine(label, note, diff) else lines
    }
  }
}
