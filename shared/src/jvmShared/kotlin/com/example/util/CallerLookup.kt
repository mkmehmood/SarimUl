package com.example.util

import com.example.data.local.CalculatorSettlementEntity
import com.example.data.local.CustomerEntity
import com.example.data.local.PaymentEntityRecord
import com.example.data.local.PaymentTransactionEntity
import com.example.data.local.SaleTransactionEntity
import com.example.data.remote.NotificationTarget
import com.example.data.repository.SarimLinkEngine
import kotlin.math.abs

/** Who a phone number belongs to in the ledger: a customer, a rep customer or a payment entity. */
enum class CallerKind(val label: String) {
  CUSTOMER("Customer"),
  REP_CUSTOMER("Rep customer"),
  ENTITY("Entity"),
}

/** One dotted-leader line on the card; [tone] picks the palette colour in the UI. */
data class CallerLine(val label: String, val value: String, val tone: CallerTone = CallerTone.NEUTRAL)

enum class CallerTone { NEUTRAL, GOOD, BAD, WARN }

/** Summary card content for an incoming call from a saved number. */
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
) {
  val title: String get() = name
  val headline: String
    get() = if (balanceAmount.isBlank()) balanceLabel else "$balanceLabel Rs $balanceAmount"

  val detail: String
    get() = buildList {
      add(kind.label)
      if (ledgerPage.isNotBlank()) add("Page $ledgerPage")
      add(headline)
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

  /** All saved customers, rep customers and entities that have [incoming] among their numbers (usually one). */
  fun findAll(
    incoming: String?,
    customers: List<CustomerEntity>,
    entities: List<PaymentEntityRecord>,
    sales: List<SaleTransactionEntity>,
    settlements: List<CalculatorSettlementEntity>,
    payments: List<PaymentTransactionEntity> = emptyList(),
  ): List<CallerSummary> {
    if (PhoneNumbers.canonical(incoming).length < 7) return emptyList()
    val out = ArrayList<CallerSummary>()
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
      out += CallerSummary(
        kind = if (c.isRepCustomer) CallerKind.REP_CUSTOMER else CallerKind.CUSTOMER,
        id = c.id, name = c.name, numbers = PhoneNumbers.matching(c.phone, incoming).ifEmpty { PhoneNumbers.primary(c.phone) }, ledgerPage = c.ledgerPage,
        balanceLabel = label, balanceAmount = amount,
        address = c.address, photoUri = c.photoUri,
        lines = buildList {
          add(CallerLine("Total sale", SarimFormat.formatRs(totalSale)))
          add(CallerLine("Received", SarimFormat.formatRs(received), CallerTone.GOOD))
          if (moneyOut > 0.005) add(CallerLine("Paid out to customer", SarimFormat.formatRs(moneyOut), CallerTone.WARN))
        },
        headLabel = "BALANCE DUE",
        stamp = if (debt <= EPS) "SETTLED" else "UNPAID",
        balanceTone = if (debt > EPS) CallerTone.WARN else CallerTone.GOOD,
        tallyPercent = if (custSales.isNotEmpty()) pct else null,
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
      out += CallerSummary(
        kind = CallerKind.ENTITY, id = e.id, name = e.name, numbers = PhoneNumbers.matching(e.phone, incoming).ifEmpty { PhoneNumbers.primary(e.phone) }, ledgerPage = e.ledgerPage,
        balanceLabel = label, balanceAmount = amount,
        address = e.address, photoUri = e.photoUri,
        lines = listOf(
          CallerLine("Total in", SarimFormat.formatRs(totalIn), CallerTone.GOOD),
          CallerLine("Total out", SarimFormat.formatRs(totalOut), CallerTone.BAD),
        ),
        headLabel = head,
        stamp = if (settled) "SETTLED" else head,
        balanceTone = if (bal > EPS) CallerTone.BAD else CallerTone.GOOD,
      )
    }
    return out
  }
}
