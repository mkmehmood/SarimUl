package com.example

import com.example.data.local.PaymentEntityRecord
import com.example.data.local.PaymentTransactionEntity
import com.example.data.repository.SarimLinkEngine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The entity's old balance shows as the first history row but is never counted as a payment. */
class SarimEntityOpeningRowTest {
  private val day = 1_700_000_000_000L

  private fun entity(type: String, amount: Double) = PaymentEntityRecord(
    id = "ent-1", name = "ALI", openingType = type, openingAmount = amount, createdAt = day,
  )

  private val payIn = PaymentTransactionEntity(
    id = "p1", dateEpoch = day, type = "PAYMENT_IN", entityOrExpenseName = "ALI", entityId = "ent-1", amount = 500.0,
  )

  @Test
  fun openingRowIsOptInAndComesFirst() {
    val e = entity("CREDIT", 100.0)
    val plain = SarimLinkEngine.entityLedgerTransactions(payments = listOf(payIn), entity = e)
    assertEquals(1, plain.size)
    val withRow = SarimLinkEngine.entityLedgerTransactions(payments = listOf(payIn), entity = e, includeOpeningRow = true)
    assertEquals(2, withRow.size)
    val row = withRow.single { SarimLinkEngine.isOpeningRow(it) }
    assertEquals(100.0, row.amount, 0.001)
    assertTrue(row.createdAt < payIn.createdAt)
  }

  @Test
  fun noOpeningRowWhenThereIsNoOldBalance() {
    val rows = SarimLinkEngine.entityLedgerTransactions(
      payments = listOf(payIn), entity = entity("CREDIT", 0.0), includeOpeningRow = true,
    )
    assertEquals(1, rows.size)
  }

  @Test
  fun openingRowNeverChangesTheLiveBalance() {
    val e = entity("DEBIT", 100.0)
    val live = SarimLinkEngine.withLiveEntityBalances(listOf(e), emptyList(), emptyList(), listOf(payIn)).single()
    assertEquals(-100.0 + 500.0, live.currentBalance, 0.001)
  }

  @Test
  fun savedOpeningRowIsShownOnceAndNeverCounted() {
    val e = entity("CREDIT", 100.0)
    val saved = PaymentTransactionEntity(
      id = "pay-open", dateEpoch = day, type = SarimLinkEngine.OPENING_ROW_TYPE, entityOrExpenseName = "ALI",
      entityId = "ent-1", amount = 100.0, createdAt = day,
    )
    val rows = SarimLinkEngine.entityLedgerTransactions(payments = listOf(saved, payIn), entity = e, includeOpeningRow = true)
    assertEquals(1, rows.count { SarimLinkEngine.isOpeningRow(it) })
    val live = SarimLinkEngine.withLiveEntityBalances(listOf(e), emptyList(), emptyList(), listOf(saved, payIn)).single()
    assertEquals(600.0, live.currentBalance, 0.001)
  }
}
