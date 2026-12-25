package com.example

import com.example.data.local.*
import com.example.data.repository.*
import java.util.Calendar
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import com.example.data.repository.zakat.*
import com.example.data.local.codec.*

class SarimZakatPeriodTest {
  private val period = ZakatPeriod(1447, 1)
  private val day = 86_400_000L
  private val inside = period.startEpoch + 30 * day
  private val before = period.startEpoch - 30 * day
  private val after = period.endEpoch + 30 * day

  private fun sale(id: String, at: Long, value: Double, type: String = "CASH") = SaleTransactionEntity(
    id = id, dateEpoch = at, mode = "SALE", customerId = "c", customerName = "C",
    totalValue = value, paymentType = type, creditReceived = type == "CASH",
  )

  private fun collection(id: String, at: Long, parent: String, amount: Double) = SaleTransactionEntity(
    id = id, dateEpoch = at, mode = "COLLECTION", customerId = "c", customerName = "C",
    paymentType = "COLLECTION", isCollection = true, totalValue = 0.0, collectedAmount = amount,
    allocationsJson = JsonCodecs.encodeAllocations(listOf(JsonCodecs.AllocationItem(parent, amount, true))),
  )

  private fun paidCredit(at: Long, cid: String) = sale("credit", at, 100_000.0, "CREDIT").copy(
    creditReceived = true,
    partialPaymentReceived = 100_000.0,
    collectionAllocsJson = JsonCodecs.encodeCollectionAllocs(listOf(JsonCodecs.CollectionAllocItem(cid, 100_000.0, true))),
  )

  private fun payment(id: String, at: Long, amount: Double) =
    PaymentTransactionEntity(id = id, dateEpoch = at, type = "PAYMENT_IN", entityOrExpenseName = "X", amount = amount)

  private fun run(
    sales: List<SaleTransactionEntity> = emptyList(),
    payments: List<PaymentTransactionEntity> = emptyList(),
    purchases: List<RawMaterialPurchaseEntity> = emptyList(),
    paid: Double = 0.0,
    p: ZakatPeriod = period,
  ) = SarimZakatPeriodEngine.compute(
    period = p, config = ZakatConfig(silverRate = 1_000.0), paid = paid,
    sales = sales, settlements = emptyList(), payments = payments, factoryBatches = emptyList(),
    productionEntries = emptyList(), expenses = emptyList(), materials = emptyList(), purchases = purchases,
    formulas = emptyList(), customers = emptyList(), entities = emptyList(),
  )

  private fun gregorian(millis: Long): List<Int> = Calendar.getInstance().run {
    timeInMillis = millis
    listOf(get(Calendar.YEAR), get(Calendar.MONTH) + 1, get(Calendar.DAY_OF_MONTH))
  }

  @Test
  fun ummAlQuraKnownDates() {
    assertEquals(listOf(2025, 6, 26), gregorian(period.startEpoch))
    assertEquals(listOf(2026, 6, 15), gregorian(period.endEpoch))
    assertEquals(listOf(2026, 2, 18), gregorian(ZakatPeriod(1447, 9).startEpoch))
    val c = Calendar.getInstance().apply { clear(); set(2026, Calendar.DECEMBER, 17, 12, 0) }
    assertEquals(HijriDate(1448, 7, 8), SarimHijriCalendar.fromMillis(c.timeInMillis))
  }

  @Test
  fun periodsAreContiguousForEveryStartMonth() {
    for (m in 1..12) for (y in 1440..1455) {
      val p = ZakatPeriod(y, m)
      assertEquals(p.endEpoch + 1, ZakatPeriod(y + 1, m).startEpoch)
      assertEquals(p, ZakatPeriod.containing(p.startEpoch, m))
      assertEquals(p, ZakatPeriod.containing(p.endEpoch, m))
    }
  }

  @Test
  fun cashIsPeriodOnly_butOutstandingCreditIsAlwaysCountedInFull_andLaterRecordsAreNot() {
    val s = run(sales = listOf(sale("open", inside, 70_000.0, "CREDIT"), sale("old", before, 900_000.0, "CREDIT"), sale("new", after, 800_000.0, "CREDIT")),
      payments = listOf(payment("a", inside, 400_000.0), payment("b", before, 5_000_000.0), payment("c", after, 6_000_000.0)))
    // Receivables: everything still owed at the end of the year (70k this year + 900k older), not the 800k dated after it.
    assertEquals(970_000.0, s.app.directReceivablesTotal, 0.01)
    assertEquals(400_000.0, s.app.paymentsAndExpensesNet, 0.01)
  }

  @Test
  fun boundariesAreInclusive() {
    val s = run(payments = listOf(payment("a", period.startEpoch, 1.0), payment("b", period.endEpoch, 2.0),
      payment("c", period.startEpoch - 1, 4.0), payment("d", period.endEpoch + 1, 8.0)))
    assertEquals(3.0, s.app.paymentsAndExpensesNet, 0.001)
  }

