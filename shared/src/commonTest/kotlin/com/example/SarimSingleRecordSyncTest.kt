package com.example

import com.example.data.local.*
import com.example.data.model.FormulaIngredient
import com.example.data.remote.sync.InMemoryKvStorePersistence
import com.example.data.remote.firestore.SarimFirestorePullMappers
import com.example.data.remote.firestore.SarimFirestoreSchema
import com.example.data.remote.sync.UuidSyncRegistry
import com.example.data.repository.SarimLinkEngine
import com.example.data.repository.SarimLocalReconciler
import com.example.data.repository.SarimRepository
import kotlinx.coroutines.runBlocking
import kotlin.test.*
import com.example.data.local.codec.*

class SarimSingleRecordSyncTest {
  private lateinit var dao: InMemorySarimDao
  private lateinit var repo: SarimRepository
  private val day = 1_700_000_000_000L

  @BeforeTest
  fun setUp() {
    dao = InMemorySarimDao()
    repo = SarimRepository(dao, SafeSqliteCacheReader(dao), UuidSyncRegistry(InMemoryKvStorePersistence()))
  }

  private fun castNonNull(m: Map<String, Any?>): Map<String, Any> =
    m.entries.mapNotNull { (k, v) -> v?.let { k to it } }.toMap()

  @Test
  fun singleRecordOutboxPerSaveAction() = runBlocking {
    // Seed base catalog entities once
    val store = StoreEntity(storeKey = "s1", name = "MAIN", formulaId = "f1", salePricePerKg = 500.0)
    val store2 = StoreEntity(storeKey = "s2", name = "BRANCH", formulaId = "f1", salePricePerKg = 520.0)
    dao.upsertStore(store)
    dao.upsertStore(store2)
    val sup = repo.savePaymentEntity(
      editingId = null, name = "Sup A", phone = "123", wallet = "", ledgerPage = "",
      openingType = "NONE", openingAmount = 0.0, photoUri = "",
    ).copy(isSupplier = true)
    dao.upsertPaymentEntity(sup)
    val buyer = repo.savePaymentEntity(
      editingId = null, name = "Buyer A", phone = "456", wallet = "", ledgerPage = "",
      openingType = "NONE", openingAmount = 0.0, photoUri = "",
    )
    val cust = repo.saveCustomer(
      editingId = null, name = "Cust A", phone = "789", address = "", oldDebit = 0.0,
      customSalePrice = null, ledgerPage = "", photoUri = "", isRepCustomer = false, repName = "Direct",
    )
    val repCust = repo.saveCustomer(
      editingId = null, name = "Rep A", phone = "111", address = "", oldDebit = 0.0,
      customSalePrice = null, ledgerPage = "", photoUri = "", isRepCustomer = true, repName = "Rep A",
    )
    repo.saveRawMaterialPurchase("Leaf", day, "bag", 10.0, 10.0, 1000.0, "EXISTING", sup, "", "")
    val leaf = dao.getAllRawMaterials().first { it.name == "Leaf" }
    val formula = FormulaEntity(
      id = "f1",
      name = "Mix 1",
      ingredientsJson = JsonCodecs.encodeIngredients(listOf(FormulaIngredient("MATERIAL", leaf.id, "Leaf", 2.0))),
      additionalCostPerUnit = 50.0,
    )
    dao.upsertFormula(formula)
    dao.clearOutbox()

    // 1. Purchase lot on existing material -> 1 outbox doc (COL_INVENTORY lot only, no synthetic PAYMENT_IN or entity update)
    repo.saveRawMaterialPurchase("Leaf", day, "bag", 5.0, 10.0, 1200.0, "EXISTING", sup, "", "")
    var ob = dao.getOutboxAll()
    assertEquals(1, ob.size, "Expected 1 outbox doc for purchase lot, got: ${ob.map { it.collection + ":" + it.docId }}")
    assertEquals(SarimFirestoreSchema.COL_INVENTORY, ob.single().collection)
    assertTrue(dao.getAllPaymentTransactions().none { it.type == "PAYMENT_IN" && it.isPayable })
    dao.clearOutbox()

    // 2. Distribution to existing buyer -> 1 outbox doc (COL_VENDOR_DISTRIBUTIONS only)
    repo.saveRawMaterialDistribution(
      editingId = null, materialId = leaf.id, dateEpoch = day, dateStr = "2023-11-14",
      unitName = "bag", unitsSold = 2.0, weightPerUnitKg = 10.0, pricePerUnit = 1500.0,
      buyerMode = "EXISTING", existingBuyerId = buyer.id, newBuyerName = "", newBuyerPhone = "",
    )
    ob = dao.getOutboxAll()
    assertEquals(1, ob.size, "Expected 1 outbox doc for distribution, got: ${ob.map { it.collection + ":" + it.docId }}")
    assertEquals(SarimFirestoreSchema.COL_VENDOR_DISTRIBUTIONS, ob.single().collection)
    // Local buyer display row still exists and is NOT marked syncPending
    val buyerRow = dao.getAllPaymentTransactions().single { it.isMaterialSale }
    assertFalse(buyerRow.syncPending)
    dao.clearOutbox()

    // 3. Factory batch -> 1 outbox doc (COL_FACTORY only)
    repo.saveFactoryBatch(day, formula, 5.0)
    ob = dao.getOutboxAll()
    assertEquals(1, ob.size, "Expected 1 outbox doc for factory batch, got: ${ob.map { it.collection + ":" + it.docId }}")
    assertEquals(SarimFirestoreSchema.COL_FACTORY, ob.single().collection)
    dao.clearOutbox()

    // 4. Production entry -> 1 outbox doc (COL_PRODUCTION only)
    repo.saveProductionEntry(
      editingId = null, dateEpoch = day, store = store, formula = formula,
      grossKg = 12.0, containerKg = 2.0, unitsUsed = 5.0,
      unitCost = 100.0, photoUris = emptyList(),
    )
    ob = dao.getOutboxAll()
    assertEquals(1, ob.size, "Expected 1 outbox doc for production entry, got: ${ob.map { it.collection + ":" + it.docId }}")
    assertEquals(SarimFirestoreSchema.COL_PRODUCTION, ob.single().collection)
    dao.clearOutbox()

    // 5. Stock transfer -> 1 outbox doc (COL_PRODUCTION single pair doc)
    repo.saveStockTransfer(store, store2, day, 2.0, "move")
    ob = dao.getOutboxAll()
    assertEquals(1, ob.size, "Expected 1 outbox doc for stock transfer, got: ${ob.map { it.collection + ":" + it.docId }}")
    assertEquals(SarimFirestoreSchema.COL_PRODUCTION, ob.single().collection)
    dao.clearOutbox()

    // 6. Sale -> 1 outbox doc (COL_SALES only, no customer/daily_ledger cloud write)
    repo.saveSaleOrCollection(
      editingId = null, dateEpoch = day, mode = "SALE", customerName = cust.name,
      newCustomerPhone = "", repName = "Direct", store = store, quantityKg = 3.0,
      costPerKg = 100.0, paymentType = "CASH", amountReceived = 0.0, expiredQtyKg = 0.0,
      returnedQtyKg = 0.0, addToLedger = true, isRepSale = false, customerId = cust.id,
    )
    ob = dao.getOutboxAll()
    assertEquals(1, ob.size, "Expected 1 outbox doc for sale, got: ${ob.map { it.collection + ":" + it.docId }}")
    assertEquals(SarimFirestoreSchema.COL_SALES, ob.single().collection)
    assertNull(dao.getKvMetaByUserKey("${SarimFirestoreSchema.COL_DAILY_LEDGER}_dirty"))
    dao.clearOutbox()

    // 7. Payment OUT to supplier -> 1 outbox doc (COL_TRANSACTIONS only, no COL_EXPENSES/COL_ENTITIES/COL_INVENTORY)
    repo.savePaymentTransaction(
      editingId = null, dateEpoch = day, type = "PAYMENT_OUT", name = sup.name,
      amount = 5000.0, description = "partial", photoUri = "", addToLedger = true, entityId = sup.id,
    )
    ob = dao.getOutboxAll()
    assertEquals(1, ob.size, "Expected 1 outbox doc for payment OUT, got: ${ob.map { it.collection + ":" + it.docId }}")
    assertEquals(SarimFirestoreSchema.COL_TRANSACTIONS, ob.single().collection)
    assertTrue(dao.getAllExpenses().isEmpty())
    dao.clearOutbox()

    // 8. Operating Expense -> 1 outbox doc (COL_TRANSACTIONS only, no COL_EXPENSES mirror)
    repo.savePaymentTransaction(
      editingId = null, dateEpoch = day, type = "EXPENSE", name = "Fuel",
      amount = 800.0, description = "van fuel", photoUri = "", addToLedger = true, category = "Fuel",
    )
    ob = dao.getOutboxAll()
    assertEquals(1, ob.size, "Expected 1 outbox doc for expense, got: ${ob.map { it.collection + ":" + it.docId }}")
    assertEquals(SarimFirestoreSchema.COL_TRANSACTIONS, ob.single().collection)
    assertTrue(dao.getAllExpenses().isEmpty())
    dao.clearOutbox()

    // 9. Payment IN then Payment Transfer -> 1 outbox doc (COL_TRANSACTIONS single pair doc)
    repo.savePaymentTransaction(
      editingId = null, dateEpoch = day, type = "PAYMENT_IN", name = buyer.name,
      amount = 2000.0, description = "receipt", photoUri = "", addToLedger = false, entityId = buyer.id,
    )
    dao.clearOutbox()
    val refreshedBuyer = dao.getAllPaymentEntities().first { it.id == buyer.id }
    val refreshedSup = dao.getAllPaymentEntities().first { it.id == sup.id }
    repo.savePaymentTransfer(refreshedSup, refreshedBuyer, day, 500.0, "shift", "")
    ob = dao.getOutboxAll()
    assertEquals(1, ob.size, "Expected 1 outbox doc for payment transfer, got: ${ob.map { it.collection + ":" + it.docId }}")
    assertEquals(SarimFirestoreSchema.COL_TRANSACTIONS, ob.single().collection)
    dao.clearOutbox()

    // 10. Calculator settlement -> 1 outbox doc (COL_CALCULATOR only, no COL_RETURNS/COL_PRODUCTION/COL_SALES/COL_REP)
    val settlement = CalculatorSettlementEntity(
      id = "calc_1",
      repName = repCust.name,
      fromDateEpoch = day,
      toDateEpoch = day,
      dateEpoch = day,
      totalSoldKg = 5.0,
      returnedKg = 1.0,
      expiredKg = 0.0,
      sharedDeductionKg = 0.0,
      netSoldKg = 4.0,
      returnStoreKey = store.storeKey,
      creditSalesQty = 0.0,
      commissionPerUnit = 0.0,
      commissionPaid = 0.0,
      recoveredCredit = 0.0,
      fieldExpenses = 0.0,
      receivedCash = 1000.0,
      expectedCash = 1000.0,
      status = "OK",
      statusDiff = 0.0,
      grossCommission = 0.0,
      commissionPayable = 0.0,
      totalCost = 0.0,
      grossRevenue = 1000.0,
      netProfit = 1000.0,
      creditIssuedValue = 0.0,
      addToLedger = true,
      dateStr = "2023-11-14",
    )
    repo.saveCalculatorSettlement(settlement)
    ob = dao.getOutboxAll()
    assertEquals(1, ob.size, "Expected 1 outbox doc for settlement, got: ${ob.map { it.collection + ":" + it.docId }}")
    assertEquals(SarimFirestoreSchema.COL_CALCULATOR, ob.single().collection)
    assertTrue(dao.getAllReturns().isEmpty())
    assertNull(dao.getKvMetaByUserKey("${SarimFirestoreSchema.COL_DAILY_LEDGER}_dirty"))
  }

