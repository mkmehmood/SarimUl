package com.example.viewmodel

import com.example.data.local.*
import com.example.data.model.AuditFinding
import com.example.data.model.AuditFixKind
import com.example.data.model.ChartSeries
import com.example.data.model.IssueGroupCount
import com.example.data.model.MonthlySummaryRow
import com.example.data.model.ProfitAuditSummary
import com.example.data.model.ProfitWorstSale
import com.example.data.model.RankedBarItem
import com.example.data.model.RecentActivityItem
import com.example.data.model.TimePeriod
import com.example.data.repository.FormulaCalculator
import com.example.data.repository.FormulaCostSummary
import com.example.data.repository.SarimLinkEngine
import com.example.util.CostIndex
import com.example.util.SarimFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs

enum class CalcIndMetric(val label: String) {
  NET_PROFIT("Net Profit"),
  GROSS_REV("Gross Revenue"),
  QTY_SOLD("Qty Sold"),
}

data class StoreStockMetrics(
  val store: StoreEntity,
  val producedKg: Double,
  val soldKg: Double,
  val transferredInKg: Double,
  val transferredOutKg: Double,
  val remainingKg: Double,
  val avgCostPerKg: Double,
  val totalValue: Double,
  val totalCost: Double,
  val netProfit: Double,
)

data class BusinessSnapshot(
  val formulaSummaries: Map<String, FormulaCostSummary>,
  val storeMetrics: Map<String, StoreStockMetrics>,
  val repsList: List<String>,
  val netProfit: Double,
  val salesTotal: Double,
  val salesCount: Int,
  val producedKg: Double,
  val returnsKg: Double,
  val remainingKg: Double,
  val cashIn: Double,
  val cashOut: Double,
  val expensesTotal: Double,
  val owedToYou: Double,
  val unpaidSalesCount: Int,
  val totalStockValue: Double,
  val outOfStockCount: Int,
  val todayProducedKg: Double,
  val todaySalesValue: Double,
  val todayCashIn: Double,
  val todayCashOut: Double,
  val auditFindings: List<AuditFinding>,
  val monthlyRows: List<MonthlySummaryRow>,
  val owedAgingUpTo30: Double,
  val owedAging31To60: Double,
  val owedAgingOver60: Double,
  val cashInHandBalance: Double,
  val rawInventoryValue: Double,
  val formulaUnitsInventoryValue: Double,
  val directReceivables: Double,
  val repReceivables: Double,
  val supplierPayables: Double,
  val entityPayables: Double,
  val entityReceivables: Double = 0.0,
  val recentActivity: List<RecentActivityItem> = emptyList(),
  val salesByStore: List<RankedBarItem> = emptyList(),
  val salesByCustomerTrend: Pair<List<String>, List<ChartSeries>> = emptyList<String>() to emptyList(),
  val salesByStoreTrend: Pair<List<String>, List<ChartSeries>> = emptyList<String>() to emptyList(),
  val customerOldestDays: Map<String, Int> = emptyMap(),
  val prodByFormula: List<RankedBarItem> = emptyList(),
  val prodByFormulaTrend: Pair<List<String>, List<ChartSeries>> = emptyList<String>() to emptyList(),
  val prodByStoreTrend: Pair<List<String>, List<ChartSeries>> = emptyList<String>() to emptyList(),
  val factoryOutputByMonth: List<Double> = emptyList(),
  val factoryOutputByFormula: List<RankedBarItem> = emptyList(),
  val formulaLinkedMap: Map<String, Boolean> = emptyMap(),
  val profitAudit: ProfitAuditSummary? = null,
  val auditByCheck: List<IssueGroupCount> = emptyList(),
  val auditScannedCount: Int = 0,
  /** Web Overview: production value in the selected months (denominator of the Net profit margin). */
  val prodValueTotal: Double = 0.0,
  /** Web Overview additions for full parity. */
  val prodCostTotal: Double = 0.0,
  val rangeInKg: Double = 0.0,
  val rangeSoldKg: Double = 0.0,
  val stockItemsCount: Int = 0,
  val owedOldestDays: Int = 0,
  val owedCustomers: List<RankedBarItem> = emptyList(),
  val topCustomers: List<RankedBarItem> = emptyList(),
  val soldByCustomerKg: List<RankedBarItem> = emptyList(),
  val rangeCashSalesTotal: Double = 0.0,
  val rangeCreditSalesTotal: Double = 0.0,
  val prodByStore: List<RankedBarItem> = emptyList(),
  val prodFormulaMoves: List<RankedBarItem> = emptyList(),
  val prodStoreMoves: List<RankedBarItem> = emptyList(),
  val expensesByCategory: List<RankedBarItem> = emptyList(),
  val stockByValue: List<RankedBarItem> = emptyList(),
)

object SarimMetricsEngine {
  private val trendPaletteHex = listOf(
    0xFF67C49CL,
    0xFF70C2B8L,
    0xFFE5B454L,
    0xFFC4A1E3L,
    0xFFEB8575L,
    0xFF75C982L,
  )

  fun periodStart(period: TimePeriod, now: Long = System.currentTimeMillis()): Long {
    val cal = Calendar.getInstance().apply { timeInMillis = now }
    return when (period) {
      TimePeriod.DAILY -> SarimFormat.startOfDay(now)
      TimePeriod.WEEKLY -> {
        cal.add(Calendar.DAY_OF_YEAR, -6)
        SarimFormat.startOfDay(cal.timeInMillis)
      }
      TimePeriod.MONTHLY -> {
        cal.set(Calendar.DAY_OF_MONTH, 1)
        SarimFormat.startOfDay(cal.timeInMillis)
      }
      TimePeriod.YEARLY -> {
        cal.set(Calendar.DAY_OF_YEAR, 1)
        SarimFormat.startOfDay(cal.timeInMillis)
      }
      TimePeriod.ALL_TIME -> 0L
    }
  }

  /**
   * Port of `modules/calc-tab.js` `updateIndChart`:
   * Produces bar chart labels and values for a single representative across
   * WEEKLY (7 days ending at referenceDateEpoch), MONTHLY (day 1..daysInMonth),
   * YEARLY (Jan..Dec of referenceDateEpoch's year), or ALL_TIME (last 12 chronological months).
   */
  fun computeCalcIndChartData(
    repSettlements: List<CalculatorSettlementEntity>,
    period: TimePeriod,
    metric: CalcIndMetric,
    referenceDateEpoch: Long = System.currentTimeMillis(),
    fromDateEpoch: Long? = null,
  ): Pair<List<String>, List<Double>> {
    fun metricValue(s: CalculatorSettlementEntity): Double = when (metric) {
      CalcIndMetric.NET_PROFIT -> s.grossRevenue - s.totalCost - s.fieldExpenses - s.commissionPaid - s.commissionPayable
      CalcIndMetric.GROSS_REV -> s.grossRevenue
      CalcIndMetric.QTY_SOLD -> s.netSoldKg
    }

    val active = repSettlements.filter { !it.isDeleted }
    if (fromDateEpoch != null) {
      val rangeStart = SarimFormat.startOfDay(minOf(fromDateEpoch, referenceDateEpoch))
      val rangeEnd = SarimFormat.endOfDay(maxOf(fromDateEpoch, referenceDateEpoch))
      val inRange = active.filter { it.dateEpoch in rangeStart..rangeEnd }
      val totalDays = (((SarimFormat.startOfDay(rangeEnd) - rangeStart) / 86_400_000L).toInt() + 1).coerceAtLeast(1)
      if (totalDays <= 31) {
        val dayFmt = SimpleDateFormat(if (totalDays <= 7) "EEE" else "dd MMM", Locale.US)
        val labels = mutableListOf<String>()
        val values = mutableListOf<Double>()
        for (i in 0 until totalDays) {
          val c = Calendar.getInstance().apply {
            timeInMillis = rangeStart
            add(Calendar.DAY_OF_YEAR, i)
          }
          val key = SarimFormat.dateInput(c.timeInMillis)
          labels += dayFmt.format(c.time)
          values += inRange.filter { SarimFormat.dateInput(it.dateEpoch) == key }.sumOf(::metricValue)
        }
        return labels to values
      } else {
        val labelFmt = SimpleDateFormat("MMM yy", Locale.US)
        val monthBuckets = sortedMapOf<String, Pair<String, Double>>()
        val c = Calendar.getInstance().apply {
          timeInMillis = rangeStart
          set(Calendar.DAY_OF_MONTH, 1)
        }
        val endMonthCal = Calendar.getInstance().apply {
          timeInMillis = SarimFormat.startOfDay(rangeEnd)
          set(Calendar.DAY_OF_MONTH, 1)
        }
        val spanMonths = (endMonthCal.get(Calendar.YEAR) - c.get(Calendar.YEAR)) * 12 +
          (endMonthCal.get(Calendar.MONTH) - c.get(Calendar.MONTH)) + 1
        if (spanMonths <= 24) {
          while (!c.after(endMonthCal)) {
            val ymKey = String.format(Locale.US, "%04d-%02d", c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1)
            monthBuckets[ymKey] = labelFmt.format(c.time) to 0.0
            c.add(Calendar.MONTH, 1)
          }
        }
        inRange.forEach { s ->
          c.timeInMillis = s.dateEpoch
          val ymKey = String.format(Locale.US, "%04d-%02d", c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1)
          val lbl = labelFmt.format(c.time)
          val prev = monthBuckets[ymKey]?.second ?: 0.0
          monthBuckets[ymKey] = lbl to (prev + metricValue(s))
        }
        val entries = monthBuckets.values.toList().takeLast(24)
        return entries.map { it.first } to entries.map { it.second }
      }
    }
    val refCal = Calendar.getInstance().apply { timeInMillis = referenceDateEpoch }

    return when (period) {
      TimePeriod.WEEKLY, TimePeriod.DAILY -> {
        val dayFmt = SimpleDateFormat("EEE", Locale.US)
        val labels = mutableListOf<String>()
        val values = mutableListOf<Double>()
        for (i in 6 downTo 0) {
          val c = Calendar.getInstance().apply {
            timeInMillis = referenceDateEpoch
            add(Calendar.DAY_OF_YEAR, -i)
          }
          val key = SarimFormat.dateInput(c.timeInMillis)
          labels += dayFmt.format(c.time)
          values += active.filter { SarimFormat.dateInput(it.dateEpoch) == key }.sumOf(::metricValue)
        }
        labels to values
      }
      TimePeriod.MONTHLY -> {
        val year = refCal.get(Calendar.YEAR)
        val month = refCal.get(Calendar.MONTH)
        val daysInMonth = refCal.getActualMaximum(Calendar.DAY_OF_MONTH)
        val labels = (1..daysInMonth).map { it.toString() }
        val totals = DoubleArray(daysInMonth)
        val c = Calendar.getInstance()
        active.forEach { s ->
          c.timeInMillis = s.dateEpoch
          if (c.get(Calendar.YEAR) == year && c.get(Calendar.MONTH) == month) {
            val idx = (c.get(Calendar.DAY_OF_MONTH) - 1).coerceIn(0, daysInMonth - 1)
            totals[idx] += metricValue(s)
          }
        }
        labels to totals.toList()
      }
      TimePeriod.YEARLY -> {
        val year = refCal.get(Calendar.YEAR)
        val labels = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
        val totals = DoubleArray(12)
        val c = Calendar.getInstance()
        active.forEach { s ->
          c.timeInMillis = s.dateEpoch
          if (c.get(Calendar.YEAR) == year) {
            val mIdx = c.get(Calendar.MONTH).coerceIn(0, 11)
            totals[mIdx] += metricValue(s)
          }
        }
        labels to totals.toList()
      }
      TimePeriod.ALL_TIME -> {
        val labelFmt = SimpleDateFormat("MMM yy", Locale.US)
        val monthBuckets = sortedMapOf<String, Pair<String, Double>>()
        val c = Calendar.getInstance()
        active.forEach { s ->
          c.timeInMillis = s.dateEpoch
          val ymKey = String.format(Locale.US, "%04d-%02d", c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1)
          val lbl = labelFmt.format(c.time)
          val prev = monthBuckets[ymKey]?.second ?: 0.0
          monthBuckets[ymKey] = lbl to (prev + metricValue(s))
        }
        val entries = monthBuckets.values.toList().takeLast(12)
        entries.map { it.first } to entries.map { it.second }
      }
    }
  }


