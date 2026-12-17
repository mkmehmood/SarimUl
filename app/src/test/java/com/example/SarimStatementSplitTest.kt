package com.example

import com.example.data.local.SaleTransactionEntity
import com.example.data.repository.SarimLinkEngine
import com.example.util.TxOrder
import com.example.data.local.CustomerEntity
import com.example.data.local.PaymentEntityRecord
import com.example.data.local.PaymentTransactionEntity
import com.example.util.SarimFormat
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
  fun oldDebtIsADebitRow_andPaidPartIsTheOnlyCredit() {
    // Customer owes 1000 old debt (a credit purchase from before the app) and has paid 400 of it.
    val od = SaleTransactionEntity(
      id = "od", dateEpoch = 1_600_000_000_000L, mode = "OLD_DEBT", transactionType = "OLD_DEBT", customerId = "c1",
      customerName = "Ali", totalValue = 1000.0, partialPaymentReceived = 400.0, paymentType = "CREDIT",
    )
    val delta = SarimLinkEngine.debtDelta(od)
    assertEquals(600.0, delta, 0.001) // still owed
    val gross = od.totalValue
    val credit = (gross - delta).coerceAtLeast(0.0)
    assertEquals(1000.0, delta + credit, 0.001) // Debit column = full old debt
    assertEquals(400.0, credit, 0.001) // Credit = only what was paid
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

  @Test
  fun statementFromToSubRange_computesOpeningAndClosingBalancesAccurately() {
    val day = 86_400_000L
    val baseDay = SarimFormat.startOfDay(1_700_000_000_000L)
    val cust = CustomerEntity(name = "Ali", phone = "0300")
    // Old debt dated after day1, sale on day1, sale on day3, collection on day4, sale on day6
    val s1 = credit("s1", 1000.0).copy(dateEpoch = baseDay + day)
    val od = SaleTransactionEntity(
      id = "od1", dateEpoch = baseDay + 2 * day, mode = "OLD_DEBT", transactionType = "OLD_DEBT",
      customerId = "c-Ali", customerName = "Ali", totalValue = 500.0, paymentType = "CREDIT",
    )
    val s2 = credit("s2", 2000.0).copy(dateEpoch = baseDay + 3 * day)
    val col = SaleTransactionEntity(
      id = "col1", dateEpoch = baseDay + 4 * day, mode = "COLLECTION", isCollection = true,
      customerId = "c-Ali", customerName = "Ali", totalValue = 800.0, amountReceived = 800.0,
      collectedAmount = 800.0, paymentType = "COLLECTION",
    )
    val s3 = credit("s3", 1500.0).copy(dateEpoch = baseDay + 6 * day)
    val all = listOf(s1, od, s2, col, s3)

    // Statement for [day2 .. day4] should open at 1000 (s1), include od (+500), s2 (+2000), col (-800), and close at 2700 (not double-counting od)
    val spec = StatementData.salesStatement(
      kind = StatementKind.CUSTOMER,
      customer = cust,
      allSales = all,
      from = baseDay + 2 * day + 12 * 3_600_000L, // noon timestamp inside day2 must still include day2!
      to = baseDay + 4 * day + 8 * 3_600_000L,    // morning timestamp inside day4 must still include day4!
      hide = false,
    )
    assertEquals("Prior", spec.lines.first().date)
    assertEquals("1,000", spec.lines.first().balance)
    assertEquals(4, spec.lines.size) // Opening + od + s2 + col
    assertEquals("2,700", spec.lines.last().balance.replace(",", "").let { if (it == "2700") "2,700" else spec.lines.last().balance })
    assertEquals(2700.0, spec.lines.last().balance.replace(",", "").toDouble(), 0.01)

    // Entity statement for day2 only when t1 is day1 and t2 is day2: opening 800, closing 700
    val ent = PaymentEntityRecord(id = "e1", name = "Supplier", currentBalance = 700.0)
    val tIn = PaymentTransactionEntity(id = "t1", dateEpoch = baseDay + day + 12 * 3_600_000L, type = "PAYMENT_IN", entityOrExpenseName = "Supplier", entityId = "e1", amount = 300.0)
    val tOut = PaymentTransactionEntity(id = "t2", dateEpoch = baseDay + 2 * day + 10 * 3_600_000L, type = "PAYMENT_OUT", entityOrExpenseName = "Supplier", entityId = "e1", amount = 100.0)
    val entSpec = StatementData.entityStatement(ent, listOf(tIn, tOut), baseDay + 2 * day, baseDay + 2 * day, false)
    assertEquals(SarimFormat.formatDate(baseDay + 2 * day), entSpec.rangeLabel)
    assertEquals("800", entSpec.lines.first().balance)
    assertEquals("700", entSpec.lines.last().balance)
  }
}
