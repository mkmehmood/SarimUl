package com.example.data.repository.zakat

import kotlin.math.abs

/** One named amount in the itemised bridge: a formula, customer, rep, payee or expense category. */
data class ZakatDetailLine(
  val title: String,
  val note: String = "",
  val amount: Double,
)

/** Items behind the on-screen Zakat figures. Today: the Production → Cash Bridge split by category. */
data class ZakatDetail(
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
