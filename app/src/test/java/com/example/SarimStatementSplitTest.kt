package com.example

import com.example.data.local.SaleTransactionEntity
import com.example.data.repository.SarimLinkEngine
import com.example.util.TxOrder
import com.example.data.local.CustomerEntity
import com.example.data.local.PaymentEntityRecord
import com.example.data.local.PaymentTransactionEntity
import com.example.util.StatementData
import com.example.util.StatementKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

  @Test
  fun oldDebtIsADebitRow_withNoCreditOnTheRow() {
    // Customer owes 1000 old debt (a credit purchase from before the app). Live ledger: no partial-paid link,
    // so the whole amount is the debit and nothing is credited on the row.
    val od = SaleTransactionEntity(
      id = "od", dateEpoch = 1_600_000_000_000L, mode = "OLD_DEBT", transactionType = "OLD_DEBT", customerId = "c1",
      customerName = "Ali", totalValue = 1000.0, partialPaymentReceived = 400.0, paymentType = "CREDIT",
    )
    val delta = SarimLinkEngine.debtDelta(od)
    assertEquals(1000.0, delta, 0.001) // owed in full
    val gross = od.totalValue
    val credit = (gross - delta).coerceAtLeast(0.0)
    assertEquals(1000.0, delta + credit, 0.001) // Debit column = full old debt
    assertEquals(0.0, credit, 0.001) // nothing is credited on the row itself
  }

  @Test
  fun statementHasNoPaidSettledOrPartialLabels_andClosesAtTheLiveBalance() {
    val cust = CustomerEntity(name = "Ali", phone = "0300")
    val paid = credit("s1", 9600.0).copy(creditReceived = true, dateEpoch = 1_700_000_000_000L)
    val part = credit("s2", 3200.0).copy(partialPaymentReceived = 750.0, dateEpoch = 1_700_000_100_000L)
    val open = credit("s3", 1000.0).copy(dateEpoch = 1_700_000_200_000L)
    val sales = listOf(paid, part, open)
    val spec = StatementData.salesStatement(StatementKind.CUSTOMER, cust, sales, 1_699_000_000_000L, 1_800_000_000_000L, false)
    spec.lines.forEach { l ->
      val text = l.type + " " + l.details
      assertFalse(text, text.contains("PAID") || text.contains("PARTIAL") || text.contains("Settled by") || text.contains("Paid:"))
    }
    val live = SarimLinkEngine.partyBalance("Ali", sales)
    val closing = spec.lines.last().balance.replace(",", "").toDouble()
    assertEquals(live, closing, 0.01)
  }

  @Test
  fun entityLiveBalancesWalkForwardAndCloseAtTheLiveBalance() {
    val ent = PaymentEntityRecord(id = "e1", name = "Supplier", currentBalance = 700.0)
    val day = 86_400_000L
    val tIn = PaymentTransactionEntity(id = "t1", dateEpoch = 1_700_000_000_000L, type = "PAYMENT_IN", entityOrExpenseName = "Supplier", entityId = "e1", amount = 300.0)
    val tOut = PaymentTransactionEntity(id = "t2", dateEpoch = 1_700_000_000_000L + day, type = "PAYMENT_OUT", entityOrExpenseName = "Supplier", entityId = "e1", amount = 100.0)
    val m = StatementData.entityLiveBalances(ent, listOf(tOut, tIn))
    assertEquals(800.0, m.getValue("t1"), 0.001) // opening 500, +300 in
    assertEquals(700.0, m.getValue("t2"), 0.001) // -100 out = live balance
  }
}
