package com.example

import com.example.data.local.SaleTransactionEntity
import com.example.data.repository.SarimLinkEngine
import com.example.util.SarimFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Web parity: `input-guards.js::phoneIssue` and `finance.js::periodQuantity` (the "kg sold" shown on customer and
 * rep ledger month headers, net of returned and expired goods).
 */
class SarimWebParityQuantityAndPhoneTest {

  private val base = 1_735_689_600_000L

  private fun row(id: String, mode: String, paymentType: String, quantityKg: Double = 0.0) =
    SaleTransactionEntity(
      id = id,
      dateEpoch = base,
      mode = mode,
      customerId = "c1",
      customerName = "Ali",
      paymentType = paymentType,
      quantityKg = quantityKg,
      createdAt = base,
    )

  @Test
  fun phone_accepts_what_the_web_accepts() {
    assertTrue(SarimFormat.isValidPhone("0300-1234567"))
    assertTrue(SarimFormat.isValidPhone("0300 1234567"))
    assertTrue(SarimFormat.isValidPhone("(0300) 1234567"))
    assertTrue(SarimFormat.isValidPhone("+92 (300) 123-4567"))
    assertTrue(SarimFormat.isValidPhone("  03001234567  "))
  }

  @Test
  fun phone_rejects_what_the_web_rejects() {
    assertFalse(SarimFormat.isValidPhone(""))
    assertFalse(SarimFormat.isValidPhone("+"))
    assertFalse(SarimFormat.isValidPhone("abc1234567"))
    assertFalse(SarimFormat.isValidPhone("123456")) // 6 digits
    assertFalse(SarimFormat.isValidPhone("1234567890123456")) // 16 digits
    assertFalse(SarimFormat.isValidPhone("++923001234567"))
    assertFalse(SarimFormat.isValidPhone("92+3001234567")) // "+" only allowed first
  }

  @Test
  fun sale_counts_its_full_quantity() {
    assertEquals(100.0, SarimLinkEngine.periodQuantity(listOf(row("s", "SALE", "CASH", 100.0))), 0.001)
  }

  @Test
  fun expired_goods_on_a_collection_and_rep_returns_are_taken_off() {
    val sale = row("s", "SALE", "CASH", 100.0)
    val collection = row("c", "COLLECTION", "COLLECTION").copy(isCollection = true, expiredQtyKg = 10.0)
    val repReturn = row("r", "SALE", "REP_RETURN").copy(isRepReturn = true, returnedQtyKg = 5.0, expiredQtyKg = 2.0)
    assertEquals(90.0, SarimLinkEngine.periodQuantity(listOf(sale, collection)), 0.001)
    assertEquals(83.0, SarimLinkEngine.periodQuantity(listOf(sale, collection, repReturn)), 0.001)
  }

  @Test
  fun opening_rows_and_money_out_do_not_count() {
    val sale = row("s", "SALE", "CASH", 40.0)
    val merged = row("m", "SALE", "CREDIT", 50.0).copy(isMerged = true)
    val oldDebt = row("o", "SALE", "CREDIT", 30.0).copy(transactionType = "OLD_DEBT")
    val moneyOut = row("x", "MONEY_OUT", "MONEY_OUT", 7.0).copy(isMoneyOut = true)
    assertEquals(40.0, SarimLinkEngine.periodQuantity(listOf(sale, merged, oldDebt, moneyOut)), 0.001)
  }

  @Test
  fun deleted_rows_are_skipped_and_the_total_never_goes_negative() {
    val deleted = row("d", "SALE", "CASH", 25.0).copy(isDeleted = true)
    val collection = row("c", "COLLECTION", "COLLECTION").copy(isCollection = true, expiredQtyKg = 10.0)
    assertEquals(0.0, SarimLinkEngine.periodQuantity(listOf(deleted, collection)), 0.001)
  }
}
