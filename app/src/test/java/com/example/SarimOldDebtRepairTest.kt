package com.example

import com.example.data.local.SaleTransactionEntity
import com.example.data.repository.SarimLinkEngine
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SarimOldDebtRepairTest {
  private val day = 86_400_000L
  private val base = 1_700_000_000_000L

  private fun credit(id: String, at: Long, value: Double) = SaleTransactionEntity(
    id = id, dateEpoch = at, mode = "SALE", customerId = "c1", customerName = "Ali", totalValue = value, paymentType = "CREDIT",
  )

  private fun oldDebt(id: String, value: Double) = SaleTransactionEntity(
    id = id, dateEpoch = base - 30 * day, mode = "OLD_DEBT", transactionType = "OLD_DEBT", customerId = "c1", customerName = "Ali",
    totalValue = value, paymentType = "CREDIT",
  )

  private fun collection(id: String, at: Long, cash: Double) = SaleTransactionEntity(
    id = id, dateEpoch = at, mode = "COLLECTION", customerId = "c1", customerName = "Ali", totalValue = cash, amountReceived = cash,
    // Same shape saveSaleOrCollection stores: collectedAmount mirrors the cash received and profit equals the unallocated cash.
    collectedAmount = cash, profit = cash,
    paymentType = "COLLECTION",
  )

  @Test
  fun collectionCash_isNeverAppliedToSales() {
    val sales = listOf(
      oldDebt("od", 500.0),
      credit("s1", base, 200.0),
      collection("c", base + day, 400.0),
    )
    val plan = SarimLinkEngine.planLinkRepairs(sales)
    assertTrue(plan.updatedSales.isEmpty())
  }

  @Test
  fun alreadyCorrectRecords_areNotTouched() {
    val plan = SarimLinkEngine.planLinkRepairs(listOf(credit("s1", base, 200.0), oldDebt("od", 500.0)))
    assertTrue(plan.updatedSales.isEmpty())
  }

  @Test
  fun auditDoesNotFlagCollectionWhenDebtRemains() {
    val issues = SarimLinkEngine.auditLinks(listOf(oldDebt("od", 500.0), collection("c", base, 300.0)))
    assertTrue(issues.none { it.kind == "col_unapplied" })
  }
}
