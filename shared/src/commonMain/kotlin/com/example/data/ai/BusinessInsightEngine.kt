package com.example.data.ai

import com.example.data.local.FactoryBatchEntity
import com.example.data.local.SaleTransactionEntity
import com.example.util.format.SarimFormat
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * On-device insights about the whole business (everything except single-customer behaviour, which
 * [BuyerInsightEngine] covers): sales volume, collections, credit mix, rep performance, production volume and
 * margin, factory cost per kg, expenses, and gaps in data entry.
 *
 * It learns the same way as the buyer model: every metric is compared with this business's own recent
 * history (recency-weighted weekly mean and spread), so "unusual" always means unusual for you.
 * Nothing leaves the device.
 */
object BusinessInsightEngine {

  private const val DAY = BuyerInsightEngine.MS_PER_DAY
  /** Bucket 0 = the last 7 days, buckets 1..8 = the eight weeks before. */
  private const val WEEKS = 9
  private const val MIN_ACTIVE_PRIOR_WEEKS = 4

  private class Anomaly(val current: Double, val mean: Double, val z: Double, val rel: Double)

  fun analyze(
    input: AuditInput,
    nowMillis: Long,
    zoneOffsetMillis: Long = BuyerInsightEngine.localOffsetMillis(nowMillis),
  ): List<AppAlert> {
    val today = BuyerInsightEngine.dayIndex(nowMillis, zoneOffsetMillis)
    val sales = input.sales.filter { !it.isDeleted && !it.isMerged && it.dateEpoch > 0L }
    val out = mutableListOf<AppAlert>()
    fun day(epoch: Long) = BuyerInsightEngine.dayIndex(epoch, zoneOffsetMillis)

    // ---- sales volume ----
    val soldRows = sales.filter { isSale(it) }
    anomaly(weekly(soldRows.map { day(it.dateEpoch) to it.quantityKg }, today))?.let { a ->
      if (a.z <= -2.0 && a.rel <= -0.25) {
        val pct = pct(a.rel)
        out += alert(
          "SALES_DOWN", AlertArea.SALES,
          if (a.rel <= -0.5 && a.z <= -3.0) InsightSeverity.HIGH else InsightSeverity.MEDIUM,
          "Sales are down $pct% this week",
          "Sold ${SarimFormat.formatKg(a.current)} in the last 7 days against a usual ${SarimFormat.formatKg(a.mean)}.",
          a.z,
        )
      } else if (a.z >= 2.0 && a.rel >= 0.3) {
        out += alert(
          "SALES_UP", AlertArea.SALES, InsightSeverity.LOW,
          "Sales are up ${pct(a.rel)}% this week",
          "Sold ${SarimFormat.formatKg(a.current)} in the last 7 days against a usual ${SarimFormat.formatKg(a.mean)}.",
          a.z,
        )
      }
    }

    // ---- collections ----
    val collections = sales.filter { it.mode == "COLLECTION" || it.isCollection }
    anomaly(weekly(collections.map { day(it.dateEpoch) to collected(it) }, today))?.let { a ->
      if (a.z <= -2.0 && a.rel <= -0.35 && a.mean >= 1.0) {
        out += alert(
          "COLLECTIONS_SLOW", AlertArea.COLLECTIONS,
          if (a.rel <= -0.6) InsightSeverity.HIGH else InsightSeverity.MEDIUM,
          "Collections slowed by ${pct(a.rel)}% this week",
          "Received ${SarimFormat.formatRs(a.current)} in the last 7 days against a usual ${SarimFormat.formatRs(a.mean)}.",
          a.z,
        )
      }
    }

    // ---- credit mix: a rising share of sales on credit means more money outstanding later ----
    val recent28 = soldRows.filter { today - day(it.dateEpoch) in 0..27 }
    val before28 = soldRows.filter { today - day(it.dateEpoch) in 28..55 }
    val shareNow = creditShare(recent28)
    val sharePrev = creditShare(before28)
    if (shareNow != null && sharePrev != null && recent28.size >= 8 && before28.size >= 8 && shareNow - sharePrev >= 0.2) {
      out += alert(
        "CREDIT_SHARE_UP", AlertArea.RECEIVABLES,
        if (shareNow - sharePrev >= 0.35) InsightSeverity.HIGH else InsightSeverity.MEDIUM,
        "More sales are going on credit",
        "${pct(shareNow)}% of the last 4 weeks' sales value was on credit, up from ${pct(sharePrev)}% in the 4 weeks before.",
        (shareNow - sharePrev) * 10.0,
      )
    }

    // ---- reps ----
    sales.filter { it.isRepSale && isSale(it) && it.repName.isNotBlank() }.groupBy { it.repName.trim() }.forEach { (rep, rows) ->
      anomaly(weekly(rows.map { day(it.dateEpoch) to it.quantityKg }, today))?.let { a ->
        if (a.z <= -2.0 && a.rel <= -0.4) {
          out += alert(
            "REP_DOWN|${rep.lowercase()}", AlertArea.REPS, InsightSeverity.MEDIUM,
            "$rep sold ${pct(a.rel)}% less this week",
            "${SarimFormat.formatKg(a.current)} in the last 7 days against a usual ${SarimFormat.formatKg(a.mean)}.",
            a.z,
          )
        }
      }
    }

    // ---- production volume & margin ----
    val production = input.production.filter { !it.isDeleted && !it.isReturn && !it.isMerged && it.netWeightKg > 0.0 && it.dateEpoch > 0L }
    anomaly(weekly(production.map { day(it.dateEpoch) to it.netWeightKg }, today))?.let { a ->
      if (a.z <= -2.0 && a.rel <= -0.3) {
        out += alert(
          "PRODUCTION_DOWN", AlertArea.PRODUCTION, InsightSeverity.MEDIUM,
          "Production is down ${pct(a.rel)}% this week",
          "Produced ${SarimFormat.formatKg(a.current)} in the last 7 days against a usual ${SarimFormat.formatKg(a.mean)}.",
          a.z,
        )
      }
    }
    val recentProd = production.filter { today - day(it.dateEpoch) in 0..13 }
    val belowCost = recentProd.filter { it.costPerKg > 0.0 && it.salePricePerKg > 0.0 && it.salePricePerKg < it.costPerKg }
    if (belowCost.isNotEmpty()) {
      val e = belowCost.first()
      out += alert(
        "BELOW_COST", AlertArea.PRODUCTION,
        if (belowCost.size >= 3) InsightSeverity.HIGH else InsightSeverity.MEDIUM,
        "${belowCost.size} production ${if (belowCost.size == 1) "entry is" else "entries are"} priced below cost",
        "For example ${e.storeName}: cost ${SarimFormat.formatRs(e.costPerKg)}/kg against a sale price of ${SarimFormat.formatRs(e.salePricePerKg)}/kg.",
        belowCost.size.toDouble(),
      )
    }
    val older = production.filter { today - day(it.dateEpoch) >= 14 }.sortedBy { it.dateEpoch }.takeLast(30)
    if (older.size >= 8 && recentProd.size >= 2) {
      val (m, sd) = BuyerInsightEngine.weightedStats(older.map { it.profitPerKg })
      val kg = recentProd.sumOf { it.netWeightKg }
      val recent = recentProd.sumOf { it.profitPerKg * it.netWeightKg } / kg
      val z = (recent - m) / max(sd, max(0.05 * abs(m), 0.5))
      if (m > 0.0 && z <= -2.0 && recent / m - 1.0 <= -0.2) {
        out += alert(
          "MARGIN_DOWN", AlertArea.PRODUCTION, InsightSeverity.MEDIUM,
          "Profit per kg fell ${pct(recent / m - 1.0)}%",
          "Recent production earns ${SarimFormat.formatRs(recent)}/kg against a usual ${SarimFormat.formatRs(m)}/kg.",
          z,
        )
      }
    }

    // ---- factory cost per kg, per formula ----
    input.batches.filter { !it.isDeleted && it.outputKg > 0.0 && it.totalCost > 0.0 && it.dateEpoch > 0L }
      .groupBy { it.formulaId }
      .forEach { (_, list) -> factoryCost(list, today, ::day)?.let { out += it } }

    // ---- expenses ----
    val expenses = input.expenses.filter { !it.isDeleted && !it.isMerged && it.category == "operating" && it.amount > 0.0 && it.dateEpoch > 0L }
    anomaly(weekly(expenses.map { day(it.dateEpoch) to it.amount }, today))?.let { a ->
      if (a.z >= 2.0 && a.rel >= 0.4) {
        out += alert(
          "EXPENSES_UP", AlertArea.EXPENSES,
          if (a.rel >= 1.0) InsightSeverity.HIGH else InsightSeverity.MEDIUM,
          "Expenses are up ${pct(a.rel)}% this week",
          "Spent ${SarimFormat.formatRs(a.current)} in the last 7 days against a usual ${SarimFormat.formatRs(a.mean)}.",
          a.z,
        )
      }
    }

    // ---- data entry gaps: normally sells most days, but nothing entered for the last few ----
    val saleDays = soldRows.map { day(it.dateEpoch) }.toSet()
    if (saleDays.isNotEmpty() && today - saleDays.min() >= 56) {
      val activeDays = (1L..56L).count { (today - it) in saleDays }
      if (activeDays >= 34) {
        var gap = 0
        while (gap < 14 && (today - 1 - gap) !in saleDays && today !in saleDays) gap++
        if (gap >= 3) {
          out += alert(
            "NO_SALES_ENTERED", AlertArea.SALES, InsightSeverity.MEDIUM,
            "No sales entered for $gap days",
            "You normally record sales on most days (${activeDays} of the last 56). Entries may be missing, or sales have stopped.",
            gap.toDouble(),
          )
        }
      }
    }

    return out.sortedByDescending { it.priority }
  }

