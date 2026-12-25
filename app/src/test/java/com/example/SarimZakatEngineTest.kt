package com.example

import com.example.data.local.*
import com.example.data.model.StandaloneScreen
import com.example.data.repository.*
import com.example.ui.navigation.SarimRoute
import com.example.viewmodel.BusinessSnapshot
import com.example.viewmodel.StoreStockMetrics
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import com.example.data.repository.zakat.*

class SarimZakatEngineTest {

  private fun baseSnapshot(
    cash: Double = 0.0,
    raw: Double = 0.0,
    formulaUnits: Double = 0.0,
    directRec: Double = 0.0,
    repRec: Double = 0.0,
    entityRec: Double = 0.0,
    supplierPay: Double = 0.0,
    entityPay: Double = 0.0,
    storeMetrics: Map<String, StoreStockMetrics> = emptyMap(),
  ) = BusinessSnapshot(
    formulaSummaries = emptyMap(),
    storeMetrics = storeMetrics,
    repsList = emptyList(),
    netProfit = 0.0,
    salesTotal = 0.0,
    salesCount = 0,
    producedKg = 0.0,
    returnsKg = 0.0,
    remainingKg = 0.0,
    cashIn = 0.0,
    cashOut = 0.0,
    expensesTotal = 0.0,
    owedToYou = 0.0,
    unpaidSalesCount = 0,
    totalStockValue = raw,
    outOfStockCount = 0,
    todayProducedKg = 0.0,
    todaySalesValue = 0.0,
    todayCashIn = 0.0,
    todayCashOut = 0.0,
    auditFindings = emptyList(),
    monthlyRows = emptyList(),
    owedAgingUpTo30 = 0.0,
    owedAging31To60 = 0.0,
    owedAgingOver60 = 0.0,
    cashInHandBalance = cash,
    rawInventoryValue = raw,
    formulaUnitsInventoryValue = formulaUnits,
    directReceivables = directRec,
    repReceivables = repRec,
    supplierPayables = supplierPay,
    entityPayables = entityPay,
    entityReceivables = entityRec,
  )

  private fun storeMetric(store: StoreEntity, remKg: Double, avgCost: Double) = StoreStockMetrics(
    store = store,
    producedKg = remKg,
    soldKg = 0.0,
    transferredInKg = 0.0,
    transferredOutKg = 0.0,
    remainingKg = remKg,
    avgCostPerKg = avgCost,
    totalValue = remKg * store.salePricePerKg,
    totalCost = remKg * avgCost,
    netProfit = 0.0,
  )

  private fun settlementWithCommission(commPayable: Double) = CalculatorSettlementEntity(
    id = "calc-z1",
    repName = "Ali",
    fromDateEpoch = 1000L,
    toDateEpoch = 2000L,
    dateEpoch = 2000L,
    totalSoldKg = 0.0,
    returnedKg = 0.0,
    expiredKg = 0.0,
    sharedDeductionKg = 0.0,
    netSoldKg = 0.0,
    creditSalesQty = 0.0,
    commissionPerUnit = 0.0,
    commissionPaid = 0.0,
    recoveredCredit = 0.0,
    fieldExpenses = 0.0,
    receivedCash = 0.0,
    expectedCash = 0.0,
    status = "OK",
    statusDiff = 0.0,
    grossCommission = commPayable,
    commissionPayable = commPayable,
    totalCost = 0.0,
    grossRevenue = 0.0,
    netProfit = 0.0,
    creditIssuedValue = 0.0,
  )

  @Test
  fun silverNisabThresholdAndRateRequired() {
    val snap = baseSnapshot(cash = 200_000.0)
    val noRate = SarimZakatEngine.compute(snap, emptyList(), emptyList(), emptyList(), ZakatConfig())
    assertEquals(ZakatEligibilityStatus.RATE_REQUIRED, noRate.status)
    assertFalse(noRate.nisabConfigured)
    assertEquals(0.0, noRate.remainingZakatPayable, 1e-6)
    assertEquals(5_000.0, noRate.estimatedZakatAtRate, 1e-6)

    val due = SarimZakatEngine.compute(
      snap,
      emptyList(),
      emptyList(),
      emptyList(),
      ZakatConfig(silverRate = 3_000.0),
    )
    assertEquals(ZakatEligibilityStatus.ZAKAT_DUE, due.status)
    assertEquals(157_500.0, due.nisabThreshold, 1e-6)
    assertEquals(5_000.0, due.remainingZakatPayable, 1e-6)

    val below = SarimZakatEngine.compute(
      snap,
      emptyList(),
      emptyList(),
      emptyList(),
      ZakatConfig(silverRate = 5_000.0),
    )
    assertEquals(ZakatEligibilityStatus.BELOW_NISAB, below.status)
    assertFalse(below.meetsNisab)
    assertEquals(0.0, below.remainingZakatPayable, 1e-6)
  }

