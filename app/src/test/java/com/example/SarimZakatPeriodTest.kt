package com.example

import com.example.data.local.*
import com.example.data.repository.*
import java.util.Calendar
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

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
  fun onlyRecordsInsideThePeriodCount() {
    val s = run(sales = listOf(sale("open", inside, 70_000.0, "CREDIT"), sale("old", before, 900_000.0, "CREDIT"), sale("new", after, 800_000.0, "CREDIT")),
      payments = listOf(payment("a", inside, 400_000.0), payment("b", before, 5_000_000.0), payment("c", after, 6_000_000.0)))
    assertEquals(70_000.0, s.app.directReceivablesTotal, 0.01)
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
      creditReceivedDate = com.example.util.SarimFormat.dateInput(after))
    assertEquals(50_000.0, run(sales = listOf(received)).app.directReceivablesTotal, 0.01)
  }

  @Test
  fun inventoryIsWhatThePeriodAdded() {
    fun lot(id: String, at: Long, value: Double) = RawMaterialPurchaseEntity(
      id = id, materialId = "m", materialName = "M", dateEpoch = at, unitName = "bag", unitsBought = 1.0,
      weightPerUnitKg = 1.0, costPerUnit = value, totalKg = 1.0, totalAmount = value, paymentStatus = "paid")
    val s = run(purchases = listOf(lot("a", inside, 30_000.0), lot("b", before, 999_000.0)))
    assertEquals(30_000.0, s.app.factoryInventoryTotal, 0.01)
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
