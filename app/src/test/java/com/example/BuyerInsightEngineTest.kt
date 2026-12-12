package com.example

import com.example.data.ai.BuyerInsight
import com.example.data.ai.BuyerInsightEngine
import com.example.data.ai.BuyerModelState
import com.example.data.ai.BuyerNotificationPlanner
import com.example.data.ai.CustomerLearned
import com.example.data.ai.InsightKind
import com.example.data.ai.InsightSeverity
import com.example.data.ai.NotifiedMark
import com.example.data.local.CustomerEntity
import com.example.data.local.SaleTransactionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BuyerInsightEngineTest {

  private val day = 86_400_000L
  private val now = 1_800_000_000_000L

  private fun customer(id: String = "c1", name: String = "Ali", credit: Double = 0.0) =
    CustomerEntity(id = id, name = name, currentCredit = credit)

  private fun sale(
    id: String,
    daysAgo: Int,
    qty: Double = 100.0,
    price: Double = 100.0,
    cust: String = "c1",
    paymentType: String = "CASH",
    mode: String = "SALE",
    creditReceived: Boolean = false,
    creditReceivedDate: String? = null,
    deleted: Boolean = false,
    repReturn: Boolean = false,
  ) = SaleTransactionEntity(
    id = id,
    dateEpoch = now - daysAgo * day,
    mode = mode,
    customerId = cust,
    customerName = "x",
    quantityKg = qty,
    pricePerKg = price,
    totalValue = qty * price,
    paymentType = paymentType,
    creditReceived = creditReceived,
    creditReceivedDate = creditReceivedDate,
    isDeleted = deleted,
    isRepReturn = repReturn,
  )

  /** A purchase every [every] days; the most recent is [lastAgo] days ago. */
  private fun rhythm(count: Int, every: Int, lastAgo: Int, cust: String = "c1", qty: Double = 100.0, price: Double = 100.0) =
    (0 until count).map { i -> sale("$cust-r$i", lastAgo + i * every, qty, price, cust) }

  private fun analyze(
    customers: List<CustomerEntity>,
    sales: List<SaleTransactionEntity>,
    state: BuyerModelState = BuyerModelState(),
  ) = BuyerInsightEngine.analyze(
    customers = customers,
    sales = sales,
    nowMillis = now,
    state = state,
    zoneOffsetMillis = 0L,
    // test dates are written as "days ago"
    parseDate = { raw -> raw.toIntOrNull()?.let { now - it * day } },
  )

  // ---------------------------------------------------------------- rhythm

  @Test
  fun weeklyBuyerWhoIsLateIsFlaggedOverdue() {
    val a = analyze(listOf(customer()), rhythm(count = 6, every = 7, lastAgo = 12))
    val ins = a.insights.single { it.kind == InsightKind.OVERDUE_TO_BUY }
    assertEquals(InsightSeverity.MEDIUM, ins.severity)
    assertTrue(ins.detail.contains("7 days"))
    assertTrue(ins.detail.contains("12 days"))
  }

  @Test
  fun longSilenceIsGoneQuietAndHighForAValuableCustomer() {
    val a = analyze(listOf(customer()), rhythm(count = 6, every = 7, lastAgo = 40))
    val ins = a.insights.single { it.kind == InsightKind.GONE_QUIET }
    assertEquals(InsightSeverity.HIGH, ins.severity)
    assertTrue(a.insights.none { it.kind == InsightKind.OVERDUE_TO_BUY })
  }

  @Test
  fun buyerOnScheduleGetsAForecastNotAnAlarm() {
    val a = analyze(listOf(customer()), rhythm(count = 6, every = 7, lastAgo = 6))
    assertTrue(a.insights.none { it.kind == InsightKind.OVERDUE_TO_BUY || it.kind == InsightKind.GONE_QUIET })
    val f = a.forecasts.single()
    assertEquals(1, f.daysToGo)
    assertEquals(100.0, f.expectedQtyKg, 1e-6)
    assertTrue(a.insights.any { it.kind == InsightKind.ORDER_DUE_SOON })
  }

  @Test
  fun tooLittleHistoryProducesNoGapInsights() {
    val a = analyze(listOf(customer()), listOf(sale("a", 30), sale("b", 20), sale("c", 10)))
    assertTrue(a.insights.isEmpty())
    assertTrue(a.forecasts.isEmpty())
  }

  @Test
  fun deletedSalesAndRepReturnsAreIgnored() {
    val sales = rhythm(count = 6, every = 7, lastAgo = 12) +
      sale("del", 1, deleted = true) +
      sale("ret", 1, repReturn = true)
    val a = analyze(listOf(customer()), sales)
    // had the one-day-old rows counted, the customer would not be overdue
    assertTrue(a.insights.any { it.kind == InsightKind.OVERDUE_TO_BUY })
  }

  @Test
  fun moreValuableCustomerRanksHigherForTheSameLateness() {
    val big = customer("big", "Big")
    val small = customer("small", "Small")
    val sales = rhythm(6, 7, 12, cust = "big", qty = 100.0) + rhythm(6, 7, 12, cust = "small", qty = 5.0)
    val a = analyze(listOf(big, small), sales)
    val pBig = a.insights.single { it.customerId == "big" && it.kind == InsightKind.OVERDUE_TO_BUY }.priority
    val pSmall = a.insights.single { it.customerId == "small" && it.kind == InsightKind.OVERDUE_TO_BUY }.priority
    assertTrue("big=$pBig small=$pSmall", pBig > pSmall)
    assertEquals("big", a.insights.first().customerId)
  }

  // ---------------------------------------------------------------- shifts

  @Test
  fun suddenSmallOrderIsFlagged() {
    // five 100 kg orders a week apart, then 30 kg last week
    val sales = (1..5).map { sale("q$it", 7 * (it + 1), qty = 100.0) } + sale("last", 7, qty = 30.0)
    val a = analyze(listOf(customer()), sales)
    val ins = a.insights.single { it.kind == InsightKind.QUANTITY_DROP }
    assertEquals(InsightSeverity.HIGH, ins.severity)
    assertTrue(ins.title.contains("70%"))
  }

  @Test
  fun lowerRateIsFlaggedWithoutAQuantityAlert() {
    val sales = (1..5).map { sale("p$it", 7 * (it + 1), qty = 50.0, price = 100.0) } + sale("last", 7, qty = 50.0, price = 80.0)
    val a = analyze(listOf(customer()), sales)
    assertNotNull(a.insights.singleOrNull { it.kind == InsightKind.PRICE_DROP })
    assertTrue(a.insights.none { it.kind == InsightKind.QUANTITY_DROP || it.kind == InsightKind.QUANTITY_SPIKE })
  }

  // ---------------------------------------------------------------- payment

  @Test
  fun creditOlderThanTheCustomerUsuallyTakesIsPaymentLate() {
    val settled = listOf(100, 90, 80, 70).mapIndexed { i, ago ->
      sale("s$i", ago, paymentType = "CREDIT", creditReceived = true, creditReceivedDate = (ago - 5).toString())
    }
    val open = sale("open", 40, paymentType = "CREDIT")
    val a = analyze(listOf(customer(credit = 50_000.0)), settled + open)
    val ins = a.insights.single { it.kind == InsightKind.PAYMENT_LATE }
    assertEquals(InsightSeverity.HIGH, ins.severity)
    assertTrue(ins.detail.contains("40 days"))
    assertTrue(ins.detail.contains("5 days"))
  }

  @Test
  fun balanceLargeComparedWithNormalBuyingIsCreditBuildup() {
    val a = analyze(listOf(customer(credit = 100_000.0)), rhythm(count = 6, every = 7, lastAgo = 6))
    val ins = a.insights.single { it.kind == InsightKind.CREDIT_BUILDUP }
    assertEquals(InsightSeverity.MEDIUM, ins.severity)
    assertTrue(a.insights.none { it.kind == InsightKind.PAYMENT_LATE })
  }

  @Test
  fun customerWithNoBalanceHasNoPaymentInsights() {
    val a = analyze(listOf(customer(credit = 0.0)), rhythm(count = 6, every = 7, lastAgo = 6))
    assertTrue(a.insights.none { it.kind == InsightKind.PAYMENT_LATE || it.kind == InsightKind.CREDIT_BUILDUP })
  }

  // ---------------------------------------------------------------- learning

  @Test
  fun modelScoresItsOwnForecastWhenTheNextPurchaseArrives() {
    val first = rhythm(count = 5, every = 7, lastAgo = 12)
    val run1 = analyze(listOf(customer()), first)
    val learned1 = run1.nextState.customers.getValue("c1")
    assertEquals(5, learned1.purchaseCount)
    assertEquals(7.0, learned1.predictedGapDays, 1e-9)
    assertEquals(0, learned1.scored)
    assertNull(run1.forecastErrorDays)

    // the customer then buys 9 days after the last order instead of the predicted 7
    val run2 = analyze(listOf(customer()), first + sale("new", 3), run1.nextState)
    val learned2 = run2.nextState.customers.getValue("c1")
    assertEquals(6, learned2.purchaseCount)
    assertEquals(1, learned2.scored)
    assertEquals(2.0, learned2.errEwmaDays, 1e-9)
    assertEquals(2.0, run2.forecastErrorDays!!, 1e-9)
    assertEquals(2, run2.nextState.runs)
  }

  @Test
  fun learnedForecastErrorWidensTheAlertThreshold() {
    val sales = rhythm(count = 6, every = 7, lastAgo = 12)
    val plain = analyze(listOf(customer()), sales).insights.single { it.kind == InsightKind.OVERDUE_TO_BUY }
    // this customer's past forecasts were typically 6 days off, so 12 days since last order is less surprising
    val erratic = BuyerModelState(customers = mapOf("c1" to CustomerLearned(6, 7.0, 6.0, 3)))
    val tolerant = analyze(listOf(customer()), sales, erratic).insights.firstOrNull { it.kind == InsightKind.OVERDUE_TO_BUY }
    assertTrue(tolerant == null || tolerant.priority < plain.priority)
  }

  // ---------------------------------------------------------------- state

  @Test
  fun stateSurvivesEncodeAndDecode() {
    val state = BuyerModelState(
      customers = mapOf("c1" to CustomerLearned(8, 6.5, 1.25, 3), "c2" to CustomerLearned(4, 10.0, 0.0, 0)),
      notified = mapOf("c1|OVERDUE_TO_BUY" to NotifiedMark(20_000L, 2)),
      runs = 7,
      lastRunMillis = 123456789L,
    )
    assertEquals(state, BuyerModelState.decode(state.encode()))
  }

  @Test
  fun damagedStateStartsFresh() {
    assertEquals(BuyerModelState(), BuyerModelState.decode(null))
    assertEquals(BuyerModelState(), BuyerModelState.decode("not a model"))
    val partly = BuyerModelState.decode("BUYER_MODEL_V1\t2\t5\nc\tc1\tNaN\tx\ty\tz\nn\tk\t10\t1\n")
    assertTrue(partly.customers.isEmpty())
    assertEquals(NotifiedMark(10L, 1), partly.notified["k"])
  }

  // ---------------------------------------------------------------- notification planning

  private fun insight(key: String, sev: InsightSeverity, priority: Double = 10.0) = BuyerInsight(
    key = key, customerId = key.substringBefore('|'), customerName = "N", isRepCustomer = false,
    kind = InsightKind.OVERDUE_TO_BUY, severity = sev, title = "t", detail = "d", priority = priority, confidence = 1.0,
  )

  @Test
  fun highInsightsAreIndividualMediumGoToTheDigestLowStayInApp() {
    val list = listOf(
      insight("a|K", InsightSeverity.HIGH, 30.0),
      insight("b|K", InsightSeverity.MEDIUM, 20.0),
      insight("c|K", InsightSeverity.LOW, 10.0),
    )
    val (plan, _) = BuyerNotificationPlanner.plan(list, BuyerModelState(), today = 100L, allowNotify = true)
    assertEquals(listOf("a|K"), plan.individual.map { it.key })
    assertEquals(listOf("b|K"), plan.digest.map { it.key })
  }

  @Test
  fun anInsightIsNotRepeatedUntilItsCooldownPasses() {
    val list = listOf(insight("a|K", InsightSeverity.HIGH))
    val (p1, s1) = BuyerNotificationPlanner.plan(list, BuyerModelState(), 100L, true)
    assertEquals(1, p1.individual.size)
    val (p2, s2) = BuyerNotificationPlanner.plan(list, s1, 101L, true)
    assertTrue(p2.isEmpty)
    val (p3, _) = BuyerNotificationPlanner.plan(list, s2, 103L, true) // HIGH cooldown is 3 days
    assertEquals(1, p3.individual.size)
  }

  @Test
  fun anInsightThatGetsMoreSevereIsAnnouncedAgain() {
    val (_, s1) = BuyerNotificationPlanner.plan(listOf(insight("a|K", InsightSeverity.MEDIUM)), BuyerModelState(), 100L, true)
    val (p, _) = BuyerNotificationPlanner.plan(listOf(insight("a|K", InsightSeverity.HIGH)), s1, 100L, true)
    assertEquals(1, p.individual.size)
  }

  @Test
  fun resolvedInsightIsForgottenSoARecurrenceIsAnnounced() {
    val list = listOf(insight("a|K", InsightSeverity.HIGH))
    val (_, s1) = BuyerNotificationPlanner.plan(list, BuyerModelState(), 100L, true)
    val (_, s2) = BuyerNotificationPlanner.plan(emptyList(), s1, 101L, true)
    assertTrue(s2.notified.isEmpty())
    val (p, _) = BuyerNotificationPlanner.plan(list, s2, 102L, true)
    assertEquals(1, p.individual.size)
  }

  @Test
  fun nothingIsMarkedWhileNotificationsAreHeldBack() {
    val list = listOf(insight("a|K", InsightSeverity.HIGH))
    val (held, s1) = BuyerNotificationPlanner.plan(list, BuyerModelState(), 100L, allowNotify = false)
    assertTrue(held.isEmpty)
    assertFalse(s1.notified.containsKey("a|K"))
    val (later, _) = BuyerNotificationPlanner.plan(list, s1, 100L, allowNotify = true)
    assertEquals(1, later.individual.size)
  }

  @Test
  fun onlyFourHighInsightsPopIndividuallyTheRestJoinTheDigest() {
    val list = (1..6).map { insight("c$it|K", InsightSeverity.HIGH, priority = it.toDouble()) }
    val (plan, _) = BuyerNotificationPlanner.plan(list, BuyerModelState(), 100L, true)
    assertEquals(4, plan.individual.size)
    assertEquals(2, plan.digest.size)
    assertEquals("c6|K", plan.individual.first().key)
  }
}