  // ------------------------------------------------------------------ pieces

  private fun factoryCost(list: List<FactoryBatchEntity>, today: Long, day: (Long) -> Long): AppAlert? {
    val sorted = list.sortedBy { it.dateEpoch }
    if (sorted.size < 5) return null
    val last = sorted.last()
    if (today - day(last.dateEpoch) > 45) return null
    val prior = sorted.dropLast(1).takeLast(10).map { it.totalCost / it.outputKg }
    val now = last.totalCost / last.outputKg
    val (m, sd) = BuyerInsightEngine.weightedStats(prior)
    if (m <= 0.0) return null
    val z = (now - m) / max(sd, 0.02 * m)
    val rel = now / m - 1.0
    if (z < 2.0 || rel < 0.08) return null
    return alert(
      "FACTORY_COST_UP|${last.formulaId}", AlertArea.FACTORY,
      if (rel >= 0.2) InsightSeverity.HIGH else InsightSeverity.MEDIUM,
      "${last.formulaName} costs ${pct(rel)}% more per kg",
      "Latest batch cost ${SarimFormat.formatRs(now)}/kg against a usual ${SarimFormat.formatRs(m)}/kg. Check raw material prices.",
      z,
    )
  }

  private fun isSale(s: SaleTransactionEntity) =
    s.mode == "SALE" && s.quantityKg > 0.0 && !s.isRepReturn && !s.isRepTransfer && s.transactionType != "OLD_DEBT"