  /**
   * Port of the entity-payable & receivable section of web `calculateNetCash` / `#unified-summary`: balance
   * per non-expense entity from its payment rows only (OUT subtracts, IN adds), skipping raw-material
   * suppliers and orphan supplier invoices. Returns (entityPayables, entityReceivables).
   */
  internal fun webEntityPayablesAndReceivables(
    entities: List<PaymentEntityRecord>,
    docs: List<SarimLinkEngine.InventoryDoc>,
    payments: List<PaymentTransactionEntity>,
  ): Pair<Double, Double> {
    val supplierIds = hashSetOf<String>()
    docs.forEach { d -> d.supplierId?.takeIf { it.isNotBlank() }?.let { supplierIds += it } }
    payments.forEach { t ->
      if (t.isPayable && (t.type == "PAYMENT_IN" || t.type == "PAYMENT_OUT") && t.supplierCreditAmount > 0.0) t.entityId?.let { supplierIds += it }
    }
    val balances = hashMapOf<String, Double>()
    entities.forEach { e -> if (!e.isExpenseEntity) balances[e.id] = 0.0 }
    payments.forEach { t ->
      if (t.isExpense || t.type == "EXPENSE") return@forEach
      val eid = t.entityId ?: return@forEach
      if (eid in supplierIds) return@forEach
      if (SarimLinkEngine.isOrphanSupplierTx(t, docs)) return@forEach
      val cur = balances[eid] ?: return@forEach
      balances[eid] = when (t.type) {
        "PAYMENT_OUT" -> cur - t.amount
        "PAYMENT_IN" -> cur + t.amount
        else -> cur
      }
    }
    var payables = 0.0
    var receivables = 0.0
    balances.forEach { (id, v) ->
      if (id in supplierIds) return@forEach
      if (v > 0.0) payables += v else if (v < 0.0) receivables += abs(v)
    }
    return payables to receivables
  }


  /**
   * Tile totals for Unified Records, summed from the same per-entity balances the list rows show:
   * positive supplier balances -> Supplies Payable, positive other balances -> Entity Payable,
   * negative balances (any entity) -> Receivable. [unlinkedSupplierPayables] is supplier debt that has no
   * entity row (invoices without a supplier) and is added to Supplies Payable.
   * Returns (suppliesPayable, entityPayable, receivable); payables - receivable == sum of signed row balances.
   */
  internal fun unifiedTileTotals(
    rows: List<PaymentEntityRecord>,
    supplierIds: Set<String>,
    unlinkedSupplierPayables: Double = 0.0,
  ): Triple<Double, Double, Double> {
    var sup = unlinkedSupplierPayables
    var ent = 0.0
    var rec = 0.0
    rows.forEach { e ->
      if (e.isDeleted || e.isExpenseEntity) return@forEach
      val b = e.currentBalance
      when {
        b > 0.01 -> if (e.id in supplierIds || e.isSupplier) sup += b else ent += b
        b < -0.01 -> rec += abs(b)
      }
    }
    return Triple(sup, ent, rec)
  }

  /** Port of the supplier-payable section of web `calculateNetCash` (inventory = materials AND purchase lots); returns (sum of per-supplier floored debt, unlinked debt with no supplier row). */
  private fun webSupplierPayableParts(
    docs: List<SarimLinkEngine.InventoryDoc>,
    payments: List<PaymentTransactionEntity>,
    matIdsWithLots: Set<String> = emptySet(),
  ): Pair<Double, Double> {
    // Per supplier: pending invoices + supplier credit - advances paid. A supplier we have over-paid is an asset, not a
    // negative liability, so each supplier is floored at zero and the advance never cancels another supplier's debt.
    val perSupplier = HashMap<String, Double>()
    var unlinked = 0.0
    docs.forEach { d ->
      if (!d.isLot && d.id in matIdsWithLots) return@forEach
      val pending = d.paymentStatus == "pending" || d.paymentStatus.isBlank()
      if (!pending) return@forEach
      val sid = d.supplierId?.takeIf { it.isNotBlank() }
      if (sid != null) {
        if (d.totalPayable > 0.0 && SarimLinkEngine.hasLiveSupplierInvoice(d, payments)) perSupplier[sid] = (perSupplier[sid] ?: 0.0) + d.totalPayable
      } else if (!d.isLot && !d.purchasesTracked && d.totalPayable > 0.0) {
        unlinked += d.totalPayable
      }
    }
    payments.forEach { t ->
      if (t.isExpense || !t.isPayable || t.supplierCreditAmount <= 0.0) return@forEach
      val key = t.entityId?.takeIf { it.isNotBlank() }
      when (t.type) {
        "PAYMENT_IN" -> if (key != null) perSupplier[key] = (perSupplier[key] ?: 0.0) + t.supplierCreditAmount else unlinked += t.supplierCreditAmount
        "PAYMENT_OUT" -> if (key != null) perSupplier[key] = (perSupplier[key] ?: 0.0) - t.supplierCreditAmount
      }
    }
    return perSupplier.values.sumOf { it.coerceAtLeast(0.0) } to unlinked
  }

