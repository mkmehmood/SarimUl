package com.example

import com.example.data.ai.BuyerForecast
import com.example.data.ai.BuyerInsight
import com.example.data.ai.InsightKind
import com.example.data.ai.InsightSeverity
import com.example.data.local.CustomerEntity
import com.example.data.local.PaymentEntityRecord
import com.example.util.CallDirection
import com.example.util.CallerLookup
import com.example.util.CallerTone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CallerLookupTest {

  @Test
  fun surfacesTopBuyerInsightAsBadgeAndDottedLine() {
    val cust = CustomerEntity(id = "c1", name = "Ali Traders", phone = "0300-1112223")
    val low = BuyerInsight(
      key = "c1:low",
      customerId = "c1",
      customerName = "Ali Traders",
      isRepCustomer = false,
      kind = InsightKind.PRICE_DROP,
      severity = InsightSeverity.LOW,
      title = "Lower rate",
      detail = "Paying less per kg",
      priority = 1.0,
      confidence = 0.5,
    )
    val high = BuyerInsight(
      key = "c1:high",
      customerId = "c1",
      customerName = "Ali Traders",
      isRepCustomer = false,
      kind = InsightKind.PAYMENT_LATE,
      severity = InsightSeverity.HIGH,
      title = "Paying late",
      detail = "Usually pays in 7 days",
      priority = 5.0,
      confidence = 0.9,
    )
    val summary = CallerLookup.findAll(
      incoming = "+923001112223",
      customers = listOf(cust),
      entities = emptyList(),
      sales = emptyList(),
      settlements = emptyList(),
      buyerInsights = listOf(low, high),
      direction = CallDirection.OUTGOING,
    ).single()

    assertEquals(CallDirection.OUTGOING, summary.direction)
    assertEquals("Paying late", summary.badge)
    assertEquals(InsightSeverity.HIGH, summary.insightSeverity)
    assertTrue(summary.detail.contains("Paying late"))
    val insightLine = summary.lines.first { it.label == "Buyer insight" }
    assertEquals("High priority", insightLine.value)
    assertEquals(CallerTone.BAD, insightLine.tone)
  }

  @Test
  fun surfacesNextOrderForecastWhenNoBuyerInsightAlertExists() {
    val cust = CustomerEntity(id = "c2", name = "Hamza Feed", phone = "0321-5556667")
    val forecast = BuyerForecast(
      customerId = "c2",
      customerName = "Hamza Feed",
      isRepCustomer = false,
      daysToGo = 1,
      expectedQtyKg = 250.0,
      confidence = 0.8,
    )
    val summary = CallerLookup.findAll(
      incoming = "03215556667",
      customers = listOf(cust),
      entities = emptyList(),
      sales = emptyList(),
      settlements = emptyList(),
      buyerForecasts = listOf(forecast),
      direction = CallDirection.INCOMING,
    ).single()

    assertNull(summary.badge)
    assertTrue(summary.insightSummary?.contains("Tomorrow") == true)
    assertTrue(summary.lines.any { it.label == "Next order" && it.value.contains("Tomorrow") })
  }

  @Test
  fun prioritizesHighInsightMatchesBeforeEntities() {
    val ent = PaymentEntityRecord(id = "e1", name = "Big Supplier", phone = "0300-8889990", currentBalance = 900_000.0)
    val cust = CustomerEntity(id = "c3", name = "Overdue Buyer", phone = "0300-8889990")
    val ins = BuyerInsight(
      key = "c3:overdue",
      customerId = "c3",
      customerName = "Overdue Buyer",
      isRepCustomer = false,
      kind = InsightKind.OVERDUE_TO_BUY,
      severity = InsightSeverity.HIGH,
      title = "Overdue to buy",
      detail = "Usually orders every 5 days",
      priority = 9.0,
      confidence = 0.9,
    )
    val matches = CallerLookup.findAll(
      incoming = "03008889990",
      customers = listOf(cust),
      entities = listOf(ent),
      sales = emptyList(),
      settlements = emptyList(),
      buyerInsights = listOf(ins),
    )

    assertEquals(2, matches.size)
    assertEquals("c3", matches.first().id)
    assertEquals("e1", matches.last().id)
  }
}
