package com.example.data.ai

import com.example.data.local.CustomerEntity
import com.example.data.local.SaleTransactionEntity
import com.example.util.SarimFormat
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * On-device buyer-behaviour intelligence.
 *
 * Nothing here leaves the device: the model is trained only on this app's own ledger (sales,
 * collections, credit settlements) and is plain Kotlin, so it runs the same on Android and Desktop.
 *
 * How it learns:
 *  - Every customer gets a recency-weighted profile (reorder gap, order size, rate per kg, how fast
 *    they settle credit, how often they pay). Newer behaviour counts more, so the profile follows a
 *    customer as habits change. The ledger stays the source of truth, so edits and deletes correct it.
 *  - The model scores its own forecasts: each run compares the gap it predicted last time with the
 *    gap that really happened ([CustomerLearned.errEwmaDays]) and widens or tightens its alert
 *    sensitivity for that customer accordingly. Accuracy improves as more purchases arrive.
 *  - What it already told you is remembered ([BuyerModelState.notified]) so alerts are not repeated.
 */
enum class InsightKind(val label: String) {
  OVERDUE_TO_BUY("Overdue to buy"),
  GONE_QUIET("Gone quiet"),
  PAYMENT_LATE("Paying late"),
  CREDIT_BUILDUP("Credit building up"),
  QUANTITY_DROP("Smaller orders"),
  QUANTITY_SPIKE("Bigger order"),
  PRICE_DROP("Lower rate"),
  PRICE_RISE("Higher rate"),
  ORDER_DUE_SOON("Order expected"),
}

enum class InsightSeverity { LOW, MEDIUM, HIGH }

data class BuyerInsight(
  /** Stable id: customer + kind, used for de-duplication across runs. */
  val key: String,
  val customerId: String,
  val customerName: String,
  val isRepCustomer: Boolean,
  val kind: InsightKind,
  val severity: InsightSeverity,
  val title: String,
  val detail: String,
  /** Higher = more important (severity, customer value, strength of the signal, confidence). */
  val priority: Double,
  /** 0..1, grows with the amount of history behind the insight. */
  val confidence: Double,
)

data class BuyerForecast(
  val customerId: String,
  val customerName: String,
  val isRepCustomer: Boolean,
  /** 0 = expected today, 1 = tomorrow ... */
  val daysToGo: Int,
  val expectedQtyKg: Double,
  val confidence: Double,
)

data class BuyerAnalysis(
  val insights: List<BuyerInsight>,
  val forecasts: List<BuyerForecast>,
  val nextState: BuyerModelState,
  val purchasesLearned: Int,
  val customersLearned: Int,
  /** Average days the model's next-order predictions were off by, once it has scored some; else null. */
  val forecastErrorDays: Double?,
) {
  /** One line for the UI: what the model has learned so far. */
  val summary: String
    get() {
      if (customersLearned == 0) return "Still learning. Insights appear after a few purchases per customer."
      val base = "Learned from $purchasesLearned purchases of $customersLearned customers"
      val err = forecastErrorDays ?: return base
      val rounded = (err * 10.0).roundToInt() / 10.0
      return "$base · forecasts off by ~$rounded days"
    }
}

/** What the model has learned about one customer, persisted between runs. */
data class CustomerLearned(
  val purchaseCount: Int = 0,
  /** The reorder gap (days) predicted at the last run, scored when the next purchase arrives. */
  val predictedGapDays: Double = 0.0,
  /** Exponentially-weighted absolute error (days) of those predictions. */
  val errEwmaDays: Double = 0.0,
  val scored: Int = 0,
)

data class NotifiedMark(val dayIndex: Long, val severityOrdinal: Int)