  @Test
  fun goldNisabCustomNisabSolarHawlAndUnitConversion() {
    val snap = baseSnapshot(cash = 2_500_000.0)

    val goldSolar = SarimZakatEngine.compute(
      snap,
      emptyList(),
      emptyList(),
      emptyList(),
      ZakatConfig(
        nisabStandard = ZakatNisabStandard.GOLD,
        goldRate = 250_000.0,
        hawlCalendar = ZakatHawlCalendar.SOLAR,
      ),
    )
    assertEquals(1_875_000.0, goldSolar.nisabThreshold, 1e-6)
    assertEquals(ZakatEligibilityStatus.ZAKAT_DUE, goldSolar.status)
    assertEquals(2_500_000.0 * 0.02577, goldSolar.remainingZakatPayable, 1e-4)

    val customBelow = SarimZakatEngine.compute(
      snap,
      emptyList(),
      emptyList(),
      emptyList(),
      ZakatConfig(nisabStandard = ZakatNisabStandard.CUSTOM, customNisabAmount = 3_000_000.0),
    )
    assertEquals(ZakatEligibilityStatus.BELOW_NISAB, customBelow.status)
    assertEquals(0.0, customBelow.remainingZakatPayable, 1e-6)

    val perTola = ZakatConfig(silverRate = 3_500.0, goldRate = 280_000.0, priceUnit = ZakatPriceUnit.PER_TOLA)
    val perGram = SarimZakatEngine.convertConfigUnit(perTola, ZakatPriceUnit.PER_GRAM)
    assertEquals(ZakatPriceUnit.PER_GRAM, perGram.priceUnit)
    assertEquals(SarimZakatEngine.computeNisabThreshold(perTola), SarimZakatEngine.computeNisabThreshold(perGram), 10.0)
  }

  @Test
  fun appBusinessDataGroupsChannelSplitAndToggles() {
    val s1 = StoreEntity(storeKey = "zubair", name = "Zubair", formulaId = "f1", salePricePerKg = 500.0)
    val snap = baseSnapshot(
      cash = 100_000.0,
      raw = 50_000.0,
      formulaUnits = 20_000.0,
      directRec = 40_000.0,
      repRec = 15_000.0,
      entityRec = 5_000.0,
      supplierPay = 30_000.0,
      entityPay = 10_000.0,
      storeMetrics = mapOf(
        "zubair" to storeMetric(s1, remKg = 100.0, avgCost = 300.0),
      ),
    )
    val ledger = listOf(
      DailyLedgerEntity(id = "l1", dateEpoch = 1000L, type = "IN", amount = 60_000.0, mode = "Cash"),
      DailyLedgerEntity(id = "l2", dateEpoch = 2000L, type = "IN", amount = 50_000.0, mode = "Bank Transfer"),
      DailyLedgerEntity(id = "l3", dateEpoch = 3000L, type = "OUT", amount = 10_000.0, mode = "Bank Transfer"),
    )
    val settlements = listOf(settlementWithCommission(8_000.0))

    val fullCfg = ZakatConfig(silverRate = 2_000.0)
    val summary = SarimZakatEngine.compute(snap, listOf(s1), ledger, settlements, fullCfg)

    assertEquals(60_000.0, summary.app.cashChannelBalance, 1e-6)
    assertEquals(40_000.0, summary.app.bankChannelBalance, 1e-6)
    assertEquals(70_000.0, summary.app.factoryInventoryTotal, 1e-6)
    assertEquals(60_000.0, summary.app.totalReceivables, 1e-6)
    assertEquals(8_000.0, summary.app.commissionPayablesTotal, 1e-6)
    assertEquals(48_000.0, summary.app.totalPayables, 1e-6)
    assertEquals(230_000.0, summary.app.includedAppAssetsFull, 1e-6)
    assertEquals(48_000.0, summary.app.includedAppLiabilitiesFull, 1e-6)
    assertEquals(182_000.0, summary.netZakatableWealth, 1e-6)
    assertEquals(4_550.0, summary.remainingZakatPayable, 1e-6)

    val noInvCfg = fullCfg.copy(includeInventory = false, includePayables = false)
    val noInvSummary = SarimZakatEngine.compute(snap, listOf(s1), ledger, settlements, noInvCfg)
    assertEquals(160_000.0, noInvSummary.app.includedAppAssetsFull, 1e-6)
    assertEquals(0.0, noInvSummary.app.includedAppLiabilitiesFull, 1e-6)
    assertEquals(160_000.0, noInvSummary.netZakatableWealth, 1e-6)
  }