  fun compute(
    stores: List<StoreEntity>,
    materials: List<RawMaterialEntity>,
    formulas: List<FormulaEntity>,
    production: List<ProductionEntryEntity>,
    sales: List<SaleTransactionEntity>,
    customers: List<CustomerEntity>,
    entities: List<PaymentEntityRecord>,
    payments: List<PaymentTransactionEntity>,
    ledger: List<DailyLedgerEntity>,
    settlements: List<CalculatorSettlementEntity>,
    stockTransfers: List<StockTransferEntity>,
    accounts: List<AppAccountEntity>,
    overviewMonths: Int = 6,
    factoryBatches: List<FactoryBatchEntity> = emptyList(),
    storedReps: List<String> = emptyList(),
    expenses: List<ExpenseRecordEntity> = emptyList(),
    purchases: List<RawMaterialPurchaseEntity> = emptyList(),
  ): BusinessSnapshot {
    val now = System.currentTimeMillis()
    val cal = Calendar.getInstance().apply {
      timeInMillis = now
      add(Calendar.MONTH, -(overviewMonths - 1))
      set(Calendar.DAY_OF_MONTH, 1)
    }
    val rangeStart = SarimFormat.startOfDay(cal.timeInMillis)
    val todayStart = SarimFormat.startOfDay(now)

    val liveStores = stores.filter { !it.isDeleted }
    val liveFormulas = formulas.filter { !it.isDeleted }
    val liveMaterials = materials.filter { !it.isDeleted }
    val liveProduction = production.filter { !it.isDeleted }
    val liveSales = sales.filter { !it.isDeleted }
    val liveCustomers = customers.filter { !it.isDeleted }
    val liveEntities = entities.filter { !it.isDeleted }
    val livePayments = payments.filter { !it.isDeleted }
    val liveLedger = ledger.filter { !it.isDeleted }
    val liveSettlements = settlements.filter { !it.isDeleted }
    val liveStockTransfers = stockTransfers.filter { !it.isDeleted }
    val liveBatches = factoryBatches.filter { !it.isDeleted }
    val liveExpenses = expenses.filter { !it.isDeleted }

    val formulaMap = liveFormulas.associateBy { it.id }
    val materialMap = liveMaterials.associateBy { it.id }
    val formulaSummaries = liveFormulas.associate { f ->
      f.id to FormulaCalculator.computeFormulaSummary(f, formulaMap, materialMap)
    }
    val formulaLinkedMap = liveFormulas.associate { f ->
      f.id to JsonCodecs.decodeIngredients(f.ingredientsJson).any { it.refType.equals("FORMULA", ignoreCase = true) }
    }

    val calcReturnEntryIds = liveSettlements.mapNotNullTo(hashSetOf()) { it.returnEntryId?.takeIf { id -> id.isNotBlank() } }
    val storeMetricsMap = liveStores.associate { store ->
      val prodList = liveProduction.filter { it.storeKey == store.storeKey && !it.isReturn }
      val saleList = liveSales.filter { it.storeKey == store.storeKey && it.mode == "SALE" && !it.isRepSale && !it.isRepReturn && !it.isRepTransfer }
      val tIn = liveStockTransfers.filter { it.toStoreKey == store.storeKey }.sumOf { it.quantityKg }
      val tOut = liveStockTransfers.filter { it.fromStoreKey == store.storeKey }.sumOf { it.quantityKg }
      val produced = prodList.sumOf { it.netWeightKg }
      val sold = saleList.sumOf { it.quantityKg }
      val settlementReturned = liveSettlements
        .filter { !it.returnType.equals("TRANSFER", ignoreCase = true) && it.returnStoreKey == store.storeKey }
        .sumOf { it.returnedKg }
      val standaloneReturned = liveProduction
        .filter {
          it.storeKey == store.storeKey && it.isReturn && it.id !in calcReturnEntryIds &&
            !(it.returnedBy != null && liveSettlements.any { s ->
              !s.returnType.equals("TRANSFER", true) && s.returnStoreKey == store.storeKey &&
                s.repName == it.returnedBy && s.dateStr == it.dateStr && s.returnedKg > 0.0
            })
        }
        .sumOf { it.netWeightKg }
      val returned = settlementReturned + standaloneReturned
      val remaining = (produced + tIn + returned - sold - tOut).coerceAtLeast(0.0)
      val totalCost = prodList.sumOf { it.totalFormulaCost }
      val avgCost = if (produced > 0.0001) totalCost / produced else {
        formulaSummaries[store.formulaId]?.costPerKgAdjusted ?: 0.0
      }
      store.storeKey to StoreStockMetrics(
        store = store,
        producedKg = produced,
        soldKg = sold,
        transferredInKg = tIn,
        transferredOutKg = tOut,
        remainingKg = remaining,
        avgCostPerKg = avgCost,
        totalValue = prodList.sumOf { it.totalValue },
        totalCost = totalCost,
        netProfit = prodList.sumOf { it.totalProfit },
      )
    }

    val reps = (
      storedReps +
        accounts.filter { it.approved && it.rolesCsv.contains("REP", ignoreCase = true) }.map { it.name } +
        liveSettlements.map { it.repName } +
        liveSales.map { it.repName }
      )
      .map { it.trim() }
      .filter {
        it.isNotBlank() &&
          !it.equals("Direct", ignoreCase = true) &&
          !it.equals("NONE", ignoreCase = true) &&
          !it.equals("ADMIN", ignoreCase = true)
      }
      .distinctBy { it.uppercase() }
      .sorted()

    // Web Overview only counts the selected calendar months (current month is the last one); later dates are ignored.
    val rangeEnd = Calendar.getInstance().apply {
      timeInMillis = now
      set(Calendar.DAY_OF_MONTH, 1)
      add(Calendar.MONTH, 1)
    }.timeInMillis.let { SarimFormat.startOfDay(it) }
    val liveProd = liveProduction
    val livePay = livePayments
    val liveMats = liveMaterials

    val linkedExpenseIds = livePay
      .filter { it.type == "EXPENSE" && !it.expenseId.isNullOrBlank() }
      .mapNotNull { it.expenseId }
      .toSet()
    val livePayIds = livePay.map { it.id }.toSet()
    val standaloneExpenses = com.example.data.repository.OperatingCategoriesHelper
      .liveExpensesOnly(payments, expenses)
      .filter { it.id !in linkedExpenseIds && it.id !in livePayIds }

    val rangeSales = liveSales.filter { it.dateEpoch >= rangeStart && it.dateEpoch < rangeEnd && it.mode == "SALE" && !it.isRepReturn }
    val rangeProd = liveProd.filter { it.dateEpoch >= rangeStart && it.dateEpoch < rangeEnd && !it.isReturn }
    val rangePay = livePay.filter { it.dateEpoch >= rangeStart && it.dateEpoch < rangeEnd }
    val rangeStandaloneExp = standaloneExpenses.filter { it.dateEpoch >= rangeStart && it.dateEpoch < rangeEnd }
    val rangeLedger = ledger.filter { !it.isDeleted && it.dateEpoch >= rangeStart && it.dateEpoch < rangeEnd }
    val rangeBatches = liveBatches.filter { it.dateEpoch >= rangeStart && it.dateEpoch < rangeEnd }

    // ---- Web `buildOverview` (modules/overview-data.js) card figures ----
    fun webLedgerRow(s: SaleTransactionEntity): Boolean =
      s.isCollection || s.isRepTransfer || s.isRepReturn || s.transactionType == "OLD_DEBT" ||
        s.mode in setOf("COLLECTION", "MONEY_OUT", "OLD_DEBT", "REP_RETURN") ||
        s.paymentType in setOf("COLLECTION", "PARTIAL_PAYMENT", "MONEY_OUT", "REP_RETURN")
    fun effectiveSupplyEpoch(s: SaleTransactionEntity): Long {
      val raw = s.supplyDate.trim()
      if (raw.length >= 10) {
        SarimFormat.parseDateInput(raw.take(10))?.let { return it }
      }
      return s.dateEpoch
    }
    fun paymentExpenseCat(t: PaymentTransactionEntity): String =
      t.category?.takeIf { it.isNotBlank() && !it.equals("operating", ignoreCase = true) }
        ?: t.entityOrExpenseName.ifBlank { "Other" }
    fun recordExpenseCat(e: ExpenseRecordEntity): String =
      e.category.takeIf { it.isNotBlank() && !it.equals("operating", ignoreCase = true) }
        ?: e.name.ifBlank { "Other" }

    val webSaleRows = liveSales.filter { it.dateEpoch >= rangeStart && it.dateEpoch < rangeEnd }
    val webNonLedgerRangeSales = liveSales.filter { !webLedgerRow(it) && !it.isRepSale && it.dateEpoch >= rangeStart && it.dateEpoch < rangeEnd }
    val webSupplyRangeSales = liveSales.filter {
      !webLedgerRow(it) && !it.isRepSale && effectiveSupplyEpoch(it).let { se -> se >= rangeStart && se < rangeEnd }
    }
    val webProdRows = liveProd.filter { it.dateEpoch >= rangeStart && it.dateEpoch < rangeEnd }
    val ovProdProfit = webProdRows.filter { !it.isReturn }.sumOf { it.totalProfit }
    val ovProdValue = webProdRows.filter { !it.isReturn }.sumOf { it.totalValue }
    val ovProdCost = webProdRows.filter { !it.isReturn }.sumOf { it.totalFormulaCost }
    val ovReturnsKg = webProdRows.filter { it.isReturn }.sumOf { it.netWeightKg }
    // Cash flow comes from the same function as the Economic Health dashboard so both always agree:
    // In = sales cash + calculator cash + payments in; Out = payments out + expenses + factory additional cost.
    fun cashFlow(fromEpoch: Long, toExclusive: Long): SarimLinkEngine.CashInHandBreakdown =
      SarimLinkEngine.computeCashInHandBreakdown(
        sales = sales,
        settlements = settlements,
        payments = payments,
        factoryBatches = factoryBatches,
        cutoffEpoch = fromEpoch,
        endEpoch = toExclusive - 1L,
        productions = null,
        expenses = expenses,
      )
    // Standalone expense records (web / manual entries with no payment row) that are not year-close merged are not
    // in the dashboard breakdown (it counts live payment rows and merged records), so add them here exactly once.
    fun extraExpenses(fromEpoch: Long, toExclusive: Long): Double = standaloneExpenses.filter {
      it.dateEpoch >= fromEpoch && it.dateEpoch < toExclusive &&
        !(it.isMerged || com.example.data.backup.YearCloseMerge.isMergedId(it.id))
    }.sumOf { it.amount }
    fun SarimLinkEngine.CashInHandBreakdown.flowIn() = salesCash + calcCash + paymentInCash
    fun SarimLinkEngine.CashInHandBreakdown.flowOut(fromEpoch: Long, toExclusive: Long) =
      paymentOutCash + expensesCash + extraExpenses(fromEpoch, toExclusive) + factoryAdditionalCost
    val ovCash = cashFlow(rangeStart, rangeEnd)
    val ovCashIn = ovCash.flowIn()
    val ovCashOut = ovCash.flowOut(rangeStart, rangeEnd)
    val dayMs = 24L * 60L * 60L * 1000L
    fun unpaidBalance(s: SaleTransactionEntity): Double = (s.totalValue - s.partialPaymentReceived).coerceAtLeast(0.0)
    val owedSales = liveSales.filter {
      !webLedgerRow(it) && !it.isRepSale && !it.paymentType.equals("CASH", true) && !it.creditReceived && unpaidBalance(it) > 0.01
    }
    val effectiveOwedRows: List<SaleTransactionEntity>
    val ovOwedTotal: Double
    val ovOwedCount: Int
    if (owedSales.isNotEmpty()) {
      effectiveOwedRows = owedSales
      ovOwedTotal = owedSales.sumOf(::unpaidBalance)
      ovOwedCount = owedSales.size
    } else {
      val open = liveSales.filter { !webLedgerRow(it) && !it.isRepSale && !it.paymentType.equals("CASH", true) && !it.creditReceived && unpaidBalance(it) > 0.01 }
      effectiveOwedRows = open
      ovOwedTotal = open.sumOf(::unpaidBalance)
      ovOwedCount = open.size
    }
    fun owedAge(s: SaleTransactionEntity) = ((now - s.dateEpoch) / dayMs).coerceAtLeast(0L)

    // Revenue and profit come from sale invoices only. Collections, money-out, opening debt and rep returns move cash or
    // debt; counting them here reported a credit sale and its later collection as two sales (and the collection's
    // `profit = amount` as extra profit).
    // Rep customers' sales are the rep's own sales; the business already booked that stock as a rep-linked sale, so
    // counting them again would double the revenue.
    val revenueRows = webSaleRows.filter { !webLedgerRow(it) && !it.isRepSale }
    val salesTotal = revenueRows.sumOf { it.totalValue }
    val salesProfit = revenueRows.sumOf { it.profit }
    val expensesTotal = ovCash.expensesCash + extraExpenses(rangeStart, rangeEnd)
    // Web: Net profit = production profit (sold and unsold production); sales profit is measured separately.
    val netProfit = ovProdProfit
    val producedKg = rangeProd.sumOf { it.netWeightKg }
    val returnsKg = ovReturnsKg
    val rangeInKg = producedKg + returnsKg
    val rangeSoldKg = webSupplyRangeSales.sumOf { it.quantityKg }
    val totalRemaining = rangeInKg - rangeSoldKg

    val cashIn = ovCashIn
    val cashOut = ovCashOut

    val owedToYou = SarimLinkEngine.computeOutstandingCredits(sales = sales, settlements = settlements).total
    val unpaidCount = ovOwedCount

    val positiveStockMats = liveMats.filter { it.stockKg > 0.001 }
    val stockItemsCount = positiveStockMats.size
    val totalStockVal = positiveStockMats.sumOf { it.stockKg * it.avgCostPerKg }
    val outOfStockCount = liveMats.count { !it.name.equals("CHORA", ignoreCase = true) && it.stockKg <= 0.001 }

    val todayProdKg = liveProd.filter { it.dateEpoch >= todayStart && it.dateEpoch < todayStart + dayMs && !it.isReturn }.sumOf { it.netWeightKg }
    val todaySalesVal = liveSales.filter { !webLedgerRow(it) && !it.isRepSale && it.dateEpoch >= todayStart && it.dateEpoch < todayStart + dayMs }.sumOf { it.totalValue }
    val todayCash = cashFlow(todayStart, todayStart + dayMs)
    val todayIn = todayCash.flowIn()
    val todayOut = todayCash.flowOut(todayStart, todayStart + dayMs)

    val customerIdByName = customers
      .filter { !it.isDeleted && it.name.isNotBlank() }
      .associateBy { it.name.trim().lowercase() }

    val oldestDaysMap = mutableMapOf<String, Int>()
    customers.filter { !it.isDeleted && it.currentCredit > 0.01 }.forEach { cust ->
      val custSales = liveSales.filter {
        (it.customerId == cust.id || it.customerName.equals(cust.name, ignoreCase = true)) &&
          it.isRepSale == cust.isRepCustomer &&
          !SarimLinkEngine.isRepLinkedAdminSale(it) &&
          !it.isRepReturn &&
          it.mode == "SALE" &&
          it.paymentType == "CREDIT"
      }
      val oldest = custSales.filter { !it.creditReceived }
        .minByOrNull { it.dateEpoch }?.dateEpoch
        ?: custSales.minByOrNull { it.dateEpoch }?.dateEpoch
        ?: cust.updatedAt
      val ageDays = ((now - oldest) / dayMs).coerceAtLeast(0L).toInt()
      oldestDaysMap[cust.id] = ageDays
    }

    // Web `buildExtras`: aging buckets and customer debtor list come directly from unpaid sales.
    var upTo30 = 0.0
    var d31To60 = 0.0
    var over60 = 0.0
    var owedOldestDays = 0
    owedSales.forEach { s ->
      val age = owedAge(s).toInt()
      val bal = unpaidBalance(s)
      if (age > owedOldestDays) owedOldestDays = age
      when {
        age <= 30 -> upTo30 += bal
        age <= 60 -> d31To60 += bal
        else -> over60 += bal
      }
    }
    val owedCustomers = owedSales
      .groupBy { it.customerName.ifBlank { "Walk-in" } }
      .map { (cName, list) ->
        val key = cName.trim().lowercase()
        val sumVal = list.sumOf(::unpaidBalance)
        val maxAge = list.maxOf { owedAge(it).toInt() }
        val cid = list.firstOrNull { it.customerId.isNotBlank() }?.customerId ?: customerIdByName[key]?.id.orEmpty()
        RankedBarItem(
          label = if (maxAge > 0) "$cName (${maxAge}d)" else cName,
          value = sumVal,
          secondaryText = SarimFormat.formatRs(sumVal),
          id = cid,
        )
      }
      .sortedByDescending { it.value }

    // Monthly buckets & summary rows
    val monthWindows = (0 until overviewMonths).map { offset ->
      val mCal = Calendar.getInstance().apply {
        timeInMillis = rangeStart
        add(Calendar.MONTH, offset)
      }
      val mStart = SarimFormat.startOfDay(mCal.timeInMillis)
      mCal.add(Calendar.MONTH, 1)
      val mEnd = mCal.timeInMillis
      Triple(SarimFormat.formatMonthYear(mStart), mStart, mEnd)
    }

    val monthlyRows = monthWindows.map { (label, mStart, mEnd) ->
      val mSales = revenueRows.filter { it.dateEpoch in mStart until mEnd }
      val mProd = rangeProd.filter { it.dateEpoch in mStart until mEnd }
      val mCash = cashFlow(mStart, mEnd)
      val mExp = mCash.expensesCash + extraExpenses(mStart, mEnd)
      val mIn = mCash.flowIn()
      val mOut = mCash.flowOut(mStart, mEnd)
      val sp = mSales.sumOf { it.profit }
      MonthlySummaryRow(
        monthLabel = label,
        monthStartEpoch = mStart,
        producedKg = mProd.sumOf { it.netWeightKg },
        salesValue = mSales.sumOf { it.totalValue },
        netProfit = mProd.sumOf { it.totalProfit },
        salesProfit = sp,
        cashIn = mIn,
        cashOut = mOut,
        expenses = mExp,
      )
    }

    val monthLabels = monthWindows.map { it.first.take(3) }

    val salesByStore = webNonLedgerRangeSales
      .groupBy { it.storeName.ifBlank { it.storeKey }.ifBlank { "Unassigned" } }
      .map { (name, list) ->
        RankedBarItem(
          label = name,
          value = list.sumOf { it.totalValue },
          secondaryText = "${list.size} sale${if (list.size == 1) "" else "s"}",
        )
      }
      .sortedByDescending { it.value }

    val topCustomers = revenueRows
      .groupBy { it.customerName.ifBlank { "Walk-in" } }
      .map { (cName, list) ->
        val valSum = list.sumOf { it.totalValue }
        val qtySum = list.sumOf { it.quantityKg }
        val cid = list.firstOrNull { it.customerId.isNotBlank() }?.customerId
          ?: customerIdByName[cName.trim().lowercase()]?.id.orEmpty()
        RankedBarItem(
          label = cName,
          value = valSum,
          secondaryText = if (qtySum > 0.01) "${SarimFormat.formatKg(qtySum)} · ${SarimFormat.formatRs(valSum)}" else SarimFormat.formatRs(valSum),
          id = cid,
        )
      }
      .sortedByDescending { it.value }
      .take(6)

    val soldByCustomerKg = webSupplyRangeSales
      .filter { it.quantityKg > 0.001 }
      .groupBy { it.customerName.ifBlank { "Unknown" } }
      .map { (cName, list) ->
        val qtySum = list.sumOf { it.quantityKg }
        val valSum = list.sumOf { it.totalValue }
        val cid = list.firstOrNull { it.customerId.isNotBlank() }?.customerId
          ?: customerIdByName[cName.trim().lowercase()]?.id.orEmpty()
        RankedBarItem(
          label = cName,
          value = qtySum,
          secondaryText = "${SarimFormat.formatKg(qtySum)} · ${SarimFormat.formatRs(valSum)}",
          id = cid,
        )
      }
      .sortedByDescending { it.value }

    val rangeCashSalesTotal = webNonLedgerRangeSales
      .filter { it.paymentType.equals("CASH", ignoreCase = true) }
      .sumOf { it.totalValue }
    val rangeCreditSalesTotal = webNonLedgerRangeSales
      .filter { !it.paymentType.equals("CASH", ignoreCase = true) }
      .sumOf { it.totalValue }

    val topCustomerKeys = revenueRows
      .groupBy { it.customerName.ifBlank { "Walk-in" } }
      .mapValues { (_, list) -> list.sumOf { abs(it.totalValue) } }
      .toList()
      .sortedByDescending { it.second }
      .take(6)
      .map { it.first }
    val salesByCustomerTrend = monthLabels to topCustomerKeys.mapIndexed { idx, custName ->
      ChartSeries(
        label = custName,
        values = monthWindows.map { (_, mStart, mEnd) ->
          revenueRows.filter { it.dateEpoch in mStart until mEnd && it.customerName.ifBlank { "Walk-in" } == custName }
            .sumOf { it.totalValue }
        },
        colorHex = trendPaletteHex[idx % trendPaletteHex.size],
      )
    }

    val topSalesStoreKeys = revenueRows
      .groupBy { it.storeName.ifBlank { it.storeKey }.ifBlank { "Unassigned" } }
      .mapValues { (_, list) -> list.sumOf { abs(it.totalValue) } }
      .toList()
      .sortedByDescending { it.second }
      .take(6)
      .map { it.first }
    val salesByStoreTrend = monthLabels to topSalesStoreKeys.mapIndexed { idx, storeLabel ->
      ChartSeries(
        label = storeLabel,
        values = monthWindows.map { (_, mStart, mEnd) ->
          revenueRows.filter { it.dateEpoch in mStart until mEnd && it.storeName.ifBlank { it.storeKey }.ifBlank { "Unassigned" } == storeLabel }
            .sumOf { it.totalValue }
        },
        colorHex = trendPaletteHex[idx % trendPaletteHex.size],
      )
    }

    val prodByFormula = rangeProd
      .groupBy { it.formulaName.ifBlank { it.formulaId.ifBlank { "No formula" } } }
      .map { (name, list) ->
        RankedBarItem(
          label = name,
          value = list.sumOf { it.netWeightKg },
          secondaryText = "${list.size} batch${if (list.size == 1) "" else "es"}",
        )
      }
      .sortedByDescending { it.value }
      .take(6)

    val rangeReturnProd = webProdRows.filter { it.isReturn }
    val prodFormulaMoves = if (rangeReturnProd.isNotEmpty()) {
      listOf(
        RankedBarItem(
          label = "Returns",
          value = rangeReturnProd.sumOf { kotlin.math.abs(it.netWeightKg) },
          secondaryText = SarimFormat.formatKg(rangeReturnProd.sumOf { kotlin.math.abs(it.netWeightKg) }),
          badge = "Move",
        )
      )
    } else emptyList()

    val prodByStore = rangeProd
      .groupBy { it.storeName.ifBlank { it.storeKey }.ifBlank { "Unassigned" } }
      .map { (name, list) ->
        val kg = list.sumOf { it.netWeightKg }
        RankedBarItem(
          label = name,
          value = kg,
          secondaryText = SarimFormat.formatKg(kg),
        )
      }
      .sortedByDescending { it.value }
      .take(5)

    val prodStoreMoves = rangeReturnProd
      .groupBy { "${it.storeName.ifBlank { it.storeKey }.ifBlank { "Unassigned" }} – Returns" }
      .map { (name, list) ->
        val kg = list.sumOf { kotlin.math.abs(it.netWeightKg) }
        RankedBarItem(
          label = name,
          value = kg,
          secondaryText = SarimFormat.formatKg(kg),
          badge = "Move",
        )
      }
      .sortedByDescending { it.value }
      .take(6)

    val topProdFormulas = prodByFormula.take(6).map { it.label }
    val prodByFormulaTrend = monthLabels to topProdFormulas.mapIndexed { idx, fName ->
      ChartSeries(
        label = fName,
        values = monthWindows.map { (_, mStart, mEnd) ->
          rangeProd.filter {
            it.dateEpoch in mStart until mEnd &&
              it.formulaName.ifBlank { it.formulaId.ifBlank { "No formula" } } == fName
          }.sumOf { it.netWeightKg }
        },
        colorHex = trendPaletteHex[idx % trendPaletteHex.size],
      )
    }

    val topProdStores = rangeProd
      .groupBy { it.storeName.ifBlank { it.storeKey }.ifBlank { "Unassigned" } }
      .mapValues { (_, list) -> list.sumOf { it.netWeightKg } }
      .toList()
      .sortedByDescending { it.second }
      .take(6)
      .map { it.first }
    val prodByStoreTrend = monthLabels to topProdStores.mapIndexed { idx, sName ->
      ChartSeries(
        label = sName,
        values = monthWindows.map { (_, mStart, mEnd) ->
          rangeProd.filter {
            it.dateEpoch in mStart until mEnd &&
              it.storeName.ifBlank { it.storeKey }.ifBlank { "Unassigned" } == sName
          }.sumOf { it.netWeightKg }
        },
        colorHex = trendPaletteHex[idx % trendPaletteHex.size],
      )
    }

    val factoryOutputByMonth = monthWindows.map { (_, mStart, mEnd) ->
      liveBatches.filter { it.dateEpoch in mStart until mEnd }.sumOf { it.unitsProduced }
    }
    val factoryOutputByFormula = rangeBatches
      .groupBy { it.formulaName.ifBlank { it.formulaId.ifBlank { "Formula" } } }
      .map { (name, list) ->
        RankedBarItem(
          label = name,
          value = list.sumOf { it.unitsProduced },
          secondaryText = "${list.size} batch${if (list.size == 1) "" else "es"}",
        )
      }
      .sortedByDescending { it.value }

    val expCatTotals = linkedMapOf<String, Double>()
    rangePay.filter { it.type == "EXPENSE" }.forEach { t ->
      val cat = paymentExpenseCat(t)
      expCatTotals[cat] = (expCatTotals[cat] ?: 0.0) + t.amount
    }
    rangeStandaloneExp.forEach { e ->
      val cat = recordExpenseCat(e)
      expCatTotals[cat] = (expCatTotals[cat] ?: 0.0) + e.amount
    }
    val expensesByCategory = expCatTotals.entries
      .filter { it.value > 0.001 }
      .map { (cat, sumAmt) ->
        RankedBarItem(label = cat, value = sumAmt, secondaryText = SarimFormat.formatRs(sumAmt))
      }
      .sortedByDescending { it.value }
      .take(5)

    val stockByValue = positiveStockMats
      .map { m ->
        RankedBarItem(
          label = m.name,
          value = m.stockKg * m.avgCostPerKg,
          secondaryText = "${SarimFormat.formatKg(m.stockKg)} · ${SarimFormat.formatRs(m.stockKg * m.avgCostPerKg)}",
        )
      }
      .sortedByDescending { it.value }
      .take(6)

    data class TimedActivity(val sortTs: Long, val item: RecentActivityItem)
    val recentActivity = buildList {
      liveSales.forEach { s ->
        add(
          TimedActivity(
            sortTs = maxOf(s.createdAt, s.dateEpoch),
            item = RecentActivityItem(
              id = "sale_${s.id}",
              title = s.customerName.ifBlank { "Sale" },
              subtitle = "Sale · ${s.storeName.ifBlank { s.storeKey }} · ${SarimFormat.formatKg(s.quantityKg)}",
              amountText = SarimFormat.formatRs(s.totalValue),
              toneHex = 0xFF67C49CL,
              dateEpoch = s.dateEpoch,
              createdTimeText = SarimFormat.formatDisplayTime(s.timeStr, s.createdAt),
            ),
          )
        )
      }
      liveProd.forEach { p ->
        add(
          TimedActivity(
            sortTs = maxOf(p.createdAt, p.dateEpoch),
            item = RecentActivityItem(
              id = "prod_${p.id}",
              title = p.storeName.ifBlank { p.storeKey },
              subtitle = "${if (p.isReturn) "Return" else "Production"} · ${p.formulaName}",
              amountText = SarimFormat.formatKg(p.netWeightKg),
              toneHex = 0xFF70C2B8L,
              dateEpoch = p.dateEpoch,
              createdTimeText = SarimFormat.formatDisplayTime(p.timeStr, p.createdAt),
            ),
          )
        )
      }
      livePay.forEach { p ->
        val isExp = p.type == "EXPENSE"
        val isIn = p.type == "PAYMENT_IN"
        val isCreditPurchase = isIn && p.isPayable
        add(
          TimedActivity(
            sortTs = maxOf(p.createdAt, p.dateEpoch),
            item = RecentActivityItem(
              id = "pay_${p.id}",
              title = p.entityOrExpenseName.ifBlank { "Payment" },
              subtitle = when {
                isExp -> "Expense"
                isCreditPurchase -> "Credit purchase"
                isIn -> "Cash in"
                else -> "Cash out"
              } + if (p.description.isNotBlank()) " · ${p.description}" else "",
              amountText = SarimFormat.formatRs(p.amount),
              toneHex = when {
                isIn -> 0xFF67C49CL
                isExp -> 0xFFE5B454L
                else -> 0xFFEB8575L
              },
              dateEpoch = p.dateEpoch,
              createdTimeText = SarimFormat.formatDisplayTime(p.timeStr, p.createdAt),
            ),
          )
        )
      }
      standaloneExpenses.forEach { e ->
        add(
          TimedActivity(
            sortTs = maxOf(e.createdAt, e.dateEpoch),
            item = RecentActivityItem(
              id = "exp_${e.id}",
              title = e.name.ifBlank { e.category.ifBlank { "Expense" } },
              subtitle = "Expense" + if (e.category.isNotBlank() && !e.category.equals("operating", true)) " · ${e.category}" else "",
              amountText = SarimFormat.formatRs(e.amount),
              toneHex = 0xFFE5B454L,
              dateEpoch = e.dateEpoch,
              createdTimeText = if (e.createdAt > 0L) SarimFormat.formatTime(e.createdAt) else "",
            ),
          )
        )
      }
      ledger.filter { !it.isDeleted && it.sourceType == "MANUAL" }.forEach { l ->
        add(
          TimedActivity(
            sortTs = maxOf(l.createdAt, l.dateEpoch),
            item = RecentActivityItem(
              id = "led_${l.id}",
              title = l.party.ifBlank { l.category.ifBlank { l.mode } },
              subtitle = "Ledger ${l.type} · ${l.mode}",
              amountText = SarimFormat.formatRs(l.amount),
              toneHex = when (l.type) {
                "IN" -> 0xFF67C49CL
                "OUT" -> 0xFFEB8575L
                else -> 0xFFC4A1E3L
              },
              dateEpoch = l.dateEpoch,
              createdTimeText = if (l.createdAt > 0L) SarimFormat.formatTime(l.createdAt) else "",
            ),
          )
        )
      }
    }.sortedByDescending { it.sortTs }.take(8).map { it.item }

    // Audit Findings for Overview -> Checks panel (port of modules/overview-audit.js)
    val findings = mutableListOf<AuditFinding>()
    val activeSales = sales.filter { !it.isDeleted }
    val activeProd = production.filter { !it.isDeleted }
    val activePay = payments.filter { !it.isDeleted }
    val activeMats = materials.filter { !it.isDeleted }

    fun isLedgerSaleRow(s: SaleTransactionEntity): Boolean =
      s.isCollection || s.isRepTransfer || s.isRepReturn ||
        s.transactionType == "OLD_DEBT" ||
        s.mode in setOf("COLLECTION", "MONEY_OUT", "OLD_DEBT", "REP_RETURN") ||
        s.paymentType in setOf("COLLECTION", "PARTIAL_PAYMENT", "MONEY_OUT", "REP_RETURN")

    // 1. Duplicate ID checks
    listOf(
      "SALE" to activeSales.groupBy { it.id }.filterValues { it.size > 1 },
      "PRODUCTION" to activeProd.groupBy { it.id }.filterValues { it.size > 1 },
      "PAYMENT" to activePay.groupBy { it.id }.filterValues { it.size > 1 },
      "EXPENSE" to standaloneExpenses.groupBy { it.id }.filterValues { it.size > 1 },
    ).forEach { (rType, dupMap) ->
      dupMap.forEach { (dupId, group) ->
        val first = group.first()
        val dEpoch = when (first) {
          is SaleTransactionEntity -> first.dateEpoch
          is ProductionEntryEntity -> first.dateEpoch
          is PaymentTransactionEntity -> first.dateEpoch
          is ExpenseRecordEntity -> first.dateEpoch
          else -> now
        }
        findings += AuditFinding(
          id = "dup_id_${rType}_$dupId",
          severity = "ERROR",
          recordType = rType,
          recordId = dupId,
          dateEpoch = dEpoch,
          title = "Duplicate $rType ID · $dupId",
          reasons = listOf("Same record ID appears ${group.size} times"),
          note = "Assign a fresh unique ID to resolve the collision.",
          suggestedFieldLabel = "New Record ID",
          currentFieldValue = dupId,
          fixKind = AuditFixKind.NEW_ID,
          fieldKey = "newId",
          code = "duplicate_id",
        )
      }
    }

    // 2. Duplicate identical sales check
    activeSales.filter { !isLedgerSaleRow(it) && it.mode == "SALE" }
      .groupBy { s ->
        listOf(
          s.customerName.trim().lowercase(),
          s.dateStr.ifBlank { SarimFormat.dateInput(s.dateEpoch) },
          s.timeStr.trim(),
          com.example.data.repository.SarimLinkEngine.round2(s.quantityKg).toString(),
          com.example.data.repository.SarimLinkEngine.round2(s.totalValue).toString(),
        ).joinToString("|")
      }
      .filterValues { it.size > 1 }
      .forEach { (_, group) ->
        group.drop(1).forEach { dup ->
          findings += AuditFinding(
            id = "dup_rec_sale_${dup.id}",
            severity = "WARNING",
            recordType = "SALE",
            recordId = dup.id,
            dateEpoch = dup.dateEpoch,
            title = "Possible duplicate sale · ${dup.customerName}",
            reasons = listOf("Identical record entered ${group.size} times (${SarimFormat.formatKg(dup.quantityKg)}, ${SarimFormat.formatRs(dup.totalValue)})"),
            note = "Verify and delete the duplicate copy if entered twice by mistake.",
            suggestedFieldLabel = "Delete Duplicate",
            currentFieldValue = "",
            fixKind = AuditFixKind.DELETE_ONLY,
            fieldKey = "duplicate",
            deletable = true,
            code = "duplicate_record",
            impact = dup.totalValue,
          )
        }
      }

    // 3. Future date checks
    activeSales.filter { SarimFormat.isFutureDate(it.dateEpoch) }.forEach { s ->
      findings += AuditFinding(
        id = "future_sale_${s.id}",
        severity = "WARNING",
        recordType = "SALE",
        recordId = s.id,
        dateEpoch = s.dateEpoch,
        title = "Future dated sale · ${s.customerName}",
        reasons = listOf("Dated in the future (${SarimFormat.dateInput(s.dateEpoch)})"),
        note = "Reset record date to today or an earlier valid date.",
        suggestedFieldLabel = "Date",
        currentFieldValue = SarimFormat.startOfDay(now).toString(),
        fixKind = AuditFixKind.DATE,
        fieldKey = "dateEpoch",
        code = "future_date",
      )
    }
    activeProd.filter { !it.isReturn && SarimFormat.isFutureDate(it.dateEpoch) }.forEach { p ->
      findings += AuditFinding(
        id = "future_prod_${p.id}",
        severity = "WARNING",
        recordType = "PRODUCTION",
        recordId = p.id,
        dateEpoch = p.dateEpoch,
        title = "Future dated production · ${p.storeName}",
        reasons = listOf("Dated in the future (${SarimFormat.dateInput(p.dateEpoch)})"),
        note = "Reset record date to today or an earlier valid date.",
        suggestedFieldLabel = "Date",
        currentFieldValue = SarimFormat.startOfDay(now).toString(),
        fixKind = AuditFixKind.DATE,
        fieldKey = "dateEpoch",
        code = "future_date",
      )
    }
    activePay.filter { SarimFormat.isFutureDate(it.dateEpoch) }.forEach { tx ->
      findings += AuditFinding(
        id = "future_pay_${tx.id}",
        severity = "WARNING",
        recordType = "PAYMENT",
        recordId = tx.id,
        dateEpoch = tx.dateEpoch,
        title = "Future dated payment · ${tx.entityOrExpenseName}",
        reasons = listOf("Dated in the future (${SarimFormat.dateInput(tx.dateEpoch)})"),
        note = "Reset record date to today or an earlier valid date.",
        suggestedFieldLabel = "Date",
        currentFieldValue = SarimFormat.startOfDay(now).toString(),
        fixKind = AuditFixKind.DATE,
        fieldKey = "dateEpoch",
        code = "future_date",
      )
    }
    standaloneExpenses.filter { SarimFormat.isFutureDate(it.dateEpoch) }.forEach { exp ->
      findings += AuditFinding(
        id = "future_exp_${exp.id}",
        severity = "WARNING",
        recordType = "EXPENSE",
        recordId = exp.id,
        dateEpoch = exp.dateEpoch,
        title = "Future dated expense · ${exp.name.ifBlank { exp.category }}",
        reasons = listOf("Dated in the future (${SarimFormat.dateInput(exp.dateEpoch)})"),
        note = "Reset record date to today or an earlier valid date.",
        suggestedFieldLabel = "Date",
        currentFieldValue = SarimFormat.startOfDay(now).toString(),
        fixKind = AuditFixKind.DATE,
        fieldKey = "dateEpoch",
        code = "future_date",
      )
    }
    // Missing or invalid dates (matches web auditData `bad_date`)
    activeSales.filter { it.dateEpoch <= 0L }.forEach { s ->
      findings += AuditFinding(
        id = "bad_date_sale_${s.id}",
        severity = "ERROR",
        recordType = "SALE",
        recordId = s.id,
        dateEpoch = now,
        title = "Missing or invalid sale date · ${s.customerName}",
        reasons = listOf("Sale date is missing or invalid"),
        note = "Pick a valid date.",
        suggestedFieldLabel = "Date",
        currentFieldValue = SarimFormat.startOfDay(now).toString(),
        fixKind = AuditFixKind.DATE,
        fieldKey = "dateEpoch",
        code = "bad_date",
      )
    }
    activeProd.filter { it.dateEpoch <= 0L }.forEach { p ->
      findings += AuditFinding(
        id = "bad_date_prod_${p.id}",
        severity = "ERROR",
        recordType = "PRODUCTION",
        recordId = p.id,
        dateEpoch = now,
        title = "Missing or invalid production date · ${p.storeName}",
        reasons = listOf("Production date is missing or invalid"),
        note = "Pick a valid date.",
        suggestedFieldLabel = "Date",
        currentFieldValue = SarimFormat.startOfDay(now).toString(),
        fixKind = AuditFixKind.DATE,
        fieldKey = "dateEpoch",
        code = "bad_date",
      )
    }
    activePay.filter { it.dateEpoch <= 0L }.forEach { tx ->
      findings += AuditFinding(
        id = "bad_date_pay_${tx.id}",
        severity = "ERROR",
        recordType = "PAYMENT",
        recordId = tx.id,
        dateEpoch = now,
        title = "Missing or invalid payment date · ${tx.entityOrExpenseName}",
        reasons = listOf("Payment date is missing or invalid"),
        note = "Pick a valid date.",
        suggestedFieldLabel = "Date",
        currentFieldValue = SarimFormat.startOfDay(now).toString(),
        fixKind = AuditFixKind.DATE,
        fieldKey = "dateEpoch",
        code = "bad_date",
      )
    }
    standaloneExpenses.filter { it.dateEpoch <= 0L }.forEach { exp ->
      findings += AuditFinding(
        id = "bad_date_exp_${exp.id}",
        severity = "ERROR",
        recordType = "EXPENSE",
        recordId = exp.id,
        dateEpoch = now,
        title = "Missing or invalid expense date · ${exp.name.ifBlank { exp.category }}",
        reasons = listOf("Expense date is missing or invalid"),
        note = "Pick a valid date.",
        suggestedFieldLabel = "Date",
        currentFieldValue = SarimFormat.startOfDay(now).toString(),
        fixKind = AuditFixKind.DATE,
        fieldKey = "dateEpoch",
        code = "bad_date",
      )
    }

    // 4. Sales checks (excluding ledger / collection / transfer rows)
    val auditCostIndex = CostIndex.build(activeProd)
    activeSales.filter { !isLedgerSaleRow(it) && it.mode == "SALE" }.forEach { s ->
      if (s.quantityKg <= 0.0) {
        findings += AuditFinding(
          id = "sale_bad_qty_${s.id}",
          severity = "ERROR",
          recordType = "SALE",
          recordId = s.id,
          dateEpoch = s.dateEpoch,
          title = "Invalid quantity · ${s.customerName}",
          reasons = listOf("Sale has zero or negative quantity (${s.quantityKg} kg)"),
          note = "Enter a positive quantity in kg.",
          suggestedFieldLabel = "Quantity (kg)",
          currentFieldValue = s.quantityKg.coerceAtLeast(1.0).toString(),
          fixKind = AuditFixKind.NUMBER,
          fieldKey = "quantityKg",
          deletable = true,
          code = "sale_bad_qty",
        )
      } else if (s.totalValue < 0.0) {
        findings += AuditFinding(
          id = "sale_negative_val_${s.id}",
          severity = "ERROR",
          recordType = "SALE",
          recordId = s.id,
          dateEpoch = s.dateEpoch,
          title = "Negative sale value · ${s.customerName}",
          reasons = listOf("Total value is ${SarimFormat.formatRs(s.totalValue)}"),
          note = "Update unit price to recalculate a positive sale total.",
          suggestedFieldLabel = "Price per kg (Rs)",
          currentFieldValue = s.pricePerKg.coerceAtLeast(0.0).toString(),
          fixKind = AuditFixKind.NUMBER,
          fieldKey = "pricePerKg",
          code = "sale_negative_value",
          impact = s.totalValue,
        )
      } else {
        val expectedVal = com.example.data.repository.SarimLinkEngine.round2(s.quantityKg * s.pricePerKg)
        val expectedProfit = com.example.data.repository.SarimLinkEngine.round2(s.totalValue - s.totalCost)
        val missingUnitPrice = s.pricePerKg <= 0.0 && s.totalValue > 0.0 && s.quantityKg > 0.0001
        if (missingUnitPrice || (s.pricePerKg > 0.0 && abs(s.totalValue - expectedVal) > maxOf(1.0, s.totalValue * 0.005))) {
          val suggestedPrice = if (missingUnitPrice) {
            com.example.data.repository.SarimLinkEngine.round2(s.totalValue / s.quantityKg)
          } else {
            s.pricePerKg
          }
          findings += AuditFinding(
            id = "sale_total_mismatch_${s.id}",
            severity = "ERROR",
            recordType = "SALE",
            recordId = s.id,
            dateEpoch = s.dateEpoch,
            title = if (missingUnitPrice) "Missing unit price · ${s.customerName}" else "Sale total mismatch · ${s.customerName}",
            reasons = listOf(
              if (missingUnitPrice) "Total ${SarimFormat.formatRs(s.totalValue)} for ${SarimFormat.formatKg(s.quantityKg)} has Rs 0 unit price"
              else "Recorded ${SarimFormat.formatRs(s.totalValue)}, expected ${SarimFormat.formatRs(expectedVal)}"
            ),
            note = "Confirm or update unit price to resync total and profit.",
            suggestedFieldLabel = "Price per kg (Rs)",
            currentFieldValue = suggestedPrice.toString(),
            fixKind = AuditFixKind.NUMBER,
            fieldKey = "pricePerKg",
            code = "sale_total_mismatch",
            impact = expectedVal - s.totalValue,
          )
        } else if (abs(s.profit - expectedProfit) > 1.0) {
          findings += AuditFinding(
            id = "sale_profit_mismatch_${s.id}",
            severity = "WARNING",
            recordType = "SALE",
            recordId = s.id,
            dateEpoch = s.dateEpoch,
            title = "Profit mismatch · ${s.customerName}",
            reasons = listOf("Recorded profit ${SarimFormat.formatRs(s.profit)}, expected ${SarimFormat.formatRs(expectedProfit)}"),
            note = "Save profit = total value minus total cost.",
            suggestedFieldLabel = "Profit (Rs)",
            currentFieldValue = expectedProfit.toString(),
            fixKind = AuditFixKind.NUMBER,
            fieldKey = "profit",
            code = "sale_profit_mismatch",
            impact = s.profit - expectedProfit,
          )
        }
      }
      if (s.totalCost <= 0.0 && s.totalValue > 0.0) {
        val sDate = s.supplyDate.ifBlank { s.dateStr.ifBlank { SarimFormat.dateInput(s.dateEpoch) } }
        val estPerKg = auditCostIndex.costPerKgOrFormula(s.storeKey, sDate, liveStores, activeProd, liveFormulas, activeMats)
        val estTotal = if (estPerKg > 0.0 && s.quantityKg > 0.0) com.example.data.repository.SarimLinkEngine.round2(estPerKg * s.quantityKg) else 0.0
        findings += AuditFinding(
          id = "sale_no_cost_${s.id}",
          severity = "WARNING",
          recordType = "SALE",
          recordId = s.id,
          dateEpoch = s.dateEpoch,
          title = "Sale with no cost · ${s.customerName}",
          reasons = listOf("Sale value ${SarimFormat.formatRs(s.totalValue)} has Rs 0 cost recorded"),
          note = if (estTotal > 0.0) {
            "Suggested total cost from batch/formula (${SarimFormat.formatRs(estPerKg)}/kg). Enter a positive cost."
          } else {
            "Enter a positive total cost so profit figures stay accurate."
          },
          suggestedFieldLabel = "Total Cost (Rs)",
          currentFieldValue = if (estTotal > 0.0) estTotal.toString() else "",
          fixKind = AuditFixKind.NUMBER,
          fieldKey = "totalCost",
          code = "sale_no_cost",
          impact = s.totalValue,
        )
      }
      if (s.profit < -0.01) {
        val unitCost = if (s.quantityKg > 0.0001 && s.totalCost > 0.0) s.totalCost / s.quantityKg else 0.0
        findings += AuditFinding(
          id = "loss_sale_${s.id}",
          severity = "WARNING",
          recordType = "SALE",
          recordId = s.id,
          dateEpoch = s.dateEpoch,
          title = "Sale at negative profit · ${s.customerName}",
          reasons = listOf("Sale price (${SarimFormat.formatRs(s.pricePerKg)}/kg) is below cost", "Net loss of ${SarimFormat.formatRs(abs(s.profit))}"),
          note = if (unitCost > 0.0) {
            "Avg cost is ${SarimFormat.formatRs(unitCost)}/kg — set unit price above this to clear loss, or skip if intentional."
          } else {
            "Update unit price or review production batch cost."
          },
          suggestedFieldLabel = "Price per kg (Rs)",
          currentFieldValue = s.pricePerKg.toString(),
          fixKind = AuditFixKind.NUMBER,
          fieldKey = "pricePerKg",
          code = "sale_loss",
          impact = s.profit,
        )
      }
      if (s.paymentType.equals("CASH", ignoreCase = true) && !s.creditReceived) {
        findings += AuditFinding(
          id = "sale_cash_unreceived_${s.id}",
          severity = "WARNING",
          recordType = "SALE",
          recordId = s.id,
          dateEpoch = s.dateEpoch,
          title = "Cash sale not marked received · ${s.customerName}",
          reasons = listOf("Cash sale for ${SarimFormat.formatRs(s.totalValue)} has creditReceived = false"),
          note = "Mark cash as received to keep credit ledgers consistent.",
          suggestedFieldLabel = "Cash has been received",
          currentFieldValue = "true",
          fixKind = AuditFixKind.BOOLEAN,
          fieldKey = "creditReceived",
          code = "sale_cash_unreceived",
        )
      }
    }

    // 5. Link repair checks
    com.example.data.repository.SarimLinkEngine.auditLinks(liveSales, liveSettlements).forEach { linkIssue ->
      findings += AuditFinding(
        id = linkIssue.id,
        severity = linkIssue.severity,
        recordType = "LINK_REPAIR",
        recordId = linkIssue.recordId,
        dateEpoch = linkIssue.dateEpoch,
        title = linkIssue.title,
        reasons = listOf(linkIssue.detail),
        note = "One-tap repair removes broken references and recalculates collection balances.",
        suggestedFieldLabel = "Repair Link",
        currentFieldValue = "1",
        fixKind = AuditFixKind.LINK_REPAIR,
        fieldKey = "linkRepair",
        code = linkIssue.kind,
      )
    }

    // 6. Payment & Expense checks
    val activeEntityIds = entities.filter { !it.isDeleted }.map { it.id }.toSet()
    activePay.forEach { tx ->
      if (tx.type !in setOf("PAYMENT_IN", "PAYMENT_OUT", "EXPENSE")) {
        findings += AuditFinding(
          id = "txn_bad_type_${tx.id}",
          severity = "ERROR",
          recordType = "PAYMENT",
          recordId = tx.id,
          dateEpoch = tx.dateEpoch,
          title = "Invalid payment type · ${tx.entityOrExpenseName}",
          reasons = listOf("Payment type '${tx.type}' is neither IN, OUT, nor EXPENSE"),
          note = "Choose the proper transaction type.",
          suggestedFieldLabel = "Payment Type",
          currentFieldValue = "PAYMENT_OUT",
          fixKind = AuditFixKind.SELECT_PAY_TYPE,
          fieldKey = "type",
          code = "txn_bad_type",
        )
      }
      if (tx.type == "EXPENSE" && tx.amount <= 0.0) {
        findings += AuditFinding(
          id = "exp_bad_amount_${tx.id}",
          severity = "ERROR",
          recordType = "PAYMENT",
          recordId = tx.id,
          dateEpoch = tx.dateEpoch,
          title = "Expense with zero or negative amount · ${tx.entityOrExpenseName}",
          reasons = listOf("Amount is ${SarimFormat.formatRs(tx.amount)}"),
          note = "Enter a positive expense amount or delete this record.",
          suggestedFieldLabel = "Amount (Rs)",
          currentFieldValue = tx.amount.coerceAtLeast(1.0).toString(),
          fixKind = AuditFixKind.NUMBER,
          fieldKey = "amount",
          deletable = true,
          code = "exp_bad_amount",
          impact = tx.amount,
        )
      } else if (tx.amount < 0.0) {
        findings += AuditFinding(
          id = "txn_bad_amount_${tx.id}",
          severity = "ERROR",
          recordType = "PAYMENT",
          recordId = tx.id,
          dateEpoch = tx.dateEpoch,
          title = "Negative payment amount · ${tx.entityOrExpenseName}",
          reasons = listOf("Payment amount is ${SarimFormat.formatRs(tx.amount)}"),
          note = "Enter a non-negative amount.",
          suggestedFieldLabel = "Amount (Rs)",
          currentFieldValue = "0",
          fixKind = AuditFixKind.NUMBER,
          fieldKey = "amount",
          code = "txn_bad_amount",
          impact = tx.amount,
        )
      }
      if (tx.type != "EXPENSE" && !tx.entityId.isNullOrBlank() && tx.entityId !in activeEntityIds) {
        findings += AuditFinding(
          id = "txn_missing_entity_${tx.id}",
          severity = "WARNING",
          recordType = "PAYMENT",
          recordId = tx.id,
          dateEpoch = tx.dateEpoch,
          title = "Orphan payment entity · ${tx.entityOrExpenseName}",
          reasons = listOf("Linked account (${tx.entityId}) was deleted or is missing"),
          note = "Reassign this payment to an active account or restore from Recycle Bin.",
          suggestedFieldLabel = "Account",
          currentFieldValue = entities.firstOrNull { !it.isDeleted && !it.isExpenseEntity }?.id.orEmpty(),
          fixKind = AuditFixKind.SELECT_ENTITY,
          fieldKey = "entityId",
          code = "txn_missing_entity",
          impact = tx.amount,
        )
      }
    }
    standaloneExpenses.forEach { exp ->
      if (exp.amount <= 0.0) {
        findings += AuditFinding(
          id = "exp_bad_amount_exp_${exp.id}",
          severity = "ERROR",
          recordType = "EXPENSE",
          recordId = exp.id,
          dateEpoch = exp.dateEpoch,
          title = "Expense with zero or negative amount · ${exp.name.ifBlank { exp.category }}",
          reasons = listOf("Amount is ${SarimFormat.formatRs(exp.amount)}"),
          note = "Enter a positive expense amount or delete this record.",
          suggestedFieldLabel = "Amount (Rs)",
          currentFieldValue = exp.amount.coerceAtLeast(1.0).toString(),
          fixKind = AuditFixKind.NUMBER,
          fieldKey = "amount",
          deletable = true,
          code = "exp_bad_amount",
          impact = exp.amount,
        )
      }
    }

    // 7. Production checks
    activeProd.filter { !it.isReturn }.forEach { p ->
      if (p.netWeightKg <= 0.0) {
        findings += AuditFinding(
          id = "zero_prod_${p.id}",
          severity = "ERROR",
          recordType = "PRODUCTION",
          recordId = p.id,
          dateEpoch = p.dateEpoch,
          title = "Zero net production weight · ${p.storeName}",
          reasons = listOf("Gross weight (${p.grossWeightKg} kg) does not exceed container (${p.containerWeightKg} kg)"),
          note = "Container weight is ${p.containerWeightKg} kg — enter gross weight greater than container.",
          suggestedFieldLabel = "Gross Weight (kg)",
          currentFieldValue = "",
          fixKind = AuditFixKind.NUMBER,
          fieldKey = "grossWeightKg",
          deletable = true,
          code = "prod_bad_net",
        )
      }
      if (p.formulaName.isBlank()) {
        findings += AuditFinding(
          id = "prod_no_formula_${p.id}",
          severity = "ERROR",
          recordType = "PRODUCTION",
          recordId = p.id,
          dateEpoch = p.dateEpoch,
          title = "Production without formula · ${p.storeName}",
          reasons = listOf("Missing formula makes batch cost and profit unreliable"),
          note = "Assign a formula to recalculate cost and profit.",
          suggestedFieldLabel = "Formula",
          currentFieldValue = formulas.firstOrNull { !it.isDeleted }?.id.orEmpty(),
          fixKind = AuditFixKind.SELECT_FORMULA,
          fieldKey = "formulaId",
          code = "prod_no_formula",
          impact = p.totalProfit,
        )
      }
      val expectedProdProfit = com.example.data.repository.SarimLinkEngine.round2(p.totalValue - p.totalFormulaCost)
      if (p.totalValue > 0.0 && abs(p.totalProfit - expectedProdProfit) > 1.0) {
        findings += AuditFinding(
          id = "prod_profit_mismatch_${p.id}",
          severity = "WARNING",
          recordType = "PRODUCTION",
          recordId = p.id,
          dateEpoch = p.dateEpoch,
          title = "Production profit mismatch · ${p.storeName}",
          reasons = listOf("Saved profit ${SarimFormat.formatRs(p.totalProfit)}, expected ${SarimFormat.formatRs(expectedProdProfit)}"),
          note = "Update profit to sale value minus formula cost.",
          suggestedFieldLabel = "Profit (Rs)",
          currentFieldValue = expectedProdProfit.toString(),
          fixKind = AuditFixKind.NUMBER,
          fieldKey = "totalProfit",
          code = "prod_profit_mismatch",
          impact = p.totalProfit - expectedProdProfit,
        )
      }
    }

    // 8. Inventory / Material checks
    activeMats.filter { !it.name.equals("CHORA", ignoreCase = true) }.forEach { m ->
      if (m.stockKg < -0.001) {
        findings += AuditFinding(
          id = "inv_neg_${m.id}",
          severity = "ERROR",
          recordType = "MATERIAL",
          recordId = m.id,
          dateEpoch = m.updatedAt,
          title = "Negative material stock · ${m.name}",
          reasons = listOf("Current stock is ${SarimFormat.formatKg(m.stockKg)}"),
          note = "Reset stock quantity to 0 or record the missing purchase.",
          suggestedFieldLabel = "Stock (kg)",
          currentFieldValue = "0",
          fixKind = AuditFixKind.NUMBER,
          fieldKey = "stockKg",
          code = "inv_negative_qty",
          impact = m.stockKg * m.avgCostPerKg,
        )
      } else if (m.stockKg <= 0.001) {
        findings += AuditFinding(
          id = "oos_mat_${m.id}",
          severity = "WARNING",
          recordType = "MATERIAL",
          recordId = m.id,
          dateEpoch = m.updatedAt,
          title = "Out of stock material · ${m.name}",
          reasons = listOf("Current stock is ${SarimFormat.formatKg(m.stockKg)}"),
          note = "Enter restocked quantity in kg (> 0).",
          suggestedFieldLabel = "Stock (kg)",
          currentFieldValue = "",
          fixKind = AuditFixKind.NUMBER,
          fieldKey = "stockKg",
          code = "oos_mat",
        )
      }
      if (m.stockKg > 0.001 && m.avgCostPerKg <= 0.0) {
        findings += AuditFinding(
          id = "inv_bad_cost_${m.id}",
          severity = "WARNING",
          recordType = "MATERIAL",
          recordId = m.id,
          dateEpoch = m.updatedAt,
          title = "Material with no cost · ${m.name}",
          reasons = listOf("${SarimFormat.formatKg(m.stockKg)} on hand has Rs 0 avg cost/kg"),
          note = "Enter a positive cost per kg (> 0) so formula batch costing works.",
          suggestedFieldLabel = "Avg Cost / kg (Rs)",
          currentFieldValue = "",
          fixKind = AuditFixKind.NUMBER,
          fieldKey = "avgCostPerKg",
          code = "inv_bad_cost",
        )
      }
    }

    findings.sortWith(
      compareBy<AuditFinding> { if (it.severity == "ERROR") 0 else 1 }
        .thenByDescending { abs(it.impact) }
        .thenByDescending { it.dateEpoch }
    )

    val auditByCheck = findings
      .filter { it.code.isNotBlank() }
      .groupBy { it.code }
      .map { (code, group) ->
        IssueGroupCount(
          code = code,
          label = issueCodeLabel(code),
          count = group.size,
          severity = if (group.any { it.severity == "ERROR" }) "ERROR" else "WARNING",
        )
      }
      .sortedWith(compareBy<IssueGroupCount> { if (it.severity == "ERROR") 0 else 1 }.thenByDescending { it.count })

    val auditScannedCount = activeSales.size + activeProd.size + activePay.size + standaloneExpenses.size + activeMats.size

    // Profit / Loss breakdown for Checks panel (port of modules/overview-data.js & profitCheckHtml)
    val auditRangeSales = rangeSales.filter { !isLedgerSaleRow(it) && !it.isRepSale }
    val losingSales = auditRangeSales.filter { it.profit < -0.01 }
    val gainingSales = auditRangeSales.filter { it.profit >= -0.01 }
    val auditTotalQtyKg = auditRangeSales.sumOf { it.quantityKg }
    val auditTotalVal = auditRangeSales.sumOf { it.totalValue }
    val auditTotalCost = auditRangeSales.sumOf { it.totalCost }
    val auditAvgPricePerKg = if (auditTotalQtyKg > 0.001) auditTotalVal / auditTotalQtyKg else 0.0
    val auditAvgCostPerKg = if (auditTotalQtyKg > 0.001) auditTotalCost / auditTotalQtyKg else 0.0
    val prodValueTotal = rangeProd.sumOf { it.totalValue }
    val prodCostTotal = rangeProd.sumOf { it.totalFormulaCost }
    val prodProfitTotal = rangeProd.sumOf { it.totalProfit }
    val prodMarginPct = if (prodValueTotal > 0.01) (prodProfitTotal / prodValueTotal) * 100.0 else 0.0

    val lossByCustomer = losingSales
      .groupBy { it.customerName.ifBlank { "Customer" } }
      .map { (custName, list) ->
        RankedBarItem(
          label = custName,
          value = list.sumOf { abs(it.profit) },
          secondaryText = "${SarimFormat.formatRs(list.sumOf { abs(it.profit) })} · ${list.size} sale${if (list.size == 1) "" else "s"}",
          id = list.firstOrNull { it.customerId.isNotBlank() }?.customerId.orEmpty(),
        )
      }
      .sortedByDescending { it.value }
      .take(6)

    val lossByStore = losingSales
      .groupBy { it.storeName.ifBlank { it.storeKey } }
      .map { (storeLabel, list) ->
        RankedBarItem(
          label = storeLabel,
          value = list.sumOf { abs(it.profit) },
          secondaryText = "${SarimFormat.formatRs(list.sumOf { abs(it.profit) })} · ${list.size} sale${if (list.size == 1) "" else "s"}",
        )
      }
      .sortedByDescending { it.value }
      .take(6)

    val worstSales = losingSales
      .sortedBy { it.profit }
      .take(8)
      .map { s ->
        ProfitWorstSale(
          saleId = s.id,
          customerName = s.customerName.ifBlank { "Customer" },
          storeName = s.storeName.ifBlank { s.storeKey },
          dateEpoch = s.dateEpoch,
          quantityKg = s.quantityKg,
          pricePerKg = s.pricePerKg,
          costPerKg = if (s.quantityKg > 0.001) s.totalCost / s.quantityKg else 0.0,
          lossAmount = abs(s.profit),
          isRepSale = s.isRepSale,
        )
      }

    val profitAudit = ProfitAuditSummary(
      totalSalesCount = auditRangeSales.size,
      netProfit = netProfit,
      salesProfit = salesProfit,
      prodValue = prodValueTotal,
      prodCost = prodCostTotal,
      prodProfit = prodProfitTotal,
      prodMarginPct = prodMarginPct,
      losingCount = losingSales.size,
      losingSum = losingSales.sumOf { abs(it.profit) },
      gainingCount = gainingSales.size,
      gainingSum = gainingSales.sumOf { it.profit.coerceAtLeast(0.0) },
      totalQtyKg = auditTotalQtyKg,
      avgPricePerKg = auditAvgPricePerKg,
      avgCostPerKg = auditAvgCostPerKg,
      monthlyLabels = monthLabels,
      monthlyProfits = monthlyRows.map { it.salesProfit },
      lossByCustomer = lossByCustomer,
      lossByStore = lossByStore,
      worstSales = worstSales,
    )

    val ledgerInAll = liveLedger.filter { it.type == "IN" }.sumOf { it.amount }
    val ledgerOutAll = liveLedger.filter { it.type == "OUT" }.sumOf { it.amount }
    // Receivables come from the sales ledger (web calculateNetCash), not stored customer balances.
    val webCredits = com.example.data.repository.SarimLinkEngine.computeOutstandingCredits(
      sales = liveSales,
      settlements = emptyList(),
    )
    val liveLots = purchases.filter { !it.isDeleted }
    val matIdsWithLots = liveLots.mapTo(hashSetOf()) { it.materialId }
    val inventoryDocs = SarimLinkEngine.inventoryDocs(liveMaterials, liveLots)
    // One source of truth with the Unified Records rows / PDF: the tiles are the sum of the very same live
    // per-entity balances (opening + invoices + payments), so rows always add up to the tiles.
    val rowBalances = SarimLinkEngine.withLiveEntityBalances(liveEntities, liveMaterials, liveLots, livePayments)
    val rowSupplierIds = SarimLinkEngine.supplierIdSet(liveEntities, liveMaterials, liveLots, livePayments)
    val unlinkedSupplierPayables = webSupplierPayableParts(inventoryDocs, livePayments, matIdsWithLots).second
    val (supPay, entPay, entRec) = unifiedTileTotals(rowBalances, rowSupplierIds, unlinkedSupplierPayables)
    // Web computeUnitPools: available = max(0, produced - consumed) per formula, from factory batches
    // and production rows, instead of a stored per-formula counter.
    val producedUnits = liveBatches.filter { it.unitsProduced > 0.0 && it.formulaId.isNotBlank() }
      .groupBy { it.formulaId }.mapValues { (_, l) -> l.sumOf { it.unitsProduced } }
    val consumedUnits = liveProduction.filter { !it.isReturn && it.formulaId.isNotBlank() && it.formulaUnitsUsed > 0.0 }
      .groupBy { it.formulaId }.mapValues { (_, l) -> l.sumOf { it.formulaUnitsUsed } }
    val formulaUnitInv = liveFormulas.sumOf { f ->
      val unitCost = formulaSummaries[f.id]?.totalCostPerUnit ?: 0.0
      val available = ((producedUnits[f.id] ?: 0.0) - (consumedUnits[f.id] ?: 0.0)).coerceAtLeast(0.0)
      available * unitCost
    }

    return BusinessSnapshot(
      formulaSummaries = formulaSummaries,
      storeMetrics = storeMetricsMap,
      repsList = reps,
      netProfit = netProfit,
      salesTotal = salesTotal,
      salesCount = revenueRows.size,
      producedKg = producedKg,
      returnsKg = returnsKg,
      remainingKg = totalRemaining,
      cashIn = cashIn,
      cashOut = cashOut,
      expensesTotal = expensesTotal,
      owedToYou = owedToYou,
      unpaidSalesCount = unpaidCount,
      totalStockValue = totalStockVal,
      outOfStockCount = outOfStockCount,
      todayProducedKg = todayProdKg,
      todaySalesValue = todaySalesVal,
      todayCashIn = todayIn,
      todayCashOut = todayOut,
      auditFindings = findings,
      monthlyRows = monthlyRows,
      owedAgingUpTo30 = upTo30,
      owedAging31To60 = d31To60,
      owedAgingOver60 = over60,
      cashInHandBalance = ledgerInAll - ledgerOutAll,
      rawInventoryValue = totalStockVal,
      formulaUnitsInventoryValue = formulaUnitInv,
      directReceivables = webCredits.salesTabCredits,
      repReceivables = com.example.data.repository.SarimLinkEngine.computeOutstandingCredits(sales = emptyList(), settlements = liveSettlements).calculatorCredits,
      supplierPayables = supPay,
      entityPayables = entPay,
      entityReceivables = entRec,
      recentActivity = recentActivity,
      salesByStore = salesByStore,
      salesByCustomerTrend = salesByCustomerTrend,
      salesByStoreTrend = salesByStoreTrend,
      customerOldestDays = oldestDaysMap,
      prodByFormula = prodByFormula,
      prodByFormulaTrend = prodByFormulaTrend,
      prodByStoreTrend = prodByStoreTrend,
      factoryOutputByMonth = factoryOutputByMonth,
      factoryOutputByFormula = factoryOutputByFormula,
      formulaLinkedMap = formulaLinkedMap,
      profitAudit = profitAudit,
      auditByCheck = auditByCheck,
      auditScannedCount = auditScannedCount,
      prodValueTotal = ovProdValue,
      prodCostTotal = ovProdCost,
      rangeInKg = rangeInKg,
      rangeSoldKg = rangeSoldKg,
      stockItemsCount = stockItemsCount,
      owedOldestDays = owedOldestDays,
      owedCustomers = owedCustomers,
      topCustomers = topCustomers,
      soldByCustomerKg = soldByCustomerKg,
      rangeCashSalesTotal = rangeCashSalesTotal,
      rangeCreditSalesTotal = rangeCreditSalesTotal,
      prodByStore = prodByStore,
      prodFormulaMoves = prodFormulaMoves,
      prodStoreMoves = prodStoreMoves,
      expensesByCategory = expensesByCategory,
      stockByValue = stockByValue,
    )
  }