data class BuyerModelState(
  val customers: Map<String, CustomerLearned> = emptyMap(),
  val notified: Map<String, NotifiedMark> = emptyMap(),
  val runs: Int = 0,
  val lastRunMillis: Long = 0L,
) {
  /** Tab-separated, one record per line. No JSON dependency, so it is identical on every platform. */
  fun encode(): String = buildString {
    append(HEADER).append('\t').append(runs).append('\t').append(lastRunMillis).append('\n')
    customers.forEach { (id, c) ->
      append("c\t").append(clean(id)).append('\t').append(c.purchaseCount).append('\t')
        .append(c.predictedGapDays).append('\t').append(c.errEwmaDays).append('\t').append(c.scored).append('\n')
    }
    notified.forEach { (key, m) ->
      append("n\t").append(clean(key)).append('\t').append(m.dayIndex).append('\t').append(m.severityOrdinal).append('\n')
    }
  }

  companion object {
    const val HEADER = "BUYER_MODEL_V1"

    private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')

    /** Tolerant: unknown or damaged input yields an empty state (the model simply starts learning again). */
    fun decode(raw: String?): BuyerModelState {
      if (raw.isNullOrBlank()) return BuyerModelState()
      val lines = raw.lines()
      val head = lines.firstOrNull()?.split('\t') ?: return BuyerModelState()
      if (head.firstOrNull() != HEADER) return BuyerModelState()
      val customers = linkedMapOf<String, CustomerLearned>()
      val notified = linkedMapOf<String, NotifiedMark>()
      for (line in lines.drop(1)) {
        val p = line.split('\t')
        when (p.firstOrNull()) {
          "c" -> if (p.size >= 6) {
            val count = p[2].toIntOrNull()
            val pred = p[3].toDoubleOrNull()
            val err = p[4].toDoubleOrNull()
            val scored = p[5].toIntOrNull()
            if (count != null && pred != null && err != null && scored != null) {
              customers[p[1]] = CustomerLearned(count, pred, err, scored)
            }
          }
          "n" -> if (p.size >= 4) {
            val day = p[2].toLongOrNull()
            val sev = p[3].toIntOrNull()
            if (day != null && sev != null) notified[p[1]] = NotifiedMark(day, sev)
          }
        }
      }
      return BuyerModelState(
        customers = customers,
        notified = notified,
        runs = head.getOrNull(1)?.toIntOrNull() ?: 0,
        lastRunMillis = head.getOrNull(2)?.toLongOrNull() ?: 0L,
      )
    }
  }
}

object BuyerInsightEngine {
  const val MS_PER_DAY = 86_400_000L
  const val MIN_PURCHASES_FOR_RHYTHM = 4
  const val MIN_PURCHASES_FOR_SHIFT = 5

  /** Local-time day number of [epochMillis]; uses the device zone unless [zoneOffsetMillis] is given. */
  fun dayIndex(epochMillis: Long, zoneOffsetMillis: Long): Long = Math.floorDiv(epochMillis + zoneOffsetMillis, MS_PER_DAY)

  fun localOffsetMillis(atMillis: Long): Long = TimeZone.getDefault().getOffset(atMillis).toLong()

  private class Purchase(val day: Long, val qty: Double, val value: Double) {
    val price: Double get() = if (qty > 0.0) value / qty else 0.0
  }

  private class Profile(
    val customer: CustomerEntity,
    val sales: List<SaleTransactionEntity>,
    val buys: List<Purchase>,
    val gaps: List<Double>,
    val gapMean: Double,
    val gapSigma: Double,
    val confidence: Double,
    val revenue90: Double,
    val avgOrderValue: Double,
    val avgQty: Double,
  ) {
    val hasRhythm: Boolean get() = buys.size >= BuyerInsightEngine.MIN_PURCHASES_FOR_RHYTHM && gapMean > 0.0
    val lastDay: Long get() = buys.last().day
  }

