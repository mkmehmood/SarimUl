package com.example.data.repository

import com.example.data.local.CalculatorSettlementEntity
import com.example.data.local.CustomerEntity
import com.example.data.local.ExpenseRecordEntity
import com.example.data.local.FactoryBatchEntity
import com.example.data.local.FormulaEntity
import com.example.data.local.JsonCodecs
import com.example.data.local.PaymentEntityRecord
import com.example.data.local.PaymentTransactionEntity
import com.example.data.local.ProductionEntryEntity
import com.example.data.local.RawMaterialEntity
import com.example.data.local.RawMaterialPurchaseEntity
import com.example.data.local.SaleTransactionEntity
import com.example.util.SarimFormat
import com.example.viewmodel.SarimMetricsEngine
import java.util.Calendar
import java.util.TimeZone
import java.util.UUID

data class HijriDate(val year: Int, val month: Int, val day: Int)

/**
 * Umm al-Qura Islamic calendar for 1400-1500 AH. Table driven because `java.time.chrono.HijrahDate`
 * only exists from Android API 26 and this app supports API 24. Each entry is one Hijri year: bit `m - 1`
 * is set when month `m` has 30 days, clear when it has 29. Generated from the JDK's `Hijrah-umalqura`.
 */
object SarimHijriCalendar {
  const val MIN_YEAR = 1400
  const val MAX_YEAR = 1500
  private const val FIRST_EPOCH_DAY = 3611L // 1 Muharram 1400
  private val MONTH_MASKS = intArrayOf(
    2725, 2635, 1175, 2359, 694, 2421, 3433, 3410, 3221, 2347, 603, 1243, 2517, 1490, 3493, 3402, 2709, 1357, 2733, 938,
    3026, 3012, 2953, 2709, 1325, 1453, 2922, 1748, 3529, 3474, 2726, 2390, 686, 1389, 874, 2901, 2730, 2381, 1181, 2397,
    698, 1461, 1450, 3413, 2714, 2350, 622, 1373, 2778, 1748, 1701, 2855, 2637, 1197, 1389, 2906, 1876, 3913, 3730, 3366,
    2646, 854, 1717, 2986, 2962, 2853, 1675, 2715, 1370, 2778, 1460, 3497, 2898, 2714, 1334, 630, 1397, 2802, 1748, 1705,
    1365, 685, 1213, 2490, 1396, 2921, 2898, 2709, 1325, 2653, 1242, 2777, 1714, 3733, 3626, 3222, 2350, 2733, 1386, 3429,
    3402,
  )

  val MONTH_NAMES = listOf(
    "Muharram", "Safar", "Rabi al-Awwal", "Rabi al-Thani", "Jumada al-Ula", "Jumada al-Akhirah",
    "Rajab", "Shaban", "Ramadan", "Shawwal", "Dhu al-Qadah", "Dhu al-Hijjah",
  )

  fun monthLength(year: Int, month: Int): Int =
    if (MONTH_MASKS[year - MIN_YEAR] and (1 shl (month - 1)) != 0) 30 else 29

  fun toEpochDay(date: HijriDate): Long {
    var days = FIRST_EPOCH_DAY
    for (y in MIN_YEAR until date.year) days += Integer.bitCount(MONTH_MASKS[y - MIN_YEAR]) + 29 * 12
    for (m in 1 until date.month) days += monthLength(date.year, m)
    return days + date.day - 1
  }

  fun fromEpochDay(epochDay: Long): HijriDate {
    var rest = (epochDay - FIRST_EPOCH_DAY).coerceAtLeast(0L)
    for (y in MIN_YEAR..MAX_YEAR) {
      for (m in 1..12) {
        val len = monthLength(y, m)
        if (rest < len) return HijriDate(y, m, rest.toInt() + 1)
        rest -= len
      }
    }
    return HijriDate(MAX_YEAR, 12, monthLength(MAX_YEAR, 12))
  }

