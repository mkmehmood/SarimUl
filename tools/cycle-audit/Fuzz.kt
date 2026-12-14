package com.example.audit

import com.example.data.local.*
import com.example.data.model.FormulaIngredient
import com.example.data.repository.*
import com.example.viewmodel.SarimMetricsEngine
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.math.max
import kotlin.random.Random

class Report {
  val hits = LinkedHashMap<String, MutableList<String>>()
  fun check(seed: Long, name: String, repo: Double, oracle: Double, tol: Double) {
    if (repo.isNaN() || oracle.isNaN() || abs(repo - oracle) > tol) hits.getOrPut(name) { mutableListOf() }.add("seed=$seed repo=$repo oracle=$oracle diff=${repo - oracle}")
  }
  fun flag(seed: Long, name: String, msg: String) { hits.getOrPut(name) { mutableListOf() }.add("seed=$seed $msg") }
}

class OMat(val name: String, var id: String = "", var stock: Double = 0.0, var avg: Double = 0.0, var collected: Double = 0.0, var pending: Double = 0.0)
class SRec(val id: String, val kind: String, val cust: String, val sn: String, var qty: Double, val price: Double)
class OLot(val id: String, val supplier: String?, val date: Long, var payable: Double)

suspend fun custs0(dao: SarimDao, name: String) = dao.getAllCustomers().first { it.name == name }
fun st0Price(stores: Map<String, StoreEntity>, srecs: List<SRec>, c: String): Double = stores.values.maxOf { it.salePricePerKg }
fun r2(v: Double) = Math.round(v * 100.0) / 100.0