  fun analyze(
    customers: List<CustomerEntity>,
    sales: List<SaleTransactionEntity>,
    nowMillis: Long,
    state: BuyerModelState = BuyerModelState(),
    zoneOffsetMillis: Long = localOffsetMillis(nowMillis),
    parseDate: (String) -> Long? = { SarimFormat.parseDateInput(it) },
  ): BuyerAnalysis {
    val today = dayIndex(nowMillis, zoneOffsetMillis)
    val live = customers.filter { !it.isDeleted && it.id.isNotBlank() }
    val salesByCustomer = sales.filter { !it.isDeleted && it.customerId.isNotBlank() }.groupBy { it.customerId }

    val profiles = live.mapNotNull { c ->
      buildProfile(c, salesByCustomer[c.id].orEmpty(), today, zoneOffsetMillis, state.customers[c.id])
    }
    val importance = importanceByCustomer(profiles)

    val insights = mutableListOf<BuyerInsight>()
    val forecasts = mutableListOf<BuyerForecast>()
    for (p in profiles) {
      val imp = importance[p.customer.id] ?: 0.5
      insights += rhythmInsights(p, today, imp, forecasts)
      insights += paymentInsights(p, today, zoneOffsetMillis, imp, parseDate)
      insights += shiftInsights(p, today, imp)
    }

    // ---- learn: score last run's predictions against what actually happened ----
    val learned = linkedMapOf<String, CustomerLearned>()
    for (p in profiles) {
      if (p.buys.isEmpty()) continue
      val old = state.customers[p.customer.id]
      var err = old?.errEwmaDays ?: 0.0
      var scored = old?.scored ?: 0
      if (old != null && old.predictedGapDays > 0.0 && old.purchaseCount > 0 && p.buys.size > old.purchaseCount && p.gaps.isNotEmpty()) {
        val e = abs(p.gaps.last() - old.predictedGapDays)
        err = if (scored == 0) e else 0.7 * err + 0.3 * e
        scored++
      }
      learned[p.customer.id] = CustomerLearned(
        purchaseCount = p.buys.size,
        predictedGapDays = if (p.hasRhythm) p.gapMean else (old?.predictedGapDays ?: 0.0),
        errEwmaDays = err,
        scored = scored,
      )
    }
    val scoredErrors = learned.values.filter { it.scored > 0 }.map { it.errEwmaDays }
    val next = state.copy(customers = learned, runs = state.runs + 1, lastRunMillis = nowMillis)

    return BuyerAnalysis(
      insights = insights.sortedByDescending { it.priority },
      forecasts = forecasts.sortedBy { it.daysToGo },
      nextState = next,
      purchasesLearned = profiles.sumOf { it.buys.size },
      customersLearned = profiles.count { it.buys.size >= MIN_PURCHASES_FOR_RHYTHM },
      forecastErrorDays = if (scoredErrors.isEmpty()) null else scoredErrors.average(),
    )
  }

  // ---------------------------------------------------------------- profile

  private fun isPurchase(s: SaleTransactionEntity): Boolean =
    s.mode == "SALE" && s.quantityKg > 0.0 && s.totalValue > 0.0 && s.dateEpoch > 0L &&
      !s.isRepReturn && !s.isRepTransfer && !s.isMerged &&
      s.transactionType != "OLD_DEBT" && s.paymentType != "REP_RETURN"