  fun fromMillis(millis: Long): HijriDate {
    val local = Calendar.getInstance().apply { timeInMillis = millis }
    val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
      clear()
      set(local.get(Calendar.YEAR), local.get(Calendar.MONTH), local.get(Calendar.DAY_OF_MONTH))
    }
    return fromEpochDay(Math.floorDiv(utc.timeInMillis, 86_400_000L))
  }

  /** Local midnight at the start of the given Hijri day. */
  fun startMillis(date: HijriDate): Long {
    val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = toEpochDay(date) * 86_400_000L }
    return Calendar.getInstance().apply {
      clear()
      set(utc.get(Calendar.YEAR), utc.get(Calendar.MONTH), utc.get(Calendar.DAY_OF_MONTH))
    }.timeInMillis
  }

  fun format(date: HijriDate): String = "${date.day} ${MONTH_NAMES[date.month - 1]} ${date.year}"
}

/** One Zakat year (Hawl): from the 1st of [startMonth] [startYear] up to the day before the same date a year later. */
data class ZakatPeriod(val startYear: Int, val startMonth: Int) {
  val id: String get() = "$startYear-${startMonth.toString().padStart(2, '0')}"
  val startEpoch: Long get() = SarimHijriCalendar.startMillis(HijriDate(startYear, startMonth, 1))
  /** Last millisecond of the period (inclusive). */
  val endEpoch: Long get() = SarimHijriCalendar.startMillis(HijriDate(startYear + 1, startMonth, 1)) - 1L

  val title: String
    get() = if (startMonth == 1) "$startYear AH" else "$startYear–${startYear + 1} AH"
  val hijriRange: String
    get() = "${SarimHijriCalendar.format(SarimHijriCalendar.fromMillis(startEpoch))} – " +
      SarimHijriCalendar.format(SarimHijriCalendar.fromMillis(endEpoch))
  val gregorianRange: String
    get() = "${SarimFormat.formatDateFriendly(startEpoch)} – ${SarimFormat.formatDateFriendly(endEpoch)}"

  operator fun contains(millis: Long): Boolean = millis in startEpoch..endEpoch

  companion object {
    fun containing(millis: Long, startMonth: Int): ZakatPeriod {
      val h = SarimHijriCalendar.fromMillis(millis)
      val y = if (h.month >= startMonth) h.year else h.year - 1
      return ZakatPeriod(y.coerceIn(SarimHijriCalendar.MIN_YEAR, SarimHijriCalendar.MAX_YEAR - 1), startMonth)
    }

    fun fromId(id: String): ZakatPeriod? {
      val parts = id.split('-')
      if (parts.size != 2) return null
      val y = parts[0].toIntOrNull() ?: return null
      val m = parts[1].toIntOrNull() ?: return null
      if (y !in SarimHijriCalendar.MIN_YEAR until SarimHijriCalendar.MAX_YEAR || m !in 1..12) return null
      return ZakatPeriod(y, m)
    }
  }
}

/** Zakat actually handed over to a recipient, filed under the Zakat period it settles. */
data class ZakatPayment(
  val id: String = "zkp_${UUID.randomUUID()}",
  val periodId: String,
  val name: String,
  val phone: String,
  val address: String = "",
  val amount: Double,
  val dateEpoch: Long,
  val note: String = "",
)

