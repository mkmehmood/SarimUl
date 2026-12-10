package com.example

import com.example.data.local.SaleTransactionEntity
import com.example.data.repository.SarimLinkEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Balance-only sales: collections only lower a balance and a credit sale is paid exclusively through Calculator
 * reconciliation, so only sales tied to a rep carry a paid / pending status.
 */
class SarimBalanceOnlyStatusTest {

  private val day = 1_735_689_600_000L

  private fun sale(
    mode: String = "SALE",
    paymentType: String = "CREDIT",
    isRepSale: Boolean = false,
    repName: String = "",
  ) = SaleTransactionEntity(
    id = "t1", dateEpoch = day, mode = mode, customerId = "c1", customerName = "Ali",
    paymentType = paymentType, isRepSale = isRepSale, repName = repName, createdAt = day,
  )

  @Test
  fun plain_sales_collections_and_money_out_show_no_status() {
    assertNull(SarimLinkEngine.calcLinkStatus(sale()))
    assertNull(SarimLinkEngine.calcLinkStatus(sale(paymentType = "CASH")))
    assertNull(SarimLinkEngine.calcLinkStatus(sale(mode = "COLLECTION", paymentType = "COLLECTION")))
    assertNull(SarimLinkEngine.calcLinkStatus(sale(mode = "MONEY_OUT", paymentType = "MONEY_OUT")))
    assertFalse(SarimLinkEngine.isAwaitingCalc(sale()))
  }

  @Test
  fun a_legacy_paid_flag_or_partial_payment_on_a_plain_sale_is_not_shown() {
    val legacy = sale().copy(creditReceived = true, partialPaymentReceived = 500.0)
    assertNull(SarimLinkEngine.calcLinkStatus(legacy))
    assertFalse(SarimLinkEngine.carriesCalcStatus(legacy))
  }

  @Test
  fun admin_sale_linked_to_a_rep_is_rep_linked_until_the_calculator_pays_it() {
    val linked = sale(repName = "Ali")
    assertEquals("REP LINKED", SarimLinkEngine.calcLinkStatus(linked))
    assertTrue(SarimLinkEngine.isAwaitingCalc(linked))
    assertEquals("PAID", SarimLinkEngine.calcLinkStatus(linked.copy(usedInCalcId = "calc1", creditReceived = true)))
    assertFalse(SarimLinkEngine.isAwaitingCalc(linked.copy(usedInCalcId = "calc1", creditReceived = true)))
    assertEquals("PAID", SarimLinkEngine.calcLinkStatus(linked, viaCalc = true))
  }

  @Test
  fun direct_none_and_admin_rep_names_are_not_rep_links() {
    listOf("Direct", "direct", "NONE", "ADMIN", "  ").forEach { name ->
      assertNull(name, SarimLinkEngine.calcLinkStatus(sale(repName = name)))
    }
  }

  @Test
  fun rep_credit_sales_are_pending_until_reconciled_and_rep_cash_sales_show_nothing() {
    val repCredit = sale(isRepSale = true, repName = "Ali")
    assertEquals("PENDING", SarimLinkEngine.calcLinkStatus(repCredit))
    assertTrue(SarimLinkEngine.isAwaitingCalc(repCredit))
    assertEquals("PAID", SarimLinkEngine.calcLinkStatus(repCredit, viaCalc = true))
    assertFalse(SarimLinkEngine.isAwaitingCalc(repCredit, viaCalc = true))
    assertNull(SarimLinkEngine.calcLinkStatus(repCredit.copy(paymentType = "CASH")))
    assertNull(SarimLinkEngine.calcLinkStatus(repCredit.copy(mode = "COLLECTION", paymentType = "COLLECTION")))
  }

  @Test
  fun a_deleted_linked_sale_is_balance_only() {
    assertNull(SarimLinkEngine.calcLinkStatus(sale(repName = "Ali").copy(isDeleted = true)))
  }

  @Test
  fun every_ordinary_credit_sale_keeps_the_hatch_and_a_calculator_paid_one_loses_it() {
    assertTrue(SarimLinkEngine.showsCreditHatch(sale()))
    assertTrue(SarimLinkEngine.showsCreditHatch(sale().copy(creditReceived = true, partialPaymentReceived = 500.0)))
    assertFalse(SarimLinkEngine.showsCreditHatch(sale(paymentType = "CASH")))
    assertFalse(SarimLinkEngine.showsCreditHatch(sale(mode = "COLLECTION", paymentType = "COLLECTION")))
    assertFalse(SarimLinkEngine.showsCreditHatch(sale().copy(isMerged = true)))
    val linked = sale(repName = "Ali")
    assertTrue(SarimLinkEngine.showsCreditHatch(linked))
    assertFalse(SarimLinkEngine.showsCreditHatch(linked, viaCalc = true))
    assertFalse(SarimLinkEngine.showsCreditHatch(linked.copy(usedInCalcId = "c1", creditReceived = true)))
  }
}
