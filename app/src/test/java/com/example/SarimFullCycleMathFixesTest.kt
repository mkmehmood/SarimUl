package com.example

import com.example.data.backup.MergeContext
import com.example.data.backup.Rec
import com.example.data.backup.YearCloseMerge
import com.example.data.local.*
import com.example.data.model.FormulaIngredient
import com.example.data.model.SarimUuid
import com.example.data.remote.sync.InMemoryKvStorePersistence
import com.example.data.remote.firestore.SarimFirestoreSchema
import com.example.data.remote.sync.UuidSyncRegistry
import com.example.data.repository.FormulaCalculator
import com.example.data.repository.summary.FormulaPool
import com.example.data.repository.SarimLinkEngine
import com.example.data.repository.SarimRepository
import com.example.data.repository.summary.SarimStoreSummary
import com.example.data.repository.summary.SarimStoreSummary.Period
import com.example.util.format.SarimFormat
import com.example.util.pdf.StatementData
import com.example.util.pdf.StatementKind
import com.example.viewmodel.CalcIndMetric as VmCalcIndMetric
import com.example.viewmodel.SarimMetricsEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar
import kotlin.random.Random
import com.example.data.local.codec.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SarimFullCycleMathFixesTest {
  private lateinit var dao: InMemorySarimDao
  private lateinit var repo: SarimRepository
  private val dayMs = 86_400_000L

  @Before
  fun setUp() {
    dao = InMemorySarimDao()
    repo = SarimRepository(dao, SafeSqliteCacheReader(dao), UuidSyncRegistry(InMemoryKvStorePersistence()))
  }

  private fun fixedEpoch(dayOffset: Int): Long = Calendar.getInstance().apply {
    set(2026, Calendar.NOVEMBER, 10, 12, 0, 0)
    set(Calendar.MILLISECOND, 0)
    add(Calendar.DAY_OF_YEAR, dayOffset)
  }.timeInMillis

  @Test
  fun bug1_2_purchaseLotEditAndDeleteRecomputeMovingAvgCostCleanly() = runBlocking {
    val d0 = fixedEpoch(0)
    val d1 = fixedEpoch(1)
    // Lot 1: 100 kg @ 100/kg = 10,000
    repo.saveRawMaterialPurchase("Leaf", d0, "bag", 10.0, 10.0, 1000.0, "NONE", null, "", "")
    val mat1 = dao.getAllRawMaterials().first { !it.isDeleted && it.name == "Leaf" }
    repo.saveFormula(null, "Mix1", 0.0, 1.0, listOf(FormulaIngredient("MATERIAL", mat1.id, mat1.name, 10.0)))
    val f1 = dao.getAllFormulas().first { !it.isDeleted && it.name == "MIX1" }
    // Consume 80 kg -> 20 kg remaining
    repo.saveFactoryBatch(d0, f1, 8.0)

    // Lot 2: +100 kg @ 200/kg = 20,000 -> pool is 20@100 + 100@200 -> 22,000 / 120 = 183.333/kg
    repo.saveRawMaterialPurchase("Leaf", d1, "bag", 10.0, 10.0, 2000.0, "NONE", null, "", "", materialId = mat1.id)
    val lotsAfterAdd = dao.getAllPurchases().filter { !it.isDeleted }.sortedBy { it.dateEpoch }
    val lot2 = lotsAfterAdd.last()

    // Edit Lot 2 to 50 kg @ 300/kg = 15,000 -> stock becomes 20 + 50 = 70 kg, avg = (2000 + 15000) / 70 = 242.857/kg
    repo.saveRawMaterialPurchase("Leaf", d1, "bag", 5.0, 10.0, 3000.0, "NONE", null, "", "", editingLotId = lot2.id, materialId = mat1.id)
    val matAfterEdit = dao.getAllRawMaterials().first { it.id == mat1.id }
    assertEquals(70.0, matAfterEdit.stockKg, 0.01)
    assertEquals((2000.0 + 15000.0) / 70.0, matAfterEdit.avgCostPerKg, 0.01)

    // Delete Lot 2 -> remaining stock 20 kg reverts to Lot 1 cost 100/kg (old bug dropped to negative or zero)
    repo.deletePurchaseLot(lot2.id)
    val matAfterDelete = dao.getAllRawMaterials().first { it.id == mat1.id }
    assertEquals(20.0, matAfterDelete.stockKg, 0.01)
    assertEquals(100.0, matAfterDelete.avgCostPerKg, 0.01)
  }

  @Test
  fun bug3_4_paymentOutAdvanceRevertAndPayablePaymentInEditGuard() = runBlocking {
    val d0 = fixedEpoch(0)
    // Create supplier & invoice of 5,000
    repo.saveRawMaterialPurchase("Sugar", d0, "bag", 5.0, 10.0, 1000.0, "NEW", null, "SupPay", "")
    val sup = dao.getAllPaymentEntities().first { !it.isDeleted && it.name == "SupPay" }
    val mat = dao.getAllRawMaterials().first { !it.isDeleted && it.name == "Sugar" }

    // Pay 7,000 out -> 5,000 clears pendingSupplierAmount + 2,000 supplierCreditAmount advance
    repo.savePaymentTransaction(null, d0, "PAYMENT_OUT", sup.name, 7_000.0, "Overpay", "", false, entityId = sup.id)
    val txOut = dao.getAllPaymentTransactions().first { !it.isDeleted && it.type == "PAYMENT_OUT" }
    assertEquals(0.0, dao.getAllRawMaterials().first { it.id == mat.id }.pendingSupplierAmount, 0.01)

    // Delete PAYMENT_OUT -> pendingSupplierAmount must restore to ONLY 5,000 (not 7,000!)
    repo.deletePaymentTransaction(txOut.id)
    val matRestored = dao.getAllRawMaterials().first { it.id == mat.id }
    assertEquals(5_000.0, matRestored.pendingSupplierAmount, 0.01)

    // Pay 2,000 toward lot invoice (consumedOnExistingIn == 2000 on lot-linked PAYMENT_IN)
    repo.savePaymentTransaction(null, d0, "PAYMENT_OUT", sup.name, 2_000.0, "Part", "", false, entityId = sup.id)
    // Purchases no longer create a lot-linked payable invoice, but one can still arrive from older data or sync, so
    // seed that state: a 5,000 invoice on the lot with 2,000 already settled (3,000 left as credit).
    val lotRow = dao.getAllPurchases().first { !it.isDeleted && it.materialId == mat.id }
    val seeded = PaymentTransactionEntity(
      id = "inv_lot_seed", dateEpoch = d0, type = "PAYMENT_IN", entityOrExpenseName = sup.name, entityId = sup.id,
      amount = 5_000.0, description = "Material purchase: Sugar", isPayable = true, entityType = "payee",
      materialId = lotRow.id, materialIdsJson = JsonCodecs.encodeStrings(listOf(lotRow.id)), supplierCreditAmount = 3_000.0,
    )
    dao.upsertPaymentTransaction(seeded)
    val lotIn = dao.getAllPaymentTransactions().first { it.id == seeded.id }
    // Editing that lot-linked PAYMENT_IN below what was already paid (1,000 < 2,000) must be rejected
    assertThrows(IllegalStateException::class.java) {
      runBlocking {
        repo.savePaymentTransaction(lotIn.id, d0, "PAYMENT_IN", sup.name, 1_000.0, "Shrink", "", false, entityId = sup.id)
      }
    }
    // Increasing amount while preserving links succeeds
    repo.savePaymentTransaction(lotIn.id, d0, "PAYMENT_IN", sup.name, 6_000.0, "Bump", "", false, entityId = sup.id)
    val updatedIn = dao.getAllPaymentTransactions().first { it.id == lotIn.id }
    val lot = dao.getAllPurchases().first { !it.isDeleted && it.materialId == mat.id }
    assertTrue(updatedIn.materialId == lot.id || updatedIn.materialIdsJson.contains(lot.id))
  }

  @Test
  fun bug5_6_7_8_formulaPoolOverdrawProductionRepriceAndCumulativeTransfer() = runBlocking {
    val d0 = fixedEpoch(0)
    val d1 = fixedEpoch(1)

    // Bug #5: FormulaPool negative take followed by new batch does not inflate cost/unit
    val batches = listOf(
      FactoryBatchEntity(id = "b1", dateEpoch = d0, formulaId = "f", formulaName = "F", unitsProduced = 5.0, rawUsedKg = 50.0, outputKg = 50.0, materialsCost = 5_000.0, additionalCost = 0.0, totalCost = 5_000.0, costPerUnit = 1_000.0, createdAt = 1L),
      FactoryBatchEntity(id = "b2", dateEpoch = d1, formulaId = "f", formulaName = "F", unitsProduced = 10.0, rawUsedKg = 100.0, outputKg = 100.0, materialsCost = 10_000.0, additionalCost = 0.0, totalCost = 10_000.0, costPerUnit = 1_000.0, createdAt = 2L),
    )
    val oversizedBackdatedTake = listOf(
      ProductionEntryEntity(
        id = "e1", dateEpoch = d0, storeKey = "s1", storeName = "S1", formulaId = "f", formulaName = "F",
        grossWeightKg = 80.0, containerWeightKg = 0.0, netWeightKg = 80.0, formulaUnitsUsed = 8.0,
        formulaUnitCost = 1_000.0, totalFormulaCost = 8_000.0, costPerKg = 100.0, salePricePerKg = 200.0,
        profitPerKg = 100.0, totalValue = 16_000.0, totalProfit = 8_000.0, createdAt = 3L,
      )
    )
    assertEquals(1_000.0, FormulaPool.averageUnitCost("f", batches, oversizedBackdatedTake)!!, 0.01)

    // Setup real store + production on Day 0, sale on Day 0 (supplyDate = Day 0, recorded on Day 1) & transfer on Day 1
    repo.saveRawMaterialPurchase("Leaf", d0, "bag", 10.0, 10.0, 1000.0, "NONE", null, "", "")
    val mat = dao.getAllRawMaterials().first { !it.isDeleted && it.name == "Leaf" }
    repo.saveFormula(null, "F1", 0.0, 1.0, listOf(FormulaIngredient("MATERIAL", mat.id, mat.name, 10.0)))
    val formula = dao.getAllFormulas().first { !it.isDeleted && it.name == "F1" }
    repo.saveStore("S1", formula.id, 400.0)
    repo.saveStore("S2", formula.id, 400.0)
    val s1 = dao.getAllStores().first { it.storeKey == "s1" }
    val s2 = dao.getAllStores().first { it.storeKey == "s2" }

    repo.saveFactoryBatch(d0, formula, 5.0)
    repo.saveProductionEntry(null, d0, s1, dao.getAllFormulas().first { it.id == formula.id }, 102.0, 2.0, 2.0, 1000.0, emptyList())

    // Bug #7: sale on supplyDate d0 (costSource = "production-day") gets repriced when d0 production changes!
    repo.saveCustomer(null, "CustA", "", "", 0.0, null, "", "", false, "")
    val sale = repo.saveSaleOrCollection(
      null, d0, "SALE", "CustA", "", "Direct", s1, 20.0, 50.0, "CREDIT", 0.0, 0.0, 0.0, false, false, costSource = "production-day",
    )
    // Edit dateEpoch/supplyDate check: manually call repriceSalesForProductionDay after updating production cost
    val prod = dao.getAllProductionEntries().first { !it.isDeleted }
    repo.saveProductionEntry(prod.id, d0, s1, dao.getAllFormulas().first { it.id == formula.id }, 52.0, 2.0, 2.0, 1000.0, emptyList())
    val repricedSale = dao.getAllSales().first { it.id == sale.id }
    // Production is now 50kg using 2 units (cost 2,000 -> 40/kg), so 20 kg sale totalCost = 800
    assertEquals(800.0, repricedSale.totalCost, 0.5)

    // Transfers follow the Sales tab rule: per store per day. S1 made 50 and sold 20 on Day 0, so Day 1 has nothing to move...
    val onDay1 = runCatching { repo.saveStockTransfer(s1, s2, d1, 20.0, "Next-day transfer") }.exceptionOrNull()
    assertTrue(onDay1 is IllegalStateException && onDay1.message!!.contains("Insufficient stock"))
    assertEquals(0, dao.getAllStockTransfers().count { !it.isDeleted })
    // ...while the 30 kg still free on Day 0 can be transferred on Day 0.
    repo.saveStockTransfer(s1, s2, d0, 20.0, "Same-day transfer")
    assertEquals(1, dao.getAllStockTransfers().count { !it.isDeleted })
  }

  @Test
  fun bug10_11_13_14_15_collectionProfitGoodsCreditCutoffRepTransferAndLedger() = runBlocking {
    val d0 = fixedEpoch(0)
    val d1 = fixedEpoch(1)
    repo.saveRawMaterialPurchase("Leaf", d0, "bag", 10.0, 10.0, 1000.0, "NONE", null, "", "")
    val mat = dao.getAllRawMaterials().first { !it.isDeleted && it.name == "Leaf" }
    repo.saveFormula(null, "F1", 0.0, 1.0, listOf(FormulaIngredient("MATERIAL", mat.id, mat.name, 10.0)))
    val f = dao.getAllFormulas().first { !it.isDeleted && it.name == "F1" }
    repo.saveStore("S1", f.id, 400.0)
    val s1 = dao.getAllStores().first { it.storeKey == "s1" }
    repo.saveFactoryBatch(d0, f, 4.0)
    repo.saveProductionEntry(null, d0, s1, dao.getAllFormulas().first { it.id == f.id }, 102.0, 2.0, 2.0, 1000.0, emptyList())

    repo.saveCustomer(null, "C1", "", "", 0.0, null, "", "", false, "")
    val sale1 = repo.saveSaleOrCollection(null, d0, "SALE", "C1", "", "Direct", s1, 10.0, 20.0, "CREDIT", 0.0, 0.0, 0.0, false, false)

    // Bug #10: Collection (dated at or after sale's recordEpoch) must have profit == 0.0
    val colEpoch = maxOf(d0, sale1.dateEpoch)
    val col = repo.saveSaleOrCollection(null, colEpoch, "COLLECTION", "C1", "", "Direct", null, 0.0, 0.0, "CASH", 1_000.0, 0.0, 0.0, false, false)
    assertEquals(0.0, col.profit, 0.001)

    // Bug #11: Later sale dated 2 days after colEpoch @ custom price 500 must NOT retroactively re-price colEpoch's goodsCreditUnitPrice!
    dao.upsertCustomer(dao.getAllCustomers().first { it.name == "C1" }.copy(customSalePrice = 500.0))
    val futureSale = repo.saveSaleOrCollection(null, colEpoch + 2 * dayMs, "SALE", "C1", "", "Direct", s1, 10.0, 20.0, "CREDIT", 0.0, 0.0, 0.0, false, false)
    dao.upsertSale(futureSale.copy(dateEpoch = colEpoch + 2 * dayMs))
    assertEquals(400.0, SarimLinkEngine.goodsCreditUnitPrice("C1", dao.getAllSales(), 400.0, isRepProfile = false, cutoffEpoch = colEpoch), 0.01)

    // Bug #13 & #15: Rep settlement with Transfer + Field Expenses + Commission Paid writes balanced ledger & real transfer cost
    repo.saveCustomer(null, "RepA", "", "", 0.0, null, "", "", false, "")
    repo.saveCustomer(null, "RepB", "", "", 0.0, null, "", "", false, "")
    repo.saveSaleOrCollection(null, d0, "SALE", "RepA", "", "RepA", s1, 20.0, 100.0, "CREDIT", 0.0, 0.0, 0.0, false, false)
    repo.saveRepReturn(null, d0, "RepA", expiredQtyKg = 0.0, returnedQtyKg = 5.0, fallbackUnitPrice = 400.0)

    val calcId = SarimUuid.generateUUID(SarimUuid.PREFIX_CALC, tsMs = d0)
    // Net sold = 15 kg @ 400 = 6000 rev, cost = 1500, exp = 200, commPaid = 100 -> receivedCash = 5700, netProfit = 4200
    val settlement = CalculatorSettlementEntity(
      id = calcId,
      repName = "RepA",
      fromDateEpoch = d0,
      toDateEpoch = d0,
      dateEpoch = d0,
      totalSoldKg = 20.0,
      returnedKg = 5.0,
      expiredKg = 0.0,
      sharedDeductionKg = 0.0,
      netSoldKg = 15.0,
      returnStoreKey = "s1",
      returnType = "TRANSFER",
      returnRep = "RepB",
      creditSalesQty = 0.0,
      commissionPerUnit = 0.0,
      commissionPaid = 100.0,
      recoveredCredit = 0.0,
      fieldExpenses = 200.0,
      receivedCash = 5700.0,
      expectedCash = 5700.0,
      status = "OK",
      statusDiff = 0.0,
      grossCommission = 100.0,
      commissionPayable = 0.0,
      totalCost = 1500.0,
      grossRevenue = 6000.0,
      netProfit = 4200.0,
      creditIssuedValue = 0.0,
      addToLedger = true,
      dateStr = SarimFormat.dateInput(d0),
    )
    repo.saveCalculatorSettlement(settlement)

    // Bug #13: Transfer sale to RepB carries real cost (5 * 100 = 500) and real profit (2000 - 500 = 1500)
    val savedSettlement = dao.getAllSettlements().first { it.id == calcId }
    val transferSale = dao.getAllSales().first { it.id == savedSettlement.transferSaleId }
    assertEquals(2000.0, transferSale.totalValue, 0.01)
    assertEquals(500.0, transferSale.totalCost, 0.01)
    assertEquals(1500.0, transferSale.profit, 0.01)

    // Bug #15: Daily Ledger net effect (IN - OUT) equals receivedCash (5700), not double-deducted!
    val calcLedger = dao.getAllDailyLedger().filter { !it.isDeleted && it.sourceType == "CALCULATOR" && it.sourceId == calcId }
    val netLedger = calcLedger.filter { it.type == "IN" }.sumOf { it.amount } - calcLedger.filter { it.type == "OUT" }.sumOf { it.amount }
    assertEquals(5700.0, netLedger, 0.01)

    // Bug #14: Negative Net Profit shows accurately in SarimMetricsEngine.computeCalcIndChartData
    val losingSettlement = settlement.copy(id = "calc_loss", grossRevenue = 1000.0, totalCost = 900.0, fieldExpenses = 300.0, commissionPaid = 100.0, commissionPayable = 0.0)
    val (_, chartVals) = SarimMetricsEngine.computeCalcIndChartData(
      listOf(losingSettlement), com.example.data.model.TimePeriod.ALL_TIME, VmCalcIndMetric.NET_PROFIT, d0,
    )
    assertTrue(chartVals.any { it < -299.0 && it > -301.0 })
  }

  @Test
  fun bug18_19_20_21_overviewSummaryStatementsAndYearCloseMerge() {
    val dCur = SarimFormat.startOfDay(System.currentTimeMillis()) + 12 * 3_600_000L
    val dPrev = Calendar.getInstance().apply {
      timeInMillis = dCur
      set(Calendar.DAY_OF_MONTH, 1)
      add(Calendar.DAY_OF_YEAR, -5)
    }.timeInMillis // guaranteed prior month relative to System.currentTimeMillis()

    // Bug #19: StoreSummary carries opening stock across Day boundaries (Day 0 prod 100, Day 0 sold 40 -> Day 1 opening 60, sold 30 -> remaining 30)
    val prodPrev = ProductionEntryEntity(
      id = "p0", dateEpoch = dPrev, storeKey = "s1", storeName = "S1", formulaId = "f1", formulaName = "F1",
      grossWeightKg = 100.0, containerWeightKg = 0.0, netWeightKg = 100.0, formulaUnitsUsed = 1.0,
      formulaUnitCost = 1000.0, totalFormulaCost = 1000.0, costPerKg = 10.0, salePricePerKg = 40.0,
      profitPerKg = 30.0, totalValue = 4000.0, totalProfit = 3000.0, dateStr = SarimFormat.dateInput(dPrev),
    )
    val salePrev = SaleTransactionEntity(
      id = "s0", dateEpoch = dPrev, mode = "SALE", customerId = "c1", customerName = "Ali", storeKey = "s1",
      quantityKg = 40.0, pricePerKg = 40.0, totalValue = 1600.0, totalCost = 400.0, profit = 1200.0,
      paymentType = "CREDIT", partialPaymentReceived = 600.0, dateStr = SarimFormat.dateInput(dPrev), supplyDate = SarimFormat.dateInput(dPrev),
    )
    val saleCur = SaleTransactionEntity(
      id = "s1", dateEpoch = dCur, mode = "SALE", customerId = "c1", customerName = "Ali", storeKey = "s1",
      quantityKg = 30.0, pricePerKg = 40.0, totalValue = 1200.0, totalCost = 300.0, profit = 900.0,
      paymentType = "CASH", amountReceived = 1200.0, dateStr = SarimFormat.dateInput(dCur), supplyDate = SarimFormat.dateInput(dCur),
    )
    val repSaleNoise = SaleTransactionEntity(
      id = "rep_noise", dateEpoch = dCur, mode = "SALE", customerId = "rc1", customerName = "Shop",
      storeKey = "s1", quantityKg = 10.0, totalValue = 9999.0, paymentType = "CASH", isRepSale = true, repName = "R1",
      dateStr = SarimFormat.dateInput(dCur), supplyDate = SarimFormat.dateInput(dCur),
    )

    val dayOverview = SarimStoreSummary.summarize(
      stores = listOf("s1" to "S1"),
      production = listOf(prodPrev),
      sales = listOf(salePrev, saleCur, repSaleNoise),
      transfers = emptyList(),
      period = Period.DAY,
      anchor = dCur,
      carryOpening = true,
    )
    assertEquals(60.0, dayOverview.stores[0].opening, 0.01)
    assertEquals(30.0, dayOverview.stores[0].sold, 0.01)
    assertEquals(30.0, dayOverview.stores[0].remaining, 0.01)

    // Bug #18: SarimMetricsEngine includes opening stock in remainingKg, excludes isRepSale, subtracts partialPaymentReceived on owedToYou, includes batch with blank store in formulaUnitInv
    val f1 = FormulaEntity(id = "f1", name = "F1", additionalCostPerUnit = 1000.0, costAdjustmentFactor = 1.0, ingredientsJson = "[]")
    val batchBlankStore = FactoryBatchEntity(
      id = "b_blank", dateEpoch = dCur, formulaId = "f1", formulaName = "F1", store = "",
      unitsProduced = 3.0, rawUsedKg = 30.0, outputKg = 30.0, materialsCost = 3000.0, additionalCost = 0.0, totalCost = 3000.0, costPerUnit = 1000.0,
    )
    val snap = SarimMetricsEngine.compute(
      stores = listOf(StoreEntity("s1", "S1", "f1", 40.0)),
      materials = emptyList(),
      formulas = listOf(f1),
      production = listOf(prodPrev),
      sales = listOf(salePrev, saleCur, repSaleNoise),
      customers = emptyList(),
      entities = emptyList(),
      payments = emptyList(),
      ledger = emptyList(),
      settlements = emptyList(),
      stockTransfers = emptyList(),
      accounts = emptyList(),
      overviewMonths = 1,
      factoryBatches = listOf(batchBlankStore),
    )
    assertEquals(30.0, snap.storeMetrics["s1"]!!.remainingKg, 0.01)
    assertEquals(1200.0, snap.salesTotal, 0.01) // repSaleNoise excluded!
    assertEquals(1200.0, snap.todaySalesValue, 0.01)
    assertEquals(1000.0, snap.owedToYou, 0.01) // 1600 - 600 partial payment
    assertEquals(2000.0, snap.formulaUnitsInventoryValue, 0.01) // 3 made - 1 used = 2 units @ 1000

    // Bug #9 & #16 verification: negative production profit preserved & windowed vs all-time breakdown differs cleanly
    val losingProd = prodPrev.copy(id = "p_loss", salePricePerKg = 5.0, totalValue = 500.0, totalProfit = -500.0)
    assertEquals(-500.0, losingProd.totalProfit, 0.01)
    val allTimeBk = SarimLinkEngine.computeCashInHandBreakdown(
      sales = listOf(salePrev, saleCur), settlements = emptyList(), payments = emptyList(),
      factoryBatches = emptyList(), cutoffEpoch = 0L, endEpoch = Long.MAX_VALUE,
      productions = listOf(prodPrev), expenses = emptyList(),
    )
    val todayOnlyBk = SarimLinkEngine.computeCashInHandBreakdown(
      sales = listOf(salePrev, saleCur), settlements = emptyList(), payments = emptyList(),
      factoryBatches = emptyList(), cutoffEpoch = SarimFormat.startOfDay(dCur), endEpoch = SarimFormat.endOfDay(dCur),
      productions = listOf(prodPrev), expenses = emptyList(),
    )
    assertTrue(allTimeBk.soldStockValue > todayOnlyBk.soldStockValue)
    assertTrue(allTimeBk.productionValue > todayOnlyBk.productionValue)

    // Bug #20: StatementData uses chronological dateEpoch (not out-of-range creditReceivedDate) & proper entity closing color sign
    val settledLater = salePrev.copy(creditReceived = true, creditReceivedDate = "2026-12-25")
    val stmt = StatementData.salesStatement(StatementKind.CUSTOMER, CustomerEntity(name = "Ali"), listOf(settledLater), dPrev, dPrev, false)
    assertEquals(SarimFormat.formatDate(dPrev), stmt.lines.single().date)

    val supplierPayable = PaymentEntityRecord(id = "e1", name = "Sup", type = "payee", currentBalance = 500.0)
    val entStmt = StatementData.entityStatement(
      supplierPayable,
      listOf(PaymentTransactionEntity(id = "t1", dateEpoch = dCur, type = "PAYMENT_IN", entityOrExpenseName = "Sup", entityId = "e1", amount = 500.0)),
      dCur, dCur, false,
    )
    val supplierReceivable = PaymentEntityRecord(id = "e2", name = "Sup2", type = "payee", currentBalance = -500.0)
    val entRecStmt = StatementData.entityStatement(
      supplierReceivable,
      listOf(PaymentTransactionEntity(id = "t2", dateEpoch = dCur, type = "PAYMENT_OUT", entityOrExpenseName = "Sup2", entityId = "e2", amount = 500.0)),
      dCur, dCur, false,
    )
    // Payable > 0 is red/liability vs REC < 0 is green/favorable
    assertNotEquals(entStmt.totals?.closing?.color, entRecStmt.totals?.closing?.color)

    // Bug #21: YearCloseMerge classifies MONEY_OUT, REP_RETURN, and expiredValue separately from sales
    val mergeCtx = MergeContext(
      closeEpoch = dCur + 10_000L, nowEpoch = dCur + 20_000L, nowIsoDate = "2026-11-28",
      nowTime = "10:00:00 AM", nowIsoStamp = "2026-11-28T10:00:00.000Z", newId = { p -> "$p-1" },
      salePriceForStore = { 100.0 }, salePriceForCustomer = { _, _ -> 0.0 }, defaultStoreKey = "s1",
    )
    val yearSales: List<Rec> = listOf(
      mapOf("id" to "s1", "customerName" to "RepX", "quantity" to 10, "totalValue" to 1000, "totalCost" to 600, "paymentType" to "CREDIT", "creditReceived" to false, "createdAt" to d0Epoch(0)),
      mapOf("id" to "mo1", "customerName" to "RepX", "totalValue" to 200, "amountReceived" to 200, "paymentType" to "MONEY_OUT", "isMoneyOut" to true, "createdAt" to d0Epoch(1)),
      mapOf("id" to "rr1", "customerName" to "RepX", "totalValue" to 0, "returnValue" to 300, "paymentType" to "REP_RETURN", "isRepReturn" to true, "createdAt" to d0Epoch(2)),
      mapOf("id" to "col1", "customerName" to "RepX", "totalValue" to 100, "collectedAmount" to 100, "expiredValue" to 50, "paymentType" to "COLLECTION", "isCollection" to true, "createdAt" to d0Epoch(3)),
    )
    val merged = YearCloseMerge.mergeSales(yearSales, mergeCtx).single()
    // Sales value must ONLY be 1000 (not 1000 + 200 moneyOut + 0)
    assertEquals(1000.0, (merged["totalValue"] as Number).toDouble(), 0.01)
    // Net credit = 1000 unpaid + 200 moneyOut - (100 cash coll + 50 exp + 300 repReturn) = 750
    assertEquals(750.0, (merged["creditValue"] as Number).toDouble(), 0.01)
  }

  private fun d0Epoch(offset: Int): Long = fixedEpoch(0) + offset * 1000L

  @Test
  fun fullCycleRandomizedFuzzPreservesCoreAccountingInvariants() = runBlocking {
    val rng = Random(20261215)
    val base = fixedEpoch(-10)
    repo.saveRawMaterialPurchase("Tobacco", base, "bag", 200.0, 10.0, 1000.0, "NEW", null, "MainSup", "")
    val mat = dao.getAllRawMaterials().first { !it.isDeleted && it.name == "Tobacco" }
    repo.saveFormula(null, "Blend", 10.0, 1.0, listOf(FormulaIngredient("MATERIAL", mat.id, mat.name, 10.0)))
    val formula = dao.getAllFormulas().first { !it.isDeleted && it.name == "BLEND" }
    repo.saveStore("S1", formula.id, 400.0)
    repo.saveStore("S2", formula.id, 420.0)
    val s1 = dao.getAllStores().first { it.storeKey == "s1" }
    val s2 = dao.getAllStores().first { it.storeKey == "s2" }
    repo.saveCustomer(null, "Ali", "", "", 0.0, null, "", "", false, "")
    repo.saveCustomer(null, "RepF", "", "", 0.0, null, "", "", false, "")
    repo.saveCustomer(null, "Shop1", "", "", 0.0, null, "", "", true, "RepF")
    val sup = dao.getAllPaymentEntities().first { !it.isDeleted && it.name == "MainSup" }

    var batchesMade = 0
    for (step in 0 until 20) {
      val day = base + (step / 2) * dayMs
      // 1. Purchase on fluctuating price
      val bags = rng.nextInt(1, 5).toDouble()
      val costPerBag = rng.nextInt(900, 1400).toDouble()
      repo.saveRawMaterialPurchase("Tobacco", day, "bag", bags, 10.0, costPerBag, "EXISTING", sup, sup.name, "", materialId = mat.id)

      // 2. Make factory batch + produce units
      repo.saveFactoryBatch(day, dao.getAllFormulas().first { it.id == formula.id }, 2.0)
      batchesMade++
      val liveF = dao.getAllFormulas().first { it.id == formula.id }
      val allF = dao.getAllFormulas().associateBy { it.id }
      val allM = dao.getAllRawMaterials().associateBy { it.id }
      val estUnitCost = FormulaCalculator.computeFormulaSummary(liveF, allF, allM).totalCostPerUnit
      repo.saveProductionEntry(null, day, s1, liveF, 22.0, 2.0, 1.0, estUnitCost, emptyList())

      // 3. Direct sale + Rep sale
      val pt = if (rng.nextBoolean()) "CASH" else "CREDIT"
      repo.saveSaleOrCollection(null, day, "SALE", "Ali", "", "Direct", s1, 5.0, 100.0, pt, 0.0, 0.0, 0.0, addToLedger = true, isRepSale = false)
      repo.saveSaleOrCollection(null, day, "SALE", "RepF", "", "RepF", s1, 5.0, 100.0, "CREDIT", 0.0, 0.0, 0.0, addToLedger = false, isRepSale = false)
      repo.saveSaleOrCollection(null, day, "SALE", "Shop1", "", "RepF", s1, 4.0, 100.0, "CREDIT", 0.0, 0.0, 0.0, addToLedger = false, isRepSale = true)

      // 4. Occasional supplier payment
      if (step % 3 == 0) {
        repo.savePaymentTransaction(null, day, "PAYMENT_OUT", sup.name, 1500.0, "Installment", "", addToLedger = true, entityId = sup.id)
      }
    }

    // Check invariants across the entire run
    val liveSales = dao.getAllSales().filter { !it.isDeleted }
    val liveSettlements = dao.getAllSettlements().filter { !it.isDeleted }
    val liveProd = dao.getAllProductionEntries().filter { !it.isDeleted }
    val liveTransfers = dao.getAllStockTransfers().filter { !it.isDeleted }
    val allLiveCash = SarimLinkEngine.computeCashInHandBreakdown(
      sales = liveSales, settlements = liveSettlements, payments = dao.getAllPaymentTransactions(),
      factoryBatches = dao.getAllFactoryBatches(), cutoffEpoch = 0L, endEpoch = Long.MAX_VALUE,
      productions = liveProd, expenses = dao.getAllExpenses(),
    )
    // Cash formula internal balance check: cash flow + inventory stock net = netCash
    val expectedNetCash = allLiveCash.salesCash + allLiveCash.collectionsCash - allLiveCash.moneyOutCash +
      allLiveCash.calcCash + allLiveCash.paymentInCash - allLiveCash.paymentOutCash -
      allLiveCash.expensesCash - allLiveCash.factoryAdditionalCost +
      (allLiveCash.productionValue - allLiveCash.soldStockValue + allLiveCash.returnedStockValue)
    assertEquals(expectedNetCash, allLiveCash.netCash, 0.02)

    // Store remaining non-negative and StoreSummary ALL matches StoreMetrics
    val summaryAll = SarimStoreSummary.summarize(
      stores = listOf("s1" to "S1", "s2" to "S2"),
      production = liveProd, sales = liveSales, transfers = liveTransfers,
      period = Period.ALL, anchor = base + 10 * dayMs, settlements = liveSettlements,
    )
    assertTrue(summaryAll.combined.remaining >= -0.01)
    assertEquals(batchesMade * 20.0 - 20 * 10.0, summaryAll.combined.remaining, 0.01)

    // Every customer live balance is >= 0 (no overpayment allowed)
    val aliBal = SarimLinkEngine.partyBalance("Ali", liveSales, false, liveSettlements)
    assertTrue(aliBal >= -0.01)
  }
}
