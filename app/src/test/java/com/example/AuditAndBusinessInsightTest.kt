package com.example

import com.example.data.ai.AlertArea
import com.example.data.ai.AlertPlanner
import com.example.data.ai.AppAlert
import com.example.data.ai.AuditAutoFix
import com.example.data.ai.AuditCode
import com.example.data.ai.autoFix
import com.example.data.ai.coveredByLedgerChecks
import com.example.data.ai.AuditInput
import com.example.data.ai.BusinessInsightEngine
import com.example.data.ai.BuyerInsight
import com.example.data.ai.BuyerModelState
import com.example.data.ai.BuyerNotificationPlanner
import com.example.data.ai.DataAuditEngine
import com.example.data.ai.InsightKind
import com.example.data.ai.InsightSeverity
import com.example.data.ai.NotifiedMark
import com.example.data.ai.OutboxStat
import com.example.data.local.CalculatorSettlementEntity
import com.example.data.local.CustomerEntity
import com.example.data.local.DailyLedgerEntity
import com.example.data.local.ExpenseRecordEntity
import com.example.data.local.FactoryBatchEntity
import com.example.data.local.codec.JsonCodecs
import com.example.data.local.PaymentEntityRecord
import com.example.data.local.PaymentTransactionEntity
import com.example.data.local.PaymentTransferEntity
import com.example.data.local.ProductionEntryEntity
import com.example.data.local.SaleTransactionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuditAndBusinessInsightTest {

  private val day = 86_400_000L
  private val now = 1_800_000_000_000L

  // ------------------------------------------------------------------ builders

  private fun customer(id: String = "c1", name: String = "Ali", credit: Double = 0.0, qty: Double = 0.0, sale: Double = 0.0, received: Double = 0.0) =
    CustomerEntity(id = id, name = name, currentCredit = credit, totalQuantityKg = qty, totalSaleValue = sale, totalReceived = received)

  private fun sale(
    id: String,
    daysAgo: Int = 3,
    qty: Double = 100.0,
    price: Double = 100.0,
    total: Double = qty * price,
    cust: String = "c1",
    name: String = "Ali",
    paymentType: String = "CASH",
    mode: String = "SALE",
    partial: Double = 0.0,
    created: Long = now,
    deleted: Boolean = false,
    rep: String? = null,
    storeKey: String = "",
    collected: Double = 0.0,
    allocationsJson: String = "[]",
  ) = SaleTransactionEntity(
    id = id,
    dateEpoch = now - daysAgo * day,
    mode = mode,
    customerId = cust,
    customerName = name,
    repName = rep ?: "Direct",
    isRepSale = rep != null,
    storeKey = storeKey,
    quantityKg = qty,
    pricePerKg = price,
    totalValue = total,
    paymentType = paymentType,
    partialPaymentReceived = partial,
    createdAt = created,
    isDeleted = deleted,
    collectedAmount = collected,
    allocationsJson = allocationsJson,
  )

  private fun audit(input: AuditInput) = DataAuditEngine.audit(input, now, 0L)
  private fun codes(input: AuditInput) = audit(input).findings.map { it.code }

  private fun production(
    id: String, daysAgo: Int, net: Double = 100.0, cost: Double = 100.0, price: Double = 150.0, profit: Double = price - cost,
    gross: Double = net + 2.0, container: Double = 2.0, store: String = "s1",
  ) = ProductionEntryEntity(
    id = id, dateEpoch = now - daysAgo * day, storeKey = store, storeName = "Store", formulaId = "f1", formulaName = "F",
    grossWeightKg = gross, containerWeightKg = container, netWeightKg = net, formulaUnitsUsed = 1.0, formulaUnitCost = cost,
    totalFormulaCost = cost * net, costPerKg = cost, salePricePerKg = price, profitPerKg = profit, totalValue = price * net,
    totalProfit = profit * net,
  )

  private fun batch(id: String, daysAgo: Int, output: Double = 100.0, total: Double = 10_000.0, formula: String = "f1") =
    FactoryBatchEntity(
      id = id, dateEpoch = now - daysAgo * day, formulaId = formula, formulaName = "Mix $formula", outputKg = output, unitsProduced = output, rawUsedKg = output,
      materialsCost = total - 1000.0, additionalCost = 1000.0, totalCost = total, costPerUnit = total / output,
    )

  // ------------------------------------------------------------------ audit: clean data

  @Test
  fun consistentDataHasNoFindingsAndFullScore() {
    val input = AuditInput(
      customers = listOf(customer(qty = 100.0, sale = 10_000.0, received = 10_000.0)),
      sales = listOf(sale("s1")),
    )
    val r = audit(input)
    assertTrue(r.findings.toString(), r.findings.isEmpty())
    assertEquals(100, r.score)
    assertTrue(r.summary.contains("no problems"))
  }

  @Test
  fun deletedRowsAreIgnored() {
    val input = AuditInput(
      customers = listOf(customer(qty = 100.0, sale = 10_000.0, received = 10_000.0)),
      sales = listOf(sale("s1"), sale("bad", total = -5.0, deleted = true)),
    )
    assertTrue(audit(input).findings.isEmpty())
  }

  // ------------------------------------------------------------------ audit: sales

  @Test
  fun duplicateCustomerNamesAreFlagged() {
    val c = listOf(customer("a", "Ali"), customer("b", " ali "))
    assertTrue(AuditCode.DUPLICATE_CUSTOMER in codes(AuditInput(customers = c)))
  }

  @Test
  fun staleStoredBalanceIsFlaggedWithLiveFigure() {
    val input = AuditInput(
      customers = listOf(customer(credit = 0.0)),
      sales = listOf(sale("s1", paymentType = "CREDIT")), // 10,000 unpaid, stored balance says 0
    )
    val f = audit(input).findings.single { it.code == AuditCode.STALE_CUSTOMER_TOTALS }
    assertEquals(InsightSeverity.MEDIUM, f.severity)
    assertEquals("c1", f.customerId)
    assertTrue(f.detail.contains("Ali"))
  }

  @Test
  fun salesOfUnknownCustomersAreOrphans() {
    val input = AuditInput(customers = listOf(customer()), sales = listOf(sale("s1", cust = "ghost", name = "Ghost")))
    assertTrue(AuditCode.ORPHAN_SALE in codes(input))
  }

  @Test
  fun saleTotalMustMatchQuantityTimesRate() {
    val input = AuditInput(customers = listOf(customer()), sales = listOf(sale("s1", qty = 10.0, price = 100.0, total = 900.0)))
    assertTrue(AuditCode.SALE_TOTAL_MISMATCH in codes(input))
  }

  @Test
  fun partPaymentAboveTheSaleTotalIsAnError() {
    val input = AuditInput(
      customers = listOf(customer()),
      sales = listOf(sale("s1", qty = 10.0, price = 100.0, paymentType = "CREDIT", partial = 2_000.0)),
    )
    val f = audit(input).findings.single { it.code == AuditCode.OVERPAID_CREDIT }
    assertEquals(InsightSeverity.HIGH, f.severity)
  }

  @Test
  fun identicalSalesSavedMinutesApartAreFlaggedButNotWhenFarApart() {
    val twice = AuditInput(
      customers = listOf(customer()),
      sales = listOf(sale("s1", created = now), sale("s2", created = now + 60_000L)),
    )
    assertTrue(AuditCode.DUPLICATE_SALE in codes(twice))
    val separate = AuditInput(
      customers = listOf(customer()),
      sales = listOf(sale("s1", created = now), sale("s2", created = now + 6 * 3_600_000L)),
    )
    assertFalse(AuditCode.DUPLICATE_SALE in codes(separate))
  }

  @Test
  fun negativeSaleAmountIsAnError() {
    val input = AuditInput(customers = listOf(customer()), sales = listOf(sale("s1", qty = -5.0, total = -500.0)))
    val f = audit(input).findings.single { it.code == AuditCode.BAD_SALE_AMOUNT }
    assertEquals(InsightSeverity.HIGH, f.severity)
  }

  @Test
  fun collectionAllocatingMoreThanCollectedIsAnErrorAndMissingTargetsAreWarned() {
    val over = JsonCodecs.encodeAllocations(listOf(JsonCodecs.AllocationItem("s1", 5_000.0, true)))
    val input = AuditInput(
      customers = listOf(customer()),
      sales = listOf(
        sale("s1", paymentType = "CREDIT", qty = 100.0, price = 100.0),
        sale("col", mode = "COLLECTION", qty = 0.0, price = 0.0, total = 1_000.0, collected = 1_000.0, allocationsJson = over),
      ),
    )
    assertTrue(AuditCode.COLLECTION_OVER_ALLOCATED in codes(input))

    val dangling = JsonCodecs.encodeAllocations(listOf(JsonCodecs.AllocationItem("nope", 500.0, false)))
    val input2 = AuditInput(
      customers = listOf(customer()),
      sales = listOf(sale("col", mode = "COLLECTION", qty = 0.0, price = 0.0, total = 1_000.0, collected = 1_000.0, allocationsJson = dangling)),
    )
    assertTrue(AuditCode.COLLECTION_MISSING_SALE in codes(input2))
  }

  @Test
  fun futureDatedSalesAreFlagged() {
    val input = AuditInput(customers = listOf(customer()), sales = listOf(sale("s1", daysAgo = -10)))
    assertTrue(AuditCode.FUTURE_DATED in codes(input))
  }

  @Test
  fun storeThatSoldMoreThanItProducedIsFlagged() {
    val input = AuditInput(
      customers = listOf(customer()),
      sales = listOf(sale("s1", daysAgo = 2, qty = 150.0, storeKey = "s1")),
      production = listOf(production("p1", daysAgo = 2, net = 100.0)),
    )
    val f = audit(input).findings.single { it.code == AuditCode.STOCK_SOLD_OVER }
    assertTrue(f.detail.contains("50"))
    val enough = input.copy(production = listOf(production("p1", daysAgo = 2, net = 200.0)))
    assertFalse(AuditCode.STOCK_SOLD_OVER in codes(enough))
  }

  @Test
  fun shortStoreDayListsEveryDayWithASafeMoveToANeighbourWithRoom() {
    // Day A (5 days ago): 100 kg made, 120 kg sold -> short 20. Day B (4 days ago): 100 kg made, nothing sold.
    val input = AuditInput(
      customers = listOf(customer()),
      sales = listOf(
        sale("a1", daysAgo = 5, qty = 70.0, storeKey = "s1", name = "Big"),
        sale("a2", daysAgo = 5, qty = 50.0, storeKey = "s1", name = "Small"),
      ),
      production = listOf(production("pa", daysAgo = 5, net = 100.0), production("pb", daysAgo = 4, net = 100.0)),
    )
    val f = audit(input).findings.single { it.code == AuditCode.STOCK_SOLD_OVER }
    assertTrue(f.detail.contains("All 1 store-day"))
    assertTrue(f.detail.contains("move Small"))
  }

  @Test
  fun plannedMovesDoNotPileOntoTheSameSpareDay() {
    // A and C are both short by 20 and both sit next to B, which only has room for one 50 kg sale.
    val input = AuditInput(
      customers = listOf(customer()),
      sales = listOf(
        sale("a1", daysAgo = 5, qty = 70.0, storeKey = "s1", name = "A-big"),
        sale("a2", daysAgo = 5, qty = 50.0, storeKey = "s1", name = "A-small"),
        sale("c1", daysAgo = 3, qty = 70.0, storeKey = "s1", name = "C-big"),
        sale("c2", daysAgo = 3, qty = 50.0, storeKey = "s1", name = "C-small"),
      ),
      production = listOf(
        production("pa", daysAgo = 5, net = 100.0), production("pb", daysAgo = 4, net = 60.0), production("pc", daysAgo = 3, net = 100.0),
      ),
    )
    val f = audit(input).findings.single { it.code == AuditCode.STOCK_SOLD_OVER }
    assertTrue(f.detail.contains("move A-small"))
    assertFalse(f.detail.contains("move C-small"))
    assertTrue(f.detail.contains("no day within 3 days has room"))
  }

  // ------------------------------------------------------------------ audit: payments, expenses, factory, production

  @Test
  fun paymentsToMissingPartiesAndBrokenTransfersAreFlagged() {
    val orphan = PaymentTransactionEntity(entityOrExpenseName = "", id = "t1", dateEpoch = now - day, type = "PAYMENT_OUT", entityId = "gone", amount = 500.0)
    assertTrue(AuditCode.ORPHAN_PAYMENT in codes(AuditInput(paymentTransactions = listOf(orphan))))

    val transfer = PaymentTransferEntity(
      dateEpoch = now - day, fromEntityId = "a", fromEntityName = "A", toEntityId = "b", toEntityName = "B", amount = 100.0,
    )
    val f = audit(AuditInput(paymentTransfers = listOf(transfer))).findings.single { it.code == AuditCode.BROKEN_PAYMENT_TRANSFER }
    assertEquals(InsightSeverity.HIGH, f.severity)

    val out = PaymentTransactionEntity(entityOrExpenseName = "", id = transfer.outDocId, dateEpoch = now - day, type = "PAYMENT_OUT", amount = 100.0)
    val inn = PaymentTransactionEntity(entityOrExpenseName = "", id = transfer.inDocId, dateEpoch = now - day, type = "PAYMENT_IN", amount = 100.0)
    assertFalse(AuditCode.BROKEN_PAYMENT_TRANSFER in codes(AuditInput(paymentTransfers = listOf(transfer), paymentTransactions = listOf(out, inn))))
  }

  @Test
  fun zeroPaymentsAndExpensesAreFlaggedAndDuplicateExpensesToo() {
    val zero = PaymentTransactionEntity(entityOrExpenseName = "", id = "t1", dateEpoch = now - day, type = "PAYMENT_OUT", amount = 0.0)
    assertTrue(AuditCode.BAD_PAYMENT_AMOUNT in codes(AuditInput(paymentTransactions = listOf(zero))))

    fun exp(id: String, created: Long) = ExpenseRecordEntity(id = id, name = "Fuel", amount = 800.0, date = "x", dateEpoch = now - day, createdAt = created)
    val dup = AuditInput(expenses = listOf(exp("e1", now), exp("e2", now + 30_000L)))
    assertTrue(AuditCode.DUPLICATE_EXPENSE in codes(dup))
    val bad = AuditInput(expenses = listOf(ExpenseRecordEntity(id = "e3", name = "Oops", amount = 0.0, date = "x", dateEpoch = now)))
    assertTrue(AuditCode.BAD_EXPENSE in codes(bad))
  }

  @Test
  fun factoryAndProductionRecordsMustAddUp() {
    val noOutput = batch("b1", 3, output = 0.0)
    assertTrue(AuditCode.BATCH_NO_OUTPUT in codes(AuditInput(batches = listOf(noOutput))))
    val mismatch = batch("b2", 3).copy(totalCost = 12_000.0)
    assertTrue(AuditCode.BATCH_COST_MISMATCH in codes(AuditInput(batches = listOf(mismatch))))

    assertTrue(AuditCode.PRODUCTION_NO_OUTPUT in codes(AuditInput(production = listOf(production("p1", 3, net = 0.0, gross = 0.0, container = 0.0)))))
    assertTrue(AuditCode.PRODUCTION_WEIGHT_MISMATCH in codes(AuditInput(production = listOf(production("p2", 3, net = 100.0, gross = 120.0, container = 2.0)))))
  }

  @Test
  fun dailyLedgerRowsNeedAnAmountAndTransfersADestination() {
    val zero = DailyLedgerEntity(dateEpoch = now, type = "IN", amount = 0.0)
    val badTransfer = DailyLedgerEntity(dateEpoch = now, type = "TRANSFER", amount = 100.0, toMode = "")
    assertTrue(AuditCode.DAILY_LEDGER_BAD in codes(AuditInput(dailyLedger = listOf(zero, badTransfer))))
  }

  @Test
  fun syncQueueThatIsOldAndFailingIsAnError() {
    val stuck = AuditInput(outbox = listOf(OutboxStat(attempts = 7, createdAt = now - 5 * day), OutboxStat(0, now)))
    val f = audit(stuck).findings.single { it.code == AuditCode.SYNC_STUCK }
    assertEquals(InsightSeverity.HIGH, f.severity)
    assertEquals(2, f.count)

    val fresh = AuditInput(outbox = listOf(OutboxStat(0, now - 1_000L)))
    assertTrue(audit(fresh).findings.isEmpty())
    val backlog = AuditInput(outbox = (1..60).map { OutboxStat(0, now - 1_000L) })
    assertEquals(InsightSeverity.LOW, audit(backlog).findings.single().severity)
  }

  @Test
  fun scoreWeighsErrorsAboveWarningsAndNeverGoesBelowZero() {
    val one = audit(AuditInput(customers = listOf(customer("a", "Ali"), customer("b", "Ali")))) // one warning
    assertEquals(96, one.score)
    val many = AuditInput(
      customers = listOf(customer()),
      sales = (1..20).map { sale("s$it", qty = -1.0, total = -1.0, created = now + it * 3_600_000L * 5) },
      batches = listOf(batch("b", 1, output = 0.0)),
      production = listOf(production("p", 1, net = 0.0, gross = 0.0, container = 0.0)),
      paymentTransactions = listOf(PaymentTransactionEntity(entityOrExpenseName = "", id = "t", dateEpoch = now, type = "PAYMENT_OUT", amount = 0.0)),
      outbox = listOf(OutboxStat(9, now - 9 * day)),
    )
    val r = audit(many)
    assertTrue(r.score in 0..60)
    assertTrue(r.errors >= 4)
    assertEquals("audit|BAD_SALE_AMOUNT", r.toAlerts().first { it.key == "audit|BAD_SALE_AMOUNT" }.key)
    assertTrue(r.toAlerts().all { it.isAudit })
    // errors sort before warnings
    assertEquals(InsightSeverity.HIGH, r.findings.first().severity)
  }

  // ------------------------------------------------------------------ business insights

  /** One [qty]-kg sale in each of the eight weeks before this one (and optionally a different amount this week). */
  private fun weeklySales(qty: Double = 100.0, thisWeek: Double? = qty, rep: String? = null) =
    (1..8).map { w -> sale("w$w-${rep.orEmpty()}", daysAgo = 7 * w + 3, qty = qty, rep = rep) } +
      listOfNotNull(thisWeek?.let { sale("now-${rep.orEmpty()}", daysAgo = 2, qty = it, rep = rep) })

  private fun biz(input: AuditInput) = BusinessInsightEngine.analyze(input, now, 0L)
  private fun AppAlert.hasKey(k: String) = key == "biz|$k"

  @Test
  fun aSharpDropInWeeklySalesIsHighAndExplained() {
    val a = biz(AuditInput(sales = weeklySales(100.0, 30.0))).single { it.hasKey("SALES_DOWN") }
    assertEquals(InsightSeverity.HIGH, a.severity)
    assertEquals(AlertArea.SALES, a.area)
    assertTrue(a.title.contains("70%"))
    assertTrue(a.detail.contains("30"))
  }

  @Test
  fun aNormalWeekRaisesNothingAndABoomIsOnlyANote() {
    assertTrue(biz(AuditInput(sales = weeklySales(100.0, 100.0))).none { it.hasKey("SALES_DOWN") || it.hasKey("SALES_UP") })
    val up = biz(AuditInput(sales = weeklySales(100.0, 200.0))).single { it.hasKey("SALES_UP") }
    assertEquals(InsightSeverity.LOW, up.severity)
  }

  @Test
  fun tooLittleHistoryProducesNoBusinessInsights() {
    val young = (1..3).map { w -> sale("w$w", daysAgo = 7 * w + 3) } + sale("now", daysAgo = 2, qty = 5.0)
    assertTrue(biz(AuditInput(sales = young)).none { it.hasKey("SALES_DOWN") })
  }

  @Test
  fun slowCollectionsAreFlagged() {
    fun col(id: String, ago: Int, amt: Double) = sale(id, daysAgo = ago, mode = "COLLECTION", qty = 0.0, price = 0.0, total = amt, collected = amt)
    val rows = (1..8).map { col("c$it", 7 * it + 3, 5_000.0) } + col("cnow", 2, 1_000.0)
    val a = biz(AuditInput(sales = rows)).single { it.hasKey("COLLECTIONS_SLOW") }
    assertEquals(InsightSeverity.HIGH, a.severity)
    assertEquals(AlertArea.COLLECTIONS, a.area)
  }

  @Test
  fun aRisingShareOfCreditSalesIsFlagged() {
    val cash = (0 until 10).map { sale("cash$it", daysAgo = 30 + it, paymentType = "CASH") }
    val credit = (0 until 10).map { sale("cr$it", daysAgo = 1 + it, paymentType = "CREDIT") }
    val a = biz(AuditInput(sales = cash + credit)).single { it.hasKey("CREDIT_SHARE_UP") }
    assertEquals(InsightSeverity.HIGH, a.severity)
    assertEquals(AlertArea.RECEIVABLES, a.area)
  }

  @Test
  fun aRepWhoSuddenlySellsLessIsFlaggedByName() {
    val a = biz(AuditInput(sales = weeklySales(100.0, 20.0, rep = "Bilal"))).single { it.key == "biz|REP_DOWN|bilal" }
    assertEquals(AlertArea.REPS, a.area)
    assertTrue(a.title.startsWith("Bilal"))
  }

  @Test
  fun productionBelowCostAndFallingMarginAreFlagged() {
    val below = (1..3).map { production("p$it", daysAgo = it, cost = 150.0, price = 120.0) }
    val a = biz(AuditInput(production = below)).single { it.hasKey("BELOW_COST") }
    assertEquals(InsightSeverity.HIGH, a.severity)

    val history = (0 until 10).map { production("h$it", daysAgo = 20 + it * 3, profit = 50.0, cost = 100.0, price = 150.0) }
    val recent = (1..3).map { production("r$it", daysAgo = it, profit = 20.0, cost = 100.0, price = 120.0) }
    assertTrue(biz(AuditInput(production = history + recent)).any { it.hasKey("MARGIN_DOWN") })
    assertTrue(biz(AuditInput(production = history)).none { it.hasKey("MARGIN_DOWN") })
  }

  @Test
  fun factoryCostPerKgRisingIsFlaggedPerFormula() {
    val base = (1..5).map { batch("b$it", daysAgo = 10 + it * 5, total = 10_000.0) }
    val a = biz(AuditInput(batches = base + batch("last", daysAgo = 2, total = 13_000.0))).single { it.hasKey("FACTORY_COST_UP|f1") }
    assertEquals(InsightSeverity.HIGH, a.severity)
    assertTrue(a.title.contains("30%"))
    assertTrue(biz(AuditInput(batches = base + batch("same", daysAgo = 2, total = 10_050.0))).none { it.key.startsWith("biz|FACTORY_COST_UP") })
  }

  @Test
  fun expenseSpikesAreFlagged() {
    fun exp(id: String, ago: Int, amt: Double) = ExpenseRecordEntity(id = id, name = "Fuel", amount = amt, date = "x", dateEpoch = now - ago * day)
    val rows = (1..8).map { exp("e$it", 7 * it + 3, 1_000.0) } + exp("now", 2, 3_000.0)
    val a = biz(AuditInput(expenses = rows)).single { it.hasKey("EXPENSES_UP") }
    assertEquals(InsightSeverity.HIGH, a.severity)
  }

  @Test
  fun missingDataEntryIsSpottedWhenSalesNormallyHappenDaily() {
    val daily = (5..70).map { sale("d$it", daysAgo = it) }
    val a = biz(AuditInput(sales = daily)).single { it.hasKey("NO_SALES_ENTERED") }
    assertTrue(a.title.contains("4 days"))
    val withToday = daily + sale("today", daysAgo = 0)
    assertTrue(biz(AuditInput(sales = withToday)).none { it.hasKey("NO_SALES_ENTERED") })
  }

  // ------------------------------------------------------------------ shared planner

  private fun alert(key: String, sev: InsightSeverity, audit: Boolean = false) = AppAlert(
    key = key, area = AlertArea.DATA, severity = sev, title = "t", detail = "d", priority = 10.0, isAudit = audit,
  )

  @Test
  fun auditErrorsNotifyOnceAndOnlyRepeatAfterAWeek() {
    val list = listOf(alert("audit|X", InsightSeverity.HIGH, audit = true))
    val (p1, m1) = AlertPlanner.planApp(list, emptyMap(), 100L, true)
    assertEquals(1, p1.individual.size)
    assertTrue(AlertPlanner.planApp(list, m1, 103L, true).first.isEmpty) // a business alert would repeat at 3 days
    assertEquals(1, AlertPlanner.planApp(list, m1, 107L, true).first.individual.size)
  }

  @Test
  fun auditWarningsStayInTheAppButBusinessWarningsJoinTheDigest() {
    val list = listOf(
      alert("audit|W", InsightSeverity.MEDIUM, audit = true),
      alert("biz|M", InsightSeverity.MEDIUM),
      alert("biz|L", InsightSeverity.LOW),
    )
    val (plan, _) = AlertPlanner.planApp(list, emptyMap(), 100L, true)
    assertTrue(plan.individual.isEmpty())
    assertEquals(listOf("biz|M"), plan.digest.map { it.key })
  }

  @Test
  fun planningOneKindOfAlertNeverErasesAnothersMemory() {
    val buyer = BuyerInsight(
      key = "c1|OVERDUE_TO_BUY", customerId = "c1", customerName = "Ali", isRepCustomer = false, kind = InsightKind.OVERDUE_TO_BUY,
      severity = InsightSeverity.HIGH, title = "t", detail = "d", priority = 10.0, confidence = 1.0,
    )
    val state = BuyerModelState()
    val (bPlan, s1) = BuyerNotificationPlanner.plan(listOf(buyer), state, 100L, true)
    assertEquals(1, bPlan.individual.size)

    val appAlerts = listOf(alert("audit|X", InsightSeverity.HIGH, audit = true))
    val (_, marks) = AlertPlanner.planApp(appAlerts, s1.notified, 100L, true)
    assertTrue("buyer mark survives app planning", "c1|OVERDUE_TO_BUY" in marks)
    assertTrue("audit|X" in marks)

    val (again, s2) = BuyerNotificationPlanner.plan(listOf(buyer), s1.copy(notified = marks), 101L, true)
    assertTrue(again.isEmpty)
    assertTrue("audit mark survives buyer planning", "audit|X" in s2.notified)
  }

  @Test
  fun resolvedAuditFindingIsForgottenSoARecurrenceNotifiesAgain() {
    val list = listOf(alert("audit|X", InsightSeverity.HIGH, audit = true))
    val (_, m1) = AlertPlanner.planApp(list, emptyMap(), 100L, true)
    val (_, m2) = AlertPlanner.planApp(emptyList(), m1, 101L, true)
    assertNull(m2["audit|X"])
    assertNotNull(AlertPlanner.planApp(list, m2, 102L, true).first.individual.firstOrNull())
  }

  @Test
  fun mergedChecksPanelListsOnlyWhatTheLedgerChecksDoNot() {
    val input = AuditInput(
      customers = listOf(customer(credit = 0.0)),
      sales = listOf(
        sale("s1", paymentType = "CREDIT"), // stale balance: not covered by the ledger checks
        sale("s2", qty = 10.0, price = 100.0, total = 900.0), // total mismatch: covered
      ),
    )
    val r = audit(input)
    assertTrue(r.findings.any { it.code == AuditCode.SALE_TOTAL_MISMATCH })
    assertTrue(r.additional.none { it.code.coveredByLedgerChecks })
    assertTrue(r.additional.any { it.code == AuditCode.STALE_CUSTOMER_TOTALS })
  }

  @Test
  fun onlyKnownSafeRepairsAreOfferedAsOneTapFixes() {
    assertEquals(AuditAutoFix.REBUILD_BALANCES, AuditCode.STALE_CUSTOMER_TOTALS.autoFix)
    assertEquals(AuditAutoFix.REPAIR_LINKS, AuditCode.COLLECTION_OVER_ALLOCATED.autoFix)
    assertEquals(AuditAutoFix.REPAIR_LINKS, AuditCode.COLLECTION_MISSING_SALE.autoFix)
    // Anything that would change money or delete records stays manual.
    assertEquals(AuditAutoFix.NONE, AuditCode.OVERPAID_CREDIT.autoFix)
    assertEquals(AuditAutoFix.NONE, AuditCode.DUPLICATE_CUSTOMER.autoFix)
    assertEquals(AuditAutoFix.NONE, AuditCode.STOCK_SOLD_OVER.autoFix)
  }

  @Test
  fun differingCachedTotalsAloneAreNotAStaleBalance() {
    // Balance matches the ledger (nothing owed); only the cached quantity / sale totals differ.
    val input = AuditInput(
      customers = listOf(customer(credit = 0.0, qty = 5.0, sale = 1.0, received = 0.0)),
      sales = listOf(sale("s1")),
    )
    assertFalse(AuditCode.STALE_CUSTOMER_TOTALS in codes(input))
  }

  @Test
  fun stockShortageNamesTheSaleAndHintsAtASupplyDateOffByOneDay() {
    val input = AuditInput(
      customers = listOf(customer()),
      // Sold on the 8th out of stock made on the 7th: supplied on the 8th, nothing was produced that day.
      sales = listOf(sale("s1", daysAgo = 2, qty = 150.0, storeKey = "s1").copy(dateStr = "2026-11-07", supplyDate = "2026-11-08")),
      production = listOf(production("p1", daysAgo = 3, net = 200.0).copy(dateStr = "2026-11-07")),
    )
    val f = audit(input).findings.single { it.code == AuditCode.STOCK_SOLD_OVER }
    assertTrue(f.detail, f.detail.contains("2026-11-07") && f.detail.contains("supply date may be one day off"))
    assertTrue(f.detail.contains("Ali"))
    assertEquals("c1", f.customerId)
  }

  @Test
  fun undatedSettledCreditOnlyOffersTheFixWhenASettlementDateExists() {
    val undated = sale("u1", paymentType = "CREDIT").copy(creditReceived = true, creditReceivedDate = null)
    val noCalc = audit(AuditInput(customers = listOf(customer()), sales = listOf(undated)))
    val f1 = noCalc.findings.single { it.code == AuditCode.CREDIT_WITHOUT_DATE }
    assertEquals(AuditAutoFix.NONE, f1.autoFix)
    assertFalse(f1.detail.contains("can be dated"))

    val calc = CalculatorSettlementEntity(
      id = "calc1", repName = "r", fromDateEpoch = now, toDateEpoch = now, dateEpoch = now, totalSoldKg = 0.0, returnedKg = 0.0,
      expiredKg = 0.0, sharedDeductionKg = 0.0, netSoldKg = 0.0, creditSalesQty = 0.0, commissionPerUnit = 0.0, commissionPaid = 0.0,
      recoveredCredit = 0.0, fieldExpenses = 0.0, receivedCash = 0.0, expectedCash = 0.0, status = "OK", statusDiff = 0.0,
      grossCommission = 0.0, commissionPayable = 0.0, totalCost = 0.0, grossRevenue = 0.0, netProfit = 0.0, creditIssuedValue = 0.0,
    ).copy(dateStr = "2026-11-09")
    val linked = audit(AuditInput(customers = listOf(customer()), sales = listOf(undated.copy(usedInCalcId = "calc1")), settlements = listOf(calc)))
    val f2 = linked.findings.single { it.code == AuditCode.CREDIT_WITHOUT_DATE }
    assertEquals(AuditAutoFix.FILL_PAYMENT_DATES, f2.autoFix)
    assertTrue(f2.detail.contains("1 can be dated"))
  }

  @Test
  fun singleRecordPaymentTransfersAreCleanOnlyWhenBothPartiesExist() {
    val a = PaymentEntityRecord(id = "a", name = "A")
    val b = PaymentEntityRecord(id = "b", name = "B")
    val transfer = PaymentTransferEntity(
      dateEpoch = now - day, fromEntityId = "a", fromEntityName = "A", toEntityId = "b", toEntityName = "B", amount = 100.0,
    )
    // Current model: one transfer record, no out/in payment rows.
    assertFalse(AuditCode.BROKEN_PAYMENT_TRANSFER in codes(AuditInput(paymentEntities = listOf(a, b), paymentTransfers = listOf(transfer))))
    // A party that no longer exists is still a problem.
    assertTrue(AuditCode.BROKEN_PAYMENT_TRANSFER in codes(AuditInput(paymentEntities = listOf(a), paymentTransfers = listOf(transfer))))
    // A legacy transfer with only one of its two payment rows is broken.
    val half = PaymentTransactionEntity(entityOrExpenseName = "", id = transfer.outDocId, dateEpoch = now - day, type = "PAYMENT_OUT", amount = 100.0)
    assertTrue(
      AuditCode.BROKEN_PAYMENT_TRANSFER in codes(
        AuditInput(paymentEntities = listOf(a, b), paymentTransfers = listOf(transfer), paymentTransactions = listOf(half)),
      ),
    )
  }

  @Test
  fun repReturnRowsAreNotOrphanSales() {
    val ret = sale("s1", cust = "", name = "Rep A").copy(isRepReturn = true)
    assertFalse(AuditCode.ORPHAN_SALE in codes(AuditInput(customers = listOf(customer()), sales = listOf(ret))))
  }
}
