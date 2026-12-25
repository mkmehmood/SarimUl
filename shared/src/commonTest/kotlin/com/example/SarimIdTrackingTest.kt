package com.example

import kotlin.test.*
import kotlinx.coroutines.runBlocking
import com.example.platform.epochMillis
import com.example.data.local.*
import com.example.data.remote.sync.InMemoryKvStorePersistence
import com.example.data.remote.firestore.SarimFirestoreSchema
import com.example.data.remote.sync.UuidSyncRegistry
import com.example.data.repository.SarimRepository
import com.example.util.format.SarimFormat
import com.example.data.local.codec.*
class SarimIdTrackingTest {

  private lateinit var dao: InMemorySarimDao
  private lateinit var safeReader: SafeSqliteCacheReader
  private lateinit var uuidReg: UuidSyncRegistry
  private lateinit var repo: SarimRepository

  @BeforeTest
  fun setUp() {
    dao = InMemorySarimDao()
    safeReader = SafeSqliteCacheReader(dao)
    uuidReg = UuidSyncRegistry(InMemoryKvStorePersistence())
    repo = SarimRepository(dao, safeReader, uuidReg)
  }

  @Test
  fun saveSaleOrCollection_resolvesExplicitCustomerId_andUpdatesThatCustomersCredit() = runBlocking {
    val today = SarimFormat.startOfDay(epochMillis())
    val store = StoreEntity(storeKey = "main", name = "Main Store", formulaId = "f1", salePricePerKg = 200.0)
    dao.upsertStore(store)
    val custA = CustomerEntity(id = "cust_alpha", name = "Ali Traders", phone = "03001111111")
    val custB = CustomerEntity(id = "cust_beta", name = "Ali Traders", phone = "03002222222")
    dao.upsertCustomer(custA)
    dao.upsertCustomer(custB)

    val saved = repo.saveSaleOrCollection(
      editingId = null,
      dateEpoch = today,
      mode = "SALE",
      customerName = "Ali Traders",
      newCustomerPhone = "",
      repName = "Direct",
      store = store,
      quantityKg = 10.0,
      costPerKg = 120.0,
      paymentType = "CREDIT",
      amountReceived = 0.0,
      expiredQtyKg = 0.0,
      returnedQtyKg = 0.0,
      addToLedger = false,
      isRepSale = false,
      customerId = custB.id,
    )

    assertEquals(custB.id, saved.customerId)
    val refreshedA = dao.getAllCustomers().first { it.id == custA.id }
    val refreshedB = dao.getAllCustomers().first { it.id == custB.id }
    assertEquals(0.0, refreshedA.currentCredit, 0.01)
    assertEquals(2000.0, refreshedB.currentCredit, 0.01)
  }

  @Test
  fun savePaymentTransaction_resolvesExplicitEntityId_andPreservesAcrossEdit() = runBlocking {
    val today = SarimFormat.startOfDay(epochMillis())
    val ent1 = PaymentEntityRecord(id = "ent_one", name = "Bilal Transport", currentBalance = 5000.0)
    val ent2 = PaymentEntityRecord(id = "ent_two", name = "Bilal Transport", currentBalance = 1000.0)
    dao.upsertPaymentEntity(ent1)
    dao.upsertPaymentEntity(ent2)

    val tx = repo.savePaymentTransaction(
      editingId = null,
      dateEpoch = today,
      type = "PAYMENT_IN",
      name = "Bilal Transport",
      amount = 500.0,
      description = "Advance",
      photoUri = "",
      addToLedger = false,
      entityId = ent2.id,
    )
    assertEquals(ent2.id, tx.entityId)
    assertEquals(1500.0, dao.getAllPaymentEntities().first { it.id == ent2.id }.currentBalance, 0.01)
    assertEquals(5000.0, dao.getAllPaymentEntities().first { it.id == ent1.id }.currentBalance, 0.01)

    val edited = repo.savePaymentTransaction(
      editingId = tx.id,
      dateEpoch = today,
      type = "PAYMENT_IN",
      name = "Bilal Transport",
      amount = 750.0,
      description = "Updated advance",
      photoUri = "",
      addToLedger = false,
      entityId = ent2.id,
    )
    assertEquals(ent2.id, edited.entityId)
    assertEquals(1750.0, dao.getAllPaymentEntities().first { it.id == ent2.id }.currentBalance, 0.01)
  }

  @Test
  fun saveRawMaterialPurchase_usesExplicitMaterialId_insteadOfCreatingDuplicate() = runBlocking {
    val today = SarimFormat.startOfDay(epochMillis())
    val existingMat = RawMaterialEntity(
      id = "mat_sugar_1",
      name = "Refined Sugar",
      unitName = "Bag",
      conversionFactorKg = 50.0,
      stockKg = 100.0,
      collectedKg = 100.0,
      avgCostPerKg = 100.0,
    )
    dao.upsertRawMaterial(existingMat)

    repo.saveRawMaterialPurchase(
      materialName = "Refined Sugar Fine",
      dateEpoch = today,
      unitName = "Bag",
      unitsBought = 2.0,
      weightPerUnitKg = 50.0,
      costPerUnit = 7000.0,
      supplierMode = "NONE",
      existingSupplier = null,
      newSupplierName = "",
      newSupplierPhone = "",
      materialId = existingMat.id,
    )

    val activeMats = dao.getAllRawMaterials().filter { !it.isDeleted }
    assertEquals(1, activeMats.size)
    assertEquals(existingMat.id, activeMats.first().id)
    assertEquals(200.0, activeMats.first().stockKg, 0.01)
    assertEquals(120.0, activeMats.first().avgCostPerKg, 0.01)
  }