  private fun collected(s: SaleTransactionEntity): Double = when {
    s.collectedAmount > 0.0 -> s.collectedAmount
    s.amountReceived > 0.0 -> s.amountReceived
    else -> s.totalValue
  }.coerceAtLeast(0.0)

  private fun creditShare(rows: List<SaleTransactionEntity>): Double? {
    val total = rows.sumOf { it.totalValue }
    if (total <= 0.0) return null
    return rows.filter { it.paymentType == "CREDIT" }.sumOf { it.totalValue } / total
  }

  private fun weekly(points: List<Pair<Long, Double>>, today: Long): DoubleArray {
    val a = DoubleArray(WEEKS)
    for ((d, v) in points) {
      val age = today - d
      if (age < 0) continue
      val b = (age / 7).toInt()
      if (b < WEEKS) a[b] += v
    }
    return a
  }

  /** The latest 7 days against the weeks before. Null until the business has at least four active earlier weeks. */
  private fun anomaly(series: DoubleArray): Anomaly? {
    val priors = (WEEKS - 1 downTo 1).map { series[it] }.dropWhile { it <= 0.0 }
    if (priors.size < MIN_ACTIVE_PRIOR_WEEKS || priors.count { it > 0.0 } < MIN_ACTIVE_PRIOR_WEEKS) return null
    val (m, sd) = BuyerInsightEngine.weightedStats(priors)
    if (m <= 0.0) return null
    val cur = series[0]
    return Anomaly(cur, m, (cur - m) / max(sd, 0.2 * m), cur / m - 1.0)
  }

  private fun pct(x: Double) = (abs(x) * 100.0).roundToInt()

  private fun alert(key: String, area: AlertArea, severity: InsightSeverity, title: String, detail: String, strength: Double): AppAlert {
    val w = when (severity) {
      InsightSeverity.HIGH -> 3.0
      InsightSeverity.MEDIUM -> 2.0
      InsightSeverity.LOW -> 1.0
    }
    return AppAlert(
      key = "biz|$key",
      area = area,
      severity = severity,
      title = title,
      detail = detail,
      priority = w * 10.0 + min(abs(strength), 6.0),
    )
  }
}
