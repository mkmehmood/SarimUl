package com.example.util

import com.example.data.ai.BuyerForecast
import com.example.data.ai.BuyerInsight
import com.example.data.ai.InsightSeverity
import com.example.data.local.CalculatorSettlementEntity
import com.example.data.local.CustomerEntity
import com.example.data.local.PaymentEntityRecord
import com.example.data.local.PaymentTransactionEntity
import com.example.data.local.SaleTransactionEntity
import com.example.data.remote.NotificationTarget
import com.example.data.repository.SarimLinkEngine
import kotlin.math.abs

/** Direction of the phone call that triggered the caller summary. */
enum class CallDirection(val label: String) {
  INCOMING("Incoming call"),
  OUTGOING("Outgoing call"),
  UNKNOWN("Saved contact call"),
}

/** Who a phone number belongs to in the ledger: a customer, a rep customer or a payment entity. */
enum class CallerKind(val label: String) {
  CUSTOMER("Customer"),
  REP_CUSTOMER("Rep customer"),
  ENTITY("Entity"),
}

/** One dotted-leader line on the card; [tone] picks the palette colour in the UI. */
data class CallerLine(val label: String, val value: String, val tone: CallerTone = CallerTone.NEUTRAL)

enum class CallerTone { NEUTRAL, GOOD, BAD, WARN }

/** Summary card content for an incoming or outgoing call from a saved number. */
data class CallerSummary(
  val kind: CallerKind,
  val id: String,
  val name: String,
  /** The saved number that is on this call (the one that called or was dialled), not every number on the record. */
  val numbers: String,
  val ledgerPage: String,
  /** e.g. "Owes", "Credit", "We owe", "They owe" or "Settled". */
  val balanceLabel: String,
  /** Formatted amount, empty when settled. */
  val balanceAmount: String,
  val address: String = "",
  val photoUri: String = "",
  val badge: String? = null,
  /** Lines shown above the big balance on the card (same figures as the account's detail screen). */
  val lines: List<CallerLine> = emptyList(),
  /** Card heading above the amount, e.g. "BALANCE DUE". */
  val headLabel: String = "BALANCE",
  val stamp: String = "",
  val balanceTone: CallerTone = CallerTone.NEUTRAL,
  val tallyPercent: Int? = null,
  val direction: CallDirection = CallDirection.UNKNOWN,
  /** Top on-device buyer-insight label when available (e.g. "Paying late"). */
  val insightSummary: String? = null,
  val insightSeverity: InsightSeverity? = null,
) {
  val title: String get() = name
  val headline: String
    get() = if (balanceAmount.isBlank()) balanceLabel else "$balanceLabel Rs $balanceAmount"

  val detail: String
    get() = buildList {
      add(kind.label)
      if (ledgerPage.isNotBlank()) add("Page $ledgerPage")
      add(headline)
      if (!insightSummary.isNullOrBlank()) add(insightSummary)
    }.joinToString(" · ")

  /** Deep link used by the notification tap (handled by `SarimViewModel.openNotificationTarget`). */
  val target: NotificationTarget
    get() = when (kind) {
      CallerKind.CUSTOMER -> NotificationTarget("customer", id)
      CallerKind.REP_CUSTOMER -> NotificationTarget("clients", id)
      CallerKind.ENTITY -> NotificationTarget("entity", id)
    }
}

object CallerLookup {
  private const val EPS = 0.005

  private fun toneForSeverity(s: InsightSeverity): CallerTone = when (s) {
    InsightSeverity.HIGH -> CallerTone.BAD
    InsightSeverity.MEDIUM -> CallerTone.WARN
    InsightSeverity.LOW -> CallerTone.NEUTRAL
  }

  private fun severityRank(s: InsightSeverity?): Int = when (s) {
    InsightSeverity.HIGH -> 3
    InsightSeverity.MEDIUM -> 2
    InsightSeverity.LOW -> 1
    null -> 0
  }

  private fun forecastText(f: BuyerForecast): String {
    val whenText = when {
      f.daysToGo <= 0 -> "Today"
      f.daysToGo == 1 -> "Tomorrow"
      else -> "In ${f.daysToGo}d"
    }
    return if (f.expectedQtyKg > 0.05) "$whenText · ${SarimFormat.formatKg(f.expectedQtyKg)}" else whenText
  }