  @Test
  fun dailyLedgerPayloadExcludesTabOwnedRowsAndKeepsManual() {
    val rows = listOf(
      DailyLedgerEntity(id = "l_manual", dateEpoch = day, type = "IN", amount = 500.0, sourceType = "MANUAL", dateStr = "2023-11-14"),
      DailyLedgerEntity(id = "l_sale", dateEpoch = day, type = "IN", amount = 1000.0, sourceType = "SALE", sourceId = "s1", dateStr = "2023-11-14"),
      DailyLedgerEntity(id = "l_pay", dateEpoch = day, type = "OUT", amount = 300.0, sourceType = "PAYMENT", sourceId = "p1", dateStr = "2023-11-14"),
      DailyLedgerEntity(id = "l_calc", dateEpoch = day, type = "IN", amount = 700.0, sourceType = "CALCULATOR", sourceId = "c1", dateStr = "2023-11-14"),
    )
    val payload = SarimFirestoreSchema.dailyLedgerDocPayload(rows, 1000L)
    @Suppress("UNCHECKED_CAST")
    val entries = payload["daily_ledger"] as List<Map<String, Any?>>
    assertEquals(1, entries.size)
    assertEquals("l_manual", entries.single()["id"])
  }

  @Test
  fun reconstructTransfersSupportsBothSingleAndLegacySplitDocs() {
    val st = StockTransferEntity(
      id = "trp_1", dateEpoch = day, fromStoreKey = "s1", fromStoreName = "MAIN",
      toStoreKey = "s2", toStoreName = "BRANCH", quantityKg = 4.5, note = "shift",
      dateStr = "2023-11-14", outDocId = "trf_o1", inDocId = "trf_i1",
    )
    val (stId, stSingle) = SarimFirestoreSchema.stockTransferToSingleMap(st)
    val decodedStSingle = SarimFirestorePullMappers.reconstructStockTransfers(listOf(stId to castNonNull(stSingle)))
    assertEquals(1, decodedStSingle.size)
    assertEquals("s1", decodedStSingle.single().fromStoreKey)
    assertEquals("s2", decodedStSingle.single().toStoreKey)
    assertEquals(4.5, decodedStSingle.single().quantityKg, 0.001)

    val (stOut, stIn) = SarimFirestoreSchema.stockTransferToOutInMaps(st)
    val decodedStLegacy = SarimFirestorePullMappers.reconstructStockTransfers(
      listOf(stOut.first to castNonNull(stOut.second), stIn.first to castNonNull(stIn.second))
    )
    assertEquals(1, decodedStLegacy.size)
    assertEquals("s1", decodedStLegacy.single().fromStoreKey)
    assertEquals("s2", decodedStLegacy.single().toStoreKey)
    assertEquals(4.5, decodedStLegacy.single().quantityKg, 0.001)

    val pt = PaymentTransferEntity(
      id = "ptr_1", dateEpoch = day, fromEntityId = "e1", fromEntityName = "Cash",
      toEntityId = "e2", toEntityName = "Bank", amount = 2500.0, note = "deposit",
      dateStr = "2023-11-14", outDocId = "pt_o1", inDocId = "pt_i1",
    )
    val (ptId, ptSingle) = SarimFirestoreSchema.paymentTransferToSingleMap(pt)
    val decodedPtSingle = SarimFirestorePullMappers.reconstructPaymentTransfers(listOf(ptId to castNonNull(ptSingle)))
    assertEquals(1, decodedPtSingle.size)
    assertEquals("e1", decodedPtSingle.single().fromEntityId)
    assertEquals("e2", decodedPtSingle.single().toEntityId)
    assertEquals(2500.0, decodedPtSingle.single().amount, 0.001)

    val (ptOut, ptIn) = SarimFirestoreSchema.paymentTransferToOutInMaps(pt)
    val decodedPtLegacy = SarimFirestorePullMappers.reconstructPaymentTransfers(
      listOf(ptOut.first to castNonNull(ptOut.second), ptIn.first to castNonNull(ptIn.second))
    )
    assertEquals(1, decodedPtLegacy.size)
    assertEquals("e1", decodedPtLegacy.single().fromEntityId)
    assertEquals("e2", decodedPtLegacy.single().toEntityId)
    assertEquals(2500.0, decodedPtLegacy.single().amount, 0.001)
  }

