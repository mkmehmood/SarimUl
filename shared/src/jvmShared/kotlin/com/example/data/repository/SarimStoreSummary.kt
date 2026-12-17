package com.example.data.repository

import com.example.data.local.CalculatorSettlementEntity
import com.example.data.local.ProductionEntryEntity
import com.example.data.local.SaleTransactionEntity
import com.example.data.local.StockTransferEntity
import java.util.Calendar

/**
 * Port of the web production summaries:
 *  - `refreshUI` Day / Week / Month / Year / All stats for the selected store ([periodStats])
 *  - `updateAllStoresOverview` per-store cards + "Total combined" with the "Sold by customer" breakdown ([summarize])
 * Everything is relative to the date selected on the Production screen, like the web `sys-date`.
 */
object SarimStoreSummary {
  enum class Period(val label: String) { DAY("Day"), WEEK("Week"), MONTH("Month"), YEAR("Year"), ALL("All time") }

  private fun cal(epoch: Long) = Calendar.getInstance().apply { timeInMillis = epoch }

  private fun startOfDay(epoch: Long): Long = cal(epoch).apply {
    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
  }.timeInMillis

  /** Web `_inPeriod`: week = selected day and the 6 days before it; month / year = same calendar month / year. */
  fun inPeriod(epoch: Long, period: Period, anchor: Long): Boolean {
    if (period == Period.ALL) return true
    val d = cal(epoch)
    val a = cal(anchor)
    return when (period) {
      Period.DAY -> startOfDay(epoch) == startOfDay(anchor)
      Period.WEEK -> {
        val day = startOfDay(epoch)
        val end = startOfDay(anchor)
        val start = cal(end).apply { add(Calendar.DAY_OF_YEAR, -6) }.timeInMillis
        day in start..end
      }
      Period.MONTH -> d.get(Calendar.YEAR) == a.get(Calendar.YEAR) && d.get(Calendar.MONTH) == a.get(Calendar.MONTH)
      Period.YEAR -> d.get(Calendar.YEAR) == a.get(Calendar.YEAR)
      Period.ALL -> true
    }
  }

  /**
   * The day a sale takes its stock from: its Supply Date (Sales tab) when set, otherwise the entry date the Sales tab shows
   * (web: `sale.supplyDate || sale.date`). Same rule as [SarimStockCheck.snapshot], so the Sales tab's
   * inventory tile and this overview count a sale on the same day.
   */
  fun saleSupplyEpoch(s: SaleTransactionEntity): Long {
    val raw = s.supplyDate.trim()
    if (raw.length >= 10) com.example.util.SarimFormat.parseDateInput(raw.take(10))?.let { return it }
    // Web: `sale.supplyDate || sale.date`. The entry date shown on the Sales tab is dateStr.
    if (s.dateStr.length >= 10) com.example.util.SarimFormat.parseDateInput(s.dateStr.take(10))?.let { return it }
    return s.dateEpoch
  }

  data class Stats(
    val qty: Double = 0.0,
    val value: Double = 0.0,
    val cost: Double = 0.0,
    val profit: Double = 0.0,
    val formulaUnits: Double = 0.0,
    val formulaCost: Double = 0.0,
  )

  /** Store view header: stats of one store's real production (returns excluded) per period, like web `stats.*`. */
  fun periodStats(entries: List<ProductionEntryEntity>, anchor: Long): Map<Period, Stats> =
    Period.entries.associateWith { p ->
      val rows = entries.filter { !it.isDeleted && !it.isReturn && inPeriod(it.dateEpoch, p, anchor) }
      Stats(
        qty = rows.sumOf { it.netWeightKg },
        value = rows.sumOf { it.totalValue },
        cost = rows.sumOf { it.totalFormulaCost },
        profit = rows.sumOf { it.totalProfit },
        formulaUnits = rows.sumOf { it.formulaUnitsUsed },
        formulaCost = rows.sumOf { it.totalFormulaCost },
      )
    }

  /** Web store view history: that store's records on the selected day (newest first). */
  fun storeDayHistory(entries: List<ProductionEntryEntity>, storeKey: String, anchor: Long): List<ProductionEntryEntity> =
    entries.filter { !it.isDeleted && it.storeKey == storeKey && inPeriod(it.dateEpoch, Period.DAY, anchor) }
      .sortedByDescending { it.createdAt }

  private fun periodStartEpoch(period: Period, anchor: Long): Long = when (period) {
    Period.DAY -> startOfDay(anchor)
    Period.WEEK -> cal(startOfDay(anchor)).apply { add(Calendar.DAY_OF_YEAR, -6) }.timeInMillis
    Period.MONTH -> cal(startOfDay(anchor)).apply { set(Calendar.DAY_OF_MONTH, 1) }.timeInMillis
    Period.YEAR -> cal(startOfDay(anchor)).apply { set(Calendar.DAY_OF_YEAR, 1) }.timeInMillis
    Period.ALL -> 0L
  }