  @Test
  fun unsoldProductionIsRealizedInCashInHandAtFactoryLevelWithoutStoreStockDoubleCount() {
    val s1 = StoreEntity(storeKey = "zubair", name = "Zubair", formulaId = "f1", salePricePerKg = 500.0)
    val productions = listOf(
      ProductionEntryEntity(
        id = "p1",
        storeKey = "zubair",
        storeName = "Zubair",
        formulaId = "f1",
        formulaName = "Formula 1",
        dateEpoch = 10_000L,
        grossWeightKg = 600.0,
        containerWeightKg = 0.0,
        netWeightKg = 600.0,
        formulaUnitsUsed = 10.0,
        formulaUnitCost = 18_000.0,
        totalFormulaCost = 180_000.0,
        costPerKg = 300.0,
        salePricePerKg = 500.0,
        profitPerKg = 200.0,
        totalValue = 300_000.0,
        totalProfit = 120_000.0,
      ),
      ProductionEntryEntity(
        id = "p-ret",
        storeKey = "zubair",
        storeName = "Zubair",
        formulaId = "f1",
        formulaName = "Formula 1",
        dateEpoch = 10_500L,
        grossWeightKg = 20.0,
        containerWeightKg = 0.0,
        netWeightKg = 20.0,
        formulaUnitsUsed = 0.0,
        formulaUnitCost = 0.0,
        totalFormulaCost = 6_000.0,
        costPerKg = 300.0,
        salePricePerKg = 500.0,
        profitPerKg = 200.0,
        totalValue = 10_000.0,
        totalProfit = 4_000.0,
        isReturn = true,
      ),
    )
    val sales = listOf(
      // Direct cash sale 80k (160kg)
      SaleTransactionEntity(
        id = "sale-direct-cash",
        mode = "SALE",
        customerId = "c1",
        customerName = "Walk-in",
        storeKey = "zubair",
        storeName = "Zubair",
        repName = "Direct",
        isRepSale = false,
        quantityKg = 160.0,
        pricePerKg = 500.0,
        totalValue = 80_000.0,
        paymentType = "CASH",
        creditReceived = true,
        dateEpoch = 11_000L,
      ),
      // Rep-linked delivery 70k (140kg)
      SaleTransactionEntity(
        id = "sale-rep-linked",
        mode = "SALE",
        customerId = "rep-1",
        customerName = "Ali Rep",
        storeKey = "zubair",
        storeName = "Zubair",
        repName = "Ali",
        isRepSale = false,
        quantityKg = 140.0,
        pricePerKg = 500.0,
        totalValue = 70_000.0,
        paymentType = "CREDIT",
        creditReceived = false,
        dateEpoch = 12_000L,
      ),
      // Rep's own sale from delivered stock — must NOT be subtracted again from factory production
      SaleTransactionEntity(
        id = "sale-rep-customer",
        mode = "SALE",
        customerId = "rc1",
        customerName = "Bazar Shop",
        storeKey = "zubair",
        storeName = "Zubair",
        repName = "Ali",
        isRepSale = true,
        quantityKg = 50.0,
        pricePerKg = 500.0,
        totalValue = 25_000.0,
        paymentType = "CASH",
        creditReceived = true,
        dateEpoch = 12_500L,
      ),
    )
    val settlements = listOf(
      settlementWithCommission(5_000.0).copy(
        receivedCash = 40_000.0,
        expectedCash = 50_000.0,
        creditIssuedValue = 10_000.0,
        status = "SHORT",
      )
    )
    val snap = baseSnapshot(
      raw = 25_000.0,
      formulaUnits = 15_000.0,
      storeMetrics = mapOf("zubair" to storeMetric(s1, remKg = 320.0, avgCost = 300.0)),
    )

    val summary = SarimZakatEngine.compute(
      snapshot = snap,
      stores = listOf(s1),
      dailyLedger = emptyList(),
      settlements = settlements,
      config = ZakatConfig(silverRate = 2_000.0),
      sales = sales,
      payments = emptyList(),
      factoryBatches = emptyList(),
      productionEntries = productions,
      expenses = emptyList(),
    )

    assertTrue(summary.app.usedOperationalCashFormula)
    assertEquals(300_000.0, summary.app.productionTotalValue, 1e-6)
    assertEquals(10_000.0, summary.app.productionReturnedValue, 1e-6)
    assertEquals(150_000.0, summary.app.soldViaSalesTabValue, 1e-6)
    // Production 300k - Sold 150k + Return 10k = 160k unsold production assumed sold at factory level
    assertEquals(160_000.0, summary.app.factoryProductionNet, 1e-6)
    // Sales cash 80k + settlement cash 40k = 120k
    assertEquals(120_000.0, summary.app.salesAndRepCashNet, 1e-6)
    // Total Cash in Hand = 160k + 120k = 280k (matching Economic Health Dashboard)
    assertEquals(280_000.0, summary.app.cashAndBankAsset, 1e-6)
    // Inventory is purely Factory Inventory (25k + 15k = 40k)
    assertEquals(40_000.0, summary.app.factoryInventoryTotal, 1e-6)
    // Receivables: 70k open rep-linked credit + 10k calculator credit issued = 80k
    assertEquals(70_000.0, summary.app.directReceivablesTotal, 1e-6)
    assertEquals(10_000.0, summary.app.repReceivablesTotal, 1e-6)
    assertEquals(80_000.0, summary.app.totalReceivables, 1e-6)
    // Gross Business Assets = 280k cash + 40k inventory + 80k receivables = 400k (no double-counted store stock)
    assertEquals(400_000.0, summary.app.includedAppAssetsFull, 1e-6)
    assertEquals(5_000.0, summary.app.totalPayables, 1e-6)
    assertEquals(395_000.0, summary.netZakatableWealth, 1e-6)
  }