  private fun issueCodeLabel(code: String): String = when (code) {
    "duplicate_id" -> "Same record ID used twice"
    "duplicate_record" -> "Identical sales entered twice"
    "bad_date" -> "Missing or invalid date"
    "future_date" -> "Dated in the future"
    "sale_bad_qty" -> "Sale with <= 0 kg"
    "sale_negative_value" -> "Sale with negative value"
    "sale_total_mismatch" -> "Sale total mismatches billed rate"
    "sale_profit_mismatch" -> "Sale profit mismatch"
    "sale_no_cost" -> "Sale with Rs 0 cost"
    "sale_loss" -> "Sale at a loss"
    "sale_cash_unreceived" -> "Cash sale not marked received"
    "col_unapplied" -> "Collection cash unapplied"
    "link_orphan" -> "Deleted collection link"
    "txn_bad_type" -> "Invalid payment type"
    "exp_bad_amount" -> "Expense with <= 0 amount"
    "txn_bad_amount" -> "Negative payment amount"
    "txn_missing_entity" -> "Orphan payment account"
    "prod_bad_net" -> "Production <= 0 kg"
    "prod_no_formula" -> "Production without formula"
    "prod_profit_mismatch" -> "Production profit mismatch"
    "inv_negative_qty" -> "Material negative stock"
    "oos_mat" -> "Out-of-stock material"
    "inv_bad_cost" -> "Material with Rs 0 cost"
    else -> code.replace('_', ' ')
  }
}