  @Test
  fun collectionInALaterPeriodDoesNotChangeThisPeriod() {
    val s = run(sales = listOf(paidCredit(inside, "col"), collection("col", after, "credit", 100_000.0)))
    assertEquals(100_000.0, s.app.directReceivablesTotal, 0.01)
    assertEquals(0.0, s.app.salesAndRepCashNet, 0.01)
  }

  @Test
  fun collectionOfOlderCreditIsCashOfThePeriodItArrivedIn() {
    val s = run(sales = listOf(paidCredit(before, "col"), collection("col", inside, "credit", 100_000.0)))
    assertEquals(0.0, s.app.directReceivablesTotal, 0.01)
    assertEquals(100_000.0, s.app.cashAndBankAsset, 0.01)
  }

  @Test
  fun manuallyReceivedLaterStaysReceivable() {
    val received = sale("m", inside, 50_000.0, "CREDIT").copy(creditReceived = true, creditReceivedManually = true,
      creditReceivedDate = com.example.util.format.SarimFormat.dateInput(after))
    assertEquals(50_000.0, run(sales = listOf(received)).app.directReceivablesTotal, 0.01)
  }

  private fun runFull(
    p: ZakatPeriod = period,
    sales: List<SaleTransactionEntity> = emptyList(),
    payments: List<PaymentTransactionEntity> = emptyList(),
    materials: List<RawMaterialEntity> = emptyList(),
    purchases: List<RawMaterialPurchaseEntity> = emptyList(),
    batches: List<FactoryBatchEntity> = emptyList(),
    formulas: List<FormulaEntity> = emptyList(),
    entities: List<PaymentEntityRecord> = emptyList(),
  ) = SarimZakatPeriodEngine.compute(
    period = p, config = ZakatConfig(silverRate = 1_000.0), paid = 0.0,
    sales = sales, settlements = emptyList(), payments = payments, factoryBatches = batches,
    productionEntries = emptyList(), expenses = emptyList(), materials = materials, purchases = purchases,
    formulas = formulas, customers = emptyList(), entities = entities,
  )

  private fun material(stockKg: Double) =
    RawMaterialEntity(id = "m", name = "M", stockKg = stockKg, avgCostPerKg = 100.0)

  private fun lot(id: String, at: Long, value: Double) = RawMaterialPurchaseEntity(
    id = id, materialId = "m", materialName = "M", dateEpoch = at, unitName = "bag", unitsBought = 1.0,
    weightPerUnitKg = 1.0, costPerUnit = value, totalKg = 1.0, totalAmount = value, paymentStatus = "paid")

  @Test
  fun stockBoughtBeforeThePeriodAndStillHeldIsCounted() {
    val s = runFull(materials = listOf(material(500.0)), purchases = listOf(lot("a", before, 50_000.0)))
    assertEquals(50_000.0, s.app.rawMaterialsTotal, 0.01)
    assertEquals(50_000.0, s.app.factoryInventoryTotal, 0.01)
  }

  @Test
  fun stockBoughtAfterAPastPeriodIsNotInItsClosingStock() {
    val s = runFull(materials = listOf(material(800.0)),
      purchases = listOf(lot("a", before, 50_000.0), lot("b", after, 30_000.0)))
    assertEquals(50_000.0, s.app.rawMaterialsTotal, 0.01)
  }

  @Test
  fun materialUsedAfterAPastPeriodIsStillInItsClosingStock() {
    val batch = FactoryBatchEntity(id = "b", dateEpoch = after, formulaId = "f", formulaName = "F",
      unitsProduced = 1.0, rawUsedKg = 200.0, outputKg = 200.0, materialsCost = 20_000.0,
      additionalCost = 0.0, totalCost = 20_000.0, costPerUnit = 20_000.0)
    val s = runFull(materials = listOf(material(300.0)), batches = listOf(batch))
    assertEquals(50_000.0, s.app.rawMaterialsTotal, 0.01)
  }

  private val lender = PaymentEntityRecord(id = "e1", name = "Lender", createdAt = 0L)

  private fun entityPay(id: String, at: Long, type: String, amount: Double) = PaymentTransactionEntity(
    id = id, dateEpoch = at, type = type, entityOrExpenseName = "Lender", entityId = "e1", amount = amount)

  @Test
  fun repayingLastYearsLoanIsNotAReceivable() {
    val s = runFull(entities = listOf(lender),
      payments = listOf(entityPay("in", before, "PAYMENT_IN", 100_000.0), entityPay("out", inside, "PAYMENT_OUT", 100_000.0)))
    assertEquals(0.0, s.app.entityReceivablesTotal, 0.01)
    assertEquals(0.0, s.app.entityPayablesTotal, 0.01)
  }

