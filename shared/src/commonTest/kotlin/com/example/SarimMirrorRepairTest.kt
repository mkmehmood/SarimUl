package com.example

import com.example.data.local.*
import com.example.data.remote.InMemoryKvStorePersistence
import com.example.data.remote.UuidSyncRegistry
import com.example.data.repository.SarimLinkEngine
import com.example.data.repository.SarimRepository
import kotlinx.coroutines.runBlocking
import kotlin.test.*

/** One save action = one original record plus at most one ledger copy; stale links are repaired in the app. */
class SarimMirrorRepairTest {

  private val t0 = 1_735_700_000_000L

  private fun sale(id: String, ledgerId: String? = null, deleted: Boolean = false) = SaleTransactionEntity(
    id = id, dateEpoch = t0, mode = "SALE", customerId = "c1", customerName = "Ali",
    ledgerId = ledgerId, isDeleted = deleted,
  )

  private fun pay(id: String, ledgerId: String? = null) = PaymentTransactionEntity(
    id = id, dateEpoch = t0, type = "EXPENSE", entityOrExpenseName = "Fuel", amount = 100.0, ledgerId = ledgerId,
  )

  private fun led(id: String, type: String, source: String, updatedAt: Long = t0, deleted: Boolean = false) = DailyLedgerEntity(
    id = id, dateEpoch = t0, type = "IN", amount = 50.0, sourceType = type, sourceId = source,
    updatedAt = updatedAt, isDeleted = deleted,
  )

  @Test
  fun cleanData_plansNothing() {
    val plan = SarimLinkEngine.planMirrorRepairs(
      sales = listOf(sale("s1", "l1")),
      payments = listOf(pay("p1", "l2")),
      ledger = listOf(led("l1", "SALE", "s1"), led("l2", "PAYMENT", "p1")),
    )
    assertTrue(plan.isEmpty)
  }

  @Test
  fun duplicateCopies_keepsTheOneTheOriginalPointsTo() {
    val plan = SarimLinkEngine.planMirrorRepairs(
      sales = listOf(sale("s1", "l1")),
      payments = emptyList(),
      ledger = listOf(led("l1", "SALE", "s1", updatedAt = t0), led("l9", "SALE", "s1", updatedAt = t0 + 5_000)),
    )
    assertEquals(listOf("l9"), plan.duplicateLedgerIds)
    assertTrue(plan.relinkedSales.isEmpty())
  }

  @Test
  fun duplicateCopies_withBrokenLink_keepsNewestAndRelinks() {
    val plan = SarimLinkEngine.planMirrorRepairs(
      sales = listOf(sale("s1", ledgerId = null)),
      payments = emptyList(),
      ledger = listOf(led("l1", "SALE", "s1", updatedAt = t0), led("l2", "SALE", "s1", updatedAt = t0 + 1)),
      now = t0 + 10,
    )
    assertEquals(listOf("l1"), plan.duplicateLedgerIds)
    assertEquals("l2", plan.relinkedSales.single().ledgerId)
    assertTrue(plan.relinkedSales.single().syncPending)
  }

  @Test
  fun paymentLinkPointingNowhere_isRelinkedToItsLiveCopy() {
    val plan = SarimLinkEngine.planMirrorRepairs(
      sales = emptyList(),
      payments = listOf(pay("p1", ledgerId = "gone")),
      ledger = listOf(led("l2", "PAYMENT", "p1")),
    )
    assertTrue(plan.duplicateLedgerIds.isEmpty())
    assertEquals("l2", plan.relinkedPayments.single().ledgerId)
  }

  @Test
  fun leavesManualCalculatorDeletedAndOrphanCopiesAlone() {
    val plan = SarimLinkEngine.planMirrorRepairs(
      sales = listOf(sale("s1", "l1"), sale("s2", "l5", deleted = true)),
      payments = emptyList(),
      ledger = listOf(
        led("l1", "SALE", "s1"),
        led("m1", "MANUAL", "x"), led("m2", "MANUAL", "x"),
        led("c1", "CALCULATOR", "calc"), led("c2", "CALCULATOR", "calc"),
        led("l5", "SALE", "s2"), led("l6", "SALE", "s2"),
        led("o1", "SALE", "missing"), led("o2", "SALE", "missing"),
        led("old", "SALE", "s1", deleted = true),
      ),
    )
    assertTrue(plan.isEmpty)
  }

  private fun exp(id: String, ledgerId: String?, amount: Double = 100.0) = ExpenseRecordEntity(
    id = id, name = "Fuel", amount = amount, date = "2026-12-20", dateEpoch = t0, ledgerId = ledgerId,
  )

  @Test
  fun secondExpenseCopyOfTheSameSave_isPlannedForRemoval() {
    val payment = pay("p1", "l1").copy(expenseId = "e1")
    val plan = SarimLinkEngine.planMirrorRepairs(
      sales = emptyList(),
      payments = listOf(payment),
      ledger = listOf(led("l1", "PAYMENT", "p1")),
      expenses = listOf(exp("e1", "l1"), exp("e2", "l1"), exp("e3", "l1", amount = 7.0), exp("e4", "other")),
    )
    assertEquals(listOf("e2"), plan.duplicateExpenseIds)
  }

  @Test
  fun repairMirrorLinks_removesExtraCopyWithTombstone_andIsIdempotent() = runBlocking {
    val dao = InMemorySarimDao()
    val repo = SarimRepository(dao, SafeSqliteCacheReader(dao), UuidSyncRegistry(InMemoryKvStorePersistence()))
    dao.upsertSale(sale("s1", "l1"))
    dao.upsertLedgerEntry(led("l1", "SALE", "s1", updatedAt = t0))
    dao.upsertLedgerEntry(led("l9", "SALE", "s1", updatedAt = t0 + 5_000))

    assertEquals(1, repo.repairMirrorLinks(now = t0 + 10_000))
    val live = dao.getAllDailyLedger().filter { !it.isDeleted }
    assertEquals(listOf("l1"), live.map { it.id })
    assertEquals(0, repo.repairMirrorLinks(now = t0 + 20_000))
  }
}
