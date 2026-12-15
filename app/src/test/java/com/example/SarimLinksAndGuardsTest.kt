package com.example

import com.example.data.local.*
import com.example.data.model.FormulaIngredient
import com.example.data.model.SarimUuid
import com.example.data.remote.InMemoryKvStorePersistence
import com.example.data.remote.UuidSyncRegistry
import com.example.data.repository.FormulaCalculator
import com.example.data.repository.RecycleBinRecord
import com.example.data.repository.SarimLinkEngine
import com.example.data.repository.SarimRecycleRestoreEngine
import com.example.data.repository.SarimRepository
import com.example.util.SarimFormat
import com.example.viewmodel.SarimMetricsEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SarimLinksAndGuardsTest {

  private lateinit var dao: InMemorySarimDao
  private lateinit var repo: SarimRepository
  private lateinit var restoreEngine: SarimRecycleRestoreEngine

  @Before
  fun setUp() {
    dao = InMemorySarimDao()
    val safeReader = SafeSqliteCacheReader(dao)
    val uuidReg = UuidSyncRegistry(InMemoryKvStorePersistence())
    repo = SarimRepository(dao, safeReader, uuidReg)
    restoreEngine = SarimRecycleRestoreEngine(dao, uuidReg)
  }

  @Test
  fun pickReturnsCovered_prefersExactSubsetSumBeforeGreedyFallback() {
    val t1 = 1_735_700_000_000L
    val r1 = SaleTransactionEntity(id = "r1", dateEpoch = t1, mode = "REP_RETURN", customerId = "", customerName = "RepA", returnedQtyKg = 5.0, expiredQtyKg = 2.0, isRepReturn = true)
    val r2 = SaleTransactionEntity(id = "r2", dateEpoch = t1 + 1000, mode = "REP_RETURN", customerId = "", customerName = "RepA", returnedQtyKg = 3.0, expiredQtyKg = 1.0, isRepReturn = true)
    val r3 = SaleTransactionEntity(id = "r3", dateEpoch = t1 + 2000, mode = "REP_RETURN", customerId = "", customerName = "RepA", returnedQtyKg = 2.0, expiredQtyKg = 1.0, isRepReturn = true)
    // Exact subset matching returned=5, expired=2 -> r2+r3 (3+2=5, 1+1=2) or r1 (5, 2). r1 is earlier chronologically!
    val picked = SarimLinkEngine.pickReturnsCovered(listOf(r1, r2, r3), retTarget = 5.0, expTarget = 2.0)
    assertEquals(listOf("r1"), picked.map { it.id })

    // Subset only achievable via r1 + r3 (7 kg ret, 3 kg exp)
    val pickedPair = SarimLinkEngine.pickReturnsCovered(listOf(r1, r2, r3), retTarget = 7.0, expTarget = 3.0)
    assertEquals(listOf("r1", "r3"), pickedPair.map { it.id })
  }

  @Test
  fun ledgerBidirectionalLinks_resolveAndCascadeAndLockTabRows() = runBlocking {
    val now = System.currentTimeMillis()
    repo.savePaymentEntity(null, "Vendor Alpha", "03001234567", "Cash", "P1", "CREDIT", 1000.0, "")
    repo.saveCustomer(null, "Ali Traders", "03009876543", "Mardan", 500.0, null, "C1", "", false, "")

    // Ambiguous target when party exists as both entity and customer
    repo.saveCustomer(null, "Dual Party", "03111111111", "", 200.0, null, "", "", false, "")
    repo.savePaymentEntity(null, "Dual Party", "03111111111", "", "", "CREDIT", 300.0, "")
    val ambig = repo.resolveLedgerTargetForInput("OUT", "Business", "Dual Party", "General Expense")
    assertTrue(ambig is SarimLinkEngine.LedgerLinkTarget.AmbiguousTarget)

    // Save manual ledger OUT linked explicitly to Entity "Dual Party"
    repo.saveDailyLedgerEntry(
      editingId = null,
      dateEpoch = now,
      type = "OUT",
      amount = 150.0,
      mode = "Cash",
      toMode = "",
      party = "Dual Party",
      refNo = "",
      note = "Paid supplier",
      category = "Supplier Payment",
      scope = "Business",
      linkedTargetChoice = "ENTITY",
    )
    val entityAfter = dao.getAllPaymentEntities().first { it.name == "Dual Party" && !it.isDeleted }
    assertEquals(150.0, entityAfter.currentBalance, 0.01) // 300 - 150
    val createdTx = dao.getAllPaymentTransactions().first { !it.isDeleted && it.entityId == entityAfter.id }
    val ledgerRow = dao.getAllDailyLedger().first { !it.isDeleted && it.party == "Dual Party" }
    assertFalse(SarimLinkEngine.isTabOwnedLedgerRow(ledgerRow))

    // Deleting manual linked ledger entry reverses child payment transaction & restores entity balance
    repo.deleteDailyLedgerEntry(ledgerRow.id)
    val entityRestored = dao.getAllPaymentEntities().first { it.id == entityAfter.id }
    assertEquals(300.0, entityRestored.currentBalance, 0.01)
    assertTrue(dao.getAllPaymentTransactions().first { it.id == createdTx.id }.isDeleted)

    // Save manual ledger IN linked to direct Customer "Ali Traders"
    repo.saveDailyLedgerEntry(
      editingId = null,
      dateEpoch = now,
      type = "IN",
      amount = 200.0,
      mode = "Cash",
      toMode = "",
      party = "Ali Traders",
      refNo = "",
      note = "Cash collection via ledger",
      category = "Debt Collection",
      scope = "Business",
    )
    val aliAfterIn = dao.getAllCustomers().first { it.name == "Ali Traders" && !it.isDeleted }
    assertEquals(300.0, aliAfterIn.currentCredit, 0.01)

    // Tab-owned row created from Payments tab is locked against edit/delete in Daily Ledger
    val tabTx = repo.savePaymentTransaction(
      editingId = null,
      dateEpoch = now,
      type = "EXPENSE",
      name = "Fuel",
      amount = 500.0,
      description = "Diesel",
      photoUri = "",
      addToLedger = true,
      category = "Fuel",
    )
    val tabLedger = dao.getAllDailyLedger().first { !it.isDeleted && it.id == tabTx.ledgerId }
    assertTrue(SarimLinkEngine.isTabOwnedLedgerRow(tabLedger))
    assertThrows(IllegalStateException::class.java) {
      runBlocking { repo.deleteDailyLedgerEntry(tabLedger.id) }
    }
    assertThrows(IllegalStateException::class.java) {
      runBlocking {
        repo.saveDailyLedgerEntry(
          editingId = tabLedger.id,
          dateEpoch = now,
          type = "OUT",
          amount = 600.0,
          mode = "Cash",
          toMode = "",
          party = "Fuel",
          refNo = "",
          note = "",
        )
      }
    }
    Unit
  }

  @Test
  fun newCollection_isNotAppliedToCreditSale() = runBlocking {
    val now = System.currentTimeMillis()
    val store = StoreEntity(storeKey = "zubair2", name = "Zubair Store 2", formulaId = "f1", salePricePerKg = 400.0)
    dao.upsertStore(store)
    repo.saveCustomer(null, "Farid", "0301", "", 0.0, null, "", "", false, "")
    val sale = repo.saveSaleOrCollection(
      editingId = null, dateEpoch = now - 86_400_000L, mode = "SALE", customerName = "Farid", newCustomerPhone = "",
      repName = "Direct", store = store, quantityKg = 10.0, costPerKg = 200.0, paymentType = "CREDIT", amountReceived = 0.0,
      expiredQtyKg = 0.0, returnedQtyKg = 0.0, addToLedger = false, isRepSale = false,
    )
    val col = repo.saveSaleOrCollection(
      editingId = null, dateEpoch = now, mode = "COLLECTION", customerName = "Farid", newCustomerPhone = "",
      repName = "Direct", store = null, quantityKg = 0.0, costPerKg = 0.0, paymentType = "COLLECTION", amountReceived = 4000.0,
      expiredQtyKg = 0.0, returnedQtyKg = 0.0, addToLedger = false, isRepSale = false,
    )
    val after = dao.getAllSales().first { it.id == sale.id }
    assertFalse(after.creditReceived)
    assertEquals(0.0, after.partialPaymentReceived, 0.01)
    assertTrue(JsonCodecs.decodeCollectionAllocs(after.collectionAllocsJson).isEmpty())
    assertTrue(JsonCodecs.decodeAllocations(col.allocationsJson).isEmpty())
    assertEquals(4000.0, col.totalValue, 0.01)
    // The balance still drops by the collection: 4000 owed - 4000 received.
    assertEquals(0.0, dao.getAllCustomers().first { it.name == "Farid" && !it.isDeleted }.currentCredit, 0.01)
  }

  @Test
  fun auditAndRepairSaleLinks_cleansOrphansAndRecomputesPartialAndCustomerDebt() = runBlocking {
    val now = System.currentTimeMillis()
    val store = StoreEntity(storeKey = "zubair", name = "Zubair Store", formulaId = "f1", salePricePerKg = 400.0)
    dao.upsertStore(store)
    repo.saveCustomer(null, "Bilal", "0300", "", 0.0, null, "", "", false, "")

    val creditSale = repo.saveSaleOrCollection(
      editingId = null,
      dateEpoch = now - 86_400_000L,
      mode = "SALE",
      customerName = "Bilal",
      newCustomerPhone = "",
      repName = "Direct",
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
    val collection = repo.saveSaleOrCollection(
      editingId = null,
      dateEpoch = now,
      mode = "COLLECTION",
      customerName = "Bilal",
      newCustomerPhone = "",
      repName = "Direct",
      store = null,
      quantityKg = 0.0,
      costPerKg = 0.0,
      paymentType = "COLLECTION",
      amountReceived = 1500.0,
      expiredQtyKg = 0.0,
      returnedQtyKg = 0.0,
      addToLedger = false,
      isRepSale = false,
    )

    // Collections no longer allocate on save, so seed the legacy link a pre-change collection would have created.
    dao.upsertSale(
      collection.copy(
        totalValue = 0.0,
        allocationsJson = JsonCodecs.encodeAllocations(listOf(JsonCodecs.AllocationItem(saleId = creditSale.id, amount = 1500.0, full = false))),
      )
    )
    dao.upsertSale(
      creditSale.copy(
        partialPaymentReceived = 1500.0,
        collectionAllocsJson = JsonCodecs.encodeCollectionAllocs(listOf(JsonCodecs.CollectionAllocItem(cid = collection.id, amount = 1500.0, full = false))),
      )
    )

    // Deleting credit sale while collectionAllocs has an entry must throw
    assertThrows(IllegalStateException::class.java) {
      runBlocking { repo.deleteSale(creditSale.id) }
    }
    // Converting credit sale with collectionAllocs to CASH must throw
    assertThrows(IllegalStateException::class.java) {
      runBlocking {
        repo.saveSaleOrCollection(
          editingId = creditSale.id,
          dateEpoch = now - 86_400_000L,
          mode = "SALE",
          customerName = "Bilal",
          newCustomerPhone = "",
          repName = "Direct",
          store = store,
          quantityKg = 10.0,
          costPerKg = 200.0,
          paymentType = "CASH",
          amountReceived = 0.0,
          expiredQtyKg = 0.0,
          returnedQtyKg = 0.0,
          addToLedger = false,
          isRepSale = false,
        )
      }
    }

    // Simulate cloud corruption: soft-delete collection directly without clearing parent creditSale.collectionAllocsJson
    dao.softDeleteSale(collection.id, now)
    val issues = SarimLinkEngine.auditLinks(dao.getAllSales())
    assertTrue(issues.any { it.kind == "link_orphan" && it.recordId == creditSale.id })

    val snap = SarimMetricsEngine.compute(
      stores = listOf(store),
      materials = emptyList(),
      formulas = emptyList(),
      production = emptyList(),
      sales = dao.getAllSales(),
      customers = dao.getAllCustomers(),
      entities = emptyList(),
      payments = emptyList(),
      ledger = emptyList(),
      settlements = emptyList(),
      stockTransfers = emptyList(),
      accounts = emptyList(),
      overviewMonths = 6,
    )
    assertTrue(snap.auditFindings.any { it.recordType == "LINK_REPAIR" && it.recordId == creditSale.id })

    val fixedCount = repo.repairSaleLinks()
    assertTrue(fixedCount >= 1)
    val repairedCredit = dao.getAllSales().first { it.id == creditSale.id }
    assertEquals(0.0, repairedCredit.partialPaymentReceived, 0.01)
    assertFalse(repairedCredit.creditReceived)
    assertTrue(JsonCodecs.decodeCollectionAllocs(repairedCredit.collectionAllocsJson).isEmpty())
    val bilal = dao.getAllCustomers().first { it.name == "Bilal" && !it.isDeleted }
    assertEquals(4000.0, bilal.currentCredit, 0.01)
  }

  @Test
  fun guards_enforceStoreFormulaBatchPurchaseLotProductionAndCashRules() = runBlocking {
    val now = System.currentTimeMillis()
    repo.saveRawMaterialPurchase("Tobacco", now, "bag", 1.0, 50.0, 5000.0, "NONE", null, "", "")
    val mat = dao.getAllRawMaterials().first { it.name == "Tobacco" && !it.isDeleted }
    val lot = dao.getAllPurchases().first { it.materialId == mat.id && !it.isDeleted }

    repo.saveFormula(
      editingId = null,
      name = "Mix A",
      additionalCost = 100.0,
      costFactor = 1.0,
      ingredients = listOf(FormulaIngredient(refType = "MATERIAL", refId = mat.id, refName = mat.name, qtyKg = 10.0)),
    )
    val f = dao.getAllFormulas().first { it.name == "MIX A" && !it.isDeleted }
    repo.saveStore("MAIN", f.id, 400.0)
    val store = dao.getAllStores().first { !it.isDeleted }

    // Formula delete blocked while store uses it
    assertThrows(IllegalStateException::class.java) {
      runBlocking { repo.deleteFormula(f.id) }
    }

    // Batch exceeding available raw stock (6 units * 10kg = 60kg > 50kg) must throw without mutating stock
    assertThrows(IllegalStateException::class.java) {
      runBlocking { repo.saveFactoryBatch(now, f, 6.0) }
    }
    assertEquals(50.0, dao.getAllRawMaterials().first { it.id == mat.id }.stockKg, 0.01)

    // Produce 2 units (consumes 20kg Tobacco -> 30kg remaining)
    repo.saveFactoryBatch(now, f, 2.0)
    val batch = dao.getAllFactoryBatches().first { !it.isDeleted }
    assertEquals(30.0, dao.getAllRawMaterials().first { it.id == mat.id }.stockKg, 0.01)

    // Purchase lot delete blocked because 20kg of 50kg was consumed
    assertThrows(IllegalStateException::class.java) {
      runBlocking { repo.deletePurchaseLot(lot.id) }
    }

    // Production entry using 1 unit -> 1 unit remains available on formula
    val fAfterBatch = dao.getAllFormulas().first { it.id == f.id }
    repo.saveProductionEntry(null, now, store, fAfterBatch, 52.0, 2.0, 1.0, 1100.0, emptyList())
    val prod = dao.getAllProductionEntries().first { !it.isDeleted }

    // Production using 2 units when only 1 available must throw (not clamp to 0)
    val fAfterProd = dao.getAllFormulas().first { it.id == f.id }
    assertThrows(IllegalStateException::class.java) {
      runBlocking { repo.saveProductionEntry(null, now, store, fAfterProd, 52.0, 2.0, 2.0, 1100.0, emptyList()) }
    }

    // Factory batch delete blocked because 1 of 2 produced units was consumed by production
    assertThrows(IllegalStateException::class.java) {
      runBlocking { repo.deleteFactoryBatch(batch.id) }
    }

    repo.saveCustomer(null, "Zaid", "", "", 0.0, null, "", "", false, "")
    // Sale of 10kg on same day reprices when production gross weight changes
    val sale = repo.saveSaleOrCollection(
      editingId = null,
      dateEpoch = now,
      mode = "SALE",
      customerName = "Zaid",
      newCustomerPhone = "",
      repName = "Direct",
      store = store,
      quantityKg = 10.0,
      costPerKg = prod.costPerKg,
      paymentType = "CASH",
      amountReceived = 0.0,
      expiredQtyKg = 0.0,
      returnedQtyKg = 0.0,
      addToLedger = false,
      isRepSale = false,
    )
    // Deleting store blocked while production/sales exist
    assertThrows(IllegalStateException::class.java) {
      runBlocking { repo.deleteStore(store.storeKey) }
    }

    // Reprice check via audit fix doubling gross weight (costPerKg halves)
    repo.applyAuditFix("PRODUCTION", prod.id, 102.0) // net goes 50 -> 100
    val repricedSale = dao.getAllSales().first { it.id == sale.id }
    assertTrue(repricedSale.totalCost < sale.totalCost)

    // Cash guard on PAYMENT_IN delete: add cash IN 1000 then spend it via EXPENSE so netCash drops -> deleting PAYMENT_IN blocked
    repo.savePaymentEntity(null, "Investor", "", "Cash", "", "CREDIT", 0.0, "")
    val pIn = repo.savePaymentTransaction(null, now, "PAYMENT_IN", "Investor", 1000.0, "", "", false)
    val breakBeforeSpend = SarimLinkEngine.computeCashInHandBreakdown(dao.getAllSales(), dao.getAllSettlements(), dao.getAllPaymentTransactions(), dao.getAllFactoryBatches(), productions = dao.getAllProductionEntries())
    // Spend all cash + leave < pIn.amount remaining net cash
    repo.savePaymentTransaction(null, now, "EXPENSE", "Rent", breakBeforeSpend.netCash, "", "", false)
    assertThrows(IllegalStateException::class.java) {
      runBlocking { repo.deletePaymentTransaction(pIn.id) }
    }
    Unit
  }

  @Test
  fun recycleBinRestore_replaysGroupEffectsAndBlocksOrphanCalcChildren() = runBlocking {
    val now = System.currentTimeMillis()
    repo.saveRawMaterialPurchase("Leaf", now, "kg", 10.0, 1.0, 100.0, "NONE", null, "", "")
    val mat = dao.getAllRawMaterials().first { it.name == "Leaf" && !it.isDeleted }
    repo.saveFormula(
      editingId = null,
      name = "F1",
      additionalCost = 50.0,
      costFactor = 1.0,
      ingredients = listOf(FormulaIngredient(refType = "MATERIAL", refId = mat.id, refName = mat.name, qtyKg = 5.0)),
    )
    val formula = dao.getAllFormulas().first { it.name == "F1" && !it.isDeleted }
    repo.saveStore("ZUBAIR", formula.id, 400.0)
    val store = dao.getAllStores().first { !it.isDeleted }

    // Batch -> consumes 5kg Leaf, adds 1 unit to F1
    repo.saveFactoryBatch(now, formula, 1.0)
    val batch = dao.getAllFactoryBatches().first { !it.isDeleted }
    assertEquals(5.0, dao.getAllRawMaterials().first { it.id == mat.id }.stockKg, 0.01)

    // Delete batch -> restores 5kg Leaf to 10kg and 0 units available
    repo.deleteFactoryBatch(batch.id)
    assertEquals(10.0, dao.getAllRawMaterials().first { it.id == mat.id }.stockKg, 0.01)
    assertEquals(0.0, dao.getAllFormulas().first { it.id == formula.id }.unitsAvailable, 0.01)

    // Restore batch from Recycle Bin -> deducts 5kg Leaf again & adds 1 unit to F1
    restoreEngine.restoreRecycleItem(
      RecycleBinRecord(batch.id, "Factory Tab", "Factory Batch", "1 units", "Rs 550", now, "BATCH")
    )
    assertEquals(5.0, dao.getAllRawMaterials().first { it.id == mat.id }.stockKg, 0.01)
    assertEquals(1.0, dao.getAllFormulas().first { it.id == formula.id }.unitsAvailable, 0.01)

    // Calc settlement with transferSaleId -> deleting settlement tombstones both settlement and transferSaleId with shared groupId
    repo.saveCustomer(null, "RepB", "", "", 0.0, null, "", "", false, "")
    val deliv = repo.saveSaleOrCollection(null, now, "SALE", "RepB", "", "RepB", store, 10.0, 200.0, "CREDIT", 0.0, 0.0, 0.0, false, false)
    val calc = CalculatorSettlementEntity(
      id = SarimUuid.generateUUID(SarimUuid.PREFIX_CALC, tsMs = now),
      repName = "RepB",
      fromDateEpoch = SarimFormat.startOfDay(now),
      toDateEpoch = now,
      dateEpoch = now,
      totalSoldKg = 10.0,
      returnedKg = 2.0,
      expiredKg = 0.0,
      sharedDeductionKg = 0.0,
      netSoldKg = 8.0,
      returnStoreKey = "",
      creditSalesQty = 0.0,
      commissionPerUnit = 10.0,
      commissionPaid = 0.0,
      recoveredCredit = 0.0,
      fieldExpenses = 0.0,
      receivedCash = 3200.0,
      expectedCash = 3200.0,
      status = "OK",
      statusDiff = 0.0,
      grossCommission = 80.0,
      commissionPayable = 80.0,
      totalCost = 2000.0,
      grossRevenue = 3200.0,
      netProfit = 1120.0,
      creditIssuedValue = 0.0,
      returnType = "TRANSFER",
      returnRep = "RepA",
      addToLedger = false,
    )
    repo.saveCalculatorSettlement(calc)
    val savedCalc = dao.getAllSettlements().first { it.id == calc.id }
    val trSaleId = savedCalc.transferSaleId!!
    assertTrue(dao.getAllSales().first { it.id == deliv.id }.creditReceived)

    // Direct delete on Calc transfer sale is blocked
    assertThrows(IllegalStateException::class.java) {
      runBlocking { repo.deleteSale(trSaleId) }
    }

    // Delete settlement -> reverts deliv creditReceived=false and soft-deletes transfer sale
    repo.deleteSettlement(savedCalc.id)
    assertFalse(dao.getAllSales().first { it.id == deliv.id }.creditReceived)
    assertTrue(dao.getAllSales().first { it.id == trSaleId }.isDeleted)

    // Group-restore settlement -> restores settlement, transfer sale, and re-links delivery creditReceived=true
    restoreEngine.restoreRecycleItem(
      RecycleBinRecord(savedCalc.id, "Calculator Tab", "Settlement", "", "Rs 3200", now, "SETTLEMENT")
    )
    assertTrue(dao.getAllSales().first { it.id == deliv.id }.creditReceived)
    assertEquals(savedCalc.id, dao.getAllSales().first { it.id == deliv.id }.usedInCalcId)
    assertFalse(dao.getAllSales().first { it.id == trSaleId }.isDeleted)
  }

  @Test
  fun extendedGuards_stockTransferProductionEntityRepReturnPurchaseEditAndRecyclePreview() = runBlocking {
    val now = System.currentTimeMillis()
    // 1. Purchase lot edit: stock consumption guard & adjustSupplierPayable = false vs true
    repo.savePaymentEntity(null, "VendorPay", "03001112233", "Bank", "", "CREDIT", 0.0, "")
    val vendor = dao.getAllPaymentEntities().first { it.name == "VendorPay" && !it.isDeleted }
    repo.saveRawMaterialPurchase("Supari", now, "bag", 2.0, 50.0, 1000.0, "EXISTING", vendor, "", "")
    val supari = dao.getAllRawMaterials().first { it.name == "Supari" && !it.isDeleted }
    val lot = dao.getAllPurchases().first { it.materialId == supari.id && !it.isDeleted }
    assertEquals(2000.0, dao.getAllPaymentEntities().first { it.id == vendor.id }.currentBalance, 0.01)

    // Simulate 80 kg consumed so 20 kg remains -> editing lot down to 60 kg (short by 20 kg) must fail
    dao.upsertRawMaterial(supari.copy(stockKg = 20.0))
    assertThrows(IllegalStateException::class.java) {
      runBlocking {
        repo.saveRawMaterialPurchase("Supari", now, "bag", 1.2, 50.0, 1000.0, "EXISTING", vendor, "", "", editingLotId = lot.id, adjustSupplierPayable = true)
      }
    }
    // Restore 100 kg stock and edit lot to 3 bags @ 1200 (3600 total) keeping old payable
    dao.upsertRawMaterial(supari.copy(stockKg = 100.0))
    repo.saveRawMaterialPurchase("Supari", now, "bag", 3.0, 50.0, 1200.0, "EXISTING", vendor, "", "", editingLotId = lot.id, adjustSupplierPayable = false)
    assertEquals(2000.0, dao.getAllPaymentEntities().first { it.id == vendor.id }.currentBalance, 0.01)
    assertEquals(150.0, dao.getAllRawMaterials().first { it.id == supari.id }.stockKg, 0.01)

    // Edit again with adjustSupplierPayable = true -> supplier balance changes from 2000 - 2000 (old lot totalPayable) + 4000 = 4000
    repo.saveRawMaterialPurchase("Supari", now, "bag", 4.0, 50.0, 1000.0, "EXISTING", vendor, "", "", editingLotId = lot.id, adjustSupplierPayable = true)
    assertEquals(4000.0, dao.getAllPaymentEntities().first { it.id == vendor.id }.currentBalance, 0.01)

    // 2. Entity delete block when non-payable PAYMENT_IN reversal would drop Cash in Hand below zero
    repo.savePaymentEntity(null, "CashPartner", "03009998877", "Cash", "", "CREDIT", 0.0, "")
    val partner = dao.getAllPaymentEntities().first { it.name == "CashPartner" && !it.isDeleted }
    repo.savePaymentTransaction(null, now, "PAYMENT_IN", partner.name, 5000.0, "", "", false)
    assertNull(SarimLinkEngine.getEntityDeleteBlockReason(partner, dao.getAllPaymentTransactions(), dao.getAllSales(), dao.getAllSettlements(), dao.getAllFactoryBatches()))
    // Spend all cash so reversing the 5000 IN drops Cash in Hand negative
    repo.savePaymentTransaction(null, now, "EXPENSE", "Equipment", 5000.0, "", "", false)
    assertNotNull(SarimLinkEngine.getEntityDeleteBlockReason(partner, dao.getAllPaymentTransactions(), dao.getAllSales(), dao.getAllSettlements(), dao.getAllFactoryBatches()))

    // 3. Stock transfer, production delete, and rep return allowance guards
    repo.saveFormula(null, "MixS", 50.0, 1.0, listOf(FormulaIngredient("MATERIAL", supari.id, supari.name, 10.0)))
    val formula = dao.getAllFormulas().first { it.name == "MIXS" && !it.isDeleted }
    repo.saveStore("S1", formula.id, 300.0)
    repo.saveStore("S2", formula.id, 320.0)
    val s1 = dao.getAllStores().first { it.storeKey == "s1" }
    val s2 = dao.getAllStores().first { it.storeKey == "s2" }
    repo.saveFactoryBatch(now, formula, 5.0)
    repo.saveProductionEntry(null, now, s1, dao.getAllFormulas().first { it.id == formula.id }, 52.0, 2.0, 1.0, 100.0, emptyList())
    val prodS1 = dao.getAllProductionEntries().first { !it.isDeleted && it.storeKey == "s1" }

    // Transfer 20 kg from s1 -> s2, then sell 15 kg from s2
    val transfer = StockTransferEntity(
      id = SarimUuid.generateUUID("st", tsMs = now),
      dateEpoch = now,
      dateStr = SarimFormat.dateInput(now),
      fromStoreKey = "s1",
      fromStoreName = "S1",
      toStoreKey = "s2",
      toStoreName = "S2",
      quantityKg = 20.0,
      outDocId = SarimUuid.generateUUID("p_out", tsMs = now),
      inDocId = SarimUuid.generateUUID("p_in", tsMs = now),
    )
    dao.upsertStockTransfer(transfer)
    repo.saveCustomer(null, "C_S2", "", "", 0.0, null, "", "", false, "")
    repo.saveSaleOrCollection(null, now, "SALE", "C_S2", "", "Direct", s2, 15.0, 100.0, "CASH", 0.0, 0.0, 0.0, false, false)

    // Deleting stock transfer must be blocked because s2 already sold 15 kg
    assertNotNull(
      SarimLinkEngine.getStockTransferDeleteBlockReason(
        transfer, dao.getAllProductionEntries(), dao.getAllSales(), dao.getAllStockTransfers(), dao.getAllSettlements()
      )
    )
    // Deleting production entry in s1 must be blocked because 20 kg was transferred out (and remaining would go negative)
    repo.saveCustomer(null, "C_S1", "", "", 0.0, null, "", "", false, "")
    repo.saveSaleOrCollection(null, now, "SALE", "C_S1", "", "Direct", s1, 40.0, 100.0, "CASH", 0.0, 0.0, 0.0, false, false)
    assertNotNull(
      SarimLinkEngine.getProductionDeleteBlockReason(
        prodS1, dao.getAllProductionEntries(), dao.getAllSettlements(), dao.getAllStockTransfers(), dao.getAllSales()
      )
    )

    // Rep return allowance
    repo.saveCustomer(null, "RepZ", "", "", 0.0, null, "", "", false, "")
    repo.saveSaleOrCollection(null, now, "SALE", "RepZ", "", "RepZ", s1, 10.0, 100.0, "CREDIT", 0.0, 0.0, 0.0, false, false)
    val ret1 = repo.saveSaleOrCollection(null, now, "REP_RETURN", "RepZ", "", "RepZ", null, 0.0, 0.0, "REP_RETURN", 0.0, 2.0, 3.0, false, false)
    val (delivered, pendingRet, remaining) = SarimLinkEngine.getRepReturnAllowance("RepZ", null, dao.getAllSales(), dao.getAllSettlements())
    assertEquals(10.0, delivered, 0.01)
    assertEquals(5.0, pendingRet, 0.01)
    assertEquals(5.0, remaining, 0.01)
    val (_, excludingSelf, remainExcl) = SarimLinkEngine.getRepReturnAllowance("RepZ", ret1.id, dao.getAllSales(), dao.getAllSettlements())
    assertEquals(0.0, excludingSelf, 0.01)
    assertEquals(10.0, remainExcl, 0.01)

    // Preview recycle restore for batch without stock vs with stock
    dao.softDeletePurchase(lot.id, now)
    val preview = restoreEngine.previewRecycleRestore(
      RecycleBinRecord(lot.id, "Inventory", "Purchase", "", "", now, "PURCHASE_LOT")
    )
    assertNull(preview.blockedReason)
    assertTrue(preview.groupSize >= 1)
  }

  @Test
  fun productionEntry_deleteAndEditAreCheckedPerDay_notAcrossTheWholeStore() = runBlocking {
    val now = System.currentTimeMillis()
    val day = 24L * 60 * 60 * 1000
    val day1 = now - 2 * day
    val day2 = now - day
    repo.saveRawMaterialPurchase("Leaf", now, "bag", 2.0, 50.0, 1000.0, "NONE", null, "", "")
    val mat = dao.getAllRawMaterials().first { it.name == "Leaf" && !it.isDeleted }
    repo.saveFormula(null, "MixD", 50.0, 1.0, listOf(FormulaIngredient(refType = "MATERIAL", refId = mat.id, refName = mat.name, qtyKg = 10.0)))
    val formula = dao.getAllFormulas().first { it.name == "MIXD" && !it.isDeleted }
    repo.saveStore("D1", formula.id, 300.0)
    repo.saveStore("D2", formula.id, 320.0)
    val d1 = dao.getAllStores().first { it.storeKey == "d1" }
    repo.saveFactoryBatch(now, formula, 5.0)
    repo.saveProductionEntry(null, day1, d1, dao.getAllFormulas().first { it.id == formula.id }, 52.0, 2.0, 1.0, 100.0, emptyList())
    repo.saveProductionEntry(null, day2, d1, dao.getAllFormulas().first { it.id == formula.id }, 52.0, 2.0, 1.0, 100.0, emptyList())
    val prodDay1 = dao.getAllProductionEntries().first { !it.isDeleted && it.dateStr == SarimFormat.dateInput(day1) }

    // 40 kg leave d1 on day 1. Store-wide there is still 100 - 40 kg, but day 1 itself would go negative.
    dao.upsertStockTransfer(
      StockTransferEntity(
        id = SarimUuid.generateUUID("st", tsMs = now),
        dateEpoch = day1,
        dateStr = SarimFormat.dateInput(day1),
        fromStoreKey = "d1", fromStoreName = "D1", toStoreKey = "d2", toStoreName = "D2",
        quantityKg = 40.0,
        outDocId = SarimUuid.generateUUID("p_out", tsMs = now),
        inDocId = SarimUuid.generateUUID("p_in", tsMs = now),
        createdAt = now, updatedAt = now,
      ),
    )
    assertThrows(IllegalStateException::class.java) { runBlocking { repo.deleteProductionEntry(prodDay1.id) } }
    // Moving the entry to another day takes the 50 kg away from day 1 as well.
    assertThrows(IllegalStateException::class.java) {
      runBlocking { repo.saveProductionEntry(prodDay1.id, day2, d1, dao.getAllFormulas().first { it.id == formula.id }, 52.0, 2.0, 1.0, 100.0, emptyList()) }
    }
    // Net must be positive and units must be given, as on the web.
    assertThrows(IllegalStateException::class.java) {
      runBlocking { repo.saveProductionEntry(null, day2, d1, dao.getAllFormulas().first { it.id == formula.id }, 2.0, 2.0, 1.0, 100.0, emptyList()) }
    }
    assertFalse(dao.getAllProductionEntries().first { it.id == prodDay1.id }.isDeleted)
  }

  @Test
  fun purchaseSave_rejectsDuplicateSupplierMissingSupplierAndBadNumbers() = runBlocking {
    val now = System.currentTimeMillis()
    repo.savePaymentEntity(null, "Haji Traders", "03001234567", "Bank", "", "CREDIT", 0.0, "")
    // Same name (case/spacing-insensitive) as an existing entity: web asks to pick the existing supplier.
    assertThrows(IllegalStateException::class.java) {
      runBlocking { repo.saveRawMaterialPurchase("Leaf", now, "bag", 1.0, 50.0, 100.0, "NEW", null, "  haji   TRADERS ", "") }
    }
    assertThrows(IllegalStateException::class.java) {
      runBlocking { repo.saveRawMaterialPurchase("Leaf", now, "bag", 1.0, 50.0, 100.0, "NEW", null, "", "") }
    }
    assertThrows(IllegalStateException::class.java) {
      runBlocking { repo.saveRawMaterialPurchase("Leaf", now, "bag", 1.0, 50.0, 100.0, "EXISTING", null, "", "") }
    }
    assertThrows(IllegalStateException::class.java) {
      runBlocking { repo.saveRawMaterialPurchase("Leaf", now, "bag", 0.0, 50.0, 100.0, "NONE", null, "", "") }
    }
    assertTrue(dao.getAllPurchases().isEmpty())
    // "No supplier" ignores a leftover supplier selection.
    val haji = dao.getAllPaymentEntities().first { it.name == "Haji Traders" && !it.isDeleted }
    repo.saveRawMaterialPurchase("Leaf", now, "bag", 1.0, 50.0, 100.0, "NONE", haji, "", "")
    assertNull(dao.getAllPurchases().first { !it.isDeleted }.supplierId)
    assertEquals(0.0, dao.getAllPaymentEntities().first { it.id == haji.id }.currentBalance, 0.01)
  }

  @Test
  fun formulaSave_rejectsDuplicateNameEmptyIngredientsAndBadNumbers() = runBlocking {
    val now = System.currentTimeMillis()
    repo.saveRawMaterialPurchase("Leaf", now, "kg", 10.0, 1.0, 100.0, "NONE", null, "", "")
    val mat = dao.getAllRawMaterials().first { it.name == "Leaf" && !it.isDeleted }
    val ing = listOf(FormulaIngredient(refType = "MATERIAL", refId = mat.id, refName = mat.name, qtyKg = 5.0))
    repo.saveFormula(null, "Alpha Mix", 10.0, 1.0, ing)
    assertThrows(IllegalStateException::class.java) { runBlocking { repo.saveFormula(null, "  alpha   mix ", 10.0, 1.0, ing) } }
    assertThrows(IllegalStateException::class.java) { runBlocking { repo.saveFormula(null, "Beta", 10.0, 1.0, emptyList()) } }
    assertThrows(IllegalStateException::class.java) { runBlocking { repo.saveFormula(null, "Beta", -1.0, 1.0, ing) } }
    assertThrows(IllegalStateException::class.java) { runBlocking { repo.saveFormula(null, "Beta", 10.0, 0.0, ing) } }
    assertThrows(IllegalStateException::class.java) { runBlocking { repo.saveFormula(null, " ", 10.0, 1.0, ing) } }
    assertEquals(1, dao.getAllFormulas().count { !it.isDeleted })
    // Editing the same formula keeps its own name without tripping the duplicate check.
    val alpha = dao.getAllFormulas().first { !it.isDeleted }
    repo.saveFormula(alpha.id, "ALPHA MIX", 12.0, 1.0, ing)
    assertEquals(12.0, dao.getAllFormulas().first { it.id == alpha.id }.additionalCostPerUnit, 0.001)
  }

  @Test
  fun auditFix_newIdRepointsLedger_refusesWhenReferenced_andValidatesValues() = runBlocking {
    val now = System.currentTimeMillis()
    val sale = SaleTransactionEntity(dateEpoch = now, mode = "SALE", customerId = "", customerName = "Zed", quantityKg = 1.0, pricePerKg = 100.0, totalValue = 100.0)
    dao.upsertSale(sale)
    dao.upsertLedgerEntry(DailyLedgerEntity(dateEpoch = now, type = "IN", amount = 100.0, sourceType = "SALE", sourceId = sale.id))

    // Duplicate-id fix: the ledger row follows the sale to its new id (so orphan cleanup never removes it).
    assertTrue(repo.applyAuditFix("SALE", sale.id, "newId", ""))
    val moved = dao.getAllSales().first { !it.isDeleted }
    assertNotEquals(sale.id, moved.id)
    assertEquals(moved.id, dao.getAllDailyLedger().first { !it.isDeleted }.sourceId)

    // Values are validated like the web audit screen.
    assertThrows(IllegalStateException::class.java) { runBlocking { repo.applyAuditFix("SALE", moved.id, "quantityKg", "-5") } }
    assertThrows(IllegalStateException::class.java) {
      runBlocking { repo.applyAuditFix("SALE", moved.id, "dateEpoch", (now + 3L * 24 * 60 * 60 * 1000).toString()) }
    }

    // A record another record points at cannot be re-keyed.
    val child = SaleTransactionEntity(dateEpoch = now, mode = "SALE", customerId = "", customerName = "Zed", relatedSaleId = moved.id)
    dao.upsertSale(child)
    assertThrows(IllegalStateException::class.java) { runBlocking { repo.applyAuditFix("SALE", moved.id, "newId", "") } }
    assertFalse(dao.getAllSales().first { it.id == moved.id }.isDeleted)
  }

  @Test
  fun factoryBatchSave_refusesStaleEditAndKeepsWebShape() = runBlocking {
    val now = System.currentTimeMillis()
    val yesterday = now - 86_400_000L
    repo.saveRawMaterialPurchase("Leaf", now, "kg", 100.0, 1.0, 200.0, "NONE", null, "", "")
    val mat = dao.getAllRawMaterials().first { it.name == "Leaf" && !it.isDeleted }
    repo.saveFormula(null, "Mix B", 0.0, 1.0, listOf(FormulaIngredient("MATERIAL", mat.id, mat.name, 10.0)))
    val f = dao.getAllFormulas().first { it.name == "MIX B" && !it.isDeleted }
    repo.saveStore("STORE B", f.id, 400.0)

    repo.saveFactoryBatch(yesterday, f, 2.0)
    val batch = dao.getAllFactoryBatches().first { !it.isDeleted }
    // Web stores the per-kg cost of each material used, not the line total.
    val used = JsonCodecs.decodeFormulaMaterialsUsed(batch.materialsUsedJson).single()
    assertEquals(200.0, used.cost, 0.01)
    assertEquals(20.0, used.quantity, 0.0001)

    // Editing with the date the form was fed with (the batch's own date) keeps the batch's date and time.
    repo.saveFactoryBatch(batch.dateEpoch, dao.getAllFormulas().first { it.id == f.id }, 3.0, editingId = batch.id)
    val edited = dao.getAllFactoryBatches().first { it.id == batch.id }
    assertEquals(batch.dateEpoch, edited.dateEpoch)
    assertEquals(batch.dateStr, edited.dateStr)
    assertEquals(70.0, dao.getAllRawMaterials().first { it.id == mat.id }.stockKg, 0.01)
    assertEquals(3.0, dao.getAllFormulas().first { it.id == f.id }.unitsAvailable, 0.0001)

    // Changing the date on purpose moves the batch to that day.
    repo.saveFactoryBatch(now, dao.getAllFormulas().first { it.id == f.id }, 3.0, editingId = batch.id)
    val moved = dao.getAllFactoryBatches().first { it.id == batch.id }
    assertEquals(com.example.util.SarimFormat.dateInput(now), moved.dateStr)

    // A batch deleted elsewhere must not be silently re-created by a stale edit.
    repo.deleteFactoryBatch(batch.id)
    assertThrows(IllegalStateException::class.java) {
      runBlocking { repo.saveFactoryBatch(now, dao.getAllFormulas().first { it.id == f.id }, 1.0, editingId = batch.id) }
    }
    assertTrue(dao.getAllFactoryBatches().none { !it.isDeleted })
    assertEquals(100.0, dao.getAllRawMaterials().first { it.id == mat.id }.stockKg, 0.01)
  }

  @Test
  fun purchaseEdit_changingSupplierMovesPayableEvenWhenAdjustIsOff() = runBlocking {
    val now = System.currentTimeMillis()
    repo.savePaymentEntity(null, "Supplier A", "03001110001", "Cash", "", "CREDIT", 0.0, "")
    repo.savePaymentEntity(null, "Supplier B", "03001110002", "Cash", "", "CREDIT", 0.0, "")
    val a = dao.getAllPaymentEntities().first { it.name == "Supplier A" && !it.isDeleted }
    val b = dao.getAllPaymentEntities().first { it.name == "Supplier B" && !it.isDeleted }
    repo.saveRawMaterialPurchase("Lime", now, "bag", 2.0, 50.0, 1000.0, "EXISTING", a, "", "")
    val lot = dao.getAllPurchases().first { !it.isDeleted }
    assertEquals(2000.0, dao.getAllPaymentEntities().first { it.id == a.id }.currentBalance, 0.01)

    repo.saveRawMaterialPurchase("Lime", now, "bag", 2.0, 50.0, 1000.0, "EXISTING", b, "", "", editingLotId = lot.id, adjustSupplierPayable = false)
    assertEquals(0.0, dao.getAllPaymentEntities().first { it.id == a.id }.currentBalance, 0.01)
    assertEquals(2000.0, dao.getAllPaymentEntities().first { it.id == b.id }.currentBalance, 0.01)
    val moved = dao.getAllPurchases().first { it.id == lot.id }
    assertEquals(b.id, moved.supplierId)
    assertEquals(2000.0, moved.totalPayable, 0.01)
    assertEquals(2000.0, dao.getAllRawMaterials().first { it.id == moved.materialId }.pendingSupplierAmount, 0.01)

    // Switching to "No supplier" unlinks the payable too.
    repo.saveRawMaterialPurchase("Lime", now, "bag", 2.0, 50.0, 1000.0, "NONE", null, "", "", editingLotId = lot.id, adjustSupplierPayable = false)
    assertEquals(0.0, dao.getAllPaymentEntities().first { it.id == b.id }.currentBalance, 0.01)
    val none = dao.getAllPurchases().first { it.id == lot.id }
    assertNull(none.supplierId)
    assertEquals(0.0, none.totalPayable, 0.01)
    assertEquals(0.0, dao.getAllRawMaterials().first { it.id == none.materialId }.pendingSupplierAmount, 0.01)
  }

  @Test
  fun editHistoryDelete_usesTheEntryNotAStaleIndex() = runBlocking {
    repo.savePaymentEntity(null, "Hist Co", "03001110003", "Cash", "", "CREDIT", 0.0, "")
    val ent = dao.getAllPaymentEntities().first { it.name == "Hist Co" && !it.isDeleted }
    val raw = listOf(1L to "first", 2L to "second", 3L to "third").map { (ts, s) -> com.example.data.model.EditHistoryEntry(timestamp = ts, summary = s) }
    // Use the entries as they come back from storage, which is what the screen holds.
    val (e1, e2, e3) = JsonCodecs.decodeEditHistory(JsonCodecs.encodeEditHistory(raw))
    dao.upsertPaymentEntity(ent.copy(editHistoryJson = JsonCodecs.encodeEditHistory(listOf(e1, e2, e3))))

    // The screen showed [e1, e2, e3] and the user picked e2 at index 1, but a sync dropped e1 meanwhile.
    dao.upsertPaymentEntity(dao.getAllPaymentEntities().first { it.id == ent.id }.copy(editHistoryJson = JsonCodecs.encodeEditHistory(listOf(e2, e3))))
    repo.deletePaymentEntityEditHistoryEntry(ent.id, 1, e2)
    assertEquals(listOf(e3), JsonCodecs.decodeEditHistory(dao.getAllPaymentEntities().first { it.id == ent.id }.editHistoryJson))

    // An entry that is already gone is refused instead of deleting a neighbour.
    assertThrows(IllegalStateException::class.java) {
      runBlocking { repo.deletePaymentEntityEditHistoryEntry(ent.id, 0, e2) }
    }
    assertEquals(listOf(e3), JsonCodecs.decodeEditHistory(dao.getAllPaymentEntities().first { it.id == ent.id }.editHistoryJson))
  }

  @Test
  fun supplierPurchase_createsPayableInvoice_updatesHealthAndReconcilesDeleteRestore() = runBlocking {
    val now = System.currentTimeMillis()
    repo.savePaymentEntity(null, "Leaf Vendor", "03001234000", "Bank", "", "CREDIT", 0.0, "")
    val vendor = dao.getAllPaymentEntities().first { it.name == "Leaf Vendor" && !it.isDeleted }

    // 1. Purchase creates both a lot and a live payable PAYMENT_IN invoice pointing to lot.id
    repo.saveRawMaterialPurchase("Leaf", now, "bag", 2.0, 50.0, 1000.0, "EXISTING", vendor, "", "")
    val lot = dao.getAllPurchases().first { !it.isDeleted && it.materialName == "Leaf" }
    val inv = dao.getAllPaymentTransactions().first {
      !it.isDeleted && it.isPayable && it.type == "PAYMENT_IN" && it.entityId == vendor.id
    }
    assertEquals(2000.0, inv.amount, 0.01)
    assertTrue(lot.id in SarimLinkEngine.txMaterialIds(inv))

    suspend fun snapNow() = SarimMetricsEngine.compute(
      stores = emptyList(),
      materials = dao.getAllRawMaterials(),
      formulas = emptyList(),
      production = emptyList(),
      sales = emptyList(),
      customers = emptyList(),
      entities = dao.getAllPaymentEntities(),
      payments = dao.getAllPaymentTransactions(),
      ledger = dao.getAllDailyLedger(),
      settlements = emptyList(),
      stockTransfers = emptyList(),
      accounts = emptyList(),
      purchases = dao.getAllPurchases(),
    )

    val snap1 = snapNow()
    assertEquals(2000.0, snap1.supplierPayables, 0.01)
    assertEquals(0.0, snap1.entityPayables, 0.01)
    val live1 = SarimLinkEngine.withLiveEntityBalances(
      dao.getAllPaymentEntities(), dao.getAllRawMaterials(), dao.getAllPurchases(), dao.getAllPaymentTransactions()
    ).first { it.id == vendor.id }
    assertEquals(2000.0, live1.currentBalance, 0.01)

    // 2. Partial PAYMENT_OUT settles FIFO against lot & reduces Economic Health supplierPayables cleanly
    repo.savePaymentTransaction(null, now, "PAYMENT_OUT", vendor.name, 750.0, "Part 1", "", false, entityId = vendor.id)
    val outTx = dao.getAllPaymentTransactions().first { !it.isDeleted && it.type == "PAYMENT_OUT" && it.entityId == vendor.id }
    assertTrue(outTx.isPayable)
    assertTrue(lot.id in SarimLinkEngine.txMaterialIds(outTx))
    assertEquals(1250.0, dao.getAllPurchases().first { it.id == lot.id }.totalPayable, 0.01)
    assertEquals(1250.0, dao.getAllRawMaterials().first { it.id == lot.materialId }.pendingSupplierAmount, 0.01)
    assertEquals(1250.0, snapNow().supplierPayables, 0.01)

    // 3. Deleting the payable PAYMENT_IN invoice unlinks the lot and cascades the exclusive PAYMENT_OUT
    repo.deletePaymentTransaction(inv.id)
    assertTrue(dao.getAllPaymentTransactions().first { it.id == inv.id }.isDeleted)
    assertTrue(dao.getAllPaymentTransactions().first { it.id == outTx.id }.isDeleted)
    val unlinkedLot = dao.getAllPurchases().first { it.id == lot.id }
    assertNull(unlinkedLot.supplierId)
    assertEquals(0.0, unlinkedLot.totalPayable, 0.01)
    assertEquals(0.0, snapNow().supplierPayables, 0.01)
    assertEquals(0.0, dao.getAllPaymentEntities().first { it.id == vendor.id }.currentBalance, 0.01)

    // 4. Restoring the invoice/group from Recycle Bin re-links the lot and restores live payables without double-counting
    restoreEngine.restoreRecycleItem(RecycleBinRecord(inv.id, "Payments", "PAYMENT_IN", "", "", now, "PAYMENT"))
    val relinkedLot = dao.getAllPurchases().first { it.id == lot.id }
    assertEquals(vendor.id, relinkedLot.supplierId)
    assertEquals(1250.0, relinkedLot.totalPayable, 0.01)
    assertEquals(1250.0, snapNow().supplierPayables, 0.01)
    assertEquals(1250.0, dao.getAllPaymentEntities().first { it.id == vendor.id }.currentBalance, 0.01)
  }

  @Test
  fun formulaEditHistory_listsEveryIngredientIncludingUnchangedAndRemovedOnes() = runBlocking {
    val now = System.currentTimeMillis()
    repo.saveRawMaterialPurchase("Flour", now, "kg", 50.0, 10.0, 500.0, "NONE", null, "", "")
    repo.saveRawMaterialPurchase("Salt", now, "kg", 50.0, 10.0, 500.0, "NONE", null, "", "")
    repo.saveRawMaterialPurchase("Oil", now, "kg", 50.0, 10.0, 500.0, "NONE", null, "", "")
    suspend fun ing(name: String, qty: Double) = dao.getAllRawMaterials().first { it.name == name && !it.isDeleted }
      .let { FormulaIngredient(refType = "MATERIAL", refId = it.id, refName = it.name, qtyKg = qty) }
    repo.saveFormula(null, "Full Hist", 0.0, 1.0, listOf(ing("Flour", 10.0), ing("Salt", 5.0), ing("Oil", 2.0)))
    val created = dao.getAllFormulas().first { it.name == "FULL HIST" && !it.isDeleted }

    // Flour changes, Salt stays, Oil is removed.
    repo.saveFormula(created.id, "Full Hist", 0.0, 1.0, listOf(ing("Flour", 12.0), ing("Salt", 5.0)))
    val entry = JsonCodecs.decodeEditHistory(dao.getAllFormulas().first { it.id == created.id }.editHistoryJson).single()
    val byLabel = entry.changes.filter { it.fieldKey.startsWith("ingredient:") }.associateBy { it.label }
    assertEquals(setOf("Flour", "Salt", "Oil"), byLabel.keys)
    assertEquals("10 kg" to "12 kg", byLabel.getValue("Flour").let { it.from to it.to })
    assertEquals("5 kg" to "5 kg", byLabel.getValue("Salt").let { it.from to it.to })
    assertEquals("2 kg" to "Removed", byLabel.getValue("Oil").let { it.from to it.to })
  }

  @Test
  fun formulaEdits_areRecordedInEditHistoryAndEntriesCanBeDeleted() = runBlocking {
    val now = System.currentTimeMillis()
    repo.saveRawMaterialPurchase("Sugar", now, "kg", 50.0, 10.0, 500.0, "NONE", null, "", "")
    val mat = dao.getAllRawMaterials().first { it.name == "Sugar" && !it.isDeleted }
    val ing = FormulaIngredient(refType = "MATERIAL", refId = mat.id, refName = mat.name, qtyKg = 10.0)
    repo.saveFormula(null, "Hist F", 100.0, 1.0, listOf(ing))
    val created = dao.getAllFormulas().first { it.name == "HIST F" && !it.isDeleted }
    assertTrue(JsonCodecs.decodeEditHistory(created.editHistoryJson).isEmpty())

    repo.saveFormula(created.id, "Hist F", 100.0, 1.0, listOf(ing)) // nothing changed
    assertTrue(JsonCodecs.decodeEditHistory(dao.getAllFormulas().first { it.id == created.id }.editHistoryJson).isEmpty())

    repo.saveFormula(created.id, "Hist F", 150.0, 1.0, listOf(ing.copy(qtyKg = 12.0)), actor = "Ali")
    val edited = dao.getAllFormulas().first { it.id == created.id }
    val history = JsonCodecs.decodeEditHistory(edited.editHistoryJson)
    assertEquals(1, history.size)
    assertEquals("Ali", history[0].by)
    assertTrue(history[0].changes.any { it.fieldKey == "additionalCost" && it.from == "100" && it.to == "150" })
    assertTrue(history[0].changes.any { it.fieldKey.startsWith("ingredient:") && it.from == "10 kg" && it.to == "12 kg" })

    repo.deleteFormulaEditHistoryEntry(created.id, 0, history[0])
    assertTrue(JsonCodecs.decodeEditHistory(dao.getAllFormulas().first { it.id == created.id }.editHistoryJson).isEmpty())
  }

  @Test
  fun formula_customMaterialAndLinkedFormulaSaveAndCostCorrectly() = runBlocking {
    val now = System.currentTimeMillis()
    repo.saveRawMaterialPurchase("Flour", now, "bag", 1.0, 100.0, 1000.0, "NONE", null, "", "") // 1 bag of 100 kg for 1000 = 10/kg
    val flour = dao.getAllRawMaterials().first { it.name == "Flour" && !it.isDeleted }
    repo.saveFormula(null, "Base", 0.0, 1.0, listOf(
      FormulaIngredient(refType = "MATERIAL", refId = flour.id, refName = "Flour", qtyKg = 10.0),
      FormulaIngredient(refType = "MATERIAL", refId = "custom_x_0", refName = "Secret Spice", qtyKg = 2.0),
    ))
    val base = dao.getAllFormulas().first { it.name == "BASE" && !it.isDeleted }
    repo.saveFormula(null, "Top", 5.0, 1.0, listOf(FormulaIngredient(refType = "FORMULA", refId = base.id, refName = "BASE", qtyKg = 6.0)))
    val top = dao.getAllFormulas().first { it.name == "TOP" && !it.isDeleted }
    val all = dao.getAllFormulas().filter { !it.isDeleted }.associateBy { it.id }
    val mats = dao.getAllRawMaterials().filter { !it.isDeleted }.associateBy { it.id }
    val d = FormulaCalculator.describe(top, all, mats)
    // 6 kg of a 12 kg base: 5 kg flour (cost 10/kg) + 1 kg custom spice (cost 0).
    assertEquals(6.0, d.weight, 1e-6)
    assertEquals(50.0, d.raw, 1e-6)
    assertTrue(d.items.any { it.id == "custom_x_0" && it.costPerKg == 0.0 })
  }
}