  data class StoreSummary(
    val storeKey: String,
    val name: String,
    val production: Double,
    val returns: Double,
    val sold: Double,
    val value: Double,
    val cost: Double,
    val profit: Double,
    val formulaUnits: Double,
    val formulaCost: Double,
    /** Customers sold to from this store in the period, biggest first. */
    val soldByCustomer: List<CustomerSold>,
    val opening: Double = 0.0,
    /**
     * Returns that count toward the stock in. Equals [returns] except on the combined card, where web shows the
     * Calculator tab's returned kg as the Total returns figure but still works out remaining stock from the store sums.
     */
    val stockReturns: Double = returns,
  ) {
    val totalIn: Double get() = opening + production + stockReturns
    val remaining: Double get() = totalIn - sold
    /** Web "% left" chip. */
    val percentLeft: Int? get() = if (totalIn > 0.0) Math.max(0L, Math.round(remaining / totalIn * 100)).toInt() else null
    val marginPercent: Int? get() = if (value > 0.0) Math.round(profit / value * 100).toInt() else null
  }

  /** [customerId] is the first customer id seen under that name ("" when unknown) so rows can open the customer. */
  data class CustomerSold(val name: String, val customerId: String, val kg: Double)

  data class Overview(val stores: List<StoreSummary>, val combined: StoreSummary)

  /** `stores` = (storeKey, name) in display order. */
  fun summarize(
    stores: List<Pair<String, String>>,
    production: List<ProductionEntryEntity>,
    sales: List<SaleTransactionEntity>,
    transfers: List<StockTransferEntity>,
    period: Period,
    anchor: Long,
    settlements: List<CalculatorSettlementEntity> = emptyList(),
    /**
     * The web overview (`updateAllStoresOverview`) counts only what was made, returned and sold inside the period, with
     * nothing carried in from earlier days. Pass true to also carry earlier unsold stock into the period's opening.
     */
    carryOpening: Boolean = false,
  ): Overview {
    val pStart = periodStartEpoch(period, anchor)
    fun beforePeriod(epoch: Long): Boolean = period != Period.ALL && startOfDay(epoch) < pStart

    val prod = production.filter { !it.isDeleted && inPeriod(it.dateEpoch, period, anchor) }
    val preProd = production.filter { !it.isDeleted && beforePeriod(it.dateEpoch) }
    // Same sale filter as the stock metrics: plain sales only, not rep sales / returns / transfers.
    // A sale counts in the period of its supply date (the Sales tab's inventory day), not of the day it was entered.
    val plainSales = sales.filter { !it.isDeleted && it.mode == "SALE" && !it.isRepSale && !it.isRepReturn && !it.isRepTransfer }
    val soldRows = plainSales.filter { inPeriod(saleSupplyEpoch(it), period, anchor) }
    val preSoldRows = plainSales.filter { beforePeriod(saleSupplyEpoch(it)) }
    val moves = transfers.filter { !it.isDeleted && inPeriod(it.dateEpoch, period, anchor) }
    val preMoves = transfers.filter { !it.isDeleted && beforePeriod(it.dateEpoch) }

    fun resolvedReturnsForStore(key: String, prodRows: List<ProductionEntryEntity>, matchEpoch: (Long) -> Boolean): Double {
      val back = prodRows.filter { it.storeKey == key && it.isReturn }
      var calcReturns = 0.0
      settlements.filter { !it.isDeleted && it.returnedKg > 0.0 && matchEpoch(it.dateEpoch) }.forEach { h ->
        calcReturns += if (h.isMerged) {
          if (h.returnStoreKey == key) h.returnedKg else 0.0
        } else {
          production.filter {
            !it.isDeleted && it.isReturn && it.returnedBy == h.repName && it.storeKey == key && it.dateStr == h.dateStr
          }.sumOf { it.netWeightKg }
        }
      }
      return back.sumOf { it.netWeightKg }.let { if (calcReturns > 0.0 && kotlin.math.abs(it - calcReturns) > 0.01) calcReturns else it }
    }

    val per = stores.map { (key, name) ->
      val made = prod.filter { it.storeKey == key && !it.isReturn }
      val byCustomer = linkedMapOf<String, CustomerSold>()
      var sold = 0.0
      soldRows.filter { it.storeKey == key }.forEach {
        sold += it.quantityKg
        val who = it.customerName.ifBlank { "Unknown" }
        val prev = byCustomer[who]
        byCustomer[who] = CustomerSold(who, prev?.customerId?.ifBlank { it.customerId } ?: it.customerId, (prev?.kg ?: 0.0) + it.quantityKg)
      }
      // Stock moved between stores counts as production in / out, as web does for transfer records.
      val transferNet = moves.filter { it.toStoreKey == key }.sumOf { it.quantityKg } -
        moves.filter { it.fromStoreKey == key }.sumOf { it.quantityKg }
      val returned = resolvedReturnsForStore(key, prod) { inPeriod(it, period, anchor) }

      val opening = if (period == Period.ALL || !carryOpening) {
        0.0
      } else {
        val preMade = preProd.filter { it.storeKey == key && !it.isReturn }.sumOf { it.netWeightKg }
        val preTransferNet = preMoves.filter { it.toStoreKey == key }.sumOf { it.quantityKg } -
          preMoves.filter { it.fromStoreKey == key }.sumOf { it.quantityKg }
        val preReturned = resolvedReturnsForStore(key, preProd) { beforePeriod(it) }
        val preSold = preSoldRows.filter { it.storeKey == key }.sumOf { it.quantityKg }
        preMade + preTransferNet + preReturned - preSold
      }

      StoreSummary(
        storeKey = key, name = name,
        production = made.sumOf { it.netWeightKg } + transferNet,
        returns = returned,
        sold = sold,
        value = made.sumOf { it.totalValue },
        cost = made.sumOf { it.totalFormulaCost },
        profit = made.sumOf { it.totalProfit },
        formulaUnits = made.sumOf { it.formulaUnitsUsed },
        formulaCost = made.sumOf { it.totalFormulaCost },
        soldByCustomer = byCustomer.values.sortedByDescending { it.kg },
        opening = opening,
      )
    }

    val merged = linkedMapOf<String, CustomerSold>()
    per.forEach { s ->
      s.soldByCustomer.forEach { c ->
        val prev = merged[c.name]
        merged[c.name] = CustomerSold(c.name, prev?.customerId?.ifBlank { c.customerId } ?: c.customerId, (prev?.kg ?: 0.0) + c.kg)
      }
    }
    // Web: when the Calculator tab's returned kg for the period differs from the store sum, the Total returns tile shows
    // the Calculator figure (the remaining stock above still uses the store sum).
    val calcTotalReturns = settlements.filter { !it.isDeleted && inPeriod(it.dateEpoch, period, anchor) }.sumOf { it.returnedKg }
    val storeReturnsSum = per.sumOf { it.returns }
    val returnsOverride = if (calcTotalReturns > 0.0 && kotlin.math.abs(storeReturnsSum - calcTotalReturns) > 0.01) calcTotalReturns else null
    val combined = StoreSummary(
      storeKey = "", name = "Total combined",
      production = per.sumOf { it.production }, returns = returnsOverride ?: storeReturnsSum, sold = per.sumOf { it.sold },
      value = per.sumOf { it.value }, cost = per.sumOf { it.cost }, profit = per.sumOf { it.profit },
      formulaUnits = per.sumOf { it.formulaUnits }, formulaCost = per.sumOf { it.formulaCost },
      soldByCustomer = merged.values.sortedByDescending { it.kg },
      opening = per.sumOf { it.opening },
      stockReturns = storeReturnsSum,
    )
    return Overview(per, combined)
  }

