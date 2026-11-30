package com.example

import com.example.data.local.*
import com.example.data.model.TimePeriod
import com.example.data.remote.InMemoryKvStorePersistence
import com.example.data.remote.SarimActivityNotifier
import com.example.data.remote.SarimWebSchema
import com.example.data.remote.UuidSyncRegistry
import com.example.data.repository.SarimRepository
import com.example.viewmodel.SarimMetricsEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class SarimWebParityExtrasUnitTest {

  private lateinit var dao: InMemorySarimDao
  private lateinit var repo: SarimRepository

  @Before
  fun setUp() {
    dao = InMemorySarimDao()
    val safeReader = SafeSqliteCacheReader(dao)
    val uuidReg = UuidSyncRegistry(InMemoryKvStorePersistence())
    repo = SarimRepository(dao, safeReader, uuidReg)
  }

  @Test
  fun activityNotifier_filtersSelfMergedAndOldRecords_respectsPrivacyAndCapsAtFive() {
    val now = 1_750_000_000_000L
    val self = setOf("bilal", "admin@sarim.pk")

    // Self-authored sale -> skipped
    val selfSale = SarimActivityNotifier.describeRemoteMap(
      collection = SarimWebSchema.COL_SALES,
      id = "s_self",
      m = mapOf("managedBy" to "Bilal", "customerName" to "Khan", "totalValue" to 5000.0, "createdAt" to now - 5_000L),
      selfIdentifiers = self,
      privacyHidden = false,
      now = now,
    )
    assertNull(selfSale)

    // Merged or >24h old -> skipped
    assertNull(
      SarimActivityNotifier.describeRemoteMap(
        collection = SarimWebSchema.COL_SALES,
        id = "s_merged",
        m = mapOf("managedBy" to "Ali", "isMerged" to true, "totalValue" to 5000.0, "createdAt" to now - 5_000L),
        selfIdentifiers = self,
        privacyHidden = false,
        now = now,
      )
    )
    assertNull(
      SarimActivityNotifier.describeRemoteMap(
        collection = SarimWebSchema.COL_SALES,
        id = "s_old",
        m = mapOf("managedBy" to "Ali", "totalValue" to 5000.0, "createdAt" to now - SarimActivityNotifier.REMOTE_WINDOW_MS - 1_000L),
        selfIdentifiers = self,
        privacyHidden = false,
        now = now,
      )
    )

    // Teammate rep collection with privacyHidden -> redacts money
    val repCol = SarimActivityNotifier.describeRemoteMap(
      collection = SarimWebSchema.COL_REP,
      id = "r_1",
      m = mapOf(
        "salesRep" to "Usman",
        "isCollection" to true,
        "customerName" to "Al-Noor Traders",
        "totalValue" to 12500.0,
        "createdAt" to now - 10_000L,
      ),
      selfIdentifiers = self,
      privacyHidden = true,
      now = now,
    )
    assertNotNull(repCol)
    assertEquals("New collection", repCol!!.title)
    assertFalse(repCol.body.contains("12500"))
    assertTrue(repCol.body.contains("Usman"))
    assertTrue(repCol.body.contains("Al-Noor Traders"))

    // Daily ledger notification formatting
    val ledgerNotice = SarimActivityNotifier.describeRemoteLedger(
      entry = DailyLedgerEntity(
        id = "led_1",
        dateEpoch = now - 2_000L,
        type = "OUT",
        amount = 3400.0,
        mode = "Cash",
        category = "Fuel",
        party = "Shell Pump",
        createdAt = now - 2_000L,
      ),
      selfIdentifiers = self,
      privacyHidden = false,
      now = now,
    )
    assertNotNull(ledgerNotice)
    assertEquals(SarimWebSchema.COL_DAILY_LEDGER, ledgerNotice!!.collection)
    assertTrue(ledgerNotice.body.contains("Fuel"))
    assertTrue(ledgerNotice.body.contains("Shell Pump"))

    // Cap at 5 + "More new activity" summary
    val many = (1..7).map { i ->
      SarimActivityNotifier.PlannedActivityNotification(
        tag = "tx-$i",
        title = "New sale",
        body = "Teammate $i",
        collection = SarimWebSchema.COL_SALES,
        recordId = "s_$i",
      )
    }
    val planned = SarimActivityNotifier.planNotifications(many)
    assertEquals(6, planned.size)
    assertEquals("tx-more-remote", planned.last().tag)
    assertTrue(planned.last().body.contains("2 more records"))
  }

  @Test
  fun metricsEngine_computesProfitLossBreakdownAndAuditCodeSummaries() {
    val now = System.currentTimeMillis()
    val customers = listOf(
      CustomerEntity(id = "c1", name = "Loss Buyer", isRepCustomer = false),
      CustomerEntity(id = "c2", name = "Good Buyer", isRepCustomer = false),
    )
    val sales = listOf(
      SaleTransactionEntity(
        id = "sale_loss_1",
        dateEpoch = now,
        mode = "SALE",
        customerId = "c1",
        customerName = "Loss Buyer",
        storeKey = "STORE_A",
        storeName = "Store Alpha",
        quantityKg = 100.0,
        pricePerKg = 80.0,
        totalValue = 8000.0,
        totalCost = 10000.0,
        profit = -2000.0,
        paymentType = "CASH",
        creditReceived = true,
      ),
      SaleTransactionEntity(
        id = "sale_gain_1",
        dateEpoch = now,
        mode = "SALE",
        customerId = "c2",
        customerName = "Good Buyer",
        storeKey = "STORE_B",
        storeName = "Store Beta",
        quantityKg = 50.0,
        pricePerKg = 140.0,
        totalValue = 7000.0,
        totalCost = 5000.0,
        profit = 2000.0,
        paymentType = "CASH",
        creditReceived = true,
      ),
    )
    val payments = listOf(
      PaymentTransactionEntity(
        id = "pay_bad",
        dateEpoch = now,
        type = "EXPENSE",
        entityOrExpenseName = "Misc",
        amount = 0.0,
      ),
    )
    val production = listOf(
      ProductionEntryEntity(
        id = "prod_bad",
        dateEpoch = now,
        storeKey = "STORE_A",
        storeName = "Store Alpha",
        formulaName = "",
        grossWeightKg = 10.0,
        containerWeightKg = 10.0,
        netWeightKg = 0.0,
      ),
    )

    val snapshot = SarimMetricsEngine.compute(
      period = TimePeriod.ALL_TIME,
      customStartEpoch = now,
      customEndEpoch = now,
      stores = listOf(StoreEntity(storeKey = "STORE_A", name = "Store Alpha"), StoreEntity(storeKey = "STORE_B", name = "Store Beta")),
      materials = emptyList(),
      formulas = emptyList(),
      factoryBatches = emptyList(),
      production = production,
      returns = emptyList(),
      customers = customers,
      sales = sales,
      entities = emptyList(),
      payments = payments,
      expenses = emptyList(),
      ledger = emptyList(),
      settlements = emptyList(),
      stockTransfers = emptyList(),
      salesReps = emptyList(),
      operatingCategories = emptyList(),
      now = now,
    )

    // ProfitAnalysis assertions
    val pa = snapshot.profitAnalysis
    assertEquals(2, pa.count)
    assertEquals(1, pa.gainingCount)
    assertEquals(1, pa.losingCount)
    assertEquals(0.0, pa.net, 0.01)
    assertEquals(1, pa.lossByCustomer.size)
    assertEquals("Loss Buyer", pa.lossByCustomer.first().name)
    assertEquals("c1", pa.lossByCustomer.first().id)
    assertEquals(-2000.0, pa.lossByCustomer.first().value, 0.01)
    assertEquals(1, pa.lossByStore.size)
    assertEquals("Store Alpha", pa.lossByStore.first().name)
    assertEquals(1, pa.worstLosses.size)
    assertEquals("sale_loss_1", pa.worstLosses.first().saleId)

    // AuditCodeSummaries assertions with specific lowercase codes
    val codes = snapshot.auditCodeSummaries.associateBy { it.code }
    assertTrue("zero_exp" in codes)
    assertEquals("Zero expense", codes["zero_exp"]!!.label)
    assertTrue("zero_prod" in codes)
    assertTrue("no_formula" in codes)
    assertTrue("loss_sale" in codes)
    assertTrue(codes["zero_exp"]!!.isError)
  }

  @Test
  fun unlinkMaterialSupplier_reversesPayablesAndClearsSupplierLinks() = runBlocking {
    val sup = PaymentEntityRecord(
      id = "ent_sup_1",
      name = "Al-Haq Chemicals",
      currentBalance = 15000.0,
    )
    dao.upsertPaymentEntity(sup)

    val mat = RawMaterialEntity(
      id = "mat_1",
      name = "Resin A",
      stockKg = 100.0,
      avgCostPerKg = 200.0,
      supplierMode = "EXISTING",
      supplierId = "ent_sup_1",
      supplierName = "Al-Haq Chemicals",
      pendingSupplierAmount = 12000.0,
    )
    dao.upsertRawMaterial(mat)

    val lot = RawMaterialPurchaseEntity(
      id = "lot_1",
      materialId = "mat_1",
      materialName = "Resin A",
      quantityKg = 100.0,
      remainingKg = 100.0,
      costPerKg = 200.0,
      totalCost = 20000.0,
      supplierMode = "EXISTING",
      supplierId = "ent_sup_1",
      supplierName = "Al-Haq Chemicals",
      totalPayable = 10000.0,
      paymentStatus = "credit",
    )
    dao.upsertPurchase(lot)

    val tx = PaymentTransactionEntity(
      id = "ptx_1",
      dateEpoch = System.currentTimeMillis(),
      type = "PAYMENT_OUT",
      entityId = "ent_sup_1",
      entityOrExpenseName = "Al-Haq Chemicals",
      amount = 3000.0,
      materialId = "mat_1",
      materialIdsJson = "[\"mat_1\",\"mat_other\"]",
      isPayable = true,
    )
    dao.upsertPaymentTransaction(tx)

    val changed = repo.unlinkMaterialSupplier("mat_1")
    assertTrue(changed)

    val updatedMat = dao.getAllRawMaterials().first { it.id == "mat_1" }
    assertNull(updatedMat.supplierId)
    assertNull(updatedMat.supplierName)
    assertEquals("NONE", updatedMat.supplierMode)
    assertEquals(0.0, updatedMat.pendingSupplierAmount, 0.001)

    val updatedLot = dao.getAllPurchases().first { it.id == "lot_1" }
    assertNull(updatedLot.supplierId)
    assertNull(updatedLot.supplierName)
    assertEquals(0.0, updatedLot.totalPayable, 0.001)
    assertEquals("paid", updatedLot.paymentStatus)

    // Supplier balance reduced by 10000 (lot) + 2000 (remaining mat pending) = 12000 -> 3000 remaining
    val updatedSup = dao.getAllPaymentEntities().first { it.id == "ent_sup_1" }
    assertEquals(3000.0, updatedSup.currentBalance, 0.001)

    val updatedTx = dao.getAllPaymentTransactions().first { it.id == "ptx_1" }
    assertEquals("mat_other", updatedTx.materialId)
    assertFalse(updatedTx.materialIdsJson.contains("mat_1"))
    assertTrue(updatedTx.isPayable)
  }

  @Test
  fun forgetLedgerPartyManual_clearsOnlyManualMatchingRows() = runBlocking {
    val now = System.currentTimeMillis()
    dao.upsertLedgerEntry(
      DailyLedgerEntity(id = "l_m1", dateEpoch = now, type = "OUT", amount = 500.0, mode = "Cash", party = "Zain Pump", sourceType = "MANUAL")
    )
    dao.upsertLedgerEntry(
      DailyLedgerEntity(id = "l_m2", dateEpoch = now, type = "IN", amount = 700.0, mode = "Bank", party = "zain pump", sourceType = "MANUAL")
    )
    dao.upsertLedgerEntry(
      DailyLedgerEntity(id = "l_auto", dateEpoch = now, type = "IN", amount = 900.0, mode = "Cash", party = "Zain Pump", sourceType = "SALE")
    )

    val cleared = repo.forgetLedgerPartyManual("Zain Pump")
    assertEquals(2, cleared)
    assertEquals("", dao.getAllDailyLedger().first { it.id == "l_m1" }.party)
    assertEquals("", dao.getAllDailyLedger().first { it.id == "l_m2" }.party)
    assertEquals("Zain Pump", dao.getAllDailyLedger().first { it.id == "l_auto" }.party)
  }
}