fun runSeed(seed: Long, rep: Report) = runBlocking {
  val rnd = Random(seed)
  val room = FakeRoom(); val dao = room.dao(); val repo = SarimRepository(dao)
  val base = System.currentTimeMillis() - 20L * 86_400_000L
  var tick = 0L
  fun day() = base + (tick++) * 3_600_000L * 6
  dao.upsertRawMaterial(RawMaterialEntity(id = "mat_chora", name = "CHORA", unitName = "kg", conversionFactorKg = 1.0, stockKg = 0.0, collectedKg = 0.0, avgCostPerKg = 0.0, syncPending = false, createdAt = 0L, updatedAt = 0L))

  // ---------- oracle state
  val mats = linkedMapOf("TOB" to OMat("TOB"), "LIM" to OMat("LIM"), "SAL" to OMat("SAL"))
  val lots = mutableListOf<OLot>()
  val supplierCreated = HashSet<String>()
  val supplierIds = HashMap<String, String>()

  suspend fun purchase(matName: String) {
    val m = mats[matName]!!
    val units = listOf(1.0, 2.0, 2.5, 3.0, 7.25, 10.0, 12.0).random(rnd)
    val wpu = listOf(0.5, 1.0, 12.5, 25.0, 33.33, 50.0).random(rnd)
    val cost = r2(100 + rnd.nextDouble() * 9900)
    val supName = listOf("SUP1", "SUP2", null).random(rnd)
    val mode: String; var existing: PaymentEntityRecord? = null
    if (supName == null) mode = "NONE" else if (supName in supplierCreated) { mode = "EXISTING"; existing = dao.getAllPaymentEntities().first { it.name == supName } } else { mode = "NEW"; supplierCreated += supName }
    val dt = day()
    repo.saveRawMaterialPurchase(matName, dt, "bag", units, wpu, cost, mode, existing, supName ?: "", "", null, true, m.id.ifBlank { null })
    val kg = units * wpu; val amt = units * cost
    val newStock = m.stock + kg
    m.avg = if (newStock > 0.0001) (m.stock * m.avg + amt) / newStock else 0.0
    m.stock = newStock; m.collected += kg
    if (supName != null) { m.pending += amt; val lot = dao.getAllPurchases().filter { it.materialName == matName }.maxByOrNull { it.createdAt }!!; lots += OLot(lot.id, supName, dt, amt); supplierIds[supName] = dao.getAllPaymentEntities().first { it.name == supName }.id }
    m.id = dao.getAllRawMaterials().first { it.name == matName }.id
  }

  // ---------- formulas
  suspend fun seedMats() { for (n in mats.keys) purchase(n) }
  seedMats()
  val q = { lo: Double, hi: Double -> r2(lo + rnd.nextDouble() * (hi - lo)) }
  val f1q = mapOf("TOB" to q(2.0, 20.0), "LIM" to q(0.5, 8.0))
  val f1add = q(100.0, 900.0); val f1fac = listOf(1.0, 1.25, 0.9).random(rnd)
  val link = q(3.0, 17.0); val f2q = mapOf("TOB" to q(1.0, 9.0), "SAL" to q(0.5, 6.0)); val f2add = q(50.0, 800.0); val f2fac = listOf(1.0, 1.0, 1.1).random(rnd)
  val F1 = FormulaEntity(id = "F1", name = "F1", additionalCostPerUnit = f1add, costAdjustmentFactor = f1fac,
    ingredientsJson = JsonCodecs.encodeIngredients(f1q.map { (n, v) -> FormulaIngredient("MATERIAL", mats[n]!!.id, n, v) }))
  val F2 = FormulaEntity(id = "F2", name = "F2", additionalCostPerUnit = f2add, costAdjustmentFactor = f2fac,
    ingredientsJson = JsonCodecs.encodeIngredients(f2q.map { (n, v) -> FormulaIngredient("MATERIAL", mats[n]!!.id, n, v) } + FormulaIngredient("FORMULA", "F1", "F1", link)))
  dao.upsertFormula(F1); dao.upsertFormula(F2)
  val p1 = q(300.0, 700.0); val p2 = q(300.0, 700.0)
  repo.saveStore("S1", "F1", p1); repo.saveStore("S2", "F2", p2)
  val stores = dao.getAllStores().associateBy { it.name }

  // oracle flatten per unit (name -> kg) and cost
  fun flat(fid: String): Pair<Map<String, Double>, Double> = if (fid == "F1") f1q to f1add else {
    val w1 = f1q.values.sum(); val scale = link / w1
    val m = HashMap<String, Double>(); f2q.forEach { (k, v) -> m[k] = (m[k] ?: 0.0) + v }
    f1q.forEach { (k, v) -> m[k] = (m[k] ?: 0.0) + v * scale }
    m to (f2add + f1add * scale)
  }
  fun unitCost(fid: String): Double { val (m, add) = flat(fid); return m.entries.sumOf { it.value * mats[it.key]!!.avg } + add }
  fun unitWeight(fid: String) = flat(fid).first.values.sum()

  var factoryAddAll = 0.0
  val poolValue = hashMapOf("F1" to 0.0, "F2" to 0.0)
  val adv = HashMap<String, Double>()
  var guardBlocked = 0
  val poolAvail = hashMapOf("F1" to 0.0, "F2" to 0.0); val poolUsed = hashMapOf("F1" to 0.0, "F2" to 0.0)

  suspend fun batch(fid: String) {
    val (m, _) = flat(fid)
    val maxUnits = m.entries.minOf { Math.floor(mats[it.key]!!.stock / it.value) }
    if (maxUnits < 1) return
    val units = Math.floor(1 + rnd.nextDouble() * maxUnits.coerceAtMost(40.0))
    val before = unitCost(fid)
    repo.saveFactoryBatch(day(), dao.getAllFormulas().first { it.id == fid }, units)
    m.forEach { (k, v) -> mats[k]!!.stock -= v * units }
    poolAvail[fid] = poolAvail[fid]!! + units
    factoryAddAll += flat(fid).second * units
    poolValue[fid] = poolValue[fid]!! + before * units
    val b = dao.getAllFactoryBatches().maxByOrNull { it.createdAt }!!
    rep.check(seed, "batch.costPerUnit", b.costPerUnit, before, 0.01)
    rep.check(seed, "batch.totalCost", b.totalCost, before * units, 0.05)
    rep.check(seed, "batch.outputKg", b.outputKg, unitWeight(fid) * units, 1e-3)
    rep.check(seed, "batch.rawUsedKg", b.rawUsedKg, m.values.sum() * units, 1e-3)
  }

  // ---------- production
  val storeNet = hashMapOf("S1" to 0.0, "S2" to 0.0); val storeSold = hashMapOf("S1" to 0.0, "S2" to 0.0)
  val prodCosts = hashMapOf("S1" to 0.0, "S2" to 0.0)
  suspend fun produce(sn: String) {
    val fid = if (sn == "S1") "F1" else "F2"
    val avail = poolAvail[fid]!!
    if (avail < 1) return
    val units = Math.floor(1 + rnd.nextDouble() * avail.coerceAtMost(30.0)).coerceAtMost(avail)
    val container = listOf(0.0, 1.5, 10.0).random(rnd)
    val gross = r2(unitWeight(fid) * units * (0.9 + rnd.nextDouble() * 0.15)) + container
    val net = gross - container
    val liveUc = unitCost(fid)
    val uc = poolValue[fid]!! / avail   // standard costing: moving average of what the pooled units cost to make
    val entityUc = FormulaCalculator.computeFormulaSummary(dao.getAllFormulas().first { it.id == fid }, dao.getAllFormulas().filter { !it.isDeleted }.associateBy { it.id }, dao.getAllRawMaterials().associateBy { it.id }).totalCostPerUnit
    rep.check(seed, "ui.formulaSummary.totalCostPerUnit", entityUc, liveUc, 0.01)
    repo.saveProductionEntry(null, day(), stores[sn]!!, dao.getAllFormulas().first { it.id == fid }, gross, container, units, entityUc, emptyList())
    poolAvail[fid] = avail - units; poolUsed[fid] = poolUsed[fid]!! + units; poolValue[fid] = poolValue[fid]!! - units * uc
    storeNet[sn] = storeNet[sn]!! + net; prodCosts[sn] = prodCosts[sn]!! + units * uc
    val pe = dao.getAllProductionEntries().maxByOrNull { it.createdAt }!!
    rep.check(seed, "prod.netKg", pe.netWeightKg, net, 1e-6)
    rep.check(seed, "prod.unitCost", pe.formulaUnitCost, uc, 1e-6)
    rep.check(seed, "prod.totalFormulaCost", pe.totalFormulaCost, units * uc, 0.05)
    rep.check(seed, "prod.costPerKg", pe.costPerKg, units * uc / net, 1e-4)
    rep.check(seed, "prod.totalValue", pe.totalValue, net * stores[sn]!!.salePricePerKg, 0.05)
    rep.check(seed, "prod.totalProfit", pe.totalProfit, net * stores[sn]!!.salePricePerKg - units * uc, 0.06)
  }

  repeat(2) { batch("F1"); batch("F2") }
  purchase("TOB"); purchase("LIM")   // price changes mid-way
  repeat(2) { batch("F1"); batch("F2") }
  repeat(3) { produce("S1"); produce("S2") }

  // ---------- customers & sales
  val D = listOf("DIRECT_A", "DIRECT_B"); val R = listOf("REPCUST_A", "REPCUST_B"); val repName = "REP1"
  val dPrice = hashMapOf<String, Double?>("DIRECT_A" to null, "DIRECT_B" to q(250.0, 650.0))
  val rPrice = hashMapOf<String, Double?>("REPCUST_A" to q(250.0, 650.0), "REPCUST_B" to null)
  for (n in D) repo.saveCustomer(null, n, "0300000000$n".take(11), "", if (n == "DIRECT_A") 5000.0 else 0.0, dPrice[n], "", "", false, "")
  for (n in R) repo.saveCustomer(null, n, "", "", 0.0, rPrice[n], "", "", true, repName)
  val credit = HashMap<String, Double>(); credit["DIRECT_A"] = 5000.0
  var repOwes = 0.0   // admin -> rep (rep-linked sales)
  var cashSales = 0.0; var collections = 0.0
  var directCashSales = 0.0; var directColl = 0.0; var directCreditValue = 0.0; var directCashValue = 0.0; var repLinkedValue = 0.0; var paidOut = 0.0
  val srecs = mutableListOf<SRec>()

  suspend fun sale(sn: String) {
    val st = stores[sn]!!
    val remain = storeNet[sn]!! - storeSold[sn]!!
    if (remain < 1) return
    val kind = listOf("direct_credit", "direct_cash", "rep_linked", "rep_cust_credit", "rep_cust_cash").random(rnd)
    val qty = r2(1 + rnd.nextDouble() * remain.coerceAtMost(120.0)).coerceAtMost(remain)
    val costKg = prodCosts[sn]!! / storeNet[sn]!!
    when (kind) {
      "direct_credit", "direct_cash" -> {
        val c = D.random(rnd); val price = dPrice[c] ?: st.salePricePerKg; val cash = kind == "direct_cash"
        val tx = repo.saveSaleOrCollection(null, day(), "SALE", c, "", "Direct", st, qty, costKg, if (cash) "CASH" else "CREDIT", if (cash) r2(qty * price) else 0.0, 0.0, 0.0, false, false)
        storeSold[sn] = storeSold[sn]!! + qty
        if (!cash) { credit[c] = (credit[c] ?: 0.0) + r2(qty * price); directCreditValue += r2(qty * price) } else { cashSales += r2(qty * price); directCashSales += r2(qty * price); directCashValue += r2(qty * price) }
        srecs += SRec(tx.id, kind, c, sn, qty, price)
        rep.check(seed, "sale.totalValue", tx.totalValue, r2(qty * price), 0.005)
        rep.check(seed, "sale.totalCost", tx.totalCost, r2(qty * costKg), 0.02)
        rep.check(seed, "sale.profit", tx.profit, r2(qty * price) - r2(qty * costKg), 0.02)
      }
      "rep_linked" -> {
        val price = st.salePricePerKg
        val tx = repo.saveSaleOrCollection(null, day(), "SALE", repName, "", repName, st, qty, costKg, "CREDIT", 0.0, 0.0, 0.0, false, false)
        storeSold[sn] = storeSold[sn]!! + qty; repOwes += r2(qty * price); repLinkedValue += r2(qty * price)
        srecs += SRec(tx.id, kind, repName, sn, qty, price)
        rep.check(seed, "replinked.totalValue", tx.totalValue, r2(qty * price), 0.005)
      }
      else -> {
        val c = R.random(rnd); val price = rPrice[c] ?: st.salePricePerKg; val cash = kind == "rep_cust_cash"
        val tx = repo.saveSaleOrCollection(null, day(), "SALE", c, "", repName, st, qty, costKg, if (cash) "CASH" else "CREDIT", if (cash) r2(qty * price) else 0.0, 0.0, 0.0, false, true)
        if (!cash) credit[c] = (credit[c] ?: 0.0) + r2(qty * price) else cashSales += r2(qty * price)
        srecs += SRec(tx.id, kind, c, sn, qty, price)
        rep.check(seed, "repsale.totalValue", tx.totalValue, r2(qty * price), 0.005)
      }
    }
  }
  repeat(8) { sale("S1"); sale("S2") }

  // collections (cash + expired goods) on customers that owe
  for (c in D + R) {
    val owed = credit[c] ?: 0.0
    if (owed < 100) continue
    val isRep = c in R
    val amt = r2(owed * (0.2 + rnd.nextDouble() * 0.5))
    repo.saveSaleOrCollection(null, System.currentTimeMillis(), "COLLECTION", c, "", if (isRep) repName else "Direct", null, 0.0, 0.0, "CASH", amt, 0.0, 0.0, false, isRep)
    credit[c] = owed - amt; collections += amt; if (!isRep) directColl += amt
  }


  // ---------- mutation phase: edits, deletes, expired goods
  val chora0 = dao.getAllRawMaterials().first { it.name == "CHORA" }.stockKg
  srecs.filter { it.kind == "direct_credit" }.randomOrNull(rnd)?.let { r ->
    val st = stores[r.sn]!!; val newQty = r2(r.qty * (0.4 + rnd.nextDouble() * 0.6))
    try {
      val tx = repo.saveSaleOrCollection(r.id, day(), "SALE", r.cust, "", "Direct", st, newQty, prodCosts[r.sn]!! / storeNet[r.sn]!!, "CREDIT", 0.0, 0.0, 0.0, false, false)
      val oldV = r2(r.qty * r.price); val newV = r2(newQty * r.price)
      credit[r.cust] = credit[r.cust]!! - oldV + newV; directCreditValue += newV - oldV; storeSold[r.sn] = storeSold[r.sn]!! + newQty - r.qty; r.qty = newQty
      rep.check(seed, "edit.sale.totalValue", tx.totalValue, newV, 0.005)
    } catch (e: Exception) { if (e.message?.contains("credit balance") == true) guardBlocked++ else rep.flag(seed, "edit.sale.exception", e.message ?: "?") }
  }
  for (kind in listOf("direct_cash", "rep_linked", "rep_cust_credit")) srecs.filter { it.kind == kind }.randomOrNull(rnd)?.let { r ->
    try {
      val b4 = dao.getAllCustomers().firstOrNull { it.name == r.cust }?.currentCredit
      repo.deleteSale(r.id)
      val v = r2(r.qty * r.price)
      if (System.getenv("DBG") != null) println("DBG seed=$seed delete $kind cust=${r.cust} v=$v creditBefore=$b4 creditAfter=${dao.getAllCustomers().firstOrNull { it.name == r.cust }?.currentCredit} oracleBefore=${credit[r.cust]}")
      when (kind) {
        "direct_cash" -> { cashSales -= v; directCashSales -= v; directCashValue -= v; storeSold[r.sn] = storeSold[r.sn]!! - r.qty }
        "rep_linked" -> { repOwes -= v; repLinkedValue -= v; storeSold[r.sn] = storeSold[r.sn]!! - r.qty }
        else -> credit[r.cust] = credit[r.cust]!! - v
      }
      srecs.remove(r)
    } catch (e: Exception) { if (e.message?.contains("credit balance") == true) guardBlocked++ else rep.flag(seed, "delete.$kind.exception", e.message ?: "?") }
  }
  // expired goods on a collection
  D.firstOrNull { (credit[it] ?: 0.0) > 2000 }?.let { c ->
    val owed = credit[c]!!; val amt = r2(owed * 0.1); val expKg = r2(0.5 + rnd.nextDouble() * 3)
    val before = custs0(dao, c).currentCredit
    try {
      repo.saveSaleOrCollection(null, System.currentTimeMillis(), "COLLECTION", c, "", "Direct", null, 0.0, 0.0, "CASH", amt, expKg, 0.0, false, false)
      val after = custs0(dao, c).currentCredit
      val drop = before - after - amt
      val maxPrice = (srecs.filter { it.cust == c && it.kind.startsWith("direct") }.maxOfOrNull { it.price } ?: 0.0)
      val minPrice0 = (srecs.filter { it.cust == c && it.kind.startsWith("direct") }.minOfOrNull { it.price } ?: 0.0)
      if (drop < -0.01 || drop > expKg * maxOf(maxPrice, st0Price(stores, srecs, c) ) + 0.01) rep.flag(seed, "expired.creditDrop.outOfBounds", "drop=$drop expKg=$expKg price<=$maxPrice owed=$owed")
      credit[c] = after; collections += amt; directColl += amt
      val chora = dao.getAllRawMaterials().first { it.name == "CHORA" }
      rep.check(seed, "expired.choraStock", chora.stockKg - chora0, expKg, 1e-6)
    } catch (e: Exception) { rep.flag(seed, "expired.exception", e.message ?: "?") }
  }

  // ---------- payments
  val supList = supplierIds.keys.toList()
  for (s in supList) {
    val sid = supplierIds[s]!!
    val payable = lots.filter { it.supplier == s }.sumOf { it.payable }
    if (payable < 10) continue
    val over = rnd.nextInt(5) == 0
    val pay = if (over) r2(payable * 1.25) else r2(payable * (0.1 + rnd.nextDouble() * 0.7))
    repo.savePaymentTransaction(null, day(), "PAYMENT_OUT", s, pay, "", "", false, entityId = sid)
    paidOut += pay
    if (over && pay > payable) adv[s] = (adv[s] ?: 0.0) + (pay - payable)
    if (over) { val bal = SarimLinkEngine.withLiveEntityBalances(dao.getAllPaymentEntities(), dao.getAllRawMaterials(), dao.getAllPurchases(), dao.getAllPaymentTransactions()).first { it.name == s }.currentBalance
      rep.check(seed, "diag.supplier.advanceVisible", bal, -(adv[s] ?: 0.0), 0.02); if (false) rep.flag(seed, "x", "paid=$pay payable=$payable liveBalanceAfter=$bal (excess ${r2(pay - payable)} vanishes from the ledger)") }
    var rem = pay
    for (l in lots.filter { it.supplier == s }.sortedBy { it.date }) { val take = minOf(rem, l.payable); l.payable -= take; rem -= take; if (rem <= 0.001) break }
    // oracle: material pending follows its lots
    for (m in mats.values) m.pending = lots.filter { l -> dao.getAllPurchases().first { it.id == l.id }.materialId == m.id }.sumOf { it.payable }
  }

  // ---------- invariants
  val dbMats = dao.getAllRawMaterials().associateBy { it.name }
  for ((n, m) in mats) {
    val d = dbMats[n]!!
    rep.check(seed, "mat.stockKg", d.stockKg, m.stock, 1e-6)
    rep.check(seed, "mat.avgCostPerKg", d.avgCostPerKg, m.avg, 1e-6)
    rep.check(seed, "mat.collectedKg", d.collectedKg, m.collected, 1e-6)
    rep.check(seed, "mat.pendingSupplierAmount", d.pendingSupplierAmount, m.pending, 0.01)
  }
  for (l in lots) rep.check(seed, "lot.totalPayable", dao.getAllPurchases().first { it.id == l.id }.totalPayable, l.payable, 0.01)
  for (fid in listOf("F1", "F2")) {
    val f = dao.getAllFormulas().first { it.id == fid }
    rep.check(seed, "formula.unitsAvailable", f.unitsAvailable, poolAvail[fid]!!, 1e-6)
    rep.check(seed, "formula.unitsUsed", f.unitsUsed, poolUsed[fid]!!, 1e-6)
  }
  val custs = dao.getAllCustomers().associateBy { it.name }
  for ((n, v) in credit) {
    if (v < -0.01) { rep.flag(seed, "customer.negativeBalanceAfterGuard", "$n arithmetic balance=$v (customer paid more than owed) shown as ${custs[n]!!.currentCredit}"); credit[n] = 0.0 }
    rep.check(seed, "customer.currentCredit:$n", custs[n]!!.currentCredit, credit[n]!!, 0.02)
  }
  val liveEnts = SarimLinkEngine.withLiveEntityBalances(dao.getAllPaymentEntities(), dao.getAllRawMaterials(), dao.getAllPurchases(), dao.getAllPaymentTransactions())
  for (s in supList) rep.check(seed, "supplier.liveBalance", liveEnts.first { it.name == s }.currentBalance, lots.filter { it.supplier == s }.sumOf { it.payable } - (adv[s] ?: 0.0), 0.02)
  val cash = SarimLinkEngine.computeCashInHandBreakdown(dao.getAllSales(), dao.getAllSettlements(), dao.getAllPaymentTransactions(), dao.getAllFactoryBatches(), productions = dao.getAllProductionEntries(), expenses = dao.getAllExpenses())
  val prodValue = listOf("S1", "S2").sumOf { storeNet[it]!! * stores[it]!!.salePricePerKg }
  val oracleSalesCash = directCashSales + directColl
  val oracleSold = directCreditValue + directCashValue + repLinkedValue
  val factoryAdd = dao.getAllFactoryBatches().sumOf { it.additionalCost }
  val factoryAddOracle = factoryAddAll
  rep.check(seed, "cash.productionValue", cash.productionValue, prodValue, 0.05)
  rep.check(seed, "cash.salesCash", cash.salesCash, oracleSalesCash, 0.05)
  rep.check(seed, "cash.soldStockValue", cash.soldStockValue, oracleSold, 0.05)
  rep.check(seed, "cash.paymentOutCash", cash.paymentOutCash, paidOut, 0.01)
  rep.check(seed, "cash.netCash", cash.netCash, prodValue - oracleSold + oracleSalesCash - paidOut - factoryAddOracle, 0.1)
  val credits = SarimLinkEngine.computeOutstandingCredits(dao.getAllSales(), emptyList())
  if (System.getenv("DBG") != null && seed <= 2) {
    val all = dao.getAllSales().filter { !it.isDeleted && !it.isRepSale }
    println("DBG seed=$seed credits repo=${credits.salesTabCredits} dCust=${dao.getAllCustomers().filter { !it.isRepCustomer }.sumOf { it.currentCredit }} oracleD=${D.sumOf { credit[it] ?: 0.0 }} repOwes=$repOwes")
    all.sortedBy { it.dateEpoch }.forEach { println("DBG   ${it.mode} ${it.customerName} pt=${it.paymentType} total=${it.totalValue} partial=${it.partialPaymentReceived} received=${it.creditReceived} type=${it.transactionType} repName=${it.repName}") }
  }
  rep.check(seed, "credits.salesTabCredits", credits.salesTabCredits, D.sumOf { credit[it] ?: 0.0 } + repOwes, 0.05)
  val liveSalesAll = dao.getAllSales().filter { !it.isDeleted }
  rep.check(seed, "diag.sumProfit.includesCollections", liveSalesAll.filter { it.mode == "SALE" }.sumOf { it.profit }, liveSalesAll.sumOf { it.profit }, 0.01)
  val snap = SarimMetricsEngine.compute(dao.getAllStores(), dao.getAllRawMaterials(), dao.getAllFormulas(), dao.getAllProductionEntries(), dao.getAllSales(), dao.getAllCustomers(), liveEnts, dao.getAllPaymentTransactions(), emptyList(), dao.getAllSettlements(), emptyList(), emptyList(), 6, dao.getAllFactoryBatches(), listOf(repName), dao.getAllExpenses(), dao.getAllPurchases())
  rep.check(seed, "snap.supplierPayables", snap.supplierPayables, supList.sumOf { s -> max(0.0, lots.filter { it.supplier == s }.sumOf { it.payable } - (adv[s] ?: 0.0)) }, 0.05)
  rep.check(seed, "snap.salesTotal", snap.salesTotal, directCreditValue + directCashValue + repLinkedValue, 0.05)
  rep.check(seed, "snap.rawInventoryValue", snap.rawInventoryValue, mats.values.sumOf { it.stock * it.avg }, 0.05)
  val dSum = D.sumOf { credit[it] ?: 0.0 }; val rSum = R.sumOf { credit[it] ?: 0.0 }
  val cand = mapOf("colls" to collections, "D+R+repLinked+colls" to dSum + rSum + repOwes + collections, "D" to dSum, "D+repLinked" to dSum + repOwes, "D+R" to dSum + rSum, "D+R+repLinked" to dSum + rSum + repOwes)
  val hit = cand.entries.firstOrNull { abs(it.value - snap.directReceivables) < 0.05 }?.key ?: "NONE"
  rep.flag(seed, "diag.directReceivables.matches", "$hit repo=${snap.directReceivables} cand=$cand")
  rep.check(seed, "snap.directReceivables", snap.directReceivables, dSum + repOwes, 0.05)
  rep.check(seed, "snap.repReceivables", snap.repReceivables, 0.0, 0.05)
  for (sn in listOf("S1", "S2")) {
    val sm = snap.storeMetrics[stores[sn]!!.storeKey]
    if (sm != null) {
      rep.check(seed, "store.producedKg", sm.producedKg, storeNet[sn]!!, 1e-6)
      rep.check(seed, "store.soldKg", sm.soldKg, storeSold[sn]!!, 1e-6)
      rep.check(seed, "store.remainingKg", sm.remainingKg, storeNet[sn]!! - storeSold[sn]!!, 1e-6)
    }
  }
}

fun main(args: Array<String>) {
  val n = args.getOrNull(0)?.toInt() ?: 200
  val rep = Report(); var crashed = 0
  for (s in 1..n) { try { runSeed(s.toLong(), rep) } catch (e: Throwable) { crashed++; rep.flag(s.toLong(), "CRASH", "${e::class.simpleName}: ${e.message?.take(160)} @ ${e.stackTrace.firstOrNull { it.className.contains("example") }}") } }
  println("seeds=$n crashed=$crashed")
  rep.hits.forEach { (k, v) -> println("== $k  (${v.size} hits) e.g. ${v.take(2)}") }
}