data class ZakatBook(
  val startMonth: Int = 1,
  /** Period picked by the user; blank follows the period that contains today. */
  val selectedPeriodId: String = "",
  /** Calculator inputs (rates, toggles, custom items, bad debt) saved separately for every period. */
  val configs: Map<String, ZakatConfig> = emptyMap(),
  val payments: List<ZakatPayment> = emptyList(),
) {
  fun selectedPeriod(now: Long = System.currentTimeMillis()): ZakatPeriod =
    ZakatPeriod.fromId(selectedPeriodId) ?: ZakatPeriod.containing(now, startMonth)

  /** A period that was never edited starts from the latest rates and rules, without another period's items or debts. */
  fun configFor(period: ZakatPeriod): ZakatConfig =
    configs[period.id]
      ?: configs.values.maxByOrNull { it.updatedAt }
        ?.copy(customItems = emptyList(), doubtfulDebtDeduction = 0.0, zakatAlreadyPaid = 0.0)
      ?: ZakatConfig()

  fun paymentsFor(period: ZakatPeriod): List<ZakatPayment> =
    payments.filter { it.periodId == period.id }.sortedByDescending { it.dateEpoch }

  fun paidFor(period: ZakatPeriod): Double = paymentsFor(period).sumOf { it.amount }

  /** Every period that has saved inputs or payments, plus the current one, newest first. */
  fun historyPeriods(now: Long = System.currentTimeMillis()): List<ZakatPeriod> =
    (configs.keys + payments.map { it.periodId } + ZakatPeriod.containing(now, startMonth).id)
      .distinct()
      .mapNotNull { ZakatPeriod.fromId(it) }
      .sortedByDescending { it.startEpoch }
}

object SarimZakatBookCodec {
  const val KV_USER_KEY = "zakat_period_book"

  fun encode(book: ZakatBook): String = JsonCodecs.encodeMap(
    linkedMapOf(
      "startMonth" to book.startMonth,
      "selectedPeriodId" to book.selectedPeriodId,
      "configs" to book.configs.mapValues { SarimZakatCodec.encodeConfig(it.value) },
      "payments" to book.payments.map { p ->
        linkedMapOf<String, Any?>(
          "id" to p.id,
          "periodId" to p.periodId,
          "name" to p.name,
          "phone" to p.phone,
          "address" to p.address,
          "amount" to p.amount,
          "dateEpoch" to p.dateEpoch,
          "note" to p.note,
        )
      },
    )
  )

  fun decode(raw: String): ZakatBook {
    val obj = JsonCodecs.decodeObjectPreservingNulls(raw)
    val configs = (obj["configs"] as? Map<*, *>).orEmpty().entries.associate { (k, v) ->
      k.toString() to SarimZakatCodec.decodeConfig(v?.toString())
    }
    val payments = (obj["payments"] as? List<*>).orEmpty().mapNotNull { elem ->
      val m = elem as? Map<*, *> ?: return@mapNotNull null
      fun str(k: String) = m[k]?.toString().orEmpty()
      val amount = (m["amount"] as? Number)?.toDouble() ?: str("amount").toDoubleOrNull() ?: return@mapNotNull null
      ZakatPayment(
        id = str("id").ifBlank { "zkp_${UUID.randomUUID()}" },
        periodId = str("periodId"),
        name = str("name"),
        phone = str("phone"),
        address = str("address"),
        amount = amount,
        dateEpoch = (m["dateEpoch"] as? Number)?.toLong() ?: str("dateEpoch").toLongOrNull() ?: 0L,
        note = str("note"),
      )
    }
    return ZakatBook(
      startMonth = ((obj["startMonth"] as? Number)?.toInt() ?: 1).coerceIn(1, 12),
      selectedPeriodId = obj["selectedPeriodId"]?.toString().orEmpty(),
      configs = configs,
      payments = payments,
    )
  }
}

/** Calculates Zakat from the records of one [ZakatPeriod] only. */
object SarimZakatPeriodEngine {
  fun compute(
    period: ZakatPeriod,
    config: ZakatConfig,
    paid: Double,
    sales: List<SaleTransactionEntity>,
    settlements: List<CalculatorSettlementEntity>,
    payments: List<PaymentTransactionEntity>,
    factoryBatches: List<FactoryBatchEntity>,
    productionEntries: List<ProductionEntryEntity>,
    expenses: List<ExpenseRecordEntity>,
    materials: List<RawMaterialEntity>,
    purchases: List<RawMaterialPurchaseEntity>,
    formulas: List<FormulaEntity>,
    customers: List<CustomerEntity>,
    entities: List<PaymentEntityRecord>,
  ): ZakatSummary = computeDetailed(
    period, config, paid, sales, settlements, payments, factoryBatches, productionEntries,
    expenses, materials, purchases, formulas, customers, entities,
  ).first

