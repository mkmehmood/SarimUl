package com.example

import com.example.data.ai.AuditCode
import com.example.data.ai.AuditInput
import com.example.data.ai.DataAuditEngine
import com.example.data.local.*
import com.example.data.model.FormulaIngredient
import com.example.data.model.LineItemBreakdown
import com.example.data.model.SarimUuid
import com.example.data.remote.InMemoryKvStorePersistence
import com.example.data.remote.UuidSyncRegistry
import com.example.data.repository.FormulaCalculator
import com.example.data.repository.FormulaPool
import com.example.data.repository.MixIngredient
import com.example.data.repository.SarimFormulaEngine
import com.example.data.repository.SarimLinkEngine
import com.example.data.repository.SarimRepository
import com.example.data.repository.SarimStockCheck
import com.example.data.repository.SarimStoreSummary
import com.example.util.CostIndex
import com.example.util.SarimFormat
import com.example.util.StatementData
import com.example.util.StatementKind
import com.example.viewmodel.SarimMetricsEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

/**
 * Exhaustive multi-cycle end-to-end mathematical audit across every input field:
 * Raw Material Purchases -> Formulas & Factory Batches -> Production & Stock Transfers ->
 * Direct & Rep-Linked Sales + Rep Sub-Sales -> Calculator Settlements -> Payments, Entities,
 * Entity Transfers, Expenses & Daily Ledger -> Metrics, Statements & DataAuditEngine.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FullCycleMathAuditTest {

  private lateinit var dao: InMemorySarimDao
  private lateinit var safeReader: SafeSqliteCacheReader
  private lateinit var uuidReg: UuidSyncRegistry
  private lateinit var repo: SarimRepository

  private val dayMs = 24L * 60L * 60L * 1000L
  private val todayStart = SarimFormat.startOfDay(System.currentTimeMillis())
  private val d1 = todayStart - 4 * dayMs
  private val d2 = todayStart - 2 * dayMs
  private val d3 = todayStart - 1 * dayMs
  private val d4 = todayStart

  @Before
  fun setUp() {
    dao = InMemorySarimDao()
    safeReader = SafeSqliteCacheReader(dao)
    uuidReg = UuidSyncRegistry(InMemoryKvStorePersistence())
    repo = SarimRepository(dao, safeReader, uuidReg)
  }

  private suspend fun snap(): com.example.viewmodel.BusinessSnapshot = SarimMetricsEngine.compute(
    stores = dao.getAllStores(),
    materials = dao.getAllRawMaterials(),
    formulas = dao.getAllFormulas(),
    production = dao.getAllProductionEntries(),
    sales = dao.getAllSales(),
    customers = SarimLinkEngine.withLiveDebt(dao.getAllCustomers(), dao.getAllSales(), dao.getAllSettlements()),
    entities = SarimLinkEngine.withLiveEntityBalances(
      dao.getAllPaymentEntities(),
      dao.getAllRawMaterials(),
      dao.getAllPurchases(),
      dao.getAllPaymentTransactions(),
      paymentTransfers = dao.getAllPaymentTransfers(),
    ),
    payments = dao.getAllPaymentTransactions(),
    ledger = dao.getAllDailyLedger(),
    settlements = dao.getAllSettlements(),
    stockTransfers = dao.getAllStockTransfers(),
    accounts = dao.getAllAccounts(),
    factoryBatches = dao.getAllFactoryBatches(),
    expenses = dao.getAllExpenses(),
    purchases = dao.getAllPurchases(),
    paymentTransfers = dao.getAllPaymentTransfers(),
  )

  private suspend fun auditAll(): List<String> = DataAuditEngine.audit(
    AuditInput(
      customers = dao.getAllCustomers(),
      sales = dao.getAllSales(),
      settlements = dao.getAllSettlements(),
      paymentEntities = dao.getAllPaymentEntities(),
      paymentTransactions = dao.getAllPaymentTransactions(),
      paymentTransfers = dao.getAllPaymentTransfers(),
      expenses = dao.getAllExpenses(),
      rawMaterials = dao.getAllRawMaterials(),
      purchases = dao.getAllPurchases(),
      batches = dao.getAllFactoryBatches(),
      production = dao.getAllProductionEntries(),
      stockTransfers = dao.getAllStockTransfers(),
      dailyLedger = dao.getAllDailyLedger(),
    ),
    nowMillis = todayStart + 12 * 3600_000L,
  ).findings.map { "${it.code}:${it.title}" }

  // =========================================================================
  // 1. Complete 3-Cycle Integrated Stress Run (touching every input field)
  // =========================================================================
  @Test
  fun fullThreeCyclePipeline_allInputFields_conserveMassMoneyAndLedgers() = runBlocking {
    // Seed CHORA + primary entities & reps
    repo.saveRawMaterialPurchase("CHORA", d1, "kg", 20.0, 1.0, 40.0, "NONE", null, "", "")
    repo.savePaymentEntity(null, "Meezan Bank", "0300-111", "IBAN-1", "P-1", "DEBIT", 5_000.0, "", "Karachi", "Bank", "Opening rec")
    repo.savePaymentEntity(null, "Lahore Trader", "0300-222", "JazzCash", "P-2", "CREDIT", 2_000.0, "", "Lahore", "Broker", "Opening pay")
    val bankEnt = dao.getAllPaymentEntities().first { it.name == "Meezan Bank" }
    val brokerEnt = dao.getAllPaymentEntities().first { it.name == "Lahore Trader" }

    // Purchase Raw Materials: NEW supplier, EXISTING supplier, NONE supplier
    repo.saveRawMaterialPurchase("Leaf A", d1, "bag", 4.0, 25.0, 2_500.0, "NEW", null, "Leaf Supply Co", "0311-0001") // 100kg @ 100/kg = 10,000
    val supLeaf = dao.getAllPaymentEntities().first { it.name == "Leaf Supply Co" }
    repo.saveRawMaterialPurchase("Flavor X", d1, "can", 5.0, 10.0, 2_000.0, "EXISTING", supLeaf, "", "") // 50kg @ 200/kg = 10,000
    repo.saveRawMaterialPurchase("Binder B", d1, "box", 10.0, 5.0, 500.0, "NONE", null, "", "") // 50kg @ 100/kg = 5,000

    val leafMat = dao.getAllRawMaterials().first { it.name == "Leaf A" && !it.isDeleted }
    val flavorMat = dao.getAllRawMaterials().first { it.name == "Flavor X" && !it.isDeleted }
    val binderMat = dao.getAllRawMaterials().first { it.name == "Binder B" && !it.isDeleted }
    val choraMat = dao.getAllRawMaterials().first { it.name == "CHORA" && !it.isDeleted }

    // Formulas: nested sub-formula + two main store formulas (with additionalCostPerUnit & costAdjustmentFactor)
    repo.saveFormula(
      editingId = null,
      name = "Base Premix",
      additionalCost = 50.0,
      costFactor = 1.0,
      ingredients = listOf(
        FormulaIngredient("MATERIAL", flavorMat.id, flavorMat.name, 2.0),
        FormulaIngredient("MATERIAL", binderMat.id, binderMat.name, 2.0),
      ),
    )
    val baseFormula = dao.getAllFormulas().first { it.name.equals("Base Premix", true) && !it.isDeleted }
    // MixCalc + PlanBatch/Correction checks
    val baseBatchPlan = SarimFormulaEngine.planBatch(
      listOf(MixIngredient(flavorMat.id, flavorMat.name, 2.0), MixIngredient(binderMat.id, binderMat.name, 2.0)),
      mode = "units",
      value = 4.0,
    )
    assertEquals(16.0, baseBatchPlan.totalWeight, 0.01)
    repo.saveMixCalc(
      SavedMixCalcEntity(
        kind = "BATCHING",
        name = "Premix 4x",
        formulaId = baseFormula.id,
        formulaName = baseFormula.name,
        unit = "kg",
        mode = "UNITS",
        inputValue = 4.0,
        summaryText = "16.0 kg",
      ),
    )

    repo.saveFormula(
      editingId = null,
      name = "Gold Blend",
      additionalCost = 100.0,
      costFactor = 1.1,
      ingredients = listOf(
        FormulaIngredient("MATERIAL", leafMat.id, leafMat.name, 10.0),
        FormulaIngredient("FORMULA", baseFormula.id, baseFormula.name, 4.0),
        FormulaIngredient("MATERIAL", choraMat.id, choraMat.name, 1.0),
      ),
    )
    repo.saveFormula(
      editingId = null,
      name = "Silver Blend",
      additionalCost = 60.0,
      costFactor = 1.0,
      ingredients = listOf(
        FormulaIngredient("MATERIAL", leafMat.id, leafMat.name, 8.0),
        FormulaIngredient("MATERIAL", binderMat.id, binderMat.name, 2.0),
      ),
    )
    val goldF = dao.getAllFormulas().first { it.name.equals("Gold Blend", true) && !it.isDeleted }
    val silverF = dao.getAllFormulas().first { it.name.equals("Silver Blend", true) && !it.isDeleted }

    // Stores
    repo.saveStore("Gold Store", goldF.id, 300.0)
    repo.saveStore("Silver Store", silverF.id, 260.0)
    val goldStore = dao.getAllStores().first { it.name.equals("Gold Store", true) }
    val silverStore = dao.getAllStores().first { it.name.equals("Silver Store", true) }
    repo.setDefaultStore(goldStore.storeKey)

    // Customers & Reps
    repo.saveSalesReps(listOf("Rep A", "Rep B"))
    repo.saveCustomer(null, "Direct Walk", "0321-1", "Market 1", 1_000.0, 320.0, "D1", "", false, "")
    repo.saveCustomer(null, "Direct Wholesale", "0321-2", "Market 2", 0.0, null, "D2", "", false, "")
    repo.saveCustomer(null, "Rep A Contact", "0321-3", "Route A", 0.0, 290.0, "R1", "", false, "")
    repo.saveCustomer(null, "Rep A Buyer 1", "0333-1", "Shop 1", 500.0, 305.0, "RA1", "", true, "Rep A")
    repo.saveCustomer(null, "Rep A Buyer 2", "0333-2", "Shop 2", 0.0, null, "RA2", "", true, "Rep A")
    repo.saveCustomer(null, "Rep B Buyer 1", "0333-3", "Shop 3", 0.0, 310.0, "RB1", "", true, "Rep B")

    // ===================== CYCLE 1 (d1) =====================
    // Storeless batch for sub-formula + store batches for Gold & Silver
    repo.saveFactoryBatch(d1, baseFormula, 2.0) // store = ""
    repo.saveFactoryBatch(d1, goldF, 4.0)
    repo.saveFactoryBatch(d1, silverF, 3.0)

    // Production into Gold Store (gross 62 - cont 2 = 60kg, using 4 units) & Silver Store (32 - 2 = 30kg, using 3 units)
    repo.saveProductionEntry(null, d1, goldStore, goldF, 62.0, 2.0, 4.0, 0.0, emptyList())
    repo.saveProductionEntry(null, d1, silverStore, silverF, 32.0, 2.0, 3.0, 0.0, emptyList())

    // Stock Transfer: 10 kg from Gold -> Silver on d1
    repo.saveStockTransfer(goldStore, silverStore, d1, 10.0, "Balance Silver stock")

    val costIdx1 = CostIndex.build(dao.getAllProductionEntries())
    val goldCost1 = costIdx1.costPerKgOrFormula(goldStore.storeKey, SarimFormat.dateInput(d1), dao.getAllStores(), dao.getAllProductionEntries(), dao.getAllFormulas(), dao.getAllRawMaterials())
    val silverCost1 = costIdx1.costPerKgOrFormula(silverStore.storeKey, SarimFormat.dateInput(d1), dao.getAllStores(), dao.getAllProductionEntries(), dao.getAllFormulas(), dao.getAllRawMaterials())

    // Direct Sales on d1
    repo.saveSaleOrCollection(null, d1, "SALE", "Direct Walk", "", "Direct", goldStore, 15.0, goldCost1, "CREDIT", 0.0, 0.0, 0.0, false, false, notes = "C1 credit")
    repo.saveSaleOrCollection(null, d1, "SALE", "Direct Wholesale", "", "Direct", silverStore, 20.0, silverCost1, "CASH", 0.0, 0.0, 0.0, true, false, notes = "C1 cash")

    // Rep A delivery on d1 (25kg) + Rep Return on d1 (3kg returned, 1kg expired)
    repo.saveSaleOrCollection(null, d1, "SALE", "", "", "Rep A", goldStore, 25.0, goldCost1, "CREDIT", 0.0, 0.0, 0.0, false, false, notes = "C1 delivery Rep A")
    repo.saveRepReturn(null, d1, "Rep A", 1.0, 3.0, 290.0)

    // Rep A Sub-sales on d1: Cash 10kg to Buyer 2 (300/kg), Credit 11kg to Buyer 1 (305/kg), Collection from Buyer 1 (1,500 cash + 1kg expired)
    repo.saveSaleOrCollection(null, d1, "SALE", "Rep A Buyer 2", "", "Rep A", goldStore, 10.0, goldCost1, "CASH", 0.0, 0.0, 0.0, false, true, lat = 24.86, lng = 67.0)
    repo.saveSaleOrCollection(null, d1, "SALE", "Rep A Buyer 1", "", "Rep A", goldStore, 11.0, goldCost1, "CREDIT", 0.0, 0.0, 0.0, false, true, lat = 24.87, lng = 67.01)
    repo.saveSaleOrCollection(null, d1, "COLLECTION", "Rep A Buyer 1", "", "Rep A", goldStore, 0.0, 0.0, "COLLECTION", 1_500.0, 1.0, 0.0, false, true)

    // Calculator Settlement Cycle 1 for Rep A (remaining sold: 25kg delivered, 3kg ret -> Silver, 1kg exp, 1kg shared -> 20kg net; 11kg credit, 1,500 recovered)
    val netSold1 = 20.0
    val unitPrice1 = 300.0
    val creditVal1 = 11.0 * unitPrice1
    val grossRev1 = netSold1 * unitPrice1
    val commPerUnit1 = 5.0
    val grossComm1 = netSold1 * commPerUnit1
    val commPaid1 = 60.0
    val fieldExp1 = 140.0
    val cashQty1 = netSold1 - 11.0
    val expected1 = cashQty1 * unitPrice1 + 1_500.0 - fieldExp1 - commPaid1
    repo.saveCalculatorSettlement(
      CalculatorSettlementEntity(
        repName = "Rep A",
        fromDateEpoch = d1,
        toDateEpoch = d1,
        dateEpoch = d1,
        totalSoldKg = 25.0,
        returnedKg = 3.0,
        expiredKg = 1.0,
        sharedDeductionKg = 1.0,
        netSoldKg = netSold1,
        returnStoreKey = silverStore.storeKey,
        returnType = "RETURN",
        creditSalesQty = 11.0,
        commissionPerUnit = commPerUnit1,
        commissionPaid = commPaid1,
        commissionItemsJson = JsonCodecs.encodeLineItems(listOf(LineItemBreakdown("Fuel", commPaid1))),
        recoveredCredit = 1_500.0,
        fieldExpenses = fieldExp1,
        expenseItemsJson = JsonCodecs.encodeLineItems(listOf(LineItemBreakdown("Travel", fieldExp1))),
        receivedCash = expected1 - 100.0,
        expectedCash = expected1,
        status = "SHORT",
        statusDiff = -100.0,
        grossCommission = grossComm1,
        commissionPayable = grossComm1 - commPaid1,
        totalCost = SarimLinkEngine.round2(netSold1 * goldCost1),
        grossRevenue = grossRev1,
        netProfit = SarimLinkEngine.round2(grossRev1 - netSold1 * goldCost1),
        creditIssuedValue = creditVal1,
        addToLedger = true,
      ),
    )

    // ===================== CYCLE 2 (d2 -> price escalation & transfers) =====================
    repo.saveRawMaterialPurchase("Leaf A", d2, "bag", 2.0, 25.0, 3_500.0, "EXISTING", supLeaf, "", "", materialId = leafMat.id) // +50kg @ 140/kg = 7,000
    repo.saveFactoryBatch(d2, goldF, 3.0)
    repo.saveProductionEntry(null, d2, goldStore, goldF, 48.0, 3.0, 3.0, 0.0, emptyList()) // +45kg
    val costIdx2 = CostIndex.build(dao.getAllProductionEntries())
    val goldCost2 = costIdx2.costPerKgOrFormula(goldStore.storeKey, SarimFormat.dateInput(d2), dao.getAllStores(), dao.getAllProductionEntries(), dao.getAllFormulas(), dao.getAllRawMaterials())

    // Direct Collection + MONEY_OUT (recorded on d4 after d4-recorded direct sale)
    repo.saveSaleOrCollection(null, d4, "COLLECTION", "Direct Walk", "", "Direct", goldStore, 0.0, 0.0, "COLLECTION", 2_000.0, 2.0, 0.0, true, false)
    repo.saveSaleOrCollection(null, d4, "MONEY_OUT", "Direct Walk", "", "Direct", null, 0.0, 0.0, "MONEY_OUT", 500.0, 0.0, 0.0, true, false, notes = "Advance refund")

    // Rep A delivery 30kg -> Rep A keeps 10kg net, transfers 20kg to Rep B in Calculator!
    repo.saveSaleOrCollection(null, d2, "SALE", "", "", "Rep A", goldStore, 30.0, goldCost2, "CREDIT", 0.0, 0.0, 0.0, false, false)
    val netSold2 = 10.0
    val expected2 = netSold2 * unitPrice1
    repo.saveCalculatorSettlement(
      CalculatorSettlementEntity(
        repName = "Rep A",
        fromDateEpoch = d2,
        toDateEpoch = d2,
        dateEpoch = d2,
        totalSoldKg = 30.0,
        returnedKg = 20.0,
        expiredKg = 0.0,
        sharedDeductionKg = 0.0,
        netSoldKg = netSold2,
        returnStoreKey = "",
        returnType = "TRANSFER",
        returnRep = "Rep B",
        creditSalesQty = 0.0,
        commissionPerUnit = 0.0,
        commissionPaid = 0.0,
        recoveredCredit = 0.0,
        fieldExpenses = 0.0,
        receivedCash = expected2 + 250.0,
        expectedCash = expected2,
        status = "OVER",
        statusDiff = 250.0,
        grossCommission = 0.0,
        commissionPayable = 0.0,
        totalCost = SarimLinkEngine.round2(netSold2 * goldCost2),
        grossRevenue = expected2,
        netProfit = SarimLinkEngine.round2(expected2 - netSold2 * goldCost2),
        creditIssuedValue = 0.0,
        addToLedger = true,
      ),
    )

    // ===================== CYCLE 3 (d3 -> Rep B + Payments + Transfers + Daily Ledger) =====================
    repo.saveFactoryBatch(d3, silverF, 1.0)
    repo.saveProductionEntry(null, d3, silverStore, silverF, 21.0, 1.0, 1.0, 0.0, emptyList())
    val costIdx3 = CostIndex.build(dao.getAllProductionEntries())
    val goldCost3 = costIdx3.costPerKgOrFormula(goldStore.storeKey, SarimFormat.dateInput(d3), dao.getAllStores(), dao.getAllProductionEntries(), dao.getAllFormulas(), dao.getAllRawMaterials())

    // Rep B sells 15kg Credit to Rep B Buyer 1 and settles Cycle 3 (total 20kg transferred from Rep A -> 15kg credit, 5kg cash)
    repo.saveSaleOrCollection(null, d3, "SALE", "Rep B Buyer 1", "", "Rep B", goldStore, 15.0, goldCost3, "CREDIT", 0.0, 0.0, 0.0, false, true)
    val repBRev = 20.0 * unitPrice1
    val repBExpected = 5.0 * unitPrice1
    repo.saveCalculatorSettlement(
      CalculatorSettlementEntity(
        repName = "Rep B",
        fromDateEpoch = d2,
        toDateEpoch = d3,
        dateEpoch = d3,
        totalSoldKg = 20.0,
        returnedKg = 0.0,
        expiredKg = 0.0,
        sharedDeductionKg = 0.0,
        netSoldKg = 20.0,
        creditSalesQty = 15.0,
        commissionPerUnit = 4.0,
        commissionPaid = 0.0,
        recoveredCredit = 0.0,
        fieldExpenses = 0.0,
        receivedCash = repBExpected,
        expectedCash = repBExpected,
        status = "OK",
        statusDiff = 0.0,
        grossCommission = 80.0,
        commissionPayable = 80.0,
        totalCost = SarimLinkEngine.round2(20.0 * goldCost3),
        grossRevenue = repBRev,
        netProfit = SarimLinkEngine.round2(repBRev - 20.0 * goldCost3),
        creditIssuedValue = 15.0 * unitPrice1,
        addToLedger = true,
      ),
    )

    // Payments: pay supplier partial + pay extra advance, broker IN, expense, bank-to-broker transfer, manual Daily Ledger TRANSFER
    repo.savePaymentTransaction(null, d3, "PAYMENT_OUT", supLeaf.name, 12_000.0, "Partial supplier payout", "", true, entityId = supLeaf.id)
    repo.savePaymentTransaction(null, d3, "PAYMENT_IN", brokerEnt.name, 3_000.0, "Loan from trader", "", true, entityId = brokerEnt.id)
    repo.savePaymentTransaction(null, d3, "EXPENSE", "Electricity", 1_200.0, "Factory power", "", true, category = "Utilities")
    // Transfer 1,000 from Lahore Trader (has opening 2,000 + IN 3,000 = 5,000) to Meezan Bank (opening -5,000 -> -4,000)
    val latestBroker = dao.getAllPaymentEntities().first { it.id == brokerEnt.id }
    val latestBank = dao.getAllPaymentEntities().first { it.id == bankEnt.id }
    repo.savePaymentTransfer(latestBroker, latestBank, d3, 1_000.0, "Shift payable to bank", "")
    repo.saveDailyLedgerEntry(null, d4, "TRANSFER", 2_500.0, "Cash", "Bank", "Internal", "TR-1", "Deposit", "Transfer", scope = "BUSINESS")

    // -------------------- ASSERT INVARIANTS ACROSS ALL ENGINES --------------------
    val s = snap()

    // A. Formula pool conservation: produced - used == available
    dao.getAllFormulas().filter { !it.isDeleted }.forEach { f ->
      val prodUnits = dao.getAllFactoryBatches().filter { !it.isDeleted && it.formulaId == f.id }.sumOf { it.unitsProduced }
      val usedUnits = dao.getAllProductionEntries().filter { !it.isDeleted && !it.isReturn && it.formulaId == f.id }.sumOf { it.formulaUnitsUsed }
      assertEquals("Formula pool mismatch on ${f.name}", prodUnits - usedUnits, f.unitsAvailable, 0.001)
      assertEquals("Formula unitsUsed mismatch on ${f.name}", usedUnits, f.unitsUsed, 0.001)
    }

    // B. Formula Units Inventory Value in Metrics MUST include storeless sub-formula batches (Base Premix has 2.0 produced, 0 direct prod used? Wait: Gold used Base Premix via sub-formula in factory, Base Premix batches had 2.0 unitsProduced with store=""!)
    val poolValueExpected = dao.getAllFormulas().filter { !it.isDeleted }.sumOf { f ->
      val uc = s.formulaSummaries[f.id]?.totalCostPerUnit ?: 0.0
      val batches = dao.getAllFactoryBatches().filter { !it.isDeleted && it.formulaId == f.id }.sumOf { it.unitsProduced }
      val used = dao.getAllProductionEntries().filter { !it.isDeleted && !it.isReturn && it.formulaId == f.id }.sumOf { it.formulaUnitsUsed }
      (batches - used).coerceAtLeast(0.0) * uc
    }
    assertEquals(
      "BUG: formulaUnitsInventoryValue dropped storeless formula batches (store == \"\")",
      poolValueExpected,
      s.formulaUnitsInventoryValue,
      0.05,
    )

    // C. Overview Stock Sold Kg & Sales Cash+Credit must NOT double-count Rep sub-sales
    val expectedDirectSoldKg = (15.0 + 20.0 + 25.0 + 30.0) // Direct + Rep deliveries (excl. rep sub-sales 10, 11, 15!)
    assertEquals(
      "BUG: rangeSoldKg double-counts Rep sub-sales (isRepSale=true)",
      expectedDirectSoldKg,
      s.rangeSoldKg,
      0.01,
    )
    assertEquals(
      "BUG: salesTotal != rangeCashSalesTotal + rangeCreditSalesTotal",
      s.salesTotal,
      s.rangeCashSalesTotal + s.rangeCreditSalesTotal,
      0.01,
    )

    // D. Overview Owed To You & Direct Receivables must exclude Rep sub-sales & match live direct ledger balances
    assertEquals(
      "BUG: owedToYou must equal directReceivables + repReceivables (computeOutstandingCredits total)",
      SarimLinkEngine.round2(s.directReceivables + s.repReceivables),
      SarimLinkEngine.round2(s.owedToYou),
      0.01,
    )
    val expectedDirectLedgerReceivables = SarimLinkEngine.liveBalances(dao.getAllSales(), dao.getAllSettlements())
      .filterKeys { it.startsWith("false|") }
      .values
      .sum()
    assertEquals(
      "BUG: directReceivables disagrees with net direct customer/rep live balances",
      expectedDirectLedgerReceivables,
      s.directReceivables,
      0.01,
    )

    // E. Store remaining weight conservation across SarimMetricsEngine & SarimStoreSummary & SarimStockCheck
    // Gold: produced 60+45=105, trOut 10, sold 15+25+30=70 -> remaining 25kg
    // Silver: produced 30+20=50, trIn 10, retIn 3, sold 20 -> remaining 43kg
    assertEquals(25.0, s.storeMetrics[goldStore.storeKey]!!.remainingKg, 0.01)
    assertEquals(43.0, s.storeMetrics[silverStore.storeKey]!!.remainingKg, 0.01)
    assertEquals(68.0, s.remainingKg, 0.01)

    // F. Entity live balances MUST include PaymentTransferEntity (Broker = 2000+3000-1000 = +4000, Bank = -5000+1000 = -4000)
    val liveEnts = SarimLinkEngine.withLiveEntityBalances(
      dao.getAllPaymentEntities(), dao.getAllRawMaterials(), dao.getAllPurchases(), dao.getAllPaymentTransactions(), paymentTransfers = dao.getAllPaymentTransfers(),
    )
    val liveSup = liveEnts.first { it.id == supLeaf.id }
    val liveBroker = liveEnts.first { it.id == brokerEnt.id }
    val liveBank = liveEnts.first { it.id == bankEnt.id }
    // Supplier: 10,000 + 10,000 + 7,000 - 12,000 = 15,000
    assertEquals(15_000.0, liveSup.currentBalance, 0.01)
    assertEquals(4_000.0, liveBroker.currentBalance, 0.01)
    assertEquals(-4_000.0, liveBank.currentBalance, 0.01)
    assertEquals(
      "BUG: Metrics supplierPayables + entityPayables - entityReceivables disagrees with live entity balances",
      15_000.0 + 4_000.0 - 4_000.0,
      s.supplierPayables + s.entityPayables - s.entityReceivables,
      0.01,
    )

    // G. StatementData entity closing balance must match live entity balance for Bank & Broker (even with transfers!)
    val brokerStmt = StatementData.entityStatement(
      liveBroker,
      dao.getAllPaymentTransactions().filter { it.entityId == liveBroker.id },
      0L,
      Long.MAX_VALUE,
      false,
    )
    assertEquals("Net Balance: 4,000", brokerStmt.closingLabel)

    // H. Customer statement & stored currentCredit & withLiveDebt parity
    val liveCusts = SarimLinkEngine.withLiveDebt(dao.getAllCustomers(), dao.getAllSales(), dao.getAllSettlements())
    liveCusts.forEach { lc ->
      val raw = dao.getAllCustomers().first { it.id == lc.id }
      assertEquals("Stored currentCredit drifted from live debt for ${lc.name}", lc.currentCredit, raw.currentCredit, 0.01)
      val cSales = dao.getAllSales().filter {
        !it.isDeleted && it.isRepSale == lc.isRepCustomer && !SarimLinkEngine.isRepLinkedAdminSale(it) &&
          !it.isRepReturn && (it.customerId == lc.id || it.customerName.equals(lc.name, true))
      }
      val spec = StatementData.salesStatement(
        if (lc.isRepCustomer) StatementKind.REP else StatementKind.CUSTOMER,
        lc,
        cSales,
        0L,
        Long.MAX_VALUE,
        false,
        dao.getAllSettlements(),
      )
      val signedBal = SarimLinkEngine.partyBalance(lc.name, dao.getAllSales(), lc.isRepCustomer, dao.getAllSettlements())
      assertEquals(signedBal.coerceAtLeast(0.0), lc.currentCredit, 0.01)
      val expectedClos = when {
        abs(signedBal) < 0.01 -> "SETTLED"
        signedBal > 0 -> SarimFormat.formatRs(signedBal, false, false)
        else -> "OVERPAID ${SarimFormat.formatRs(-signedBal, false, false)}"
      }
      assertEquals("Statement closing mismatch for ${lc.name}", expectedClos, spec.closingForText)
    }

    // I. DataAuditEngine should report NO broken payment transfers or phantom errors on a clean run!
    val findings = auditAll()
    assertFalse(
      "BUG: DataAuditEngine falsely flagged clean PaymentTransfer as BROKEN_PAYMENT_TRANSFER: $findings",
      findings.any { it.startsWith("${AuditCode.BROKEN_PAYMENT_TRANSFER}:") },
    )
    Unit
  }

  // =========================================================================
  // 2. Targeted Bug Verification Scenarios (Each pins a concrete math flaw)
  // =========================================================================

  @Test
  fun lotEditAfterPartialConsumption_preservesConsumedStockAndValue() = runBlocking {
    // Lot1: 40 kg @ 100/kg = 4,000; Lot2: 60 kg @ 200/kg = 12,000 -> total 100kg, avg = 160/kg
    repo.saveRawMaterialPurchase("Tobacco", d1, "bag", 4.0, 10.0, 1_000.0, "NONE", null, "", "")
    val mat = dao.getAllRawMaterials().first { it.name == "Tobacco" && !it.isDeleted }
    repo.saveRawMaterialPurchase("Tobacco", d1, "bag", 6.0, 10.0, 2_000.0, "NONE", null, "", "", materialId = mat.id)
    val lot2 = dao.getAllPurchases().filter { !it.isDeleted && it.materialId == mat.id }.maxBy { it.totalAmount }

    // Consume 50 kg in factory (stockKg drops from 100 -> 50)
    repo.saveFormula(null, "Mix", 0.0, 1.0, listOf(FormulaIngredient("MATERIAL", mat.id, mat.name, 10.0)))
    val f = dao.getAllFormulas().first { !it.isDeleted }
    repo.saveFactoryBatch(d1, f, 5.0)
    assertEquals(50.0, dao.getAllRawMaterials().first { it.id == mat.id }.stockKg, 0.001)

    // Edit Lot2 price only (60kg stays 60kg, price rises 2,000 -> 2,500 per bag => +3,000 totalAmount)
    repo.saveRawMaterialPurchase("Tobacco", d1, "bag", 6.0, 10.0, 2_500.0, "NONE", null, "", "", editingLotId = lot2.id, materialId = mat.id)
    val afterMat = dao.getAllRawMaterials().first { it.id == mat.id }
    // Stock MUST remain 50.0 kg (not jump to 60.0 kg phantom stock!)
    assertEquals("Phantom stock invented on lot edit after partial consumption!", 50.0, afterMat.stockKg, 0.001)
    assertEquals(100.0, afterMat.collectedKg, 0.001)
    assertTrue("avgCostPerKg must stay positive weighted cost", afterMat.avgCostPerKg > 180.0)
  }

  @Test
  fun lotEditAfterPartialSupplierPayment_preservesAlreadyPaidAmount() = runBlocking {
    // Buy 100 kg @ 100/kg = 10,000 from NEW supplier -> payable 10,000
    repo.saveRawMaterialPurchase("Flavor", d1, "bag", 10.0, 10.0, 1_000.0, "NEW", null, "Sup A", "")
    val sup = dao.getAllPaymentEntities().first { it.name == "Sup A" }
    val lot = dao.getAllPurchases().first { !it.isDeleted }
    val mat = dao.getAllRawMaterials().first { it.id == lot.materialId }

    // Pay 6,000 against the lot -> lot.totalPayable = 4,000, sup = 4,000
    repo.savePaymentTransaction(null, d2, "PAYMENT_OUT", sup.name, 6_000.0, "Partial", "", false, entityId = sup.id)
    assertEquals(4_000.0, dao.getAllPurchases().first { it.id == lot.id }.totalPayable, 0.01)

    // Edit lot cost up from 10,000 -> 12,000 -> 6,000 was already paid, so remaining payable MUST be 6,000!
    repo.saveRawMaterialPurchase(
      "Flavor", d1, "bag", 10.0, 10.0, 1_200.0, "EXISTING", sup, "", "",
      editingLotId = lot.id, adjustSupplierPayable = true, materialId = mat.id,
    )
    val editedLot = dao.getAllPurchases().first { it.id == lot.id }
    val editedMat = dao.getAllRawMaterials().first { it.id == mat.id }
    val liveSup = SarimLinkEngine.withLiveEntityBalances(
      dao.getAllPaymentEntities(), dao.getAllRawMaterials(), dao.getAllPurchases(), dao.getAllPaymentTransactions(),
    ).first { it.id == sup.id }

    assertEquals("Already-paid 6,000 vanished from edited lot payable!", 6_000.0, editedLot.totalPayable, 0.01)
    assertEquals(6_000.0, editedMat.pendingSupplierAmount, 0.01)
    assertEquals(6_000.0, liveSup.currentBalance, 0.01)
  }

  @Test
  fun paymentInSupplierCreditShrink_isGuardedAgainstAlreadyConsumedCredit() = runBlocking {
    repo.saveRawMaterialPurchase("Spice", d1, "bag", 1.0, 10.0, 1_000.0, "NEW", null, "Sup Credit", "")
    val sup = dao.getAllPaymentEntities().first { it.name == "Sup Credit" }
    val lot = dao.getAllPurchases().first { !it.isDeleted }

    // Pay off the 1,000 lot first
    repo.savePaymentTransaction(null, d1, "PAYMENT_OUT", sup.name, 1_000.0, "Settle lot", "", false, entityId = sup.id)
    // Add 5,000 supplier credit PAYMENT_IN
    val creditIn = repo.savePaymentTransaction(null, d2, "PAYMENT_IN", sup.name, 5_000.0, "Credit pool", "", false, entityId = sup.id)
    // Consume 4,000 of that credit via PAYMENT_OUT (now supplierCreditAmount on creditIn is 1,000; 4,000 consumed)
    val consumeOut = repo.savePaymentTransaction(null, d2, "PAYMENT_OUT", sup.name, 4_000.0, "Use 4k credit", "", false, entityId = sup.id)
    assertEquals(1_000.0, dao.getAllPaymentTransactions().first { it.id == creditIn.id }.supplierCreditAmount, 0.01)

    // Trying to shrink creditIn from 5,000 below consumed 4,000 (to 1,000) MUST throw instead of corrupting credit ledger!
    assertThrows(IllegalStateException::class.java) {
      runBlocking {
        repo.savePaymentTransaction(creditIn.id, d2, "PAYMENT_IN", sup.name, 1_000.0, "Shrunk illegally", "", false, entityId = sup.id)
      }
    }
    // Verify deleting consumeOut and then editing creditIn succeeds cleanly without phantom credit
    repo.deletePaymentTransaction(consumeOut.id)
    repo.savePaymentTransaction(creditIn.id, d2, "PAYMENT_IN", sup.name, 2_000.0, "Valid shrink", "", false, entityId = sup.id)
    assertEquals(2_000.0, dao.getAllPaymentTransactions().first { it.id == creditIn.id }.supplierCreditAmount, 0.01)
  }

  @Test
  fun saleDateEditAndLateProductionEntry_repriceSupplyDateSalesCorrectly() = runBlocking {
    repo.saveRawMaterialPurchase("Leaf", d1, "bag", 10.0, 10.0, 1_000.0, "NONE", null, "", "")
    val mat = dao.getAllRawMaterials().first { !it.isDeleted }
    repo.saveFormula(null, "Blend", 0.0, 1.0, listOf(FormulaIngredient("MATERIAL", mat.id, mat.name, 10.0)))
    val f = dao.getAllFormulas().first { !it.isDeleted }
    repo.saveStore("Main", f.id, 300.0)
    val store = dao.getAllStores().first { !it.isDeleted }
    repo.saveFactoryBatch(d1, f, 4.0)

    // Production on d1: cost = 100/kg (1 unit = 1,000 cost for 10 kg)
    repo.saveProductionEntry(null, d1, store, f, 10.0, 0.0, 1.0, 0.0, emptyList())
    // Production on d2: cost = 50/kg (1 unit = 1,000 cost for 20 kg)
    repo.saveProductionEntry(null, d2, store, f, 20.0, 0.0, 1.0, 0.0, emptyList())

    repo.saveCustomer(null, "Buyer", "", "", 0.0, null, "", "", false, "")
    val sale = repo.saveSaleOrCollection(null, d1, "SALE", "Buyer", "", "Direct", store, 5.0, 100.0, "CASH", 0.0, 0.0, 0.0, false, false)
    assertEquals(500.0, sale.totalCost, 0.01)

    // Move direct sale's picked supplyDate from d1 to d2 -> cost MUST update from d1 (100/kg -> 500) to d2 (50/kg -> 250)
    val moved = repo.saveSaleOrCollection(sale.id, d2, "SALE", "Buyer", "", "Direct", store, 5.0, 50.0, "CASH", 0.0, 0.0, 0.0, false, false)
    assertEquals("Moving sale to d2 retained stale d1 cost!", 250.0, moved.totalCost, 0.01)

    // Now test backdated direct sale: record a sale today (d4) with supplyDate = d3 BEFORE d3 production exists, then add d3 production
    val backSale = repo.saveSaleOrCollection(null, d3, "SALE", "Buyer", "", "Direct", store, 5.0, 66.67, "CASH", 0.0, 0.0, 0.0, false, false, costSource = "store-average")
    assertEquals(SarimFormat.dateInput(d3), backSale.supplyDate)
    assertEquals(SarimFormat.dateInput(d4), backSale.dateStr)

    // Add d3 production yielding 25 kg for 1 unit (40/kg) -> MUST reprice backSale (totalCost = 200.0)
    repo.saveProductionEntry(null, d3, store, f, 25.0, 0.0, 1.0, 0.0, emptyList())
    val repriced = dao.getAllSales().first { it.id == backSale.id }
    assertEquals("repriceSalesForProductionDay ignored sale.supplyDate!", 200.0, repriced.totalCost, 0.01)
  }

  @Test
  fun customerZeroCustomPrice_collectionExpiredCredit_andMoneyOutGuard() = runBlocking {
    repo.saveRawMaterialPurchase("CHORA", d1, "kg", 10.0, 1.0, 40.0, "NONE", null, "", "")
    repo.saveRawMaterialPurchase("Leaf", d1, "bag", 10.0, 10.0, 1_000.0, "NONE", null, "", "")
    val mat = dao.getAllRawMaterials().first { it.name == "Leaf" }
    repo.saveFormula(null, "Blend", 0.0, 1.0, listOf(FormulaIngredient("MATERIAL", mat.id, mat.name, 10.0)))
    val f = dao.getAllFormulas().first { !it.isDeleted }
    repo.saveStore("Main", f.id, 300.0)
    val store = dao.getAllStores().first { !it.isDeleted }

    // Custom price stored as 0.0 must fall back to store price (300), not zero out the sale!
    repo.saveCustomer(null, "ZeroPriceCust", "", "", 0.0, 0.0, "", "", false, "")
    val sale = repo.saveSaleOrCollection(null, d2, "SALE", "ZeroPriceCust", "", "Direct", store, 10.0, 100.0, "CREDIT", 0.0, 0.0, 0.0, false, false)
    assertEquals(300.0, sale.pricePerKg, 0.01)
    assertEquals(3_000.0, sale.totalValue, 0.01)

    // Collect 2,400 cash + 2 kg expired CHORA (worth 600) on d4 -> customer becomes fully settled (0 debt, totalReceived = 3,000)
    val col = repo.saveSaleOrCollection(null, d4, "COLLECTION", "ZeroPriceCust", "", "Direct", store, 0.0, 0.0, "COLLECTION", 2_400.0, 2.0, 0.0, false, false)
    assertEquals(600.0, col.expiredValue, 0.01)
    val custAfter = dao.getAllCustomers().first { it.name == "ZeroPriceCust" }
    assertEquals(0.0, custAfter.currentCredit, 0.01)
    assertEquals("Customer stored totalReceived omitted expiredValue!", 3_000.0, custAfter.totalReceived, 0.01)

    // MONEY_OUT followed by dated COLLECTION that relies on MONEY_OUT: shrinking MONEY_OUT must be blocked cleanly!
    val mo = repo.saveSaleOrCollection(null, d1, "MONEY_OUT", "ZeroPriceCust", "", "Direct", null, 0.0, 0.0, "MONEY_OUT", 1_000.0, 0.0, 0.0, false, false)
    repo.saveSaleOrCollection(null, d1, "COLLECTION", "ZeroPriceCust", "", "Direct", store, 0.0, 0.0, "COLLECTION", 1_000.0, 0.0, 0.0, false, false)
    assertThrows(IllegalStateException::class.java) {
      runBlocking {
        repo.saveSaleOrCollection(mo.id, d1, "MONEY_OUT", "ZeroPriceCust", "", "Direct", null, 0.0, 0.0, "MONEY_OUT", 200.0, 0.0, 0.0, false, false)
      }
    }
    Unit
  }

  @Test
  fun calculatorQuickEdit_preservesEditedFromDateEpoch() = runBlocking {
    repo.saveCustomer(null, "Rep Q", "", "", 0.0, null, "", "", false, "")
    dao.upsertFormula(FormulaEntity(id = "f1", name = "F1"))
    repo.saveStore("Main", "f1", 300.0)
    val store = dao.getAllStores().first()
    repo.saveSaleOrCollection(null, d1, "SALE", "", "", "Rep Q", store, 10.0, 100.0, "CREDIT", 0.0, 0.0, 0.0, false, false)

    val orig = CalculatorSettlementEntity(
      id = "calc_q1",
      repName = "Rep Q",
      fromDateEpoch = d1,
      toDateEpoch = d2,
      dateEpoch = d2,
      totalSoldKg = 10.0,
      returnedKg = 0.0,
      expiredKg = 0.0,
      sharedDeductionKg = 0.0,
      netSoldKg = 10.0,
      creditSalesQty = 0.0,
      commissionPerUnit = 0.0,
      commissionPaid = 0.0,
      recoveredCredit = 0.0,
      fieldExpenses = 0.0,
      receivedCash = 3_000.0,
      expectedCash = 3_000.0,
      status = "OK",
      statusDiff = 0.0,
      grossCommission = 0.0,
      commissionPayable = 0.0,
      totalCost = 1_000.0,
      grossRevenue = 3_000.0,
      netProfit = 2_000.0,
      creditIssuedValue = 0.0,
      addToLedger = false,
      dateStr = SarimFormat.dateInput(d2),
    )
    repo.saveCalculatorSettlement(orig)

    // Quick edit changing fromDateEpoch from d1 to d2 (same totalSold/returned/expired/toDate)
    repo.saveCalculatorSettlement(orig.copy(fromDateEpoch = d2))
    val updated = dao.getAllSettlements().first { it.id == orig.id }
    assertEquals("Quick edit discarded user's edited fromDateEpoch!", d2, updated.fromDateEpoch)
  }

  @Test
  fun paymentTransferCashNeutrality_andEntityDeleteNoDoubleReversal() = runBlocking {
    repo.savePaymentEntity(null, "Vault A", "", "", "", "CREDIT", 10_000.0, "", "", "Bank", "")
    repo.savePaymentEntity(null, "Vault B", "", "", "", "DEBIT", 3_000.0, "", "", "Bank", "")
    val entA = dao.getAllPaymentEntities().first { it.name == "Vault A" }
    val entB = dao.getAllPaymentEntities().first { it.name == "Vault B" }

    // Transfer 4,000 from A (10k -> 6k) to B (-3k -> +1k)
    repo.savePaymentTransfer(entA, entB, d1, 4_000.0, "Internal rebalance", "")

    val breakdown = SarimLinkEngine.computeCashInHandBreakdown(
      sales = dao.getAllSales(),
      settlements = dao.getAllSettlements(),
      payments = dao.getAllPaymentTransactions(),
      factoryBatches = dao.getAllFactoryBatches(),
      paymentTransfers = dao.getAllPaymentTransfers(),
    )
    assertEquals("Internal transfer must not inflate external Payment IN", 0.0, breakdown.paymentInCash, 0.01)
    assertEquals("Internal transfer must not inflate external Payment OUT", 0.0, breakdown.paymentOutCash, 0.01)

    // Delete Vault A (cascades transfer delete) -> Vault B MUST return to -3,000 (not -7,000 from double reversal!)
    repo.deletePaymentEntity(entA.id)
    val entBAfter = SarimLinkEngine.withLiveEntityBalances(
      dao.getAllPaymentEntities(),
      dao.getAllRawMaterials(),
      dao.getAllPurchases(),
      dao.getAllPaymentTransactions(),
      paymentTransfers = dao.getAllPaymentTransfers(),
    ).first { it.id == entB.id }
    assertEquals("Deleting entity with PaymentTransfer double-reversed peer balance!", -3_000.0, entBAfter.currentBalance, 0.01)
  }

  @Test
  fun dailyLedgerManualLinks_andTabSyncIdempotency() = runBlocking {
    // Seed Store + Customer (with debt) + Entity + Cash
    repo.saveRawMaterialPurchase("Leaf", d1, "bag", 10.0, 10.0, 1_000.0, "NONE", null, "", "")
    val mat = dao.getAllRawMaterials().first()
    repo.saveFormula(null, "Blend", 0.0, 1.0, listOf(FormulaIngredient("MATERIAL", mat.id, mat.name, 10.0)))
    val f = dao.getAllFormulas().first()
    repo.saveStore("Main", f.id, 300.0)
    val store = dao.getAllStores().first()
    repo.saveCustomer(null, "Ledger Buyer", "", "", 5_000.0, 300.0, "", "", false, "")
    repo.savePaymentEntity(null, "Ledger Lender", "", "", "", "CREDIT", 2_000.0, "", "", "", "")
    val lender = dao.getAllPaymentEntities().first { it.name == "Ledger Lender" }

    // Seed sufficient Cash in Hand via CASH sale so OUT entries pass cash guard
    repo.saveCustomer(null, "Walkin", "", "", 0.0, null, "", "", false, "")
    repo.saveFactoryBatch(d1, f, 2.0)
    repo.saveProductionEntry(null, d1, store, f, 20.0, 0.0, 2.0, 0.0, emptyList())
    repo.saveSaleOrCollection(null, d1, "SALE", "Walkin", "", "Direct", store, 20.0, 100.0, "CASH", 0.0, 0.0, 0.0, true, false)

    // Manual IN linked to CUSTOMER -> must lower customer debt by 1,500 (5,000 -> 3,500)
    repo.saveDailyLedgerEntry(null, d2, "IN", 1_500.0, "Cash", "", "Ledger Buyer", "L1", "Partial receipt", null, "BUSINESS", linkedTargetChoice = "CUSTOMER")
    val buyerAfterIn = SarimLinkEngine.withLiveDebt(dao.getAllCustomers(), dao.getAllSales(), dao.getAllSettlements()).first { it.name == "Ledger Buyer" }
    assertEquals(3_500.0, buyerAfterIn.currentCredit, 0.01)

    // Manual OUT linked to ENTITY -> must lower lender payable by 500 (2,000 -> 1,500)
    repo.saveDailyLedgerEntry(null, d2, "OUT", 500.0, "Cash", "", lender.name, "L2", "Repaid lender", null, "BUSINESS", linkedTargetChoice = "ENTITY")
    val lenderAfterOut = SarimLinkEngine.withLiveEntityBalances(
      dao.getAllPaymentEntities(), dao.getAllRawMaterials(), dao.getAllPurchases(), dao.getAllPaymentTransactions(), paymentTransfers = dao.getAllPaymentTransfers(),
    ).first { it.id == lender.id }
    assertEquals(1_500.0, lenderAfterOut.currentBalance, 0.01)

    // Running syncLedgerFromTabs twice must be strictly idempotent
    val countBefore = dao.getAllDailyLedger().count { !it.isDeleted }
    repo.syncLedgerFromTabs()
    repo.syncLedgerFromTabs()
    assertEquals(countBefore, dao.getAllDailyLedger().count { !it.isDeleted })
  }

  @Test
  fun factoryBatchStockTransferRepReturnAndCalcGuards_enforceConservation() = runBlocking {
    repo.saveRawMaterialPurchase("Leaf", d1, "bag", 10.0, 10.0, 1_000.0, "NONE", null, "", "")
    val mat = dao.getAllRawMaterials().first()
    repo.saveFormula(null, "Blend", 0.0, 1.0, listOf(FormulaIngredient("MATERIAL", mat.id, mat.name, 10.0)))
    val f = dao.getAllFormulas().first()
    repo.saveStore("Store A", f.id, 300.0)
    repo.saveStore("Store B", f.id, 300.0)
    val storeA = dao.getAllStores().first { it.name.equals("Store A", true) }
    val storeB = dao.getAllStores().first { it.name.equals("Store B", true) }

    // 1. Factory batch edit & delete conservation + guard after production
    repo.saveFactoryBatch(d1, f, 3.0)
    val b = dao.getAllFactoryBatches().first { !it.isDeleted }
    repo.saveFactoryBatch(d1, f, 2.0, editingId = b.id)
    assertEquals(80.0, dao.getAllRawMaterials().first { it.id == mat.id }.stockKg, 0.001)
    assertEquals(2.0, dao.getAllFormulas().first { it.id == f.id }.unitsAvailable, 0.001)

    repo.saveProductionEntry(null, d1, storeA, f, 20.0, 0.0, 2.0, 0.0, emptyList())
    // Deleting consumed factory batch MUST throw!
    assertThrows(IllegalStateException::class.java) {
      runBlocking { repo.deleteFactoryBatch(b.id) }
    }

    // 2. Stock transfer delete guard when destination store already sold the transferred stock
    repo.saveStockTransfer(storeA, storeB, d1, 10.0, "Move to B")
    val tr = dao.getAllStockTransfers().first { !it.isDeleted }
    repo.saveCustomer(null, "Buyer B", "", "", 0.0, null, "", "", false, "")
    repo.saveSaleOrCollection(null, d1, "SALE", "Buyer B", "", "Direct", storeB, 8.0, 100.0, "CASH", 0.0, 0.0, 0.0, false, false)
    assertThrows(IllegalStateException::class.java) {
      runBlocking { repo.deleteStockTransfer(tr.id) }
    }

    // 3. Rep return allowance guard (over-return beyond pending deliveries throws!)
    repo.saveCustomer(null, "Rep Guard", "", "", 0.0, null, "", "", false, "")
    repo.saveSaleOrCollection(null, d1, "SALE", "", "", "Rep Guard", storeA, 5.0, 100.0, "CREDIT", 0.0, 0.0, 0.0, false, false)
    assertThrows(IllegalStateException::class.java) {
      runBlocking { repo.saveRepReturn(null, d1, "Rep Guard", 4.0, 3.0, 300.0) }
    }
    Unit
  }
}
