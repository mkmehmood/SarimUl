package com.example.util

import com.example.data.local.CustomerEntity
import com.example.data.local.SaleTransactionEntity

/**
 * Same ordering as web `txDeviceCompare`: opening balances (OLD_DEBT) come first, then everything else by
 * date and creation time. Used for statements and customer history so running balances match the web app.
 */
object TxOrder {
  private fun rank(type: String?): Int = if (type == "OLD_DEBT") 1 else 2

  val sales: Comparator<SaleTransactionEntity> = Comparator { a, b ->
    val ra = rank(a.transactionType)
    val rb = rank(b.transactionType)
    when {
      ra != rb -> ra.compareTo(rb)
      a.dateEpoch != b.dateEpoch -> a.dateEpoch.compareTo(b.dateEpoch)
      else -> a.createdAt.compareTo(b.createdAt)
    }
  }

  /**
   * Customers tables: debt comes from each customer's live transactions (a stored balance can go stale), is never
   * shown below zero, and the list is ordered largest debt first, then most recent sale, then name.
   */
  fun customersByDebt(
    customers: List<CustomerEntity>,
    sales: List<SaleTransactionEntity>,
    settlements: List<com.example.data.local.CalculatorSettlementEntity> = emptyList(),
  ): List<CustomerEntity> {
    val live = com.example.data.repository.SarimLinkEngine.liveBalances(sales, settlements)
    val lastSale = sales.filter { !it.isDeleted }
      .groupBy { it.customerName.trim().lowercase() }
      .mapValues { (_, v) -> v.maxOf { it.dateEpoch } }
    return customers
      .map { c ->
        val debt = (live[com.example.data.repository.SarimLinkEngine.liveKey(c.name, c.isRepCustomer)] ?: 0.0).coerceAtLeast(0.0)
        c.copy(currentCredit = debt)
      }
      .sortedWith(
        compareByDescending<CustomerEntity> { it.currentCredit }
          .thenByDescending { lastSale[it.name.trim().lowercase()] ?: 0L }
          .thenBy { it.name.lowercase() },
      )
  }
}
