package com.example

import com.example.data.local.*
import com.example.data.model.FormulaIngredient
import com.example.data.model.LineItemBreakdown
import com.example.data.model.SarimUuid
import com.example.data.remote.InMemoryKvStorePersistence
import com.example.data.remote.SarimWebSchema
import com.example.data.remote.UuidSyncRegistry
import com.example.data.repository.SarimLinkEngine
import com.example.data.repository.SarimRepository
import com.example.util.CostIndex
import com.example.util.SarimFormat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SarimSalesCalcReconciliationTest {

  private lateinit var dao: InMemorySarimDao
  private lateinit var safeReader: SafeSqliteCacheReader
  private lateinit var uuidReg: UuidSyncRegistry
  private lateinit var repo: SarimRepository

  @Before
  fun setUp() {
    dao = InMemorySarimDao()
    safeReader = SafeSqliteCacheReader(dao)
    uuidReg = UuidSyncRegistry(InMemoryKvStorePersistence())
    repo = SarimRepository(dao, safeReader, uuidReg)
  }

  private fun baseSettlement(
    id: String,
    repName: String,
    now: Long,
    totalSold: Double,
    returned: Double = 0.0,
    expired: Double = 0.0,
    shared: Double = 0.0,
    returnStoreKey: String = "",
    returnType: String? = null,
    returnRep: String? = null,
    receivedCash: Double,
    expectedCash: Double,
    totalCost: Double,
    grossRevenue: Double,
    fieldExpenses: Double = 0.0,
    commissionPaid: Double = 0.0,
  ): CalculatorSettlementEntity {
    val net = (totalSold - returned - expired - shared).coerceAtLeast(0.0)
    val diff = SarimLinkEngine.round2(receivedCash - expectedCash)
    val status = when {
      kotlin.math.abs(diff) < 0.01 -> "OK"
      diff < 0 -> "SHORT"
      else -> "OVER"
    }
    return CalculatorSettlementEntity(
      id = id,
      repName = repName,
      fromDateEpoch = SarimFormat.startOfDay(now),
      toDateEpoch = now,
      dateEpoch = now,
      totalSoldKg = totalSold,
      returnedKg = returned,
      expiredKg = expired,
      sharedDeductionKg = shared,
      netSoldKg = net,
      returnStoreKey = returnStoreKey,
      returnType = returnType,
      returnRep = returnRep,
      creditSalesQty = 0.0,
      commissionPerUnit = 0.0,
      commissionPaid = commissionPaid,
      recoveredCredit = 0.0,
      fieldExpenses = fieldExpenses,
      receivedCash = receivedCash,
      expectedCash = expectedCash,
      status = status,
      statusDiff = diff,
      grossCommission = 0.0,
      commissionPayable = 0.0,
      totalCost = totalCost,
      grossRevenue = grossRevenue,
      netProfit = SarimLinkEngine.round2(grossRevenue - totalCost),
      creditIssuedValue = 0.0,
      addToLedger = false,
      dateStr = SarimFormat.dateInput(now),
    )
  }

  @Test
  fun calcCycleSelection_editOwnIdsPreservedAndCashRepSalesExcluded() = runBlocking {
    val now = System.currentTimeMillis()
    val store = StoreEntity("zubair", "ZUBAIR", "f1", 400.0)
    dao.upsertStore(store)
    repo.saveCustomer(null, "RepX", "", "", 0.0, null, "", "", false, "")

    val deliv = repo.saveSaleOrCollection(
      editingId = null,
      dateEpoch = now,
      mode = "SALE",
      customerName = "RepX",
      newCustomerPhone = "",
      repName = "RepX",
      store = store,
      quantityKg = 20.0,
      costPerKg = 250.0,
      paymentType = "CREDIT",
      amountReceived = 0.0,
      expiredQtyKg = 0.0,
      returnedQtyKg = 0.0,
      addToLedger = false,
      isRepSale = false,
    )

    repo.saveCustomer(null, "Retail Cash", "", "", 0.0, null, "", "", true, "RepX")
    repo.saveCustomer(null, "Retail Credit", "", "", 0.0, null, "", "", true, "RepX")
    val repCashSale = repo.saveSaleOrCollection(
      editingId = null,
      dateEpoch = now,
      mode = "SALE",
      customerName = "Retail Cash",
      newCustomerPhone = "",
      repName = "RepX",
      store = store,
      quantityKg = 5.0,
      costPerKg = 250.0,
      paymentType = "CASH",
      amountReceived = 2000.0,
      expiredQtyKg = 0.0,
      returnedQtyKg = 0.0,
      addToLedger = false,
      isRepSale = true,
    )

    val repCreditSale = repo.saveSaleOrCollection(
      editingId = null,
      dateEpoch = now,
      mode = "SALE",
      customerName = "Retail Credit",
      newCustomerPhone = "",
      repName = "RepX",
      store = store,
      quantityKg = 6.0,
      costPerKg = 250.0,
      paymentType = "CREDIT",
      amountReceived = 0.0,
      expiredQtyKg = 0.0,
      returnedQtyKg = 0.0,
      addToLedger = false,
      isRepSale = true,
    )

    val preCycle = SarimLinkEngine.getCalcCycleSelection("RepX", dao.getAllSales(), dao.getAllSettlements(), null, now)
    assertEquals(20.0, preCycle.totalSoldKg, 0.01)
    assertEquals(6.0, preCycle.creditSalesQty, 0.01)
    assertFalse(preCycle.pendingRepSales.any { it.id == repCashSale.id })
    assertTrue(preCycle.pendingRepSales.any { it.id == repCreditSale.id })

    val calcId = SarimUuid.generateUUID(SarimUuid.PREFIX_CALC, tsMs = now)
    repo.saveCalculatorSettlement(
      baseSettlement(
        id = calcId,
        repName = "RepX",
        now = now,
        totalSold = 20.0,
        receivedCash = 5600.0,
        expectedCash = 5600.0,
        totalCost = 5000.0,
        grossRevenue = 8000.0,
      ).copy(creditSalesQty = 6.0, creditIssuedValue = 2400.0)
    )

    val savedCashRep = dao.getAllSales().first { it.id == repCashSale.id }
    val savedCreditRep = dao.getAllSales().first { it.id == repCreditSale.id }
    assertNull(savedCashRep.usedInCalcId)
    assertEquals(calcId, savedCreditRep.usedInCalcId)
    // Saving the settlement marks the reconciled rep credit sale as received (cash rep sale is untouched).
    assertTrue(savedCreditRep.creditReceived)

    val savedCalc = dao.getAllSettlements().first { it.id == calcId }
    assertEquals(listOf(repCreditSale.id), JsonCodecs.decodeStrings(savedCalc.linkedRepSalesIdsJson))
    assertEquals(listOf(deliv.id), JsonCodecs.decodeStrings(savedCalc.linkedSalesIdsJson))

    // Re-editing the saved settlement must still find deliv in pending deliveries via ownIds!
    val editDeliveries = SarimLinkEngine.getPendingRepDeliveries("RepX", dao.getAllSales(), dao.getAllSettlements(), excludeCalcId = calcId)
    assertEquals(listOf(deliv.id), editDeliveries.map { it.id })
    val editCycle = SarimLinkEngine.getCalcCycleSelection("RepX", dao.getAllSales(), dao.getAllSettlements(), savedCalc.fromDateEpoch, now, excludeCalcId = calcId)
    assertEquals(20.0, editCycle.totalSoldKg, 0.01)
  }

  @Test
  fun calcQuickAndFullEdits_preserveOrGuardLinksAndPopulateReturnValuation() = runBlocking {
    val now = System.currentTimeMillis()
    dao.upsertRawMaterial(RawMaterialEntity(id = "mat_chora", name = "CHORA", stockKg = 0.0, collectedKg = 0.0))
    val store = StoreEntity("zubair", "ZUBAIR", "f1", 400.0)
    dao.upsertStore(store)
    dao.upsertProductionEntry(
      ProductionEntryEntity(
        id = "prod_1",
        dateEpoch = now,
        storeKey = "zubair",
        storeName = "ZUBAIR",
        formulaId = "f1",
        formulaName = "STANDARD",
        grossWeightKg = 50.0,
        containerWeightKg = 0.0,
        netWeightKg = 50.0,
        formulaUnitsUsed = 1.0,
        formulaUnitCost = 10000.0,
        totalFormulaCost = 10000.0,
        costPerKg = 200.0,
        salePricePerKg = 400.0,
        profitPerKg = 200.0,
        totalValue = 20000.0,
        totalProfit = 10000.0,
        dateStr = SarimFormat.dateInput(now),
      )
    )
    repo.saveSaleOrCollection(null, now, "SALE", "RepM", "", "RepM", store, 20.0, 200.0, "CREDIT", 0.0, 0.0, 0.0, false, false)
    repo.saveRepReturn(null, now, "RepM", expiredQtyKg = 3.0, returnedQtyKg = 4.0, fallbackUnitPrice = 400.0)

    val calcId = SarimUuid.generateUUID(SarimUuid.PREFIX_CALC, tsMs = now)
    repo.saveCalculatorSettlement(
      baseSettlement(
        id = calcId,
        repName = "RepM",
        now = now,
        totalSold = 20.0,
        returned = 4.0,
        expired = 3.0,
        returnStoreKey = "zubair",
        returnType = "RETURN",
        receivedCash = 5200.0,
        expectedCash = 5200.0,
        totalCost = 2600.0,
        grossRevenue = 5200.0,
      )
    )

    val created = dao.getAllSettlements().first { it.id == calcId }
    val retProd = dao.getAllProductionEntries().first { it.id == created.returnEntryId }
    assertTrue(retProd.isReturn)
    assertEquals(200.0, retProd.costPerKg, 0.01)
    assertEquals(800.0, retProd.totalFormulaCost, 0.01)
    assertEquals(1600.0, retProd.totalValue, 0.01)
    assertEquals(800.0, retProd.totalProfit, 0.01)

    val cashBreakdown = SarimLinkEngine.computeCashInHandBreakdown(
      sales = dao.getAllSales(),
      settlements = dao.getAllSettlements(),
      payments = emptyList(),
      productions = dao.getAllProductionEntries(),
    )
    assertEquals(1600.0, cashBreakdown.returnedStockValue, 0.01)

    // Consume all CHORA stock so a full edit (changing expired/returned/date/rep) would be blocked
    val chora = dao.getAllRawMaterials().first { it.name == "CHORA" }
    dao.upsertRawMaterial(chora.copy(stockKg = 0.0))

    // Quick edit (only changing fieldExpenses & receivedCash) MUST succeed and MUST NOT unlink returnEntryId or touch CHORA!
    repo.saveCalculatorSettlement(
      created.copy(
        fieldExpenses = 200.0,
        expenseItemsJson = JsonCodecs.encodeLineItems(listOf(LineItemBreakdown("Fuel", 200.0))),
        receivedCash = 5000.0,
        expectedCash = 5000.0,
        status = "OK",
        statusDiff = 0.0,
      )
    )
    val afterQuick = dao.getAllSettlements().first { it.id == calcId }
    assertTrue(afterQuick.isEdited)
    assertFalse(JsonCodecs.decodeEditHistory(afterQuick.editHistoryJson).isEmpty())
    assertEquals(created.returnEntryId, afterQuick.returnEntryId)
    assertEquals(created.linkedSalesIdsJson, afterQuick.linkedSalesIdsJson)

    // Full edit (changing returned qty) when CHORA stock is already consumed MUST throw
    assertThrows(IllegalStateException::class.java) {
      runBlocking {
        repo.saveCalculatorSettlement(
          afterQuick.copy(returnedKg = 5.0, netSoldKg = 12.0)
        )
      }
    }
    Unit
  }

  @Test
  fun costIndex_formulaEstimateAndSameBasisSaleEditLock() = runBlocking {
    val now = System.currentTimeMillis()
    val mat = RawMaterialEntity(id = "mat_sugar", name = "Sugar", avgCostPerKg = 100.0, stockKg = 100.0)
    val formula = FormulaEntity(
      id = "f_std",
      name = "STANDARD",
      additionalCostPerUnit = 200.0,
      costAdjustmentFactor = 1.0,
      ingredientsJson = JsonCodecs.encodeIngredients(
        listOf(FormulaIngredient(refType = "MATERIAL", refId = mat.id, refName = mat.name, qtyKg = 10.0))
      ),
    )
    val store = StoreEntity("zubair", "ZUBAIR", formula.id, salePricePerKg = 400.0)
    dao.upsertRawMaterial(mat)
    dao.upsertFormula(formula)
    dao.upsertStore(store)

    // No production exists yet -> formula-estimate: (10 * 100 + 200) / 10 = 120/kg
    val idx = CostIndex.build(emptyList())
    val detail = idx.detail("zubair", SarimFormat.dateInput(now), listOf(store), emptyList(), listOf(formula), listOf(mat))
    assertEquals("formula-estimate", detail.source)
    assertEquals(120.0, detail.perKg, 0.01)

    repo.saveCustomer(null, "Usman", "", "", 0.0, null, "", "", false, "")
    // Record direct credit sale @ 400/kg, cost 120/kg
    val sale = repo.saveSaleOrCollection(
      editingId = null,
      dateEpoch = now,
      mode = "SALE",
      customerName = "Usman",
      newCustomerPhone = "",
      repName = "Direct",
      store = store,
      quantityKg = 10.0,
      costPerKg = detail.perKg,
      paymentType = "CREDIT",
      amountReceived = 0.0,
      expiredQtyKg = 0.0,
      returnedQtyKg = 0.0,
      addToLedger = false,
      isRepSale = false,
      costSource = detail.source,
    )
    assertEquals(400.0, sale.pricePerKg, 0.01)
    assertEquals(1200.0, sale.totalCost, 0.01)

    // Store price increases to 480 and cost changes -> editing same customer+store locks original price (400) & cost (120/kg)!
    val repricedStore = store.copy(salePricePerKg = 480.0)
    dao.upsertStore(repricedStore)
    val edited = repo.saveSaleOrCollection(
      editingId = sale.id,
      dateEpoch = now,
      mode = "SALE",
      customerName = "Usman",
      newCustomerPhone = "",
      repName = "Direct",
      store = repricedStore,
      quantityKg = 15.0,
      costPerKg = 300.0,
      paymentType = "CREDIT",
      amountReceived = 0.0,
      expiredQtyKg = 0.0,
      returnedQtyKg = 0.0,
      addToLedger = false,
      isRepSale = false,
      costSource = "production-day",
    )
    assertEquals(400.0, edited.pricePerKg, 0.01)
    assertEquals(6000.0, edited.totalValue, 0.01)
    assertEquals(1800.0, edited.totalCost, 0.01)
    assertEquals("formula-estimate", edited.costSource)
  }

  @Test
  fun creditToPaidToggle_stampsAndClearsMetadata_preservesOnEdit_andEnforcesGuards() = runBlocking {
    val now = System.currentTimeMillis()
    val store = StoreEntity("zubair", "ZUBAIR", "f1", 400.0)
    dao.upsertStore(store)
    repo.saveCustomer(null, "Tariq", "0300", "", 0.0, null, "", "", false, "")

    val creditSale = repo.saveSaleOrCollection(
      editingId = null,
      dateEpoch = now,
      mode = "SALE",
      customerName = "Tariq",
      newCustomerPhone = "",
      repName = "Direct",
      store = store,
      quantityKg = 5.0,
      costPerKg = 200.0,
      paymentType = "CREDIT",
      amountReceived = 0.0,
      expiredQtyKg = 0.0,
      returnedQtyKg = 0.0,
      addToLedger = false,
      isRepSale = false,
    )
    assertFalse(creditSale.creditReceived)
    assertNull(creditSale.creditReceivedDate)

    // Mark Paid
    val paid = repo.toggleSaleCreditStatus(creditSale.id)
    assertTrue(paid.creditReceived)
    assertTrue(paid.creditReceivedManually)
    assertFalse(paid.creditReceivedDate.isNullOrBlank())
    assertFalse(paid.creditReceivedTime.isNullOrBlank())
    assertEquals(0.0, dao.getAllCustomers().first { it.name == "Tariq" && !it.isDeleted }.currentCredit, 0.01)

    val liveCust = SarimLinkEngine.withLiveDebt(dao.getAllCustomers(), dao.getAllSales(), dao.getAllSettlements()).first { it.name == "Tariq" }
    assertEquals(2000.0, liveCust.totalReceived, 0.01)
    assertEquals(2000.0, SarimLinkEngine.periodTotals(listOf(paid)).second, 0.01)

    // Schema round-trip preserves creditReceivedDate / Time / Manually
    val mapped = SarimWebSchema.mapToSale(paid.id, SarimWebSchema.saleToMap(paid), isRep = false)!!
    assertTrue(mapped.creditReceived)
    assertTrue(mapped.creditReceivedManually)
    assertEquals(paid.creditReceivedDate, mapped.creditReceivedDate)
    assertEquals(paid.creditReceivedTime, mapped.creditReceivedTime)

    // Editing a manually settled CREDIT sale preserves paid flag & settlement timestamp
    val editedPaid = repo.saveSaleOrCollection(
      editingId = paid.id,
      dateEpoch = now,
      mode = "SALE",
      customerName = "Tariq",
      newCustomerPhone = "",
      repName = "Direct",
      store = store,
      quantityKg = 6.0,
      costPerKg = 200.0,
      paymentType = "CREDIT",
      amountReceived = 0.0,
      expiredQtyKg = 0.0,
      returnedQtyKg = 0.0,
      addToLedger = false,
      isRepSale = false,
    )
    assertTrue(editedPaid.creditReceived)
    assertTrue(editedPaid.creditReceivedManually)
    assertEquals(paid.creditReceivedDate, editedPaid.creditReceivedDate)

    // Toggle back to Pending Unpaid clears settlement metadata & restores debt
    val unpaid = repo.toggleSaleCreditStatus(creditSale.id)
    assertFalse(unpaid.creditReceived)
    assertFalse(unpaid.creditReceivedManually)
    assertNull(unpaid.creditReceivedDate)
    assertNull(unpaid.creditReceivedTime)
    assertEquals(2400.0, dao.getAllCustomers().first { it.name == "Tariq" && !it.isDeleted }.currentCredit, 0.01)

    // CASH sale toggle is blocked
    val cashSale = repo.saveSaleOrCollection(
      editingId = null,
      dateEpoch = now,
      mode = "SALE",
      customerName = "Tariq",
      newCustomerPhone = "",
      repName = "Direct",
      store = store,
      quantityKg = 2.0,
      costPerKg = 200.0,
      paymentType = "CASH",
      amountReceived = 800.0,
      expiredQtyKg = 0.0,
      returnedQtyKg = 0.0,
      addToLedger = false,
      isRepSale = false,
    )
    assertThrows(IllegalStateException::class.java) {
      runBlocking { repo.toggleSaleCreditStatus(cashSale.id) }
    }

    // Collection-allocated credit sale toggle is blocked
    dao.upsertSale(
      unpaid.copy(
        collectionAllocsJson = JsonCodecs.encodeCollectionAllocs(
          listOf(JsonCodecs.CollectionAllocItem(cid = "col_1", amount = 500.0, full = false))
        )
      )
    )
    assertThrows(IllegalStateException::class.java) {
      runBlocking { repo.toggleSaleCreditStatus(unpaid.id) }
    }
    Unit
  }

  @Test
  fun calcReconciliation_stampsAndClearsCreditDates_andKeepsRepCustomerAutoCreateBlocked() = runBlocking {
    val now = System.currentTimeMillis()
    val store = StoreEntity("zubair", "ZUBAIR", "f1", 400.0)
    dao.upsertStore(store)
    val repName = "RepNoCust"

    // Admin delivery to Rep WITHOUT a pre-existing customer profile
    val delivery = repo.saveSaleOrCollection(
      editingId = null,
      dateEpoch = now,
      mode = "SALE",
      customerName = repName,
      newCustomerPhone = "",
      repName = repName,
      store = store,
      quantityKg = 10.0,
      costPerKg = 200.0,
      paymentType = "CREDIT",
      amountReceived = 0.0,
      expiredQtyKg = 0.0,
      returnedQtyKg = 0.0,
      addToLedger = false,
      isRepSale = false,
    )
    // Auto-creation of customer profile for Admin-to-Rep deliveries remains blocked
    assertTrue(dao.getAllCustomers().none { !it.isRepCustomer && it.name.equals(repName, ignoreCase = true) })

    // Rep records sub-sale on CREDIT and toggles Paid before settlement, plus another unpaid CREDIT sub-sale
    repo.saveCustomer(null, "Shop1", "0311", "", 0.0, null, "", "", true, repName)
    val repSale = repo.saveSaleOrCollection(
      editingId = null,
      dateEpoch = now,
      mode = "SALE",
      customerName = "Shop1",
      newCustomerPhone = "",
      repName = repName,
      store = null,
      quantityKg = 4.0,
      costPerKg = 200.0,
      paymentType = "CREDIT",
      amountReceived = 0.0,
      expiredQtyKg = 0.0,
      returnedQtyKg = 0.0,
      addToLedger = false,
      isRepSale = true,
    )
    val toggledRepPaid = repo.toggleSaleCreditStatus(repSale.id)
    assertTrue(toggledRepPaid.creditReceived)
    assertFalse(toggledRepPaid.creditReceivedDate.isNullOrBlank())

    val calcId = SarimUuid.generateUUID(SarimUuid.PREFIX_CALC, tsMs = now)
    repo.saveCalculatorSettlement(
      baseSettlement(
        id = calcId,
        repName = repName,
        now = now,
        totalSold = 10.0,
        receivedCash = 4000.0,
        expectedCash = 4000.0,
        totalCost = 2000.0,
        grossRevenue = 4000.0,
      )
    )

    val settledDeliv = dao.getAllSales().first { it.id == delivery.id }
    val settledRepSale = dao.getAllSales().first { it.id == repSale.id }
    assertTrue(settledDeliv.creditReceived)
    assertEquals(calcId, settledDeliv.usedInCalcId)
    assertFalse(settledDeliv.creditReceivedDate.isNullOrBlank())
    assertTrue(settledDeliv.creditReceivedManually)
    assertEquals("CASH", settledDeliv.paymentType)
    assertEquals(settledDeliv.totalValue, settledDeliv.amountReceived, 0.01)
    assertEquals(calcId, settledRepSale.usedInCalcId)
    assertTrue(settledRepSale.creditReceived)
    assertEquals("CREDIT", settledRepSale.paymentType)

    // Reconciled delivery converted to CASH does not double-count cash in Cash-in-Hand (only calcCash counts)
    val breakdown = SarimLinkEngine.computeCashInHandBreakdown(
      sales = dao.getAllSales(),
      settlements = dao.getAllSettlements(),
      payments = emptyList(),
    )
    assertEquals(0.0, breakdown.salesCash, 0.01)
    assertEquals(4000.0, breakdown.calcCash, 0.01)

    // Still blocked from toggling once reconciled in Calculator
    assertThrows(IllegalStateException::class.java) {
      runBlocking { repo.toggleSaleCreditStatus(settledDeliv.id) }
    }
    assertThrows(IllegalStateException::class.java) {
      runBlocking { repo.toggleSaleCreditStatus(settledRepSale.id) }
    }

    // Deleting Calculator settlement reverts delivery back to CREDIT & zeroes amountReceived
    repo.deleteSettlement(calcId)
    val revertedDeliv = dao.getAllSales().first { it.id == delivery.id }
    assertEquals("CREDIT", revertedDeliv.paymentType)
    assertEquals(0.0, revertedDeliv.amountReceived, 0.01)
    assertFalse(revertedDeliv.creditReceived)
    assertFalse(revertedDeliv.creditReceivedManually)
    assertNull(revertedDeliv.creditReceivedDate)
    assertNull(revertedDeliv.usedInCalcId)

    // Restoring Calculator settlement from Recycle Bin re-converts delivery back to CASH
    val restoreEngine = com.example.data.repository.SarimRecycleRestoreEngine(dao, uuidReg, safeReader)
    restoreEngine.restoreRecycleItem(
      com.example.data.repository.RecycleBinRecord(
        id = calcId,
        tabCategory = "Calculator",
        title = "RepZ",
        subtitle = "Settlement",
        amountText = "4000",
        deletedAt = System.currentTimeMillis(),
        entityType = "SETTLEMENT",
      )
    )
    val restoredDeliv = dao.getAllSales().first { it.id == delivery.id }
    assertEquals("CASH", restoredDeliv.paymentType)
    assertEquals(restoredDeliv.totalValue, restoredDeliv.amountReceived, 0.01)
    assertTrue(restoredDeliv.creditReceived)
    assertEquals(calcId, restoredDeliv.usedInCalcId)
  }

  @Test
  fun calcSave_reconcilesRepCreditAndReturnsInBackground_andRevertsOnDelete() = runBlocking {
    val now = System.currentTimeMillis()
    val store = StoreEntity("zubair", "ZUBAIR", "f1", 400.0)
    dao.upsertStore(store)
    dao.upsertRawMaterial(RawMaterialEntity(id = "mat_chora", name = "CHORA", stockKg = 0.0, collectedKg = 0.0))
    dao.upsertProductionEntry(
      ProductionEntryEntity(
        id = "prod_bg",
        dateEpoch = now,
        storeKey = "zubair",
        storeName = "ZUBAIR",
        formulaId = "f1",
        formulaName = "STANDARD",
        grossWeightKg = 50.0,
        containerWeightKg = 0.0,
        netWeightKg = 50.0,
        formulaUnitsUsed = 1.0,
        formulaUnitCost = 10000.0,
        totalFormulaCost = 10000.0,
        costPerKg = 200.0,
        salePricePerKg = 400.0,
        profitPerKg = 200.0,
        totalValue = 20000.0,
        totalProfit = 10000.0,
        dateStr = SarimFormat.dateInput(now),
      )
    )
    val repName = "RepBg"

    val delivery = repo.saveSaleOrCollection(
      editingId = null, dateEpoch = now, mode = "SALE", customerName = repName, newCustomerPhone = "",
      repName = repName, store = store, quantityKg = 10.0, costPerKg = 200.0, paymentType = "CREDIT",
      amountReceived = 0.0, expiredQtyKg = 0.0, returnedQtyKg = 0.0, addToLedger = false, isRepSale = false,
    )
    repo.saveCustomer(null, "ShopBg", "0311", "", 0.0, null, "", "", true, repName)
    val repCredit = repo.saveSaleOrCollection(
      editingId = null, dateEpoch = now, mode = "SALE", customerName = "ShopBg", newCustomerPhone = "",
      repName = repName, store = null, quantityKg = 4.0, costPerKg = 200.0, paymentType = "CREDIT",
      amountReceived = 0.0, expiredQtyKg = 0.0, returnedQtyKg = 0.0, addToLedger = false, isRepSale = true,
    )
    repo.saveRepReturn(null, now, repName, expiredQtyKg = 1.0, returnedQtyKg = 2.0, fallbackUnitPrice = 400.0)
    val ret = dao.getAllSales().first { it.isRepReturn && it.customerName == repName }
    assertTrue(ret.usedInCalcId.isNullOrBlank())

    val calcId = SarimUuid.generateUUID(SarimUuid.PREFIX_CALC, tsMs = now)
    repo.saveCalculatorSettlement(
      baseSettlement(
        id = calcId, repName = repName, now = now, totalSold = 10.0, returned = 2.0, expired = 1.0,
        returnStoreKey = "zubair", receivedCash = 0.0, expectedCash = 0.0, totalCost = 0.0, grossRevenue = 0.0,
      )
    )

    val settlement = dao.getAllSettlements().first { it.id == calcId }
    val sales = dao.getAllSales()
    // credit deliveries become CASH and rep credit sales stay CREDIT marked received
    val savedDeliv = sales.first { it.id == delivery.id }
    assertEquals("CASH", savedDeliv.paymentType)
    assertEquals(savedDeliv.totalValue, savedDeliv.amountReceived, 0.01)
    assertTrue(savedDeliv.creditReceived)
    assertEquals(calcId, savedDeliv.usedInCalcId)
    assertTrue(sales.first { it.id == repCredit.id }.creditReceived)
    assertEquals(calcId, sales.first { it.id == repCredit.id }.usedInCalcId)
    // returns are recorded on the settlement and carry the link on the row
    assertTrue(ret.id in JsonCodecs.decodeStrings(settlement.linkedRepReturnIdsJson))
    assertEquals(calcId, sales.first { it.id == ret.id }.usedInCalcId)

    // deleting the settlement releases everything back to CREDIT
    repo.deleteSettlement(calcId)
    val after = dao.getAllSales()
    assertNull(after.first { it.id == ret.id }.usedInCalcId)
    assertEquals("CREDIT", after.first { it.id == delivery.id }.paymentType)
    assertEquals(0.0, after.first { it.id == delivery.id }.amountReceived, 0.01)
    assertFalse(after.first { it.id == delivery.id }.creditReceived)
    assertNull(after.first { it.id == delivery.id }.usedInCalcId)
    assertNull(after.first { it.id == repCredit.id }.usedInCalcId)
  }

  @Test
  fun calculatorFromToDateRange_filtersCycleDeliveriesReturnsAndChartAndNormalizesSameDayNoon() = runBlocking {
    val now = System.currentTimeMillis()
    val dayMs = 86_400_000L
    val day1 = SarimFormat.startOfDay(now - 5 * dayMs) + 12 * 3_600_000L
    val day2 = SarimFormat.startOfDay(now - 2 * dayMs) + 12 * 3_600_000L
    val todayMorning = SarimFormat.startOfDay(now) + 8 * 3_600_000L
    val todayNoon = SarimFormat.startOfDay(now) + 12 * 3_600_000L

    // Same calendar day noon From vs morning To must be valid via startOfDay/isInDateRange
    assertFalse(SarimFormat.startOfDay(todayNoon) > SarimFormat.startOfDay(todayMorning))
    assertTrue(SarimFormat.isInDateRange(todayMorning, todayNoon, todayMorning))

    val store = StoreEntity("zubair", "ZUBAIR", "f1", 400.0)
    dao.upsertStore(store)
    val repName = "RepRange"

    val d1 = repo.saveSaleOrCollection(null, day1, "SALE", repName, "", repName, store, 10.0, 200.0, "CREDIT", 0.0, 0.0, 0.0, false, false)
    val d2 = repo.saveSaleOrCollection(null, day2, "SALE", repName, "", repName, store, 15.0, 200.0, "CREDIT", 0.0, 0.0, 0.0, false, false)
    dao.upsertSale(d1.copy(dateEpoch = day1, dateStr = SarimFormat.dateInput(day1)))
    dao.upsertSale(d2.copy(dateEpoch = day2, dateStr = SarimFormat.dateInput(day2)))
    repo.saveRepReturn(null, day1, repName, expiredQtyKg = 0.0, returnedQtyKg = 2.0, fallbackUnitPrice = 400.0)
    repo.saveRepReturn(null, day2, repName, expiredQtyKg = 0.0, returnedQtyKg = 3.0, fallbackUnitPrice = 400.0)

    // Manual From-To range [day2..now] excludes day1 delivery and day1 return
    val subCycle = SarimLinkEngine.getCalcCycleSelection(
      repName = repName,
      sales = dao.getAllSales(),
      settlements = emptyList(),
      manualFromEpoch = day2,
      toEpoch = now,
    )
    assertEquals(15.0, subCycle.totalSoldKg, 0.01)
    assertEquals(3.0, subCycle.returnedKg, 0.01)

    // Chart data across [day1..now] aggregates across custom range buckets
    val s1 = baseSettlement("calc_r1", repName, day1, 10.0, receivedCash = 4000.0, expectedCash = 4000.0, totalCost = 2000.0, grossRevenue = 4000.0)
    val s2 = baseSettlement("calc_r2", repName, day2, 15.0, receivedCash = 6000.0, expectedCash = 6000.0, totalCost = 3000.0, grossRevenue = 6000.0)
    val (labels, values) = com.example.viewmodel.SarimMetricsEngine.computeCalcIndChartData(
      repSettlements = listOf(s1, s2),
      period = com.example.data.model.TimePeriod.ALL_TIME,
      metric = com.example.viewmodel.CalcIndMetric.GROSS_REV,
      referenceDateEpoch = day2,
      fromDateEpoch = day1,
    )
    assertEquals(4, labels.size)
    assertEquals(10_000.0, values.sum(), 0.01)

    // Narrowing range to [day2..day2] returns only day2 bucket (6000)
    val (narrowLabels, narrowVals) = com.example.viewmodel.SarimMetricsEngine.computeCalcIndChartData(
      repSettlements = listOf(s1, s2),
      period = com.example.data.model.TimePeriod.ALL_TIME,
      metric = com.example.viewmodel.CalcIndMetric.GROSS_REV,
      referenceDateEpoch = day2,
      fromDateEpoch = day2,
    )
    assertEquals(1, narrowLabels.size)
    assertEquals(6000.0, narrowVals.sum(), 0.01)
  }
}