  @Test
  fun overpayingLastYearsLoanIsAReceivableForTheExcessOnly() {
    val s = runFull(entities = listOf(lender),
      payments = listOf(entityPay("in", before, "PAYMENT_IN", 100_000.0), entityPay("out", inside, "PAYMENT_OUT", 130_000.0)))
    assertEquals(30_000.0, s.app.entityReceivablesTotal, 0.01)
  }

  @Test
  fun theWholeOutstandingEntityDebtCounts_notOnlyWhatAroseInThePeriod() {
    val s = runFull(entities = listOf(lender),
      payments = listOf(entityPay("a", before, "PAYMENT_IN", 100_000.0), entityPay("b", inside, "PAYMENT_IN", 40_000.0)))
    assertEquals(140_000.0, s.app.entityPayablesTotal, 0.01)
  }

  @Test
  fun anEntityCreatedAfterTheYearEndIsNotPartOfThatYear() {
    val later = lender.copy(createdAt = after, openingType = "CREDIT", openingAmount = 500_000.0)
    val s = runFull(entities = listOf(later))
    assertEquals(0.0, s.app.entityPayablesTotal, 0.01)
    val known = lender.copy(openingType = "CREDIT", openingAmount = 500_000.0)
    assertEquals(500_000.0, runFull(entities = listOf(known)).app.entityPayablesTotal, 0.01)
  }

  private fun appCash(sales: List<SaleTransactionEntity>) =
    SarimLinkEngine.computeCashInHandBreakdown(sales = sales, settlements = emptyList(), payments = emptyList(), productions = emptyList()).netCash

  private fun assertPeriodsAddUpToAppCash(sales: List<SaleTransactionEntity>) {
    val total = (1445..1449).sumOf { runFull(p = ZakatPeriod(it, 1), sales = sales).app.rawCashAndBankNet }
    assertEquals(appCash(sales), total, 0.01)
  }

  @Test
  fun directCreditCollectedNextYearAddsUpToAppCash() {
    assertPeriodsAddUpToAppCash(listOf(paidCredit(before, "col"), collection("col", inside, "credit", 100_000.0)))
  }

  @Test
  fun repLinkedCreditCollectedNextYearAddsUpToAppCash() {
    assertPeriodsAddUpToAppCash(listOf(paidCredit(before, "col").copy(repName = "Ali"), collection("col", inside, "credit", 100_000.0)))
  }

  @Test
  fun recordedPaymentsReduceRemaining() {
    val s = run(payments = listOf(payment("a", inside, 400_000.0)), paid = 4_000.0)
    assertEquals(10_000.0, s.grossZakatDue, 0.01)
    assertEquals(6_000.0, s.remainingZakatPayable, 0.01)
  }

  @Test
  fun eachPeriodKeepsItsOwnItemsAndHistory() {
    val other = ZakatPeriod(1446, 1)
    val item = ZakatCustomItem(id = "g", title = "Gold", amount = 5.0)
    val book = ZakatBook(configs = mapOf(period.id to ZakatConfig(silverRate = 9.0, customItems = listOf(item))),
      payments = listOf(ZakatPayment(id = "p1", periodId = other.id, name = "A", phone = "03001234567", amount = 7.0, dateEpoch = inside)))
    assertEquals(9.0, book.configFor(other).silverRate, 0.0)
    assertTrue(book.configFor(other).customItems.isEmpty())
    assertEquals(7.0, book.paidFor(other), 0.0)
    assertEquals(0.0, book.paidFor(period), 0.0)
  }

  @Test
  fun historyPersistsWithNamePhoneAndOptionalAddress() = runBlocking {
    val repo = SarimRepository(InMemorySarimDao())
    val book = ZakatBook(startMonth = 9, selectedPeriodId = "1447-09",
      configs = mapOf("1447-09" to ZakatConfig(silverRate = 3_400.0)),
      payments = listOf(
        ZakatPayment(id = "p1", periodId = "1447-09", name = "احمد \"Ali\"", phone = "03001234567", address = "Line 1, Sukkur", amount = 1_500.5, dateEpoch = inside),
        ZakatPayment(id = "p2", periodId = "1446-09", name = "Bilal", phone = "03111234567", amount = 20.0, dateEpoch = before),
      ))
    repo.saveZakatBook(book)
    assertEquals(book, repo.loadZakatBook())
  }

  @Test
  fun oldSingleConfigMovesIntoTheCurrentPeriod() = runBlocking {
    val repo = SarimRepository(InMemorySarimDao())
    repo.saveZakatConfig(ZakatConfig(silverRate = 3_100.0))
    val book = repo.loadZakatBook(inside)
    assertEquals(3_100.0, book.configs.getValue(period.id).silverRate, 0.0)
  }
}