  @Test
  fun savePaymentEntity_renamePropagatesToPaymentTransfersAndOutbox() = runBlocking {
    val today = SarimFormat.startOfDay(epochMillis())
    val fromEnt = PaymentEntityRecord(id = "ent_from", name = "Old Sender", currentBalance = 10_000.0)
    val toEnt = PaymentEntityRecord(id = "ent_to", name = "Old Receiver", currentBalance = 0.0)
    dao.upsertPaymentEntity(fromEnt)
    dao.upsertPaymentEntity(toEnt)
    val transfer = PaymentTransferEntity(
      id = "ptr_1",
      dateEpoch = today,
      fromEntityId = fromEnt.id,
      fromEntityName = fromEnt.name,
      toEntityId = toEnt.id,
      toEntityName = toEnt.name,
      amount = 1000.0,
      outDocId = "ptx_out_1",
      inDocId = "ptx_in_1",
    )
    dao.upsertPaymentTransfer(transfer)

    repo.savePaymentEntity(
      editingId = fromEnt.id,
      name = "New Sender",
      phone = "",
      wallet = "",
      ledgerPage = "",
      openingType = "CREDIT",
      openingAmount = 0.0,
      photoUri = "",
    )

    val updatedTransfer = dao.getAllPaymentTransfers().first { it.id == "ptr_1" }
    assertEquals("New Sender", updatedTransfer.fromEntityName)
    assertEquals("Old Receiver", updatedTransfer.toEntityName)
    val outboxDocs = dao.getOutboxAll().filter { it.collection == SarimFirestoreSchema.COL_TRANSACTIONS }.map { it.docId }.toSet()
    // A transfer syncs as ONE document; the legacy OUT/IN doc ids are no longer written.
    val (singleDocId, _) = SarimFirestoreSchema.paymentTransferToSingleMap(updatedTransfer)
    assertTrue(outboxDocs.contains(singleDocId))
  }

  @Test
  fun applyAuditFix_paymentEntityId_assignsTargetIdAndNameCleanly() = runBlocking {
    val today = SarimFormat.startOfDay(epochMillis())
    val ent = PaymentEntityRecord(id = "ent_target", name = "Target Vendor", currentBalance = 0.0)
    dao.upsertPaymentEntity(ent)
    val orphanTx = PaymentTransactionEntity(
      id = "ptx_orphan",
      dateEpoch = today,
      type = "PAYMENT_OUT",
      entityOrExpenseName = "Old Typo",
      entityId = null,
      amount = 400.0,
    )
    dao.upsertPaymentTransaction(orphanTx)

    val ok = repo.applyAuditFix("PAYMENT", orphanTx.id, "entityId", ent.id)
    assertTrue(ok)
    val repaired = dao.getAllPaymentTransactions().first { it.id == orphanTx.id }
    assertEquals(ent.id, repaired.entityId)
    assertEquals("Target Vendor", repaired.entityOrExpenseName)
    assertEquals(-400.0, dao.getAllPaymentEntities().first { it.id == ent.id }.currentBalance, 0.01)
  }

  @Test
  fun savePaymentTransaction_blocksEntityAutoCreation_andSavePaymentTransfer_supportsEdits() = runBlocking {
    val today = SarimFormat.startOfDay(epochMillis())

    // Auto-creation blocking: non-existent entity must fail and must NOT create an entity
    assertFailsWith<IllegalStateException> {
      runBlocking {
        repo.savePaymentTransaction(null, today, "PAYMENT_IN", "Unknown Party", 500.0, "", "", false)
      }
    }
    assertFailsWith<IllegalStateException> {
      runBlocking {
        repo.savePaymentTransaction(null, today, "PAYMENT_OUT", "Unknown Party", 500.0, "", "", false)
      }
    }
    assertTrue(dao.getAllPaymentEntities().isEmpty())

    // Create two entities and transfer between them, then edit the transfer
    val entA = repo.savePaymentEntity(null, "Sender Co", "", "Cash", "", "CREDIT", 1000.0, "")
    val entB = repo.savePaymentEntity(null, "Receiver Co", "", "Cash", "", "CREDIT", 200.0, "")
    val entC = repo.savePaymentEntity(null, "Third Co", "", "Cash", "", "CREDIT", 100.0, "")

    repo.savePaymentTransfer(entA, entB, today, 600.0, "Initial", "")
    val tr = dao.getAllPaymentTransfers().first { !it.isDeleted }
    assertEquals(400.0, dao.getAllPaymentEntities().first { it.id == entA.id }.currentBalance, 0.01)
    assertEquals(800.0, dao.getAllPaymentEntities().first { it.id == entB.id }.currentBalance, 0.01)

    // Edit transfer: use full reverted balance on entA (400 + 600 = 1000 available) to send 700 to entC
    val latestA = dao.getAllPaymentEntities().first { it.id == entA.id }
    val latestC = dao.getAllPaymentEntities().first { it.id == entC.id }
    repo.savePaymentTransfer(latestA, latestC, today, 700.0, "Updated target", "", editingId = tr.id)

    val editedTr = dao.getAllPaymentTransfers().first { it.id == tr.id }
    assertEquals(700.0, editedTr.amount, 0.01)
    assertEquals(entC.id, editedTr.toEntityId)
    assertEquals(300.0, dao.getAllPaymentEntities().first { it.id == entA.id }.currentBalance, 0.01)
    assertEquals(200.0, dao.getAllPaymentEntities().first { it.id == entB.id }.currentBalance, 0.01)
    assertEquals(800.0, dao.getAllPaymentEntities().first { it.id == entC.id }.currentBalance, 0.01)
  }
}
