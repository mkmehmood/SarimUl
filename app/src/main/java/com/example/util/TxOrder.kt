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

  /** Customers tables: largest debt first, then most recent sale, like the web customers list. */
  fun customersByDebt(customers: List<CustomerEntity>, sales: List<SaleTransactionEntity>): List<CustomerEntity> {
    val lastSale = sales.filter { !it.isDeleted }
      .groupBy { it.customerName.trim().lowercase() }
      .mapValues { (_, v) -> v.maxOf { it.dateEpoch } }
    return customers.sortedWith(
      compareByDescending<CustomerEntity> { it.currentCredit }
        .thenByDescending { lastSale[it.name.trim().lowercase()] ?: 0L }
        .thenBy { it.name.lowercase() },
    )
  }
}
