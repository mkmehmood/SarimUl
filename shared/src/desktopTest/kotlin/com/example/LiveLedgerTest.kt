package com.example

import com.example.data.local.SaleTransactionEntity
import com.example.data.repository.SarimLinkEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ordinary customers run a live ledger; Rep / Calculator rows keep their link logic. */
class LiveLedgerTest {
  private val day = 1_700_000_000_000L

  private fun sale(
    id: String, total: Double, type: String = "CREDIT", paid: Boolean = false, partial: Double = 0.0,
    rep: String = "Direct", isRep: Boolean = false, calc: String? = null, at: Long = day,
  ) = SaleTransactionEntity(
    id = id, dateEpoch = at, mode = "SALE", customerId = "c", customerName = "Ali", totalValue = total,
    paymentType = type, creditReceived = paid, partialPaymentReceived = partial, repName = rep,
    isRepSale = isRep, usedInCalcId = calc, createdAt = at,
  )

  private fun collection(id: String, amount: Double, at: Long) = SaleTransactionEntity(
    id = id, dateEpoch = at, mode = "COLLECTION", customerId = "c", customerName = "Ali", totalValue = amount,
    amountReceived = amount, paymentType = "COLLECTION", isCollection = true, createdAt = at,
  )

  @Test fun creditSaleAlwaysCountsInFullEvenIfMarkedPaidOrPartlyPaid() {
    assertEquals(1000.0, SarimLinkEngine.debtDelta(sale("a", 1000.0, paid = true)), 0.001)
    assertEquals(1000.0, SarimLinkEngine.debtDelta(sale("b", 1000.0, partial = 400.0)), 0.001)
  }

  @Test fun cashSaleDoesNotMoveTheBalance() {
    assertEquals(0.0, SarimLinkEngine.debtDelta(sale("c", 500.0, type = "CASH", paid = true)), 0.001)
  }

  @Test fun collectionTakesOffItsFullAmount() {
    assertEquals(-400.0, SarimLinkEngine.debtDelta(collection("k", 400.0, day)), 0.001)
  }

  @Test fun runningBalanceIsLiveLikeManualLedgerEntries() {
    val rows = listOf(
      sale("s1", 1000.0, paid = true, at = day),
      collection("k1", 400.0, day + 86_400_000L),
      sale("s2", 250.0, at = day + 2 * 86_400_000L),
    )
    val run = SarimLinkEngine.runningBalances(rows)
    assertEquals(1000.0, run.getValue("s1"), 0.001)
    assertEquals(600.0, run.getValue("k1"), 0.001)
    assertEquals(850.0, run.getValue("s2"), 0.001)
  }

  @Test fun noPaidLinkIsOfferedForOrdinaryCreditSales() {
    assertFalse(SarimLinkEngine.isSettleableSale(sale("a", 100.0)))
  }

  @Test fun repAndCalculatorRowsKeepTheirLinkLogic() {
    // Rep sale settled through the Calculator still counts as paid (0 debt)…
    assertEquals(0.0, SarimLinkEngine.debtDelta(sale("r1", 800.0, paid = true, isRep = true)), 0.001)
    // …as does an admin sale delivered to a Rep once it is reconciled in a Calculator settlement.
    assertEquals(0.0, SarimLinkEngine.debtDelta(sale("r2", 800.0, paid = true, rep = "Zaid", calc = "calc-1")), 0.001)
    assertTrue(SarimLinkEngine.isSettleableSale(sale("r3", 800.0, rep = "Zaid")))
    assertFalse(SarimLinkEngine.isLedgerPlain(sale("r4", 1.0, rep = "Zaid")))
  }
}
