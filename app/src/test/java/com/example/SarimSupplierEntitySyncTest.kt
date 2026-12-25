package com.example

import com.example.data.local.*
import com.example.data.model.SarimUuid
import com.example.data.remote.sync.InMemoryKvStorePersistence
import com.example.data.remote.firestore.SarimFirestoreSchema
import com.example.data.remote.sync.UuidSyncRegistry
import com.example.data.repository.SarimLinkEngine
import com.example.data.repository.SarimRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.example.data.local.codec.*

/** A supplier named on a material / lot always has a payee entity. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SarimSupplierEntitySyncTest {

  private lateinit var dao: InMemorySarimDao
  private lateinit var repo: SarimRepository

  @Before
  fun setUp() {
    dao = InMemorySarimDao()
    repo = SarimRepository(dao, SafeSqliteCacheReader(dao), UuidSyncRegistry(InMemoryKvStorePersistence()))
  }

  @Test
  fun missingSupplierEntity_isCreatedWithStoredId_andMarkedSupplier() = runBlocking {
    val supId = SarimUuid.generateUUID(SarimUuid.PREFIX_SUPP)
    dao.upsertRawMaterial(RawMaterialEntity(name = "Flour", supplierId = supId, supplierName = "Ali Traders", pendingSupplierAmount = 500.0))

    repo.syncSuppliersToEntities()

    val ent = dao.getAllPaymentEntities().single()
    assertEquals(supId, ent.id)
    assertEquals("Ali Traders", ent.name)
    assertEquals("payee", ent.type)
    assertTrue(ent.isSupplier)
    assertEquals(500.0, ent.currentBalance, 0.001)
  }

  @Test
  fun entityFoundByName_repointsMaterialAndLotToExistingId() = runBlocking {
    val existing = PaymentEntityRecord(name = "Ali Traders", type = "payee", isSupplier = true)
    dao.upsertPaymentEntity(existing)
    val staleId = SarimUuid.generateUUID(SarimUuid.PREFIX_SUPP)
    dao.upsertRawMaterial(RawMaterialEntity(name = "Flour", supplierId = staleId, supplierName = "Ali Traders"))
    dao.upsertPurchase(RawMaterialPurchaseEntity(
      materialId = "m1", materialName = "Flour", dateEpoch = 1L, unitName = "bag", unitsBought = 1.0,
      weightPerUnitKg = 1.0, costPerUnit = 10.0, totalKg = 1.0, totalAmount = 10.0,
      supplierId = staleId, supplierName = "Ali Traders",
    ))

    repo.syncSuppliersToEntities()

    assertEquals(1, dao.getAllPaymentEntities().size)
    assertEquals(existing.id, dao.getAllRawMaterials().single().supplierId)
    assertEquals(existing.id, dao.getAllPurchases().single().supplierId)
  }

  @Test
  fun isIdempotent_andIgnoresMaterialsWithoutSupplier() = runBlocking {
    dao.upsertRawMaterial(RawMaterialEntity(name = "Sugar"))
    dao.upsertRawMaterial(RawMaterialEntity(name = "Flour", supplierName = "Ali Traders"))

    repo.syncSuppliersToEntities()
    repo.syncSuppliersToEntities()

    assertEquals(1, dao.getAllPaymentEntities().size)
  }

  @Test
  fun supplierEntitySyncMap_carriesRawMaterialsCategory() {
    val sup = PaymentEntityRecord(name = "Ali", isSupplier = true)
    val plain = PaymentEntityRecord(name = "Bob", isSupplier = false)
    assertEquals("raw_materials", SarimFirestoreSchema.entityToMap(sup)["supplierCategory"])
    assertNull(SarimFirestoreSchema.entityToMap(plain)["supplierCategory"])
  }

  @Test
  fun gapDetector_isEmptyWhenConsistent_andFlagsMissingAndRepoint() {
    val ent = PaymentEntityRecord(name = "Ali Traders", type = "payee", isSupplier = true)
    val ok = RawMaterialEntity(name = "Flour", supplierId = ent.id, supplierName = "Ali Traders")
    val noSupplier = RawMaterialEntity(name = "Sugar")
    assertTrue(SarimLinkEngine.supplierEntityGaps(listOf(ok, noSupplier), emptyList(), listOf(ent)).isEmpty())

    val missing = RawMaterialEntity(name = "Salt", supplierName = "Nobody Ltd")
    assertEquals(1, SarimLinkEngine.supplierEntityGaps(listOf(missing), emptyList(), listOf(ent)).size)

    val stale = RawMaterialEntity(name = "Oil", supplierId = SarimUuid.generateUUID(SarimUuid.PREFIX_SUPP), supplierName = "Ali Traders")
    val gaps = SarimLinkEngine.supplierEntityGaps(listOf(stale), emptyList(), listOf(ent))
    assertEquals(setOf("repoint:material:${stale.id}"), gaps)

    // After the repository repair the detector reports nothing, so the ViewModel observer goes idle.
    runBlocking {
      dao.upsertPaymentEntity(ent)
      dao.upsertRawMaterial(stale)
      repo.syncSuppliersToEntities()
      assertTrue(
        SarimLinkEngine.supplierEntityGaps(dao.getAllRawMaterials(), dao.getAllPurchases(), dao.getAllPaymentEntities()).isEmpty(),
      )
    }
  }
}