  /**
   * One day of the combined overview: what was made / returned / sold that day (sold counted by supply date, like the
   * Sales tab inventory), stock carried in from earlier days, what is left, and the customers it was sold to.
   */
  data class DayRow(
    val dayEpoch: Long,
    val opening: Double,
    val production: Double,
    val returns: Double,
    val sold: Double,
    val remaining: Double,
    val customers: List<CustomerSold>,
  )

  /**
   * Day-by-day view for the Week and Month periods (newest first, only days with production, returns or sales).
   * Every row is the same Day summary the overview shows for that date, so the numbers always agree with it.
   */
  fun dailyBreakdown(
    stores: List<Pair<String, String>>,
    production: List<ProductionEntryEntity>,
    sales: List<SaleTransactionEntity>,
    transfers: List<StockTransferEntity>,
    period: Period,
    anchor: Long,
    settlements: List<CalculatorSettlementEntity> = emptyList(),
  ): List<DayRow> {
    if (period != Period.WEEK && period != Period.MONTH) return emptyList()
    val first = periodStartEpoch(period, anchor)
    val last = startOfDay(anchor).let { end ->
      if (period == Period.MONTH) cal(end).apply { set(Calendar.DAY_OF_MONTH, getActualMaximum(Calendar.DAY_OF_MONTH)) }.timeInMillis else end
    }
    val active = HashSet<Long>()
    production.filter { !it.isDeleted }.forEach { active += startOfDay(it.dateEpoch) }
    sales.filter { !it.isDeleted && it.mode == "SALE" && !it.isRepSale && !it.isRepReturn && !it.isRepTransfer }
      .forEach { active += startOfDay(saleSupplyEpoch(it)) }
    settlements.filter { !it.isDeleted && it.returnedKg > 0.0 }.forEach { active += startOfDay(it.dateEpoch) }
    val rows = mutableListOf<DayRow>()
    var day = first
    while (day <= last) {
      if (day in active) {
        val t = summarize(stores, production, sales, transfers, Period.DAY, day, settlements, carryOpening = true).combined
        if (t.production + t.returns + t.sold > 0.0001) {
          rows += DayRow(day, t.opening, t.production, t.returns, t.sold, t.remaining, t.soldByCustomer)
        }
      }
      day = cal(day).apply { add(Calendar.DAY_OF_YEAR, 1) }.timeInMillis
    }
    return rows.asReversed()
  }
}