  private fun buildProfile(
    c: CustomerEntity,
    sales: List<SaleTransactionEntity>,
    today: Long,
    off: Long,
    learned: CustomerLearned?,
  ): Profile? {
    val buys = sales.filter { isPurchase(it) }
      .groupBy { dayIndex(it.dateEpoch, off) }
      .toSortedMap()
      .map { (day, list) -> Purchase(day, list.sumOf { it.quantityKg }, list.sumOf { it.totalValue }) }
    if (buys.isEmpty() && c.currentCredit <= 1.0) return null

    val gaps = buys.zipWithNext { a, b -> (b.day - a.day).toDouble() }
    var mean = 0.0
    var sigma = 0.0
    if (buys.size >= MIN_PURCHASES_FOR_RHYTHM && gaps.isNotEmpty()) {
      val med = median(gaps)
      val cap = if (med > 0.0) med * 3.0 else Double.MAX_VALUE
      val (m, sd) = weightedStats(gaps.map { min(it, cap) })
      mean = m
      sigma = max(sd, max(0.25 * m, 1.0))
      if (learned != null && learned.scored >= 2) sigma = max(sigma, learned.errEwmaDays)
    }
    val cv = if (mean > 0.0) sigma / mean else 1.0
    val confidence = min(1.0, buys.size / 10.0) / (1.0 + cv)
    val revenue90 = buys.filter { today - it.day <= 90 }.sumOf { it.value }
    val recent = buys.takeLast(10)
    return Profile(
      customer = c,
      sales = sales,
      buys = buys,
      gaps = gaps,
      gapMean = mean,
      gapSigma = sigma,
      confidence = confidence,
      revenue90 = revenue90,
      avgOrderValue = if (recent.isEmpty()) 0.0 else weightedStats(recent.map { it.value }).first,
      avgQty = if (recent.isEmpty()) 0.0 else weightedStats(recent.map { it.qty }).first,
    )
  }

  /** 0..1 share of customers this one out-earns over the last 90 days (value-weights every alert). */
  private fun importanceByCustomer(profiles: List<Profile>): Map<String, Double> {
    val active = profiles.filter { it.revenue90 > 0.0 }
    if (active.size <= 1) return profiles.associate { it.customer.id to if (it.revenue90 > 0.0) 0.5 else 0.0 }
    val sorted = active.map { it.revenue90 }.sorted()
    return profiles.associate { p ->
      val below = sorted.count { it < p.revenue90 }
      p.customer.id to if (p.revenue90 <= 0.0) 0.0 else below.toDouble() / (sorted.size - 1)
    }
  }

  // ---------------------------------------------------------------- insights

  private fun rhythmInsights(p: Profile, today: Long, imp: Double, forecasts: MutableList<BuyerForecast>): List<BuyerInsight> {
    if (!p.hasRhythm) return emptyList()
    val since = (today - p.lastDay).toDouble()
    val mu = p.gapMean
    val z = (since - mu) / p.gapSigma
    val usual = days(mu)
    val qty = SarimFormat.formatKg(p.avgQty)
    val out = mutableListOf<BuyerInsight>()

    if (since >= 3.0 * mu && since >= 21.0) {
      out += insight(
        p, InsightKind.GONE_QUIET, if (imp >= 0.5) InsightSeverity.HIGH else InsightSeverity.MEDIUM,
        "${p.customer.name} has gone quiet",
        "No purchase for ${days(since)}, about ${(since / mu).roundToInt()}x their usual gap of $usual (usually $qty).",
        strength = min(z, 6.0),
        importance = imp,
      )
    } else if (z >= 1.5 && since >= mu + 2.0) {
      val sev = when {
        z >= 3.0 && imp >= 0.5 -> InsightSeverity.HIGH
        z >= 2.0 || imp >= 0.5 -> InsightSeverity.MEDIUM
        else -> InsightSeverity.LOW
      }
      out += insight(
        p, InsightKind.OVERDUE_TO_BUY, sev,
        "${p.customer.name} is overdue to buy",
        "Usually orders every $usual; ${days(since)} since the last order (usually $qty).",
        strength = min(z, 6.0),
        importance = imp,
      )
    } else if (since < mu + 2.0) {
      val toGo = (p.lastDay + mu.roundToInt() - today).toInt()
      if (toGo in 0..7 && p.confidence >= 0.4) {
        forecasts += BuyerForecast(p.customer.id, p.customer.name, p.customer.isRepCustomer, toGo, p.avgQty, p.confidence)
        if (toGo <= 1) {
          out += insight(
            p, InsightKind.ORDER_DUE_SOON, if (imp >= 0.5) InsightSeverity.MEDIUM else InsightSeverity.LOW,
            "${p.customer.name} should order ${if (toGo == 0) "today" else "tomorrow"}",
            "Expected about $qty, based on their usual $usual between orders.",
            strength = 0.0,
            importance = imp,
          )
        }
      }
    }
    return out
  }

