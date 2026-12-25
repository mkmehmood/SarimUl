package com.example

import com.example.data.local.PaymentEntityRecord
import com.example.viewmodel.SarimMetricsEngine
import com.example.data.remote.sync.InMemoryKvStorePersistence
import com.example.data.remote.sync.UuidSyncRegistry
import com.example.data.local.codec.SafeSqliteCacheReader
import com.example.data.repository.SarimRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Unified Records tiles must be the exact sum of the balances shown in the rows (opening balances included). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SarimUnifiedTilesMatchRowsTest {
  private fun ent(id: String, bal: Double, sup: Boolean = false) =
    PaymentEntityRecord(id = id, name = id.uppercase(), currentBalance = bal, isSupplier = sup)

  @Test
  fun tilesEqualSumOfRowBalances() {
    val rows = listOf(
      ent("asghar", 1_600_000.0), ent("mulvi", 1_500_000.0), ent("barkat", 802_350.0), ent("umer", 800_000.0),
      ent("farman", 413_120.0, sup = true), ent("awaal", 400_000.0, sup = true), ent("haji", 131_400.0, sup = true),
      ent("noman", 53_380.0), ent("advance", -25_000.0),
    )
    val supIds = rows.filter { it.isSupplier }.map { it.id }.toSet()
    val (sup, ent, rec) = SarimMetricsEngine.unifiedTileTotals(rows, supIds)
    assertEquals(944_520.0, sup, 0.01)
    assertEquals(4_755_730.0, ent, 0.01)
    assertEquals(25_000.0, rec, 0.01)
    // payables - receivables == sum of signed row balances (the Net Balance tile)
    assertEquals(rows.sumOf { it.currentBalance }, sup + ent - rec, 0.01)
  }

  @Test
  fun deletedAndExpenseEntitiesAreIgnored() {
    val rows = listOf(ent("a", 100.0), ent("b", 50.0).copy(isDeleted = true), ent("c", 70.0).copy(isExpenseEntity = true))
    val (sup, ent, rec) = SarimMetricsEngine.unifiedTileTotals(rows, emptySet())
    assertEquals(0.0, sup, 0.001); assertEquals(100.0, ent, 0.001); assertEquals(0.0, rec, 0.001)
  }

  @Test
  fun editingOpeningBalance_storesTheLiveBalanceEvenWhenStoredOneWasStale() = runBlocking {
    val dao = InMemorySarimDao()
    val repo = SarimRepository(dao, SafeSqliteCacheReader(dao), UuidSyncRegistry(InMemoryKvStorePersistence()))
    val e = repo.savePaymentEntity(null, "Asghar Ali", "", "", "", "CREDIT", 1_000_000.0, "")
    // Simulate drift: the stored balance no longer matches opening + transactions.
    dao.upsertPaymentEntity(dao.getAllPaymentEntities().first { it.id == e.id }.copy(currentBalance = 123.0))
    val edited = repo.savePaymentEntity(e.id, "Asghar Ali", "", "", "", "CREDIT", 1_600_000.0, "")
    assertEquals(1_600_000.0, edited.currentBalance, 0.01)
    val flipped = repo.savePaymentEntity(e.id, "Asghar Ali", "", "", "", "DEBIT", 50_000.0, "")
    assertEquals(-50_000.0, flipped.currentBalance, 0.01)
  }
}