  /** The same Zakat summary as [compute], plus the Production → Cash Bridge split by category. */
  fun computeDetailed(
    period: ZakatPeriod,
    config: ZakatConfig,
    paid: Double,
    sales: List<SaleTransactionEntity>,
    settlements: List<CalculatorSettlementEntity>,
    payments: List<PaymentTransactionEntity>,
    factoryBatches: List<FactoryBatchEntity>,
    productionEntries: List<ProductionEntryEntity>,
    expenses: List<ExpenseRecordEntity>,
    materials: List<RawMaterialEntity>,
    purchases: List<RawMaterialPurchaseEntity>,
    formulas: List<FormulaEntity>,
    customers: List<CustomerEntity>,
    entities: List<PaymentEntityRecord>,
  ): Pair<ZakatSummary, ZakatDetail> {
    val start = period.startEpoch
    val end = period.endEpoch
    fun inPeriod(epoch: Long) = epoch in start..end

    val liveSales = sales.filter { !it.isDeleted }
    val periodSales = salesAsOf(liveSales, end).filter { inPeriod(it.dateEpoch) }
    val periodSettlements = settlements.filter { !it.isDeleted && inPeriod(it.dateEpoch) }
    val periodPayments = payments.filter { !it.isDeleted && inPeriod(it.dateEpoch) }
    val periodBatches = factoryBatches.filter { !it.isDeleted && inPeriod(it.dateEpoch) }
    val periodProduction = productionEntries.filter { !it.isDeleted && inPeriod(it.dateEpoch) }
    val periodExpenses = expenses.filter { !it.isDeleted && inPeriod(it.dateEpoch) }
    val periodPurchases = purchases.filter { !it.isDeleted && inPeriod(it.dateEpoch) }
    val trackedIds = purchases.filter { !it.isDeleted }.mapTo(hashSetOf()) { it.materialId }
    val periodMaterials = materials.filter { !it.isDeleted && it.id !in trackedIds && inPeriod(it.createdAt) }

    // Payables and entity balances come from the same engine as the rest of the app, fed only this period's rows.
    val base = SarimMetricsEngine.compute(
      stores = emptyList(),
      materials = periodMaterials,
      formulas = formulas,
      production = periodProduction,
      sales = periodSales,
      customers = customers,
      entities = entities,
      payments = periodPayments,
      ledger = emptyList(),
      settlements = periodSettlements,
      stockTransfers = emptyList(),
      accounts = emptyList(),
      factoryBatches = periodBatches,
      expenses = periodExpenses,
      purchases = periodPurchases,
    )

    // Trade stock is zakatable as it is held at the end of the Zakat year, however long ago it was bought.
    val (rawStock, unitStock) = closingStock(end, materials, purchases, factoryBatches, productionEntries, formulas)

    val entityBalances = entityBalancesFromPeriod(start, end, entities, materials, purchases, payments)

    // Period cash = the app's own cash figure as of the period's end minus the same figure as of the day it opened,
    // so collections on older credit land in the year they arrived and all periods add up to Cash in Hand.
    fun cashAsOf(cutoff: Long) = SarimLinkEngine.computeCashInHandBreakdown(
      sales = salesAsOf(liveSales, cutoff).filter { it.dateEpoch <= cutoff },
      settlements = settlements,
      payments = payments,
      factoryBatches = factoryBatches,
      endEpoch = cutoff,
      productions = productionEntries,
      expenses = expenses,
    )
    val closing = cashAsOf(end)
    val opening = cashAsOf(start - 1L)

    val snapshot = base.copy(
      cashInHandBalance = closing.netCash - opening.netCash,
      rawInventoryValue = rawStock,
      formulaUnitsInventoryValue = unitStock,
      directReceivables = SarimLinkEngine.computeOutstandingCredits(periodSales, emptyList()).salesTabCredits,
      repReceivables = SarimLinkEngine.computeOutstandingCredits(emptyList(), periodSettlements).calculatorCredits,
      entityPayables = entityBalances.first,
      entityReceivables = entityBalances.second,
    )
    val summary = SarimZakatEngine.compute(
      snapshot = snapshot,
      settlements = periodSettlements,
      config = config.copy(zakatAlreadyPaid = config.zakatAlreadyPaid + paid),
    )
    fun delta(pick: (SarimLinkEngine.CashInHandBreakdown) -> Double) = pick(closing) - pick(opening)
    val finalSummary = summary.copy(
      app = summary.app.copy(
        usedOperationalCashFormula = true,
        productionTotalValue = delta { it.productionValue },
        soldViaSalesTabValue = delta { it.soldStockValue },
        productionReturnedValue = delta { it.returnedStockValue },
        factoryProductionNet = delta { it.productionStockNet },
        salesAndRepCashNet = delta { it.salesCash + it.collectionsCash - it.moneyOutCash + it.calcCash },
        paymentsAndExpensesNet = delta { it.paymentInCash - it.paymentOutCash - it.expensesCash - it.factoryAdditionalCost },
      ),
    )
    val app = finalSummary.app
    val customerById = customers.associateBy { it.id }

    // ---- Cash Bridge by category: the same maths as the cash figure, split item by item ----
    fun r2(v: Double) = kotlin.math.round(v * 100.0) / 100.0
    fun label(name: String?, fallback: String) = name?.trim()?.takeIf { it.isNotBlank() } ?: fallback
    fun nonZero(l: ZakatDetailLine) = kotlin.math.abs(l.amount) >= 0.005

    val productionByFormula = periodProduction.filter { !it.isReturn }.groupBy { label(it.formulaName, "Other") }.map { (n, l) ->
      ZakatDetailLine(n, "${SarimFormat.formatQty(l.sumOf { it.netWeightKg }, 2)} kg · ${l.size} entries", r2(l.sumOf { it.totalValue }))
    }.filter(::nonZero).sortedByDescending { it.amount }
    val returnsByFormula = periodProduction.filter { it.isReturn }.groupBy { label(it.formulaName, "Other") }.map { (n, l) ->
      ZakatDetailLine(n, "${SarimFormat.formatQty(l.sumOf { it.netWeightKg }, 2)} kg returned", r2(l.sumOf { it.totalValue }))
    }.filter(::nonZero).sortedByDescending { it.amount }

    val closingSales = salesAsOf(liveSales, end).filter { it.dateEpoch <= end }
    val openingSales = salesAsOf(liveSales, start - 1L).filter { it.dateEpoch <= start - 1L }
    fun saleKey(sale: SaleTransactionEntity) = sale.customerId.ifBlank { sale.customerName }
    val soldLines = mutableListOf<ZakatDetailLine>()
    val customerCashLines = mutableListOf<ZakatDetailLine>()
    (closingSales + openingSales).filter { !it.isRepSale }.groupBy { saleKey(it) }.keys.forEach { key ->
      fun bd(all: List<SaleTransactionEntity>) = SarimLinkEngine.computeCashInHandBreakdown(
        sales = all.filter { saleKey(it) == key },
        settlements = emptyList(),
        payments = emptyList(),
        productions = emptyList(),
      )
      val c = bd(closingSales)
      val o = bd(openingSales)
      val first = (closingSales + openingSales).first { saleKey(it) == key }
      val name = customerById[first.customerId]?.name ?: first.customerName.ifBlank { "Customer" }
      soldLines += ZakatDetailLine(name, "", -(c.soldStockValue - o.soldStockValue))
      customerCashLines += ZakatDetailLine(name, "", c.salesCash - o.salesCash)
    }
    val repCashLines = periodSettlements.groupBy { label(it.repName, "Rep") }.map { (rep, l) ->
      ZakatDetailLine(rep, "${l.size} settlement(s)", r2(l.sumOf { it.receivedCash }))
    }.filter(::nonZero).sortedByDescending { it.amount }

    val paymentsInLines = periodPayments.filter { it.type == "PAYMENT_IN" && !it.isPayable }
      .groupBy { label(it.entityOrExpenseName, "Other") }
      .map { (n, l) -> ZakatDetailLine(n, "${l.size} payment(s)", r2(l.sumOf { it.amount })) }
      .filter(::nonZero).sortedByDescending { it.amount }
    val paymentsOutLines = periodPayments.filter { it.type == "PAYMENT_OUT" }
      .groupBy { label(it.entityOrExpenseName, "Other") }
      .map { (n, l) -> ZakatDetailLine(n, "${l.size} payment(s)", -r2(l.sumOf { it.amount })) }
      .filter(::nonZero).sortedBy { it.amount }
    val expenseLines = periodPayments
      .filter {
        it.type == "EXPENSE" && !it.isMerged && !com.example.data.backup.YearCloseMerge.isMergedId(it.id) &&
          !it.category.equals("IN", true) && !it.category.equals("OUT", true)
      }
      .groupBy { label(it.category ?: it.entityOrExpenseName, "Other") }
      .map { (n, l) -> ZakatDetailLine(n, "${l.size} expense(s)", -r2(l.sumOf { it.amount })) }
      .filter(::nonZero).sortedBy { it.amount }.toMutableList()
    val mergedExpenses = periodExpenses.filter {
      (it.isMerged || com.example.data.backup.YearCloseMerge.isMergedId(it.id)) && it.category.equals("operating", true)
    }.sumOf { it.amount }
    if (mergedExpenses >= 0.005) expenseLines += ZakatDetailLine("Year-close merged operating expenses", "", -r2(mergedExpenses))
    val factoryCostLines = periodBatches.filter { !com.example.data.backup.YearCloseMerge.isMergedId(it.id) }
      .groupBy { label(it.formulaName, "Other") }
      .map { (n, l) -> ZakatDetailLine(n, "${l.size} batch(es)", -r2(l.sumOf { it.additionalCost })) }
      .filter(::nonZero).sortedBy { it.amount }

    val bridge = ZakatBridgeDetail(
      production = ZakatDetail.balanced(productionByFormula, app.productionTotalValue, "Rounding / other"),
      returns = ZakatDetail.balanced(returnsByFormula, app.productionReturnedValue, "Rounding / other"),
      soldStock = ZakatDetail.balanced(soldLines.filter(::nonZero).sortedBy { it.amount }, -app.soldViaSalesTabValue, "Rounding / other"),
      customerCash = ZakatDetail.balanced(customerCashLines.filter(::nonZero).sortedByDescending { it.amount }, delta { it.salesCash }, "Rounding / other"),
      repCash = ZakatDetail.balanced(repCashLines, delta { it.calcCash }, "Rounding / other"),
      paymentsIn = ZakatDetail.balanced(paymentsInLines, delta { it.paymentInCash }, "Rounding / other"),
      paymentsOut = ZakatDetail.balanced(paymentsOutLines, -delta { it.paymentOutCash }, "Rounding / other"),
      expenses = ZakatDetail.balanced(expenseLines, -delta { it.expensesCash }, "Rounding / other"),
      factoryCost = ZakatDetail.balanced(factoryCostLines, -delta { it.factoryAdditionalCost }, "Rounding / other"),
    )

    return finalSummary to ZakatDetail(bridge = bridge)
  }

