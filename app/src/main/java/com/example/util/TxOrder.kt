package com.example.util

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
}