  /** All saved customers, rep customers and entities that have [incoming] among their numbers (usually one). */
  fun findAll(
    incoming: String?,
    customers: List<CustomerEntity>,
    entities: List<PaymentEntityRecord>,
    sales: List<SaleTransactionEntity>,
    settlements: List<CalculatorSettlementEntity>,
    payments: List<PaymentTransactionEntity> = emptyList(),
    buyerInsights: List<BuyerInsight> = emptyList(),
    buyerForecasts: List<BuyerForecast> = emptyList(),
    direction: CallDirection = CallDirection.UNKNOWN,
  ): List<CallerSummary> {
    if (PhoneNumbers.canonical(incoming).length < 7) return emptyList()
    val insightsByCustomer = buyerInsights.groupBy { it.customerId }
    val forecastByCustomer = buyerForecasts.associateBy { it.customerId }
    val scored = ArrayList<Pair<Pair<Int, Double>, CallerSummary>>()
    customers.filter { !it.isDeleted && PhoneNumbers.matches(it.phone, incoming) }.forEach { c ->
      val bal = SarimLinkEngine.partyBalance(c.name, sales, c.isRepCustomer, settlements)
      val (label, amount) = when {
        bal > EPS -> "Owes" to SarimFormat.formatRs(bal)
        bal < -EPS -> "Credit" to SarimFormat.formatRs(-bal)
        else -> "Settled" to ""
      }
      val custSales = sales.filter {
        !it.isDeleted && it.isRepSale == c.isRepCustomer &&
          (it.customerId == c.id || it.customerName.equals(c.name, ignoreCase = true))
      }
      val (totalSale, received, moneyOut) = SarimLinkEngine.periodTotals(custSales)
      val debt = bal.coerceAtLeast(0.0)
      val pct = if (received + debt > 0.005) ((received / (received + debt)) * 100).toInt().coerceIn(0, 100) else 0
      val topInsight = insightsByCustomer[c.id]
        ?.sortedWith(compareByDescending<BuyerInsight> { severityRank(it.severity) }.thenByDescending { it.priority })
        ?.firstOrNull()
      val forecast = forecastByCustomer[c.id]
      val insightLineValue = topInsight?.let {
        when (it.severity) {
          InsightSeverity.HIGH -> "High priority"
          InsightSeverity.MEDIUM -> "Worth checking"
          InsightSeverity.LOW -> "Watch"
        }
      }
      scored += (severityRank(topInsight?.severity) to abs(bal)) to CallerSummary(
        kind = if (c.isRepCustomer) CallerKind.REP_CUSTOMER else CallerKind.CUSTOMER,
        id = c.id,
        name = c.name,
        numbers = PhoneNumbers.matching(c.phone, incoming).ifEmpty { PhoneNumbers.primary(c.phone) },
        ledgerPage = c.ledgerPage,
        balanceLabel = label,
        balanceAmount = amount,
        address = c.address,
        photoUri = c.photoUri,
        badge = topInsight?.kind?.label,
        lines = buildList {
          add(CallerLine("Total sale", SarimFormat.formatRs(totalSale)))
          add(CallerLine("Received", SarimFormat.formatRs(received), CallerTone.GOOD))
          if (moneyOut > 0.005) add(CallerLine("Paid out to customer", SarimFormat.formatRs(moneyOut), CallerTone.WARN))
          if (topInsight != null && insightLineValue != null) {
            add(CallerLine("Buyer insight", insightLineValue, toneForSeverity(topInsight.severity)))
          }
          if (forecast != null && topInsight == null) {
            add(CallerLine("Next order", forecastText(forecast), CallerTone.GOOD))
          }
        },
        headLabel = "BALANCE DUE",
        stamp = if (debt <= EPS) "SETTLED" else "UNPAID",
        balanceTone = if (debt > EPS) CallerTone.WARN else CallerTone.GOOD,
        tallyPercent = if (custSales.isNotEmpty()) pct else null,
        direction = direction,
        insightSummary = topInsight?.kind?.label ?: forecast?.let { "Next order: ${forecastText(it)}" },
        insightSeverity = topInsight?.severity,
      )
    }
    entities.filter { !it.isDeleted && PhoneNumbers.matches(it.phone, incoming) }.forEach { e ->
      val bal = e.currentBalance
      val (label, amount) = when {
        bal > EPS -> "We owe" to SarimFormat.formatRs(bal)
        bal < -EPS -> "They owe" to SarimFormat.formatRs(abs(bal))
        else -> "Settled" to ""
      }
      val txs = payments.filter { !it.isDeleted && it.type != "EXPENSE" && (it.entityId == e.id || it.entityOrExpenseName.equals(e.name, ignoreCase = true)) }
      val totalIn = txs.filter { it.type == "PAYMENT_IN" }.sumOf { it.amount }
      val totalOut = txs.filter { it.type == "PAYMENT_OUT" }.sumOf { it.amount }
      val settled = abs(bal) < EPS
      val head = when {
        bal > EPS -> "PAYABLE"
        bal < -EPS -> "RECEIVABLE"
        else -> "BALANCE"
      }
      scored += (0 to abs(bal)) to CallerSummary(
        kind = CallerKind.ENTITY,
        id = e.id,
        name = e.name,
        numbers = PhoneNumbers.matching(e.phone, incoming).ifEmpty { PhoneNumbers.primary(e.phone) },
        ledgerPage = e.ledgerPage,
        balanceLabel = label,
        balanceAmount = amount,
        address = e.address,
        photoUri = e.photoUri,
        lines = listOf(
          CallerLine("Total in", SarimFormat.formatRs(totalIn), CallerTone.GOOD),
          CallerLine("Total out", SarimFormat.formatRs(totalOut), CallerTone.BAD),
        ),
        headLabel = head,
        stamp = if (settled) "SETTLED" else head,
        balanceTone = if (bal > EPS) CallerTone.BAD else CallerTone.GOOD,
        direction = direction,
      )
    }
    return scored
      .sortedWith(compareByDescending<Pair<Pair<Int, Double>, CallerSummary>> { it.first.first }.thenByDescending { it.first.second })
      .map { it.second }
  }
}