  /**
   * Raw-material and formula-unit value held at [end]. For the running year this is exactly what the Factory tab
   * shows; for a past year, purchases and batches dated after it are unwound.
   */
  private fun closingStock(
    end: Long,
    materials: List<RawMaterialEntity>,
    purchases: List<RawMaterialPurchaseEntity>,
    factoryBatches: List<FactoryBatchEntity>,
    productionEntries: List<ProductionEntryEntity>,
    formulas: List<FormulaEntity>,
  ): Pair<Double, Double> {
    val asOf = maxOf(end, System.currentTimeMillis())
    val closed = end < asOf
    fun upToEnd(epoch: Long) = !closed || epoch <= end
    val stock = SarimMetricsEngine.compute(
      stores = emptyList(),
      materials = materials,
      formulas = formulas,
      production = productionEntries.filter { upToEnd(it.dateEpoch) },
      sales = emptyList(),
      customers = emptyList(),
      entities = emptyList(),
      payments = emptyList(),
      ledger = emptyList(),
      settlements = emptyList(),
      stockTransfers = emptyList(),
      accounts = emptyList(),
      factoryBatches = factoryBatches.filter { upToEnd(it.dateEpoch) },
    )
    var raw = stock.rawInventoryValue
    if (closed) {
      raw -= purchases.filter { !it.isDeleted && it.dateEpoch > end }.sumOf { it.totalAmount }
      raw += factoryBatches.filter { !it.isDeleted && it.dateEpoch > end }.sumOf { it.materialsCost }
    }
    return raw.coerceAtLeast(0.0) to stock.formulaUnitsInventoryValue.coerceAtLeast(0.0)
  }

