package com.example.audit

import com.example.data.local.*
import com.example.data.model.FormulaIngredient
import com.example.data.repository.*
import kotlinx.coroutines.runBlocking

fun ok(c: Boolean, m: String) { println((if (c) "PASS " else "FAIL ") + m) }
fun near(a: Double, b: Double, t: Double = 0.01) = Math.abs(a - b) <= t
fun threw(block: suspend () -> Unit): Boolean = try { runBlocking { block() }; false } catch (e: IllegalStateException) { true }

fun main() = runBlocking {
  // ---- 1 moving average
  run {
    val dao = FakeRoom().dao(); val repo = SarimRepository(dao); val now = System.currentTimeMillis()
    repo.saveRawMaterialPurchase("Tobacco", now, "bag", 10.0, 10.0, 1000.0, "NONE", null, "", "")
    val mat = dao.getAllRawMaterials().first { it.name.equals("Tobacco", true) }
    repo.saveFormula(editingId = null, name = "Mix", additionalCost = 0.0, costFactor = 1.0, ingredients = listOf(FormulaIngredient(refType = "MATERIAL", refId = mat.id, refName = mat.name, qtyKg = 10.0)))
    val f = dao.getAllFormulas().first { it.name.equals("Mix", true) }
    repo.saveStore("MAIN", f.id, 400.0); val store = dao.getAllStores().first()
    repo.saveFactoryBatch(now, f, 2.0)
    repo.saveRawMaterialPurchase("Tobacco", now, "bag", 10.0, 10.0, 2000.0, "NONE", null, "", "", materialId = mat.id)
    repo.saveFactoryBatch(now, dao.getAllFormulas().first { it.id == f.id }, 2.0)
    val pool = dao.getAllFactoryBatches().sumOf { it.totalCost } / 4.0
    repo.saveProductionEntry(null, now, store, dao.getAllFormulas().first { it.id == f.id }, 52.0, 2.0, 2.0, 99_999.0, emptyList())
    val pe = dao.getAllProductionEntries().first()
    ok(near(pe.formulaUnitCost, pool), "pool cost ${pe.formulaUnitCost} vs $pool (expected ~1277.78)")
  }
  // ---- 2 supplier advance
  run {
    val dao = FakeRoom().dao(); val repo = SarimRepository(dao); val now = System.currentTimeMillis()
    repo.saveRawMaterialPurchase("Lime", now, "bag", 10.0, 50.0, 1000.0, "NEW", null, "Supplier S", "")
    val sup = dao.getAllPaymentEntities().first { it.name.equals("Supplier S", true) }
    suspend fun live() = SarimLinkEngine.withLiveEntityBalances(dao.getAllPaymentEntities(), dao.getAllRawMaterials(), dao.getAllPurchases(), dao.getAllPaymentTransactions()).first { it.id == sup.id }.currentBalance
    repo.savePaymentTransaction(null, now, "PAYMENT_OUT", sup.name, 12_000.0, "", "", false, entityId = sup.id)
    ok(near(live(), -2000.0), "advance after overpay = ${live()} (expected -2000)")
    val mat = dao.getAllRawMaterials().first { it.name.equals("Lime", true) }
    repo.saveRawMaterialPurchase("Lime", now, "bag", 1.0, 50.0, 5000.0, "EXISTING", sup, sup.name, "", materialId = mat.id)
    ok(near(live(), 3000.0), "after new 5000 purchase = ${live()} (expected 3000)")
  }
  // ---- 3 guard
  run {
    val dao = FakeRoom().dao(); val repo = SarimRepository(dao); val now = System.currentTimeMillis()
    repo.saveRawMaterialPurchase("Tobacco", now, "bag", 10.0, 10.0, 1000.0, "NONE", null, "", "")
    val mat = dao.getAllRawMaterials().first { it.name.equals("Tobacco", true) }
    repo.saveFormula(editingId = null, name = "Mix", additionalCost = 0.0, costFactor = 1.0, ingredients = listOf(FormulaIngredient(refType = "MATERIAL", refId = mat.id, refName = mat.name, qtyKg = 10.0)))
    val f = dao.getAllFormulas().first { it.name.equals("Mix", true) }; repo.saveStore("MAIN", f.id, 400.0); val store = dao.getAllStores().first()
    repo.saveCustomer(null, "Ali", "0300", "", 0.0, null, "", "", false, "")
    val sale = repo.saveSaleOrCollection(null, now, "SALE", "Ali", "", "Direct", store, 10.0, 100.0, "CREDIT", 0.0, 0.0, 0.0, false, false)
    val col = repo.saveSaleOrCollection(null, now, "COLLECTION", "Ali", "", "Direct", null, 0.0, 0.0, "COLLECTION", 3000.0, 0.0, 0.0, false, false)
    ok(threw { repo.deleteSale(sale.id) }, "delete sale refused while collection exists")
    ok(near(dao.getAllCustomers().first { it.name == "Ali" }.currentCredit, 1000.0), "credit untouched = ${dao.getAllCustomers().first { it.name == "Ali" }.currentCredit}")
    ok(threw { repo.saveSaleOrCollection(null, now, "COLLECTION", "Ali", "", "Direct", null, 0.0, 0.0, "COLLECTION", 1500.0, 0.0, 0.0, false, false) }, "over-collection refused")
    repo.deleteSale(col.id); repo.deleteSale(sale.id)
    ok(near(dao.getAllCustomers().first { it.name == "Ali" }.currentCredit, 0.0), "credit after cleanup = ${dao.getAllCustomers().first { it.name == "Ali" }.currentCredit}")
  }
}
