package com.example

import com.example.data.local.JsonCodecs
import com.example.data.local.SaleTransactionEntity
import com.example.data.repository.SarimLinkEngine
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Running balance must behave like a paper ledger (and the web app): every row's balance equals the previous
 * row's balance plus that row's debit minus credit, and the last balance equals the live debt.
 */
class SarimLedgerBalanceTest {

  private val day = 86_400_000L
  private val base = 1_735_689_600_000L

  private fun sale(id: String, dayIndex: Int, value: Double, type: String = "CREDIT", received: Boolean = false) =
    SaleTransactionEntity(
      id = id,
      dateEpoch = base + dayIndex * day,
      mode = "SALE",
      customerId = "c1",
      customerName = "Ali",
      paymentType = type,
      totalValue = value,
      quantityKg = 10.0,
      creditReceived = received,
      createdAt = base + dayIndex * day,
    )

  /** Sale A (4,000) fully paid and sale B (6,000) partly paid by one 5,000 bulk collection. */
  private fun scenario(): Triple<SaleTransactionEntity, SaleTransactionEntity, SaleTransactionEntity> {
    val a = sale("A", 0, 4000.0, received = true).copy(
      collectionAllocsJson = JsonCodecs.encodeCollectionAllocs(listOf(JsonCodecs.CollectionAllocItem("C", 4000.0, true))),
    )
    val b = sale("B", 1, 6000.0).copy(
      partialPaymentReceived = 1000.0,
      collectionAllocsJson = JsonCodecs.encodeCollectionAllocs(listOf(JsonCodecs.CollectionAllocItem("C", 1000.0, false))),
    )
    val c = SaleTransactionEntity(
      id = "C",
      dateEpoch = base + 2 * day,
      mode = "COLLECTION",
      customerId = "c1",
      customerName = "Ali",
      paymentType = "COLLECTION",
      amountReceived = 5000.0,
      collectedAmount = 5000.0,
      totalValue = 0.0,
      isCollection = true,
      createdAt = base + 2 * day,
      allocationsJson = JsonCodecs.encodeAllocations(
        listOf(JsonCodecs.AllocationItem("A", 4000.0, true), JsonCodecs.AllocationItem("B", 1000.0, false)),
      ),
    )
    return Triple(a, b, c)
  }

  @Test
  fun runningBalance_addsEachRowsFullAmountToThePreviousBalance() {
    val (a, b, c) = scenario()
    val bal = SarimLinkEngine.runningBalances(listOf(c, a, b))

    assertEquals(4000.0, bal["A"]!!, 0.001)
    assertEquals(10000.0, bal["B"]!!, 0.001)
    assertEquals(5000.0, bal["C"]!!, 0.001)

    // previous balance + this row's amount (sales add, collections subtract) = this row's balance
    assertEquals(0.0 + SarimLinkEngine.ledgerAmount(a), bal["A"]!!, 0.001)
    assertEquals(bal["A"]!! + SarimLinkEngine.ledgerAmount(b), bal["B"]!!, 0.001)
    assertEquals(bal["B"]!! - SarimLinkEngine.ledgerAmount(c), bal["C"]!!, 0.001)
  }

  @Test
  fun closingBalance_equalsLiveDebt() {
    val (a, b, c) = scenario()
    val rows = listOf(a, b, c)
    val closing = SarimLinkEngine.runningBalances(rows)["C"]!!
    val live = rows.sumOf { SarimLinkEngine.debtDelta(it) }
    assertEquals(live, closing, 0.001)
    assertEquals(5000.0, closing, 0.001)
  }

  @Test
  fun ledgerSplit_showsFullDebitAndCreditSoDebitMinusCreditIsTheBalanceChange() {
    val (a, b, c) = scenario()
    val honor = SarimLinkEngine.allocHonor(listOf(a, b, c))

    val sa = SarimLinkEngine.ledgerSplit(a, a.totalValue, honor = honor)
    assertEquals(4000.0, sa.debit, 0.001)
    assertEquals(0.0, sa.credit, 0.001)

    val sb = SarimLinkEngine.ledgerSplit(b, b.totalValue, honor = honor)
    assertEquals(6000.0, sb.debit, 0.001)
    assertEquals(0.0, sb.credit, 0.001)

    val sc = SarimLinkEngine.ledgerSplit(c, 0.0, honor = honor)
    assertEquals(0.0, sc.debit, 0.001)
    assertEquals(5000.0, sc.credit, 0.001)

    listOf(sa, sb, sc).forEach { assertEquals(it.delta, it.debit - it.credit, 0.001) }
  }

  @Test
  fun cashSale_leavesTheBalanceUnchanged_withEqualDebitAndCredit() {
    val cash = sale("D", 0, 700.0, type = "CASH", received = true)
    val split = SarimLinkEngine.ledgerSplit(cash, cash.totalValue)
    assertEquals(700.0, split.debit, 0.001)
    assertEquals(700.0, split.credit, 0.001)
    assertEquals(0.0, SarimLinkEngine.runningBalances(listOf(cash))["D"]!!, 0.001)
  }

  @Test
  fun collectionWithExpiredCredit_showsCashPlusCreditAsItsAmount() {
    val credit = sale("A", 0, 4000.0)
    val col = SaleTransactionEntity(
      id = "C",
      dateEpoch = base + day,
      mode = "COLLECTION",
      customerId = "c1",
      customerName = "Ali",
      paymentType = "COLLECTION",
      amountReceived = 3000.0,
      collectedAmount = 3000.0,
      totalValue = 3000.0,
      expiredValue = 500.0,
      isCollection = true,
      createdAt = base + day,
    )
    val bal = SarimLinkEngine.runningBalances(listOf(credit, col))
    assertEquals(3500.0, SarimLinkEngine.ledgerAmount(col), 0.001)
    assertEquals(bal["A"]!! - SarimLinkEngine.ledgerAmount(col), bal["C"]!!, 0.001)
    assertEquals(500.0, bal["C"]!!, 0.001)
  }
}