  /**
   * (payables, receivables) towards payment entities that arose in [start]..[end]. Each entity's balance at the end
   * is compared with its balance at the start, so settling an older debt does not look like a new one.
   */
  private fun entityBalancesFromPeriod(
    start: Long,
    end: Long,
    entities: List<PaymentEntityRecord>,
    materials: List<RawMaterialEntity>,
    purchases: List<RawMaterialPurchaseEntity>,
    payments: List<PaymentTransactionEntity>,
  ): Pair<Double, Double> {
    val docs = SarimLinkEngine.inventoryDocs(materials, purchases)
    val live = payments.filter { !it.isDeleted && it.dateEpoch <= end }
    var payables = 0.0
    var receivables = 0.0
    entities.filter { !it.isDeleted }.forEach { entity ->
      val rows = live.filter { it.entityId == entity.id }
      if (rows.isEmpty()) return@forEach
      fun balance(of: List<PaymentTransactionEntity>): Double {
        val (owedByUs, owedToUs) = SarimMetricsEngine.webEntityPayablesAndReceivables(listOf(entity), docs, of)
        return owedByUs - owedToUs
      }
      val before = balance(rows.filter { it.dateEpoch < start })
      val after = balance(rows)
      payables += (maxOf(after, 0.0) - maxOf(before, 0.0)).coerceAtLeast(0.0)
      receivables += (maxOf(-after, 0.0) - maxOf(-before, 0.0)).coerceAtLeast(0.0)
    }
    return payables to receivables
  }