  private fun paymentInsights(p: Profile, today: Long, off: Long, imp: Double, parse: (String) -> Long?): List<BuyerInsight> {
    val credit = p.customer.currentCredit
    if (credit <= 1.0) return emptyList()
    val out = mutableListOf<BuyerInsight>()
    val owed = SarimFormat.formatRs(credit)

    // 1) credit sales are taking longer to settle than this customer usually takes
    val settled = p.sales
      .filter { it.mode == "SALE" && it.paymentType == "CREDIT" && it.creditReceived && !it.isMerged && it.dateEpoch > 0L }
      .sortedBy { it.dateEpoch }
      .mapNotNull { s ->
        val settledOn = s.creditReceivedDate?.takeIf { it.isNotBlank() }?.let(parse) ?: return@mapNotNull null
        val d = dayIndex(settledOn, off) - dayIndex(s.dateEpoch, off)
        if (d >= 0) d.toDouble() else null
      }
      .takeLast(12)
    val openDays = p.sales
      .filter {
        it.mode == "SALE" && it.paymentType == "CREDIT" && !it.creditReceived && !it.isMerged &&
          !it.isRepReturn && it.dateEpoch > 0L && (it.totalValue - it.partialPaymentReceived) > 1.0
      }
      .map { today - dayIndex(it.dateEpoch, off) }
    val oldestOpen = openDays.maxOrNull()?.toDouble()

    var lateZ = 0.0
    var lateDetail = ""
    if (oldestOpen != null) {
      if (settled.size >= 3) {
        val (m, sd) = weightedStats(settled)
        val sdF = max(sd, max(0.3 * m, 2.0))
        if (oldestOpen >= m + 1.5 * sdF && oldestOpen >= m + 3.0) {
          lateZ = (oldestOpen - m) / sdF
          lateDetail = "$owed unpaid; the oldest credit is ${days(oldestOpen)} old but they usually settle in ${days(m)}."
        }
      } else if (oldestOpen >= 45.0) {
        lateZ = oldestOpen / 30.0
        lateDetail = "$owed unpaid; the oldest credit is ${days(oldestOpen)} old."
      }
    }

    // 2) they normally pay in regularly and the gap since the last payment is stretching
    val payDays = p.sales
      .filter { it.mode == "COLLECTION" && it.dateEpoch > 0L && (it.amountReceived > 0.0 || it.collectedAmount > 0.0 || it.totalValue > 0.0) }
      .map { dayIndex(it.dateEpoch, off) }
      .distinct()
      .sorted()
    if (payDays.size >= 3) {
      val payGaps = payDays.zipWithNext { a, b -> (b - a).toDouble() }
      val (mp, sdp) = weightedStats(payGaps)
      val sdF = max(sdp, max(0.3 * mp, 3.0))
      val sincePay = (today - payDays.last()).toDouble()
      if (sincePay >= mp + 2.0 * sdF && sincePay >= 14.0) {
        val z = (sincePay - mp) / sdF
        if (z > lateZ) {
          lateZ = z
          lateDetail = "$owed owed; no payment for ${days(sincePay)} (they usually pay every ${days(mp)})."
        }
      }
    }

    if (lateZ >= 1.5) {
      val sev = when {
        lateZ >= 3.0 && (imp >= 0.5 || credit >= 2.0 * p.avgOrderValue) -> InsightSeverity.HIGH
        lateZ >= 2.0 -> InsightSeverity.MEDIUM
        else -> InsightSeverity.LOW
      }
      out += insight(
        p, InsightKind.PAYMENT_LATE, sev,
        "${p.customer.name} is paying late",
        lateDetail,
        strength = min(lateZ, 6.0),
        importance = imp,
      )
    }

    // 3) the balance is large compared with what they normally buy
    val monthly = when {
      p.hasRhythm && p.avgOrderValue > 0.0 -> p.avgOrderValue * 30.0 / p.gapMean
      p.revenue90 > 0.0 -> p.revenue90 / 3.0
      else -> 0.0
    }
    if (monthly > 0.0) {
      val months = credit / monthly
      if (months >= 1.5) {
        val sev = when {
          months >= 3.0 -> InsightSeverity.HIGH
          months >= 2.0 -> InsightSeverity.MEDIUM
          else -> InsightSeverity.LOW
        }
        val rounded = (months * 10.0).roundToInt() / 10.0
        out += insight(
          p, InsightKind.CREDIT_BUILDUP, sev,
          "${p.customer.name}'s credit is building up",
          "Owes $owed, about $rounded months of their usual buying.",
          strength = min(months, 6.0),
          importance = imp,
        )
      }
    }
    return out
  }