  @Test
  fun partnershipShareCustomItemsDoubtfulDebtAndAdvancePaid() {
    val snap = baseSnapshot(
      cash = 400_000.0,
      supplierPay = 100_000.0,
    )
    val cfg = ZakatConfig(
      silverRate = 2_500.0,
      ownershipSharePercent = 50.0,
      doubtfulDebtDeduction = 20_000.0,
      zakatAlreadyPaid = 1_500.0,
      customItems = listOf(
        ZakatCustomItem(id = "c1", title = "Gold Jewelry", category = ZakatCustomCategory.GOLD_BULLION, amount = 200_000.0, enabled = true),
        ZakatCustomItem(id = "c2", title = "Disabled House Fund", category = ZakatCustomCategory.CASH_SAVINGS, amount = 999_000.0, enabled = false),
        ZakatCustomItem(id = "c3", title = "Personal Loan Owed", category = ZakatCustomCategory.DEBT_LIABILITY, amount = 50_000.0, enabled = true),
      ),
    )

    val summary = SarimZakatEngine.compute(snap, emptyList(), emptyList(), emptyList(), cfg)
    assertEquals(150_000.0, summary.app.shareAdjustedBusinessWealth, 1e-6)
    assertEquals(200_000.0, summary.customAssetsTotal, 1e-6)
    assertEquals(50_000.0, summary.customLiabilitiesTotal, 1e-6)
    assertEquals(280_000.0, summary.netZakatableWealth, 1e-6)
    assertEquals(7_000.0, summary.grossZakatDue, 1e-6)
    assertEquals(5_500.0, summary.remainingZakatPayable, 1e-6)
  }

