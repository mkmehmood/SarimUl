package com.example

import com.example.data.local.*
import com.example.data.model.FormulaIngredient
import com.example.data.remote.sync.InMemoryKvStorePersistence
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

/**
 * Standard-accounting rules found by the full-cycle audit (Android is the reference):
 * inventory costed at what it cost to make, supplier prepayments kept as advances, and a customer balance that can
 * never silently turn into an overpayment.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SarimStandardAccountingTest {
  private lateinit var dao: InMemorySarimDao
  private lateinit var repo: SarimRepository

  @Before
  fun setUp() {
    dao = InMemorySarimDao()
    repo = SarimRepository(dao, SafeSqliteCacheReader(dao), UuidSyncRegistry(InMemoryKvStorePersistence()))
  }

  private suspend fun storeWithFormula(now: Long): Triple<RawMaterialEntity, FormulaEntity, StoreEntity> {
    repo.saveRawMaterialPurchase("Tobacco", now, "bag", 10.0, 10.0, 1000.0, "NONE", null, "", "") // 100 kg @ 100/kg
    val mat = dao.getAllRawMaterials().first { it.name.equals("Tobacco", true) && !it.isDeleted }
    repo.saveFormula(
      editingId = null, name = "Mix", additionalCost = 0.0, costFactor = 1.0,
      ingredients = listOf(FormulaIngredient(refType = "MATERIAL", refId = mat.id, refName = mat.name, qtyKg = 10.0)),
    )
    val f = dao.getAllFormulas().first { it.name.equals("Mix", true) && !it.isDeleted }
    repo.saveStore("MAIN", f.id, 400.0)
    return Triple(mat, f, dao.getAllStores().first { !it.isDeleted })
  }

  @Test
  fun production_isCostedAtTheMovingAverageOfWhatTheUnitsCostToMake() = runBlocking {
    val now = System.currentTimeMillis()
    val (mat, f, store) = storeWithFormula(now)
    repo.saveFactoryBatch(now, f, 2.0) // 2 units at 10 kg x 100 = 1,000 each -> 2,000
    // Material gets dearer: +100 kg at 200/kg -> average cost per kg 155.56
    repo.saveRawMaterialPurchase("Tobacco", now, "bag", 10.0, 10.0, 2000.0, "NONE", null, "", "", materialId = mat.id)
    repo.saveFactoryBatch(now, dao.getAllFormulas().first { it.id == f.id }, 2.0) // 2 more units at ~1,555.56 each
    val batches = dao.getAllFactoryBatches().filter { !it.isDeleted }
    val poolCost = batches.sumOf { it.totalCost } / 4.0 // nothing taken out yet, so the plain average of the pool
    repo.saveProductionEntry(null, now, store, dao.getAllFormulas().first { it.id == f.id }, 52.0, 2.0, 2.0, 99_999.0, emptyList())
    val pe = dao.getAllProductionEntries().first { !it.isDeleted }
    // The caller's figure (99,999) and today's material price must not be used: units carry what they cost to make.
    assertEquals(poolCost, pe.formulaUnitCost, 0.01)
    assertEquals(2.0 * poolCost, pe.totalFormulaCost, 0.01)
  }

  @Test
  fun supplierOverpayment_isRecordedAsAnAdvanceAndOffsetsTheNextPurchase() = runBlocking {
    val now = System.currentTimeMillis()
    repo.saveRawMaterialPurchase("Lime", now, "bag", 10.0, 50.0, 1000.0, "NEW", null, "Supplier S", "") // owes 10,000
    val sup = dao.getAllPaymentEntities().first { it.name.equals("Supplier S", true) }
    suspend fun live() = SarimLinkEngine.withLiveEntityBalances(
      dao.getAllPaymentEntities(), dao.getAllRawMaterials(), dao.getAllPurchases(), dao.getAllPaymentTransactions(),
    ).first { it.id == sup.id }.currentBalance

    repo.savePaymentTransaction(null, now, "PAYMENT_OUT", sup.name, 12_000.0, "", "", false, entityId = sup.id)
    assertEquals(-2_000.0, live(), 0.01) // we hold a 2,000 advance, it did not vanish

    val mat = dao.getAllRawMaterials().first { it.name.equals("Lime", true) && !it.isDeleted }
    repo.saveRawMaterialPurchase("Lime", now, "bag", 1.0, 50.0, 5000.0, "EXISTING", sup, sup.name, "", materialId = mat.id)
    assertEquals(3_000.0, live(), 0.01) // 5,000 new invoice less the 2,000 advance
  }

  @Test
  fun deletingACreditSale_thatWouldLeaveACustomerOverpaid_isRefusedUntilTheCollectionIsRemoved() = runBlocking {
    val now = System.currentTimeMillis()
    val (_, _, store) = storeWithFormula(now)
    repo.saveCustomer(null, "Ali", "0300", "", 0.0, null, "", "", false, "")
    val sale = repo.saveSaleOrCollection(
      editingId = null, dateEpoch = now, mode = "SALE", customerName = "Ali", newCustomerPhone = "", repName = "Direct",
      store = store, quantityKg = 10.0, costPerKg = 100.0, paymentType = "CREDIT", amountReceived = 0.0,
      expiredQtyKg = 0.0, returnedQtyKg = 0.0, addToLedger = false, isRepSale = false,
    )
    val col = repo.saveSaleOrCollection(
      editingId = null, dateEpoch = now, mode = "COLLECTION", customerName = "Ali", newCustomerPhone = "", repName = "Direct",
      store = null, quantityKg = 0.0, costPerKg = 0.0, paymentType = "COLLECTION", amountReceived = 3_000.0,
      expiredQtyKg = 0.0, returnedQtyKg = 0.0, addToLedger = false, isRepSale = false,
    )
    assertThrows(IllegalStateException::class.java) { runBlocking { repo.deleteSale(sale.id) } }
    assertEquals(1_000.0, dao.getAllCustomers().first { it.name == "Ali" }.currentCredit, 0.01) // untouched by the refusal
    // Collecting more than is owed is refused too.
    assertThrows(IllegalStateException::class.java) {
      runBlocking {
        repo.saveSaleOrCollection(
          editingId = null, dateEpoch = now, mode = "COLLECTION", customerName = "Ali", newCustomerPhone = "", repName = "Direct",
          store = null, quantityKg = 0.0, costPerKg = 0.0, paymentType = "COLLECTION", amountReceived = 1_500.0,
          expiredQtyKg = 0.0, returnedQtyKg = 0.0, addToLedger = false, isRepSale = false,
        )
      }
    }
    repo.deleteSale(col.id)
    repo.deleteSale(sale.id)
    assertEquals(0.0, dao.getAllCustomers().first { it.name == "Ali" }.currentCredit, 0.01)
  }
}