  private fun shiftInsights(p: Profile, today: Long, imp: Double): List<BuyerInsight> {
    if (p.buys.size < MIN_PURCHASES_FOR_SHIFT) return emptyList()
    val last = p.buys.last()
    if (today - last.day > 21) return emptyList() // stale: overdue/gone-quiet already cover it
    val prior = p.buys.dropLast(1).takeLast(10)
    val out = mutableListOf<BuyerInsight>()

    val (qm, qsd) = weightedStats(prior.map { it.qty })
    if (qm > 0.0) {
      val z = (last.qty - qm) / max(qsd, 0.1 * qm)
      val rel = last.qty / qm - 1.0
      if (abs(z) >= 2.0 && abs(rel) >= 0.25) {
        val pct = (abs(rel) * 100.0).roundToInt()
        if (rel < 0.0) {
          val sev = if (abs(rel) >= 0.6 && imp >= 0.5) InsightSeverity.HIGH else InsightSeverity.MEDIUM
          out += insight(
            p, InsightKind.QUANTITY_DROP, sev,
            "${p.customer.name} bought $pct% less",
            "Last order ${SarimFormat.formatKg(last.qty)} against a usual ${SarimFormat.formatKg(qm)}.",
            strength = min(abs(z), 6.0), importance = imp,
          )
        } else {
          out += insight(
            p, InsightKind.QUANTITY_SPIKE, InsightSeverity.LOW,
            "${p.customer.name} bought $pct% more",
            "Last order ${SarimFormat.formatKg(last.qty)} against a usual ${SarimFormat.formatKg(qm)}.",
            strength = min(abs(z), 6.0), importance = imp,
          )
        }
      }
    }

    val priorPrices = prior.map { it.price }.filter { it > 0.0 }
    if (priorPrices.size >= 4 && last.price > 0.0) {
      val (pm, psd) = weightedStats(priorPrices)
      if (pm > 0.0) {
        val z = (last.price - pm) / max(psd, 0.02 * pm)
        val rel = last.price / pm - 1.0
        if (abs(z) >= 2.0 && abs(rel) >= 0.08) {
          val pct = (abs(rel) * 100.0).roundToInt()
          val rates = "Last rate ${SarimFormat.formatRs(last.price)}/kg against a usual ${SarimFormat.formatRs(pm)}/kg."
          if (rel < 0.0) {
            out += insight(
              p, InsightKind.PRICE_DROP, InsightSeverity.MEDIUM,
              "${p.customer.name} got a $pct% lower rate", rates,
              strength = min(abs(z), 6.0), importance = imp,
            )
          } else {
            out += insight(
              p, InsightKind.PRICE_RISE, InsightSeverity.LOW,
              "${p.customer.name} paid a $pct% higher rate", rates,
              strength = min(abs(z), 6.0), importance = imp,
            )
          }
        }
      }
    }
    return out
  }

