package com.example

import com.example.data.local.*
import com.example.data.remote.sync.InMemoryKvStorePersistence
import com.example.data.remote.firestore.SarimFirestorePullMappers
import com.example.data.remote.firestore.SarimFirestoreSchema
import com.example.data.remote.sync.UuidSyncRegistry
import com.example.data.repository.SarimRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.example.data.local.codec.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SarimRawMaterialDistributionTest {
  private lateinit var dao: InMemorySarimDao
  private lateinit var repo: SarimRepository
  private val day = 1_700_000_000_000L

  @Before
  fun setUp() {
    dao = InMemorySarimDao()
    repo = SarimRepository(dao, SafeSqliteCacheReader(dao), UuidSyncRegistry(InMemoryKvStorePersistence()))
  }

  private suspend fun seedLeaf(): RawMaterialEntity {
    // 10 bags x 10 kg = 100 kg @ 1000/bag
    repo.saveRawMaterialPurchase("Leaf", day, "bag", 10.0, 10.0, 1000.0, "NONE", null, "", "")
    return dao.getAllRawMaterials().first { !it.isDeleted && it.name == "Leaf" }
  }

  private suspend fun distribute(
    mat: RawMaterialEntity,
    units: Double,
    price: Double,
    mode: String = "NONE",
    buyerId: String? = null,
    newName: String = "",
    editingId: String? = null,
  ) = repo.saveRawMaterialDistribution(
    editingId = editingId, materialId = mat.id, dateEpoch = day, dateStr = "2023-11-14",
    unitName = "bag", unitsSold = units, weightPerUnitKg = 10.0, pricePerUnit = price,
    buyerMode = mode, existingBuyerId = buyerId, newBuyerName = newName, newBuyerPhone = "",
  )

  @Test
  fun cashDistributionReducesStockAndBooksNoReceivable() = runBlocking {
    val mat = seedLeaf()
    distribute(mat, 3.0, 1500.0)
    assertEquals(70.0, dao.getAllRawMaterials().first { it.id == mat.id }.stockKg, 0.001)
    val d = dao.getAllDistributions().single()
    assertEquals("NONE", d.buyerMode)
    assertEquals(4500.0, d.totalAmount, 0.001)
  }

  @Test
  fun newBuyerCreatesPayorWithReceivableThenDeleteReversesEverything() = runBlocking {
    val mat = seedLeaf()
    distribute(mat, 2.0, 1500.0, mode = "NEW", newName = "Buyer One")
    val buyer = dao.getAllPaymentEntities().first { it.name == "Buyer One" }
    assertEquals("payor", buyer.type)
    assertEquals(-3000.0, buyer.currentBalance, 0.001)
    assertEquals(80.0, dao.getAllRawMaterials().first { it.id == mat.id }.stockKg, 0.001)

    repo.deleteRawMaterialDistribution(dao.getAllDistributions().single().id)
    assertEquals(100.0, dao.getAllRawMaterials().first { it.id == mat.id }.stockKg, 0.001)
    assertEquals(0.0, dao.getAllPaymentEntities().first { it.id == buyer.id }.currentBalance, 0.001)
    assertTrue(dao.getAllDistributions().single().isDeleted)
  }

  @Test
  fun editReversesOldEffectBeforeApplyingNew() = runBlocking {
    val mat = seedLeaf()
    distribute(mat, 2.0, 1000.0, mode = "NEW", newName = "Buyer Two")
    val buyer = dao.getAllPaymentEntities().first { it.name == "Buyer Two" }
    val dist = dao.getAllDistributions().single()
    distribute(mat, 5.0, 1000.0, mode = "EXISTING", buyerId = buyer.id, editingId = dist.id)
    assertEquals(50.0, dao.getAllRawMaterials().first { it.id == mat.id }.stockKg, 0.001)
    assertEquals(-5000.0, dao.getAllPaymentEntities().first { it.id == buyer.id }.currentBalance, 0.001)
    assertEquals(1, dao.getAllDistributions().count { !it.isDeleted })
  }

  @Test
  fun cannotDistributeMoreThanInStock() = runBlocking {
    val mat = seedLeaf()
    assertThrows(IllegalStateException::class.java) { runBlocking { distribute(mat, 11.0, 1000.0) } }
    assertEquals(100.0, dao.getAllRawMaterials().first { it.id == mat.id }.stockKg, 0.001)
    assertTrue(dao.getAllDistributions().isEmpty())
  }

  @Test
  fun distributionRoundTripsThroughCloudMapAndIsMarkedPendingSync() = runBlocking {
    val mat = seedLeaf()
    distribute(mat, 2.0, 1500.0, mode = "NEW", newName = "Buyer Three")
    val saved = dao.getAllDistributions().single()
    assertTrue(saved.syncPending)
    val back = SarimFirestorePullMappers.mapToDistribution(saved.id, SarimFirestoreSchema.distributionToMap(saved))!!
    assertEquals(saved.materialId, back.materialId)
    assertEquals(saved.totalKg, back.totalKg, 0.0001)
    assertEquals(saved.totalAmount, back.totalAmount, 0.0001)
    assertEquals(saved.buyerId, back.buyerId)
    assertEquals(saved.dateEpoch, back.dateEpoch)
    assertEquals("vendor_distributions", SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS)
    assertTrue(SarimFirestoreSchema.isGatedCollection(SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS))
  }

  @Test
  fun buyerDistributionWritesCreditSaleRowInBuyerLedgerAndFollowsEditAndDelete() = runBlocking {
    val mat = seedLeaf()
    distribute(mat, 2.0, 1500.0, mode = "NEW", newName = "Ledger Buyer")
    val buyer = dao.getAllPaymentEntities().first { it.name == "Ledger Buyer" }
    val dist = dao.getAllDistributions().single()

    val row = dao.getAllPaymentTransactions().single { !it.isDeleted && it.isMaterialSale }
    assertEquals(buyer.id, row.entityId)
    assertEquals(3000.0, row.amount, 0.001)
    assertEquals("PAYMENT_OUT", row.type)
    assertEquals(dist.id, row.materialId)
    // Balance and the ledger row agree (receivable = -3000) and it is not a supplier payable.
    assertEquals(-3000.0, buyer.currentBalance, 0.001)
    assertTrue(!row.isPayable)

    distribute(mat, 4.0, 1500.0, mode = "EXISTING", buyerId = buyer.id, editingId = dist.id)
    val edited = dao.getAllPaymentTransactions().filter { !it.isDeleted && it.isMaterialSale }
    assertEquals(1, edited.size)
    assertEquals(row.id, edited.single().id)
    assertEquals(6000.0, edited.single().amount, 0.001)

    repo.deleteRawMaterialDistribution(dist.id)
    assertTrue(dao.getAllPaymentTransactions().none { !it.isDeleted && it.isMaterialSale })
  }

  @Test
  fun deletingTheCreditSaleRowFromTheLedgerReversesStockAndReceivable() = runBlocking {
    val mat = seedLeaf()
    distribute(mat, 2.0, 1500.0, mode = "NEW", newName = "Row Buyer")
    val buyer = dao.getAllPaymentEntities().first { it.name == "Row Buyer" }
    val row = dao.getAllPaymentTransactions().single { !it.isDeleted && it.isMaterialSale }
    assertTrue(row.description.startsWith("Material sale: Leaf · "))
    assertEquals(null, com.example.data.repository.SarimLinkEngine.getPaymentTxDeleteBlockReason(
      row, dao.getAllPaymentTransactions(), emptyList(), emptyList(), emptyList()))

    repo.deletePaymentTransaction(row.id)

    assertEquals(100.0, dao.getAllRawMaterials().first { it.id == mat.id }.stockKg, 0.001)
    assertEquals(0.0, dao.getAllPaymentEntities().first { it.id == buyer.id }.currentBalance, 0.001)
    assertTrue(dao.getAllDistributions().none { !it.isDeleted })
    assertTrue(dao.getAllPaymentTransactions().none { !it.isDeleted && it.isMaterialSale })
  }

  @Test
  fun cashDistributionWritesNoLedgerRow() = runBlocking {
    val mat = seedLeaf()
    distribute(mat, 1.0, 1500.0)
    assertTrue(dao.getAllPaymentTransactions().none { it.isMaterialSale })
  }

  @Test
  fun distributionRejectsTheSameBadInputsPurchaseDoes() = runBlocking {
    val mat = seedLeaf()
    val future = System.currentTimeMillis() + 3L * 24 * 60 * 60 * 1000
    assertThrows(IllegalStateException::class.java) {
      runBlocking {
        repo.saveRawMaterialDistribution(null, mat.id, future, "2099-01-01", "bag", 1.0, 10.0, 100.0, "NONE", null, "", "")
      }
    }
    assertThrows(IllegalStateException::class.java) { runBlocking { distribute(mat, Double.NaN, 100.0) } }
    assertThrows(IllegalStateException::class.java) { runBlocking { distribute(mat, 1.0, -5.0) } }
    assertTrue(dao.getAllDistributions().isEmpty())
    assertEquals(100.0, dao.getAllRawMaterials().first { it.id == mat.id }.stockKg, 0.001)
  }

  @Test
  fun newBuyerNameDuplicateCheckIgnoresCaseAndExtraSpaces() = runBlocking {
    val mat = seedLeaf()
    distribute(mat, 1.0, 100.0, mode = "NEW", newName = "Ali  Traders")
    assertThrows(IllegalStateException::class.java) {
      runBlocking { distribute(mat, 1.0, 100.0, mode = "NEW", newName = "ali traders") }
    }
    assertEquals(1, dao.getAllDistributions().count { !it.isDeleted })
  }

  @Test
  fun materialWithLiveDistributionsCannotBeDeletedUntilTheyAreReversed() = runBlocking {
    val mat = seedLeaf()
    distribute(mat, 2.0, 1500.0, mode = "NEW", newName = "Buyer Four")
    assertThrows(IllegalStateException::class.java) { runBlocking { repo.deleteRawMaterial(mat.id) } }
    assertTrue(!dao.getAllRawMaterials().first { it.id == mat.id }.isDeleted)

    repo.deleteRawMaterialDistribution(dao.getAllDistributions().single().id)
    repo.deleteRawMaterial(mat.id)
    assertTrue(dao.getAllRawMaterials().first { it.id == mat.id }.isDeleted)
  }

  @Test
  fun deletedSaleLedgerRowIsNotCountedAsWaitingToUpload() = runBlocking {
    val mat = seedLeaf()
    distribute(mat, 2.0, 1500.0, mode = "NEW", newName = "Pending Buyer")
    repo.deleteRawMaterialDistribution(dao.getAllDistributions().single().id)
    assertEquals(0, dao.getPaymentTransactionCounts().pendingCount)
  }
}