  private fun receivedDate(s: SaleTransactionEntity): Long? =
    s.creditReceivedDate?.take(10)?.let { SarimFormat.parseDateInput(it) }

  /**
   * Sales as they stood at [end]: collections and "marked received" events dated later are undone, so a payment
   * made in a later period does not shrink this period's receivables or inflate its cash.
   */
  fun salesAsOf(sales: List<SaleTransactionEntity>, end: Long): List<SaleTransactionEntity> {
    val laterCollections = sales
      .filter { (it.isCollection || it.mode == "COLLECTION") && it.dateEpoch > end }
      .mapTo(hashSetOf()) { it.id }
    return sales.map { s ->
      if (s.mode != "SALE" && s.mode != "OLD_DEBT") return@map s
      val allocs = JsonCodecs.decodeCollectionAllocs(s.collectionAllocsJson)
      val (later, kept) = allocs.partition { it.cid in laterCollections }
      val receivedLater = s.creditReceived && (receivedDate(s)?.let { it > end } ?: false)
      if (later.isEmpty() && !receivedLater) return@map s
      s.copy(
        creditReceived = false,
        partialPaymentReceived = (s.partialPaymentReceived - later.sumOf { it.amount }).coerceAtLeast(0.0),
        // Whatever was allocated by the cut-off is only a part payment as of then.
        collectionAllocsJson = JsonCodecs.encodeCollectionAllocs(kept.map { it.copy(full = false) }),
      )
    }
  }
}
