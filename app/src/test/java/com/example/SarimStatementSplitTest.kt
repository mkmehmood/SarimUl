package com.example

import com.example.data.local.SaleTransactionEntity
import com.example.data.repository.SarimLinkEngine
import com.example.util.TxOrder
import com.example.data.local.CustomerEntity
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SarimStatementSplitTest {
  private fun credit(id: String, v: Double, name: String = "Ali") = SaleTransactionEntity(
    id = id, dateEpoch = 1_700_000_000_000L, mode = "SALE", customerId = "c-$name", customerName = name, totalValue = v, paymentType = "CREDIT",
  )

  @Test
  fun customerWithNoTransactionsListsAsZeroDebt_notStaleNegative() {
    val stale = CustomerEntity(name = "ABU ZARR", currentCredit = -1500.0)
    val live = TxOrder.customersByDebt(listOf(stale), emptyList())
    assertEquals(0.0, live.single().currentCredit, 0.001)
  }

  @Test
  fun listUsesLiveDebtAndSortsLargestFirst() {
    val a = CustomerEntity(name = "Ali", currentCredit = 0.0)
    val b = CustomerEntity(name = "Bob", currentCredit = 99999.0)
    val sales = listOf(credit("s1", 500.0, "Ali"), credit("s2", 200.0, "Bob"))
    val out = TxOrder.customersByDebt(listOf(b, a), sales)
    assertEquals(listOf("Ali", "Bob"), out.map { it.name })
    assertEquals(200.0, out[1].currentCredit, 0.001)
  }

  @Test
  fun liveBalancesSumsDebtPerCustomer() {
    val m = SarimLinkEngine.liveBalances(listOf(credit("s1", 300.0), credit("s2", 100.0)))
    assertEquals(400.0, m[SarimLinkEngine.liveKey("ali", false)] ?: 0.0, 0.001)
  }
}
