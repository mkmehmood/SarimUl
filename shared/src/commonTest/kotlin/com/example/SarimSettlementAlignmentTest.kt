package com.example

import com.example.data.local.CalculatorSettlementEntity
import com.example.data.local.codec.JsonCodecs
import com.example.data.local.SaleTransactionEntity
import com.example.data.repository.SarimLinkEngine
import com.example.platform.epochMillis
import com.example.util.format.SarimFormat
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SarimSettlementAlignmentTest {
  private val day = 24L * 60 * 60 * 1000
  private val today = SarimFormat.startOfDay(epochMillis()) + 12 * 60 * 60 * 1000
  private fun at(daysAgo: Int) = today - daysAgo * day

  private fun delivery(id: String, daysAgo: Int) = SaleTransactionEntity(
    id = id, dateEpoch = at(daysAgo), mode = "SALE", customerId = "", customerName = "RepX", repName = "RepX",
    quantityKg = 10.0, pricePerKg = 400.0, totalValue = 4000.0, paymentType = "CREDIT",
  )

  private fun repReturn(id: String, daysAgo: Int) = SaleTransactionEntity(
    id = id, dateEpoch = at(daysAgo), mode = "SALE", customerId = "", customerName = "RepX", repName = "RepX",
    paymentType = "REP_RETURN", isRepReturn = true, returnedQtyKg = 2.0,
  )

  private fun repCredit(id: String, daysAgo: Int) = SaleTransactionEntity(
    id = id, dateEpoch = at(daysAgo), mode = "SALE", customerId = "", customerName = "Shop", repName = "RepX",
    quantityKg = 5.0, pricePerKg = 450.0, totalValue = 2250.0, paymentType = "CREDIT", isRepSale = true,
  )

  private fun collection(id: String, daysAgo: Int) = SaleTransactionEntity(
    id = id, dateEpoch = at(daysAgo), mode = "COLLECTION", customerId = "", customerName = "Shop", repName = "RepX",
    amountReceived = 1000.0, totalValue = 1000.0, paymentType = "CASH", isRepSale = true, isCollection = true,
  )

  private fun settlement(from: Int, to: Int) = CalculatorSettlementEntity(
    id = "calc-1", repName = "RepX", fromDateEpoch = at(from), toDateEpoch = at(to), dateEpoch = at(to),
    totalSoldKg = 0.0, returnedKg = 0.0, expiredKg = 0.0, sharedDeductionKg = 0.0, netSoldKg = 0.0,
    creditSalesQty = 0.0, commissionPerUnit = 0.0, commissionPaid = 0.0, recoveredCredit = 0.0, fieldExpenses = 0.0,
    receivedCash = 0.0, expectedCash = 0.0, status = "OK", statusDiff = 0.0, grossCommission = 0.0,
    commissionPayable = 0.0, totalCost = 0.0, grossRevenue = 0.0, netProfit = 0.0, creditIssuedValue = 0.0,
  )

  @Test
  fun settlementPeriodMarksDeliveriesReturnsRepCreditAndCollectionsInsideItOnly() {
    val sales = listOf(
      delivery("d-in", 7), repReturn("r-in", 6), repCredit("rc-in", 8), collection("col-in", 7),
      delivery("d-out", 1), repReturn("r-out", 1),
    )
    val plan = SarimLinkEngine.planSettlementAlignment(sales, listOf(settlement(10, 5)), today)
    val byId = plan.updatedSales.associateBy { it.id }

    assertEquals(setOf("d-in", "r-in", "rc-in", "col-in"), byId.keys)
    assertEquals("CASH", byId.getValue("d-in").paymentType)
    assertTrue(byId.getValue("d-in").creditReceived)
    assertEquals("calc-1", byId.getValue("d-in").usedInCalcId)
    assertEquals("calc-1", byId.getValue("r-in").usedInCalcId)
    assertTrue(byId.getValue("rc-in").creditReceived)
    assertEquals("calc-1", byId.getValue("col-in").usedInCalcId)

    val st = plan.updatedSettlements.single()
    assertEquals(listOf("d-in"), JsonCodecs.decodeStrings(st.linkedSalesIdsJson))
    assertEquals(listOf("r-in"), JsonCodecs.decodeStrings(st.linkedRepReturnIdsJson))
    assertEquals(setOf("rc-in", "col-in"), JsonCodecs.decodeStrings(st.linkedRepSalesIdsJson).toSet())
    assertEquals(1, plan.lines.single().deliveries)
    assertEquals(1, plan.lines.single().collections)
    assertEquals(1, plan.lines.single().repCreditSales)
  }

  @Test
  fun runningTheAlignmentTwiceChangesNothingTheSecondTime() {
    val sales = listOf(delivery("d-in", 7), repReturn("r-in", 6), repCredit("rc-in", 8), collection("col-in", 7))
    val first = SarimLinkEngine.planSettlementAlignment(sales, listOf(settlement(10, 5)), today)
    val salesAfter = sales.map { s -> first.updatedSales.firstOrNull { it.id == s.id } ?: s }
    val second = SarimLinkEngine.planSettlementAlignment(salesAfter, first.updatedSettlements, today)
    assertTrue(second.isEmpty)
    assertFalse(second.lines.isNotEmpty())
  }

  @Test
  fun recordsClaimedByAnotherSettlementAreLeftAlone() {
    val claimed = delivery("d-claimed", 7).copy(paymentType = "CASH", creditReceived = true, usedInCalcId = "calc-0")
    val other = settlement(10, 5).copy(id = "calc-0", linkedSalesIdsJson = JsonCodecs.encodeStrings(listOf("d-claimed")))
    val plan = SarimLinkEngine.planSettlementAlignment(listOf(claimed), listOf(other, settlement(10, 5)), today)
    assertTrue(plan.updatedSales.none { it.id == "d-claimed" })
  }

  @Test
  fun repBalanceBreakdownExplainsDebtThatAwaitingCalcDoesNotShow() {
    val linkedUnpaid = delivery("held", 20).copy(usedInCalcId = "calc-live")
    val opening = delivery("open", 40).copy(mode = "OLD_DEBT", transactionType = "OLD_DEBT")
    val live = settlement(25, 15).copy(id = "calc-live", linkedSalesIdsJson = JsonCodecs.encodeStrings(listOf("held")))
    val sales = listOf(linkedUnpaid, opening)

    val b = SarimLinkEngine.repBalanceBreakdown("RepX", sales, listOf(live))
    assertEquals(0.0, b.awaitingCalc, 0.001)
    assertEquals(4000.0, b.linkedButUnpaid, 0.001)
    assertEquals(4000.0, b.openingDebt, 0.001)
    assertEquals(SarimLinkEngine.partyBalance("RepX", sales, false, listOf(live)), b.total, 0.001)
    assertEquals(0.0, SarimLinkEngine.getPendingRepDeliveries("RepX", sales, listOf(live)).sumOf { it.quantityKg }, 0.001)
  }

  @Test
  fun staleStampFromAMissingSettlementDoesNotHideAnUnpaidDelivery() {
    val stale = delivery("stale", 5).copy(usedInCalcId = "calc-deleted")
    val pending = SarimLinkEngine.getPendingRepDeliveries("RepX", listOf(stale), emptyList())
    assertEquals(listOf("stale"), pending.map { it.id })
    val b = SarimLinkEngine.repBalanceBreakdown("RepX", listOf(stale), emptyList())
    assertEquals(4000.0, b.awaitingCalc, 0.001)
    assertEquals(0.0, b.linkedButUnpaid, 0.001)
  }

  @Test
  fun linkedButUnpaidDeliveriesAreMarkedPaidEvenOutsideTheSettlementDates() {
    val outside = delivery("lost-out", 40).copy(usedInCalcId = "calc-1") // far before the period
    val linkedOnly = delivery("lost-link", 2) // after the period, only in the settlement's linked list
    val st = settlement(10, 5).copy(linkedSalesIdsJson = JsonCodecs.encodeStrings(listOf("lost-link")))
    val sales = listOf(outside, linkedOnly)

    assertEquals(8000.0, SarimLinkEngine.partyBalance("RepX", sales, false, listOf(st)), 0.001)
    assertEquals(0.0, SarimLinkEngine.getPendingRepDeliveries("RepX", sales, listOf(st)).sumOf { it.quantityKg }, 0.001)

    val plan = SarimLinkEngine.planSettlementAlignment(sales, listOf(st), today)
    val after = sales.map { s -> plan.updatedSales.firstOrNull { it.id == s.id } ?: s }
    assertEquals(0.0, SarimLinkEngine.partyBalance("RepX", after, false, plan.updatedSettlements.ifEmpty { listOf(st) }), 0.001)
    assertTrue(plan.updatedSales.all { it.creditReceived && it.paymentType == "CASH" })
  }
}
