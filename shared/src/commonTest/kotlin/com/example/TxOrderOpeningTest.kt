package com.example

import com.example.data.local.SaleTransactionEntity
import com.example.util.format.TxOrder
import kotlin.test.assertEquals
import kotlin.test.Test

class TxOrderOpeningTest {
  private fun tx(id: String, epoch: Long, type: String = "SALE", merged: Boolean = false) = SaleTransactionEntity(
    id = id, dateEpoch = epoch, mode = if (type == "OLD_DEBT") "OLD_DEBT" else "SALE", customerId = "c", customerName = "C",
    transactionType = type, isMerged = merged, createdAt = epoch,
  )

  @Test fun mergedThenOldDebtThenEverythingElseByDate() {
    val all = listOf(tx("late", 300), tx("old", 900, "OLD_DEBT"), tx("early", 100), tx("mg", 800, merged = true))
    assertEquals(listOf("mg", "old", "early", "late"), all.sortedWith(TxOrder.sales).map { it.id })
  }
}
