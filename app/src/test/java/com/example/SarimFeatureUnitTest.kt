package com.example

import com.example.data.local.ExpenseRecordEntity
import com.example.data.local.PaymentTransactionEntity
import com.example.data.local.ProductionEntryEntity
import com.example.data.local.RawMaterialEntity
import com.example.data.local.SaleTransactionEntity
import com.example.data.local.StoreEntity
import com.example.data.remote.sync.RemoteActivityPlanner
import com.example.data.remote.sync.RemoteActivityRecord
import com.example.data.remote.SarimPush
import com.example.util.security.AppLockGuard
import com.example.notifications.OwnActionNotifier
import com.example.sharing.ProductionPhotoSharer
import com.example.util.format.SarimFormat
import com.example.util.SarimProductionCaptions
import com.example.viewmodel.SarimMetricsEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SarimFeatureUnitTest {

  @Test
  fun remoteActivityPlanner_diffsFiltersAndCapsAlerts() {
    val now = 1_750_000_000_000L
    val before = mapOf(
      "sales" to setOf("s_existing"),
      "rep" to emptySet(), // empty baseline must not trigger burst alerts on initial load
      "daily_ledger" to setOf("dl_0"),
    )
    val after = mapOf(
      "sales" to listOf(
        RemoteActivityRecord(id = "s_existing", collection = "sales", createdAt = now - 1000L, author = "Bilal", customerName = "Old", totalValue = 100.0),
        RemoteActivityRecord(id = "s_own", collection = "sales", createdAt = now - 1000L, author = "Bilal", customerName = "Own", totalValue = 200.0),
        RemoteActivityRecord(id = "s_deleted", collection = "sales", createdAt = now - 1000L, isDeleted = true, author = "Bilal", customerName = "Del", totalValue = 200.0),
        RemoteActivityRecord(id = "s_merged", collection = "sales", createdAt = now - 1000L, isMerged = true, author = "Bilal", customerName = "Mrg", totalValue = 200.0),
        RemoteActivityRecord(id = "_placeholder_", collection = "sales", createdAt = now - 1000L, author = "Bilal", customerName = "Ph", totalValue = 200.0),
        RemoteActivityRecord(id = "s_stale", collection = "sales", createdAt = now - RemoteActivityPlanner.REMOTE_WINDOW_MS - 1000L, author = "Bilal", customerName = "Stale", totalValue = 200.0),
        RemoteActivityRecord(id = "s_new_1", collection = "sales", createdAt = now - 2000L, author = "Usman", customerName = "Afridi Store", totalValue = 1200.0),
        RemoteActivityRecord(id = "s_new_2", collection = "sales", createdAt = now - 3000L, author = "Usman", customerName = "Khyber Traders", totalValue = 2400.0),
        RemoteActivityRecord(id = "s_new_3", collection = "sales", createdAt = now - 4000L, author = "Usman", customerName = "Swat Mart", totalValue = 3600.0),
        RemoteActivityRecord(id = "s_new_4", collection = "sales", createdAt = now - 5000L, author = "Usman", customerName = "Peshawar Co", totalValue = 4800.0),
        RemoteActivityRecord(id = "s_new_5", collection = "sales", createdAt = now - 6000L, author = "Usman", customerName = "Bannu Depot", totalValue = 6000.0),
        RemoteActivityRecord(id = "s_new_6", collection = "sales", createdAt = now - 7000L, author = "Usman", customerName = "Kohat Shop", totalValue = 7200.0),
      ),
      "rep" to listOf(
        RemoteActivityRecord(id = "r_new", collection = "rep", createdAt = now - 1000L, salesRep = "Tariq", customerName = "RepClient", totalValue = 500.0),
      ),
      "daily_ledger" to listOf(
        RemoteActivityRecord(id = "dl_1", collection = "daily_ledger", createdAt = now - 1000L, type = "OUT", mode = "Cash", category = "Fuel", party = "Pump", amount = 850.0),
      ),
    )

    val alerts = RemoteActivityPlanner.diffSnapshots(
      beforeKnownIdsByCollection = before,
      afterRecordsByCollection = after,
      isOwnRecord = { it == "s_own" },
      formatMoney = { "Rs ${it.toInt()}" },
      nowMs = now,
    )

    // 6 qualifying sales + 1 qualifying daily_ledger = 7 raw alerts -> capped at 5 + 1 overflow ("More new activity")
    assertEquals(6, alerts.size)
    assertEquals("sales", alerts.first().targetKey)
    assertEquals("s_new_1", alerts.first().targetId)
    assertTrue(alerts.none { it.targetId == "r_new" }) // skipped empty baseline
    assertTrue(alerts.none { it.targetId == "s_own" }) // skipped own shard
    assertEquals("More new activity", alerts.last().title)
    assertTrue(alerts.last().body.contains("2 more records"))
  }

  @Test
  fun sarimPush_parseTargetValidatesAndPreservesNestedViewColons() {
    val saleTarget = SarimPush.parseTarget("sales:sale_abc123")
    assertEquals(com.example.data.remote.notifications.NotificationTarget("sales", "sale_abc123"), saleTarget)

    val viewTabTarget = SarimPush.parseTarget("view:tab:rep")
    assertEquals(com.example.data.remote.notifications.NotificationTarget("view", "tab:rep"), viewTabTarget)

    val explicitTarget = SarimPush.parseTarget(raw = null, explicitKey = "daily_ledger", explicitId = "dl_99")
    assertEquals(com.example.data.remote.notifications.NotificationTarget("daily_ledger", "dl_99"), explicitTarget)

    assertNull(SarimPush.parseTarget("view:unknown-screen"))
    assertNull(SarimPush.parseTarget("unknown_collection:id_1"))
    assertNull(SarimPush.parseTarget("sales:"))
    assertNull(SarimPush.parseTarget("malformed"))
  }

  @Test
  fun metricsEngine_computesProfitAuditGroupedChecksAndMonthlySummaryColumns() {
    val now = System.currentTimeMillis()
    val store = StoreEntity(storeKey = "zubair", name = "Zubair Store", formulaId = "f_1", salePricePerKg = 400.0)
    val sales = listOf(
      SaleTransactionEntity(
        id = "sale_win",
        dateEpoch = now - 60_000L,
        mode = "SALE",
        customerId = "c_1",
        customerName = "Good Customer",
        storeKey = "zubair",
        storeName = "Zubair Store",
        quantityKg = 10.0,
        pricePerKg = 400.0,
        totalValue = 4000.0,
        totalCost = 2800.0,
        profit = 1200.0,
        paymentType = "CASH",
        amountReceived = 4000.0,
      ),
      SaleTransactionEntity(
        id = "sale_loss_1",
        dateEpoch = now - 30_000L,
        mode = "SALE",
        customerId = "c_2",
        customerName = "Discount Client",
        storeKey = "zubair",
        storeName = "Zubair Store",
        quantityKg = 10.0,
        pricePerKg = 250.0,
        totalValue = 2500.0,
        totalCost = 3000.0,
        profit = -500.0,
        paymentType = "CREDIT",
      ),
      SaleTransactionEntity(
        id = "sale_no_cost",
        dateEpoch = now - 10_000L,
        mode = "SALE",
        customerId = "c_3",
        customerName = "NoCost Client",
        storeKey = "zubair",
        storeName = "Zubair Store",
        quantityKg = 5.0,
        pricePerKg = 400.0,
        totalValue = 2000.0,
        totalCost = 0.0,
        profit = 2000.0,
        paymentType = "CASH",
        amountReceived = 2000.0,
      ),
    )
    val expenses = listOf(
      PaymentTransactionEntity(
        id = "exp_1",
        dateEpoch = now - 5_000L,
        type = "EXPENSE",
        entityOrExpenseName = "Fuel",
        amount = 450.0,
        isExpense = true,
      ),
    )
    val rawMats = listOf(
      RawMaterialEntity(id = "mat_1", name = "Tobacco Leaf", stockKg = 0.0, avgCostPerKg = 150.0),
    )

    val snap = SarimMetricsEngine.compute(
      stores = listOf(store),
      materials = rawMats,
      formulas = emptyList(),
      production = emptyList(),
      sales = sales,
      customers = emptyList(),
      entities = emptyList(),
      payments = expenses,
      ledger = emptyList(),
      settlements = emptyList(),
      stockTransfers = emptyList(),
      accounts = emptyList(),
    )

    val audit = snap.profitAudit
    assertNotNull(audit)
    assertEquals(1, audit!!.losingCount)
    assertEquals(2, audit.gainingCount)
    assertEquals(500.0, audit.losingSum, 0.01)
    assertEquals(2700.0, audit.salesProfit, 0.01)
    // Net profit is production profit (unsold stock counts as sold) and matches the Overview headline; sales profit stays separate.
    assertEquals(snap.netProfit, audit.netProfit, 0.01)
    // Money out includes expenses, so the expense above shows up in cash out.
    assertEquals(450.0, snap.cashOut, 0.01)
    assertEquals("sale_loss_1", audit.worstSales.first().saleId)
    assertEquals("Discount Client", audit.lossByCustomer.first().label)
    assertEquals("Zubair Store", audit.lossByStore.first().label)

    assertTrue(snap.auditScannedCount >= 5)
    assertTrue(snap.auditByCheck.any { it.code == "sale_loss" && it.count == 1 })
    assertTrue(snap.auditByCheck.any { it.code == "sale_no_cost" && it.count == 1 })
    assertTrue(snap.auditByCheck.any { it.code == "oos_mat" && it.count == 1 })

    val curMonth = snap.monthlyRows.last()
    assertEquals(2700.0, curMonth.salesProfit, 0.01)
    assertEquals(450.0, curMonth.expenses, 0.01)
  }

  @Test
  fun productionPhotoSharer_redactsFinancialMetadataWhenHidden() {
    val entry = ProductionEntryEntity(
      id = "prod_1",
      dateEpoch = 1_750_000_000_000L,
      storeKey = "zubair",
      storeName = "Zubair Store",
      formulaId = "f1",
      formulaName = "Standard",
      grossWeightKg = 52.5,
      containerWeightKg = 2.5,
      netWeightKg = 50.0,
      formulaUnitsUsed = 1.0,
      formulaUnitCost = 10000.0,
      totalFormulaCost = 10000.0,
      costPerKg = 200.0,
      salePricePerKg = 400.0,
      profitPerKg = 200.0,
      totalValue = 20000.0,
      totalProfit = 10000.0,
      photoUrisJson = "[\"content://media/1\"]",
      dateStr = "2025-06-15",
    )

    val visibleCaptions = ProductionPhotoSharer.buildCaptionLines(entry, privacyHidden = false)
    assertEquals(5, visibleCaptions.size)
    assertEquals("Date: 2025-06-15", visibleCaptions[0])
    assertTrue(visibleCaptions[1].startsWith("Gross:") && visibleCaptions[1].contains("52.5"))
    assertTrue(visibleCaptions[2].startsWith("Container:") && visibleCaptions[2].contains("2.5"))
    assertTrue(visibleCaptions[3].startsWith("Net:") && visibleCaptions[3].contains("50"))
    assertTrue(visibleCaptions[4].startsWith("Value:"))
    val visibleText = visibleCaptions.joinToString("\n")
    assertFalse(visibleText.contains("Zubair Store"))
    assertFalse(visibleText.contains("Profit") || visibleText.contains("Cost"))

    val hiddenCaptions = ProductionPhotoSharer.buildCaptionLines(entry, privacyHidden = true)
    assertEquals(4, hiddenCaptions.size)
    assertFalse(hiddenCaptions.any { it.startsWith("Value:") })
    assertFalse(hiddenCaptions.joinToString("\n").let { it.contains("Profit") || it.contains("Zubair Store") })
  }

  @Test
  fun productionCaptionRows_omitStoreNameAndEmphasiseNetAndValue() {
    val entry = ProductionEntryEntity(
      id = "prod_2",
      dateEpoch = 1_750_000_000_000L,
      storeKey = "zubair",
      storeName = "Zubair Store",
      formulaId = "f1",
      formulaName = "Standard",
      grossWeightKg = 52.5,
      containerWeightKg = 2.5,
      netWeightKg = 50.0,
      formulaUnitsUsed = 1.0,
      formulaUnitCost = 10000.0,
      totalFormulaCost = 10000.0,
      costPerKg = 200.0,
      salePricePerKg = 400.0,
      profitPerKg = 200.0,
      totalValue = 20000.0,
      totalProfit = 10000.0,
      photoUrisJson = "[\"content://media/1\"]",
      dateStr = "2025-06-15",
    )

    val rows = SarimProductionCaptions.buildCaptionRows(entry, privacyHidden = false)
    assertEquals(listOf("Date", "Gross", "Container", "Net", "Value"), rows.map { it.label })
    assertEquals(listOf("Net", "Value"), rows.filter { it.emphasized }.map { it.label })
    assertFalse(rows.any { it.label.contains("Store") || it.value.contains("Zubair") })
    assertEquals("GULL AND ZUBAIR NASWAR DEALERS", SarimProductionCaptions.BUSINESS_TITLE)

    val hiddenRows = SarimProductionCaptions.buildCaptionRows(entry, privacyHidden = true)
    assertEquals(listOf("Date", "Gross", "Container", "Net"), hiddenRows.map { it.label })
  }

  @Test
  fun productionPhotoShare_groupsPerDayPerStoreAndCombinesCaption() {
    fun entry(id: String, store: String, name: String, date: String, net: Double, created: Long) = ProductionEntryEntity(
      id = id,
      dateEpoch = 1_750_000_000_000L,
      storeKey = store,
      storeName = name,
      formulaId = "f1",
      formulaName = "Standard",
      grossWeightKg = net + 2.0,
      containerWeightKg = 2.0,
      netWeightKg = net,
      formulaUnitsUsed = 1.0,
      formulaUnitCost = 10000.0,
      totalFormulaCost = 10000.0,
      costPerKg = 200.0,
      salePricePerKg = 400.0,
      profitPerKg = 200.0,
      totalValue = net * 400.0,
      totalProfit = net * 200.0,
      photoUrisJson = "[\"content://media/$id\"]",
      dateStr = date,
      createdAt = created,
    )

    val groups = SarimProductionCaptions.groupByDayAndStore(
      listOf(
        entry("a2", "zubair", "Zubair Store", "2025-06-15", 30.0, 2L),
        entry("a1", "zubair", "Zubair Store", "2025-06-15", 20.0, 1L),
        entry("b1", "gull", "Gull Store", "2025-06-15", 10.0, 3L),
        entry("c1", "zubair", "Zubair Store", "2025-06-16", 5.0, 4L),
      ),
    )
    assertEquals(3, groups.size)
    val zubairDay = groups.first { it.storeKey == "zubair" && it.dateLabel == "2025-06-15" }
    assertEquals(listOf("a1", "a2"), zubairDay.entries.map { it.id })
    assertEquals(50.0, zubairDay.netWeightKg, 0.0001)

    val rows = SarimProductionCaptions.buildCaptionRows(zubairDay, privacyHidden = false)
    assertEquals("Net", rows[3].label)
    assertTrue(rows[3].value.contains("50"))
    assertFalse(rows.any { it.value.contains("Zubair") })
    // A group of one behaves exactly like a single entry.
    val single = groups.first { it.storeKey == "gull" }
    assertEquals(
      SarimProductionCaptions.buildCaptionRows(single, false),
      SarimProductionCaptions.buildCaptionRows(single.entries.first(), false),
    )
  }

  @Test
  fun productionPhotoShare_summaryMatchesDetailsAndNeverNamesTheStore() {
    fun entry(id: String, net: Double, created: Long) = ProductionEntryEntity(
      id = id,
      dateEpoch = 1_750_000_000_000L,
      storeKey = "zubair",
      storeName = "Zubair Store",
      formulaId = "f1",
      formulaName = "Standard",
      grossWeightKg = net + 2.0,
      containerWeightKg = 2.0,
      netWeightKg = net,
      formulaUnitsUsed = 1.0,
      formulaUnitCost = 10000.0,
      totalFormulaCost = 10000.0,
      costPerKg = 200.0,
      salePricePerKg = 400.0,
      profitPerKg = 200.0,
      totalValue = net * 400.0,
      totalProfit = net * 200.0,
      photoUrisJson = "[\"content://media/$id\"]",
      dateStr = "2025-06-15",
      createdAt = created,
    )
    val entries = listOf(entry("p1", 20.0, 1L), entry("p2", 30.0, 2L))

    val text = ProductionPhotoSharer.formatSummaryText(entries, privacyHidden = false)
    assertEquals(
      "*GULL AND ZUBAIR NASWAR DEALERS*\n\n" +
        "📅 2025-06-15\n⚖️ Gross: 54 kg\n📦 Container: 4 kg\n✅ Net: *50 kg*\n💰 Value: *20,000*",
      text,
    )
    assertFalse(text.contains("Zubair"))

    val hidden = ProductionPhotoSharer.formatSummaryText(entries, privacyHidden = true)
    assertFalse(hidden.contains("Value"))
    assertFalse(hidden.contains("Zubair"))
  }

  @Test
  fun productionCaptionCard_hasTilesAndTotalStripWithoutStoreName() {
    val entry = ProductionEntryEntity(
      id = "prod_card",
      dateEpoch = 1_750_000_000_000L,
      storeKey = "zubair",
      storeName = "Zubair Store",
      formulaId = "f1",
      formulaName = "Standard",
      grossWeightKg = 52.5,
      containerWeightKg = 2.5,
      netWeightKg = 50.0,
      formulaUnitsUsed = 1.0,
      formulaUnitCost = 10000.0,
      totalFormulaCost = 10000.0,
      costPerKg = 200.0,
      salePricePerKg = 400.0,
      profitPerKg = 200.0,
      totalValue = 20000.0,
      totalProfit = 10000.0,
      photoUrisJson = "[\"content://media/1\"]",
      dateStr = "2025-06-15",
    )
    val group = SarimProductionCaptions.groupByDayAndStore(listOf(entry)).first()

    val card = SarimProductionCaptions.buildCaptionCard(group, privacyHidden = false)
    assertEquals("GULL AND ZUBAIR NASWAR DEALERS", card.title)
    assertEquals("2025-06-15", card.date)
    assertEquals(listOf("Gross", "Container", "Net"), card.stats.map { it.label })
    assertEquals(listOf("Net"), card.stats.filter { it.emphasized }.map { it.label })
    assertEquals("20,000", card.total?.value)
    assertFalse(card.stats.any { it.value.contains("Zubair") })

    assertEquals(null, SarimProductionCaptions.buildCaptionCard(group, privacyHidden = true).total)
  }

  @Test
  fun appLockGuard_suppressesAndConsumesWindow() {
    val t0 = 10_000L
    AppLockGuard.consumeIfSuppressed(t0 + 1_000_000L) // reset prior state
    assertFalse(AppLockGuard.isSuppressed(t0))

    AppLockGuard.suppressFor(durationMs = 60_000L)
    assertTrue(AppLockGuard.isSuppressed())
    assertTrue(AppLockGuard.consumeIfSuppressed())
    assertFalse(AppLockGuard.isSuppressed())
  }

  @Test
  fun ownActionNotifier_describesExpressiveActionTitlesCategoriesAndDeepLinks() {
    val sale = OwnActionNotifier.describeAction("Direct sale saved for Ali Traders")
    assertEquals("Sales Saved", sale.title)
    assertEquals("Sales", sale.category)
    assertEquals(com.example.data.remote.notifications.NotificationTarget("view", "tab:sales"), sale.inferredTarget)
    assertFalse(sale.failed)

    val repair = OwnActionNotifier.describeAction("Data links repaired (4 links)")
    assertEquals("Data Links Repaired", repair.title)
    assertEquals("Data Check", repair.category)
    assertFalse(repair.failed)

    val bin = OwnActionNotifier.describeAction("Sale moved to Recycle Bin")
    assertEquals("Moved to Recycle Bin", bin.title)
    assertEquals("Recycle Bin", bin.category)
    assertEquals(com.example.data.remote.notifications.NotificationTarget("view", "recycle-bin"), bin.inferredTarget)

    val acctFail = OwnActionNotifier.describeAction("Could not update account password: network unavailable")
    assertTrue(acctFail.failed)
    assertEquals("App Accounts Failed", acctFail.title)
    assertTrue(acctFail.body.contains("saved on this device"))

    val now = 1_750_000_000_000L
    val remoteSale = RemoteActivityPlanner.describeRemote(
      RemoteActivityRecord(
        id = "s_expressive",
        collection = "sales",
        createdAt = now - 5_000L,
        author = "Bilal",
        customerName = "Afridi Store",
        totalValue = 1500.0,
      ),
      formatMoney = { "Rs ${it.toInt()}" },
      nowMs = now,
    )
    assertNotNull(remoteSale)
    assertEquals("New sale", remoteSale!!.title)
    assertEquals("Sales", remoteSale.category)
    assertTrue(remoteSale.body.contains("Bilal added a sale: Afridi Store — Rs 1500"))
  }

  @Test
  fun metricsEngine_alignsOverviewMetricsBreakdownsExpensesAndImpactSorting() {
    val now = System.currentTimeMillis()
    val today = SarimFormat.startOfDay(now)
    val todayStr = SarimFormat.dateInput(today)
    val twoDaysAgo = today - 2 * 86_400_000L
    val twoDaysAgoStr = SarimFormat.dateInput(twoDaysAgo)
    val oldBeyond3M = today - 180L * 86_400_000L

    val storeA = StoreEntity(storeKey = "alpha", name = "Alpha Store", formulaId = "f1", salePricePerKg = 500.0)
    val prod = listOf(
      ProductionEntryEntity(
        id = "p_range",
        dateEpoch = twoDaysAgo,
        storeKey = "alpha",
        storeName = "Alpha Store",
        formulaId = "f1",
        formulaName = "Mix A",
        grossWeightKg = 105.0,
        containerWeightKg = 5.0,
        netWeightKg = 100.0,
        formulaUnitsUsed = 2.0,
        formulaUnitCost = 10_000.0,
        totalFormulaCost = 20_000.0,
        costPerKg = 200.0,
        salePricePerKg = 500.0,
        profitPerKg = 300.0,
        totalValue = 50_000.0,
        totalProfit = 30_000.0,
        dateStr = twoDaysAgoStr,
      ),
      ProductionEntryEntity(
        id = "p_return",
        dateEpoch = today,
        storeKey = "alpha",
        storeName = "Alpha Store",
        formulaId = "f1",
        formulaName = "Mix A",
        grossWeightKg = 10.0,
        containerWeightKg = 0.0,
        netWeightKg = 10.0,
        formulaUnitsUsed = 0.0,
        formulaUnitCost = 0.0,
        totalFormulaCost = 0.0,
        costPerKg = 0.0,
        salePricePerKg = 0.0,
        profitPerKg = 0.0,
        totalValue = 0.0,
        totalProfit = 0.0,
        isReturn = true,
        dateStr = todayStr,
        createdAt = twoDaysAgo,
      ),
      // Outside 3M range -> must not inflate Overview range KPIs
      ProductionEntryEntity(
        id = "p_old",
        dateEpoch = oldBeyond3M,
        storeKey = "alpha",
        storeName = "Alpha Store",
        formulaId = "f1",
        formulaName = "Mix A",
        grossWeightKg = 50.0,
        containerWeightKg = 0.0,
        netWeightKg = 50.0,
        formulaUnitsUsed = 1.0,
        formulaUnitCost = 10_000.0,
        totalFormulaCost = 10_000.0,
        costPerKg = 200.0,
        salePricePerKg = 500.0,
        profitPerKg = 300.0,
        totalValue = 25_000.0,
        totalProfit = 15_000.0,
        dateStr = SarimFormat.dateInput(oldBeyond3M),
        createdAt = oldBeyond3M,
      ),
    )

    val sales = listOf(
      SaleTransactionEntity(
        id = "s_cash",
        dateEpoch = twoDaysAgo,
        supplyDate = twoDaysAgoStr,
        mode = "SALE",
        customerId = "c1",
        customerName = "Ali",
        storeKey = "alpha",
        storeName = "Alpha Store",
        quantityKg = 30.0,
        pricePerKg = 500.0,
        totalValue = 15_000.0,
        totalCost = 6_000.0,
        profit = 9_000.0,
        paymentType = "CASH",
        creditReceived = true,
        amountReceived = 15_000.0,
        dateStr = twoDaysAgoStr,
        createdAt = twoDaysAgo,
      ),
      // Credit sale whose date is old (>3M) & unpaid -> still counts in all-time "Owed to you",
      // while supplyDate inside range excludes or includes rangeSoldKg per supplyDate.
      SaleTransactionEntity(
        id = "s_credit_unpaid",
        dateEpoch = twoDaysAgo,
        supplyDate = twoDaysAgoStr,
        mode = "SALE",
        customerId = "c2",
        customerName = "Bilal",
        storeKey = "alpha",
        storeName = "Alpha Store",
        quantityKg = 20.0,
        pricePerKg = 300.0,
        totalValue = 6_000.0,
        totalCost = 8_000.0,
        profit = -2_000.0,
        paymentType = "CREDIT",
        creditReceived = false,
        dateStr = twoDaysAgoStr,
        createdAt = twoDaysAgo,
      ),
      // Collection ledger row -> included in range sales totalValue/profit if rangeSaleRows, excluded from rangeSoldKg and Cash/Credit split
      SaleTransactionEntity(
        id = "col_1",
        dateEpoch = twoDaysAgo,
        mode = "COLLECTION",
        isCollection = true,
        customerId = "c2",
        customerName = "Bilal",
        totalValue = 500.0,
        profit = 0.0,
        paymentType = "COLLECTION",
        dateStr = twoDaysAgoStr,
        createdAt = twoDaysAgo,
      ),
    )

    val payments = listOf(
      PaymentTransactionEntity(
        id = "pay_exp_mirrored",
        dateEpoch = twoDaysAgo,
        type = "EXPENSE",
        entityOrExpenseName = "Fuel",
        category = "Transport",
        amount = 1_200.0,
        isExpense = true,
        expenseId = "exp_mirrored",
        dateStr = twoDaysAgoStr,
        createdAt = twoDaysAgo,
      ),
      PaymentTransactionEntity(
        id = "pay_in",
        dateEpoch = today,
        type = "PAYMENT_IN",
        entityOrExpenseName = "Client",
        amount = 4_000.0,
        dateStr = todayStr,
        createdAt = today,
      ),
      PaymentTransactionEntity(
        id = "pay_out",
        dateEpoch = today,
        type = "PAYMENT_OUT",
        entityOrExpenseName = "Supplier",
        amount = 5_000.0,
        dateStr = todayStr,
        createdAt = today,
      ),
    )

    val expenseRecords = listOf(
      // Mirrored -> must NOT double count with pay_exp_mirrored
      ExpenseRecordEntity(
        id = "exp_mirrored",
        name = "Fuel",
        amount = 1_200.0,
        date = twoDaysAgoStr,
        dateEpoch = twoDaysAgo,
        category = "Transport",
        createdAt = twoDaysAgo,
      ),
      // Standalone/merged expense -> MUST count
      ExpenseRecordEntity(
        id = "exp_merged_1",
        name = "Electricity",
        amount = 800.0,
        date = twoDaysAgoStr,
        dateEpoch = twoDaysAgo,
        category = "Utilities",
        createdAt = today,
      ),
      // Non-operating IN/OUT marker -> must be ignored in expensesTotal
      ExpenseRecordEntity(
        id = "exp_marker_in",
        name = "Cash In",
        amount = 999.0,
        date = twoDaysAgoStr,
        dateEpoch = twoDaysAgo,
        category = "IN",
        createdAt = twoDaysAgo,
      ),
      // Zero-amount standalone expense -> should raise exp_bad_amount audit error
      ExpenseRecordEntity(
        id = "exp_bad_0",
        name = "Broken Expense",
        amount = 0.0,
        date = twoDaysAgoStr,
        dateEpoch = twoDaysAgo,
        category = "Misc",
        createdAt = twoDaysAgo,
      ),
    )

    val materials = listOf(
      RawMaterialEntity(id = "m_pos", name = "Leaf", stockKg = 10.0, avgCostPerKg = 250.0),
      RawMaterialEntity(id = "m_neg", name = "Spice", stockKg = -4.0, avgCostPerKg = 100.0),
      RawMaterialEntity(id = "m_oos", name = "Paper", stockKg = 0.0, avgCostPerKg = 50.0),
    )

    val snap = SarimMetricsEngine.compute(
      stores = listOf(storeA),
      materials = materials,
      formulas = emptyList(),
      production = prod,
      sales = sales,
      customers = emptyList(),
      entities = emptyList(),
      payments = payments,
      ledger = emptyList(),
      settlements = emptyList(),
      stockTransfers = emptyList(),
      accounts = emptyList(),
      overviewMonths = 3,
      expenses = expenseRecords,
    )

    // Production KPIs (range-only)
    assertEquals(100.0, snap.producedKg, 0.01)
    assertEquals(10.0, snap.returnsKg, 0.01)
    assertEquals(110.0, snap.rangeInKg, 0.01)
    assertEquals(50.0, snap.rangeSoldKg, 0.01)
    assertEquals(60.0, snap.remainingKg, 0.01) // rangeInKg - rangeSoldKg = 110 - 50
    assertEquals(20_000.0, snap.prodCostTotal, 0.01)
    assertEquals(50_000.0, snap.prodValueTotal, 0.01)
    assertEquals(30_000.0, snap.netProfit, 0.01)

    // Expenses: 1200 mirrored payment + 800 standalone expense = 2000 (no double count, no IN marker)
    assertEquals(2_000.0, snap.expensesTotal, 0.01)
    assertEquals(2, snap.expensesByCategory.size)
    assertEquals("Transport", snap.expensesByCategory.first().label)
    assertEquals(1_200.0, snap.expensesByCategory.first().value, 0.01)

    // Positive-stock KPI counts only Leaf (10 kg * 250 = 2500), excluding Spice (-4 kg)
    assertEquals(1, snap.stockItemsCount)
    assertEquals(2_500.0, snap.totalStockValue, 0.01)
    assertEquals(1, snap.stockByValue.size)

    // Cash & Credit split excludes collection row
    assertEquals(15_000.0, snap.rangeCashSalesTotal, 0.01)
    assertEquals(6_000.0, snap.rangeCreditSalesTotal, 0.01)

    // Owed to you matches Economic Health receivables: 6,000 unpaid credit sale minus the 500 collection received
    assertEquals(5_500.0, snap.owedToYou, 0.01)
    assertEquals(1, snap.unpaidSalesCount)
    assertEquals(1, snap.owedCustomers.size)
    assertTrue(snap.owedCustomers.first().label.startsWith("Bilal"))

    // Range-scoped production by store + return move
    assertEquals("Alpha Store", snap.prodByStore.first().label)
    assertEquals(100.0, snap.prodByStore.first().value, 0.01)
    assertEquals(1, snap.prodStoreMoves.size)
    assertEquals(10.0, snap.prodStoreMoves.first().value, 0.01)

    // Recent activity includes standalone Electricity expense
    assertTrue(snap.recentActivity.any { it.id == "exp_exp_merged_1" })

    // Audit checks: ERRORS sorted before WARNINGS, and standalone exp_bad_amount caught
    assertTrue(snap.auditFindings.any { it.recordType == "EXPENSE" && it.recordId == "exp_bad_0" && it.code == "exp_bad_amount" })
    val firstWarnIdx = snap.auditFindings.indexOfFirst { it.severity != "ERROR" }
    val lastErrIdx = snap.auditFindings.indexOfLast { it.severity == "ERROR" }
    if (firstWarnIdx >= 0 && lastErrIdx >= 0) {
      assertTrue("All ERROR findings must sort before WARNING findings", lastErrIdx < firstWarnIdx)
    }
  }
}
