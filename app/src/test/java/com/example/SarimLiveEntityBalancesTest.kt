package com.example

import com.example.data.local.PaymentEntityRecord
import com.example.data.local.PaymentTransactionEntity
import com.example.data.local.RawMaterialPurchaseEntity
import com.example.data.repository.SarimLinkEngine
import com.example.util.SarimFormat
import org.junit.Assert.assertEquals
import org.junit.Test

/** Web parity: entity balances are derived live (never read from the stored `currentBalance`). */
class SarimLiveEntityBalancesTest {
  private val day = 1_700_000_000_000L

  private fun lot(id: String, supplier: String, payable: Double) = RawMaterialPurchaseEntity(
    id = id, materialId = "mat-1", materialName = "TOBACCO", dateEpoch = day, unitName = "bag", unitsBought = 1.0,
    weightPerUnitKg = 1.0, costPerUnit = payable, totalKg = 1.0, totalAmount = payable,
    supplierId = supplier, paymentStatus = "pending", totalPayable = payable,
  )

  private fun invoice(id: String, supplier: String, amount: Double, lotId: String) = PaymentTransactionEntity(
    id = id, dateEpoch = day, type = "PAYMENT_IN", entityOrExpenseName = "FARMAN", entityId = supplier, amount = amount,
    isPayable = true, materialId = lotId, materialIdsJson = "[\"$lotId\"]",
  )

  @Test
  fun supplierWithPendingInvoicesIsPayableEvenWhenStoredBalanceIsZero() {
    val farman = PaymentEntityRecord(id = "ent-f", name = "FARMAN", currentBalance = 0.0)
    val lots = listOf(lot("lot-1", "ent-f", 300_000.0), lot("lot-2", "ent-f", 50_000.0))
    val txs = listOf(invoice("p1", "ent-f", 300_000.0, "lot-1"), invoice("p2", "ent-f", 50_000.0, "lot-2"))
    val live = SarimLinkEngine.withLiveEntityBalances(listOf(farman), emptyList(), lots, txs).single()
    assertEquals(350_000.0, live.currentBalance, 0.001)
  }

  @Test
  fun staleStoredPayableIsReplacedByTheLiveFigure() {
    val mumtaz = PaymentEntityRecord(id = "ent-m", name = "MUMTAZ", currentBalance = 420_000.0)
    val live = SarimLinkEngine.withLiveEntityBalances(listOf(mumtaz), emptyList(), emptyList(), emptyList()).single()
    assertEquals(0.0, live.currentBalance, 0.001)
  }

  @Test
  fun plainEntityIsOpeningPlusInMinusOut() {
    val e = PaymentEntityRecord(id = "ent-p", name = "P", openingType = "CREDIT", openingAmount = 100.0)
    val txs = listOf(
      PaymentTransactionEntity(id = "a", dateEpoch = day, type = "PAYMENT_IN", entityOrExpenseName = "P", entityId = "ent-p", amount = 500.0),
      PaymentTransactionEntity(id = "b", dateEpoch = day, type = "PAYMENT_OUT", entityOrExpenseName = "P", entityId = "ent-p", amount = 200.0),
    )
    assertEquals(400.0, SarimLinkEngine.withLiveEntityBalances(listOf(e), emptyList(), emptyList(), txs).single().currentBalance, 0.001)
  }

  @Test
  fun rupeeFormatHasNoSignsAndUsesPakistaniGrouping() {
    assertEquals("Rs 3,00,000", SarimFormat.formatSignedRs(300_000.0, true))
    assertEquals("Rs 50,000", SarimFormat.formatSignedRs(50_000.0, false))
    assertEquals("Rs 1,50,399", SarimFormat.formatRs(150_399.0))
    assertEquals("Rs 1,50,000", SarimFormat.formatRs(150_000.0, showSymbol = false))
  }
}