  @Test
  fun codecAndRepositoryPersistenceRoundTripAndRouteWiring() = runBlocking {
    val dao = InMemorySarimDao()
    val repo = SarimRepository(dao)

    val original = ZakatConfig(
      nisabStandard = ZakatNisabStandard.SILVER,
      priceUnit = ZakatPriceUnit.PER_GRAM,
      silverRate = 285.5,
      goldRate = 24000.0,
      hawlCalendar = ZakatHawlCalendar.SOLAR,
      ownershipSharePercent = 50.0,
      includeCashAndBank = true,
      includeInventory = false,
      includeReceivables = true,
      includePayables = false,
      doubtfulDebtDeduction = 12_500.0,
      zakatAlreadyPaid = 3_000.0,
      customItems = listOf(
        ZakatCustomItem(
          id = "zk_test_1",
          title = "Silver Coins",
          category = ZakatCustomCategory.SILVER_BULLION,
          amount = 75_000.0,
          note = "Safe box",
          enabled = true,
        ),
        ZakatCustomItem(
          id = "zk_test_2",
          title = "Electricity Bill",
          category = ZakatCustomCategory.DEBT_LIABILITY,
          amount = 18_000.0,
          enabled = false,
        ),
      ),
    )

    repo.saveZakatConfig(original)
    val loaded = repo.loadZakatConfig()

    assertEquals(original.nisabStandard, loaded.nisabStandard)
    assertEquals(original.priceUnit, loaded.priceUnit)
    assertEquals(original.silverRate, loaded.silverRate, 1e-6)
    assertEquals(original.goldRate, loaded.goldRate, 1e-6)
    assertEquals(original.hawlCalendar, loaded.hawlCalendar)
    assertEquals(original.ownershipSharePercent, loaded.ownershipSharePercent, 1e-6)
    assertFalse(loaded.includeInventory)
    assertTrue(loaded.includeReceivables)
    assertFalse(loaded.includePayables)
    assertEquals(original.doubtfulDebtDeduction, loaded.doubtfulDebtDeduction, 1e-6)
    assertEquals(original.zakatAlreadyPaid, loaded.zakatAlreadyPaid, 1e-6)
    assertEquals(2, loaded.customItems.size)
    assertEquals("Silver Coins", loaded.customItems[0].title)
    assertEquals(ZakatCustomCategory.SILVER_BULLION, loaded.customItems[0].category)
    assertEquals("Safe box", loaded.customItems[0].note)
    assertFalse(loaded.customItems[1].enabled)

    val legacyJson = """{"includeRawMaterials":false,"includeFormulaUnits":false,"includeSupplierPayables":false,"includeEntityPayables":false,"includeCommissionPayables":true}"""
    val migrated = SarimZakatCodec.decodeConfig(legacyJson)
    assertFalse(migrated.includeInventory)
    assertTrue(migrated.includePayables)

    val route = SarimRoute.routeForStandalone(StandaloneScreen.ZakatCalculator)
    assertEquals("zakat_calculator", route)
    assertEquals(SarimRoute.ZakatCalculator, SarimRoute.fromRoute(route))
    assertEquals("ZAKAT CALCULATOR", SarimRoute.titleForRoute(route))
  }

  @Test
  fun urduZakatPdfSpecBuildsRtlUrduStatementAndDrawsCleanly() {
    val snap = baseSnapshot(cash = 250_000.0, raw = 40_000.0, formulaUnits = 10_000.0)
    val cfg = ZakatConfig(
      silverRate = 3_400.0,
      customItems = listOf(
        ZakatCustomItem(id = "u1", title = "گھر کا سونا", category = ZakatCustomCategory.GOLD_BULLION, amount = 100_000.0, note = "ذاتی"),
      ),
    )
    val summary = SarimZakatEngine.compute(snap, emptyList(), emptyList(), emptyList(), cfg)
    val pdfSpec = SarimZakatEngine.buildUrduPdfSpec(summary, businessName = "سارم ٹریڈرز")

    assertTrue(pdfSpec.isUrduRtl)
    assertTrue(pdfSpec.title.contains("زکوٰۃ"))
    assertTrue(pdfSpec.rows.isNotEmpty())
    assertTrue(pdfSpec.rows.any { row -> row.any { it.contains("فیکٹری") } })
    assertTrue(pdfSpec.totals?.closingKv?.first?.contains("زکوٰۃ") == true)

    val layout = com.example.util.pdf.StatementPdfLayoutBuilder.build(pdfSpec)
    assertTrue(layout.pages.isNotEmpty())
    val textCmds = layout.pages.first().commands.filterIsInstance<com.example.util.pdf.PdfDrawCommand.TextCmd>()
    assertTrue(textCmds.any { it.fontFamily == com.example.util.pdf.DocFontFamily.URDU && it.text.contains("زکوٰۃ") })
  }
}