  @Test
  fun localReconcilerRebuildsDerivedStateAndPreservesSyncPending() = runBlocking {
    val fresh = InMemorySarimDao()
    // Seed only canonical records with stale derived fields
    fresh.upsertPaymentEntity(PaymentEntityRecord(id = "sup1", name = "Sup 1", type = "payee", isSupplier = true, currentBalance = 0.0, syncPending = true))
    fresh.upsertPaymentEntity(PaymentEntityRecord(id = "buy1", name = "Buy 1", type = "payor", currentBalance = 0.0))
    fresh.upsertRawMaterial(
      RawMaterialEntity(id = "m1", name = "Leaf", stockKg = 0.0, avgCostPerKg = 0.0, pendingSupplierAmount = 0.0, purchasesTracked = true, syncPending = true)
    )
    fresh.upsertPurchase(
      RawMaterialPurchaseEntity(
        id = "lot1", materialId = "m1", materialName = "Leaf", dateEpoch = day,
        unitName = "bag", unitsBought = 10.0, weightPerUnitKg = 10.0, costPerUnit = 1000.0, totalKg = 100.0,
        totalAmount = 10000.0, supplierMode = "EXISTING", supplierId = "sup1", supplierName = "Sup 1",
        totalPayable = 10000.0, purchaseDate = "2023-11-14", syncPending = true,
      )
    )
    fresh.upsertDistribution(
      RawMaterialDistributionEntity(
        id = "d1", materialId = "m1", materialName = "Leaf", dateEpoch = day, dateStr = "2023-11-14",
        unitName = "bag", unitsSold = 2.0, weightPerUnitKg = 10.0, pricePerUnit = 1500.0, totalKg = 20.0,
        totalAmount = 3000.0, buyerMode = "EXISTING", buyerId = "buy1", buyerName = "Buy 1",
        createdAt = day, updatedAt = day,
      )
    )
    fresh.upsertPaymentTransaction(
      PaymentTransactionEntity(
        id = "tx1", dateEpoch = day, type = "PAYMENT_OUT", entityOrExpenseName = "Sup 1",
        entityId = "sup1", amount = 4000.0, dateStr = "2023-11-14",
      )
    )
    fresh.upsertPaymentTransfer(
      PaymentTransferEntity(
        id = "pt1", dateEpoch = day, fromEntityId = "sup1", fromEntityName = "Sup 1",
        toEntityId = "buy1", toEntityName = "Buy 1", amount = 1000.0, dateStr = "2023-11-14",
      )
    )

    SarimLocalReconciler.reconcileAllLocal(fresh, day)

    val mat = fresh.getAllRawMaterials().single()
    assertEquals(80.0, mat.stockKg, 0.001)
    assertEquals(100.0, mat.avgCostPerKg, 0.001)
    assertEquals(6000.0, mat.pendingSupplierAmount, 0.001)
    assertTrue(mat.syncPending, "syncPending on unsynced material must be preserved")

    val lot = fresh.getAllPurchases().single()
    assertEquals(6000.0, lot.totalPayable, 0.001)
    assertTrue(lot.syncPending, "syncPending on unsynced lot must be preserved")

    val buyerRow = fresh.getAllPaymentTransactions().single { it.isMaterialSale }
    assertEquals("buy1", buyerRow.entityId)
    assertEquals(3000.0, buyerRow.amount, 0.001)
    assertFalse(buyerRow.syncPending)

    val sup = fresh.getAllPaymentEntities().first { it.id == "sup1" }
    val buy = fresh.getAllPaymentEntities().first { it.id == "buy1" }
    // sup: +10000 lot - 4000 payment out - 1000 transfer out = 5000
    assertEquals(5000.0, sup.currentBalance, 0.001)
    assertTrue(sup.syncPending, "syncPending on unsynced entity must be preserved")
    // buy: -3000 distribution + 1000 transfer in = -2000
    assertEquals(-2000.0, buy.currentBalance, 0.001)

    // Verify SarimLinkEngine matches SarimLocalReconciler exactly
    val live = SarimLinkEngine.withLiveEntityBalances(
      entities = fresh.getAllPaymentEntities(),
      materials = fresh.getAllRawMaterials(),
      lots = fresh.getAllPurchases(),
      payments = fresh.getAllPaymentTransactions(),
      distributions = fresh.getAllDistributions(),
      paymentTransfers = fresh.getAllPaymentTransfers(),
    ).associateBy { it.id }
    assertEquals(5000.0, live.getValue("sup1").currentBalance, 0.001)
    assertEquals(-2000.0, live.getValue("buy1").currentBalance, 0.001)
  }
}