  private fun insight(
    p: Profile,
    kind: InsightKind,
    severity: InsightSeverity,
    title: String,
    detail: String,
    strength: Double,
    importance: Double,
  ): BuyerInsight {
    val weight = when (severity) {
      InsightSeverity.HIGH -> 3.0
      InsightSeverity.MEDIUM -> 2.0
      InsightSeverity.LOW -> 1.0
    }
    return BuyerInsight(
      key = "${p.customer.id}|${kind.name}",
      customerId = p.customer.id,
      customerName = p.customer.name,
      isRepCustomer = p.customer.isRepCustomer,
      kind = kind,
      severity = severity,
      title = title,
      detail = detail,
      priority = weight * 10.0 + importance * 5.0 + strength + p.confidence,
      confidence = p.confidence,
    )
  }

  // ---------------------------------------------------------------- statistics

  private fun days(d: Double): String {
    val n = d.roundToInt()
    return if (n == 1) "1 day" else "$n days"
  }

  internal fun median(values: List<Double>): Double {
    if (values.isEmpty()) return 0.0
    val s = values.sorted()
    val mid = s.size / 2
    return if (s.size % 2 == 1) s[mid] else (s[mid - 1] + s[mid]) / 2.0
  }

  /** Recency-weighted mean and standard deviation; [values] are oldest first, weights halve every [halfLife] steps. */
  internal fun weightedStats(values: List<Double>, halfLife: Double = 5.0): Pair<Double, Double> {
    if (values.isEmpty()) return 0.0 to 0.0
    val n = values.size
    var sw = 0.0
    var sx = 0.0
    val w = DoubleArray(n) { i -> 0.5.pow((n - 1 - i) / halfLife) }
    for (i in 0 until n) {
      sw += w[i]
      sx += w[i] * values[i]
    }
    val mean = sx / sw
    var sv = 0.0
    for (i in 0 until n) sv += w[i] * (values[i] - mean) * (values[i] - mean)
    return mean to sqrt(sv / sw)
  }
}

/** Which insights should reach the device notification tray, and in what shape. */
data class BuyerNotificationPlan(
  /** HIGH-severity insights, one heads-up notification each. */
  val individual: List<BuyerInsight>,
  /** MEDIUM insights (and any HIGH overflow), grouped into a single digest. */
  val digest: List<BuyerInsight>,
) {
  val isEmpty: Boolean get() = individual.isEmpty() && digest.isEmpty()
}

object BuyerNotificationPlanner {
  private fun cooldownDays(s: InsightSeverity): Int = if (s == InsightSeverity.HIGH) 3 else 7

  /**
   * Chooses what to notify now. An insight is announced when it is new, when it got more severe, or when
   * its cooldown has passed. Marks for insights that no longer apply are dropped so a recurrence is announced again.
   * LOW insights never notify (they stay in the app). With [allowNotify] false nothing is marked, so it is announced later.
   */
  fun plan(
    insights: List<BuyerInsight>,
    state: BuyerModelState,
    today: Long,
    allowNotify: Boolean,
    maxIndividual: Int = 4,
    maxDigest: Int = 8,
  ): Pair<BuyerNotificationPlan, BuyerModelState> {
    val active = insights.map { it.key }.toSet()
    val kept = state.notified.filterKeys { it in active }
    if (!allowNotify) return BuyerNotificationPlan(emptyList(), emptyList()) to state.copy(notified = kept)

    val due = insights
      .filter { it.severity != InsightSeverity.LOW }
      .filter { ins ->
        val m = kept[ins.key]
        m == null || ins.severity.ordinal > m.severityOrdinal || today - m.dayIndex >= cooldownDays(ins.severity)
      }
      .sortedByDescending { it.priority }
    val individual = due.filter { it.severity == InsightSeverity.HIGH }.take(maxIndividual)
    val digest = due.filter { it !in individual }.take(maxDigest)

    val marks = kept.toMutableMap()
    (individual + digest).forEach { marks[it.key] = NotifiedMark(today, it.severity.ordinal) }
    return BuyerNotificationPlan(individual, digest) to state.copy(notified = marks)
  }
}
