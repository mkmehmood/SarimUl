package com.example.util

import com.example.data.local.CalculatorSettlementEntity
import com.example.data.local.CustomerEntity
import com.example.data.local.PaymentEntityRecord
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

/** Summary card content for an incoming call from a saved number. */
data class CallerSummary(
  val kind: CallerKind,
  val id: String,
  val name: String,
  /** Every number saved on the record, comma separated. */
  val numbers: String,
  val ledgerPage: String,
  /** e.g. "Owes", "Credit", "We owe", "They owe" or "Settled". */
  val balanceLabel: String,
  /** Formatted amount, empty when settled. */
  val balanceAmount: String,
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
      out += CallerSummary(
        kind = if (c.isRepCustomer) CallerKind.REP_CUSTOMER else CallerKind.CUSTOMER,
        id = c.id, name = c.name, numbers = c.phone, ledgerPage = c.ledgerPage,
        balanceLabel = label, balanceAmount = amount,
      )
    }
    entities.filter { !it.isDeleted && PhoneNumbers.matches(it.phone, incoming) }.forEach { e ->
      val bal = e.currentBalance
      val (label, amount) = when {
        bal > EPS -> "We owe" to SarimFormat.formatRs(bal)
        bal < -EPS -> "They owe" to SarimFormat.formatRs(abs(bal))
        else -> "Settled" to ""
      }
      out += CallerSummary(
        kind = CallerKind.ENTITY, id = e.id, name = e.name, numbers = e.phone, ledgerPage = e.ledgerPage,
        balanceLabel = label, balanceAmount = amount,
      )
    }
    return out
  }
}
