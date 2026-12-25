package com.example.data.ai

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
import com.example.data.local.RawMaterialEntity
import com.example.data.local.RawMaterialPurchaseEntity
import com.example.data.local.SaleTransactionEntity
import com.example.data.local.StockTransferEntity
import com.example.data.repository.SarimLinkEngine
import com.example.data.repository.summary.SarimStockCheck
import com.example.util.format.SarimFormat
import kotlin.math.abs
import kotlin.math.max

/** What the audit needs from the sync queue (metadata only, so large payloads are never loaded). */
data class OutboxStat(val attempts: Int, val createdAt: Long)

/** Every table the audit reads. Rows marked deleted are ignored, so callers can pass the raw tables. */
data class AuditInput(
  val customers: List<CustomerEntity> = emptyList(),
  val sales: List<SaleTransactionEntity> = emptyList(),
  val settlements: List<CalculatorSettlementEntity> = emptyList(),
  val paymentEntities: List<PaymentEntityRecord> = emptyList(),
  val paymentTransactions: List<PaymentTransactionEntity> = emptyList(),
  val paymentTransfers: List<PaymentTransferEntity> = emptyList(),
  val expenses: List<ExpenseRecordEntity> = emptyList(),
  val rawMaterials: List<RawMaterialEntity> = emptyList(),
  val purchases: List<RawMaterialPurchaseEntity> = emptyList(),
  val batches: List<FactoryBatchEntity> = emptyList(),
  val production: List<ProductionEntryEntity> = emptyList(),
  val stockTransfers: List<StockTransferEntity> = emptyList(),
  val dailyLedger: List<DailyLedgerEntity> = emptyList(),
  val outbox: List<OutboxStat> = emptyList(),
)

enum class AuditCode {
  DUPLICATE_CUSTOMER,
  STALE_CUSTOMER_TOTALS,
  ORPHAN_SALE,
  SALE_TOTAL_MISMATCH,
  OVERPAID_CREDIT,
  CREDIT_WITHOUT_DATE,
  DUPLICATE_SALE,
  BAD_SALE_AMOUNT,
  COLLECTION_OVER_ALLOCATED,
  COLLECTION_MISSING_SALE,
  FUTURE_DATED,
  FUTURE_DATED_PAYMENT,
  FUTURE_DATED_EXPENSE,
  ORPHAN_PAYMENT,
  BROKEN_PAYMENT_TRANSFER,
  SUPPLIER_LINK_GAPS,
  DUPLICATE_PAYMENT,
  BAD_PAYMENT_AMOUNT,
  BAD_EXPENSE,
  DUPLICATE_EXPENSE,
  BATCH_COST_MISMATCH,
  BATCH_NO_OUTPUT,
  PRODUCTION_WEIGHT_MISMATCH,
  PRODUCTION_NO_OUTPUT,
  NEGATIVE_MATERIAL,
  STOCK_SOLD_OVER,
  DAILY_LEDGER_BAD,
  SYNC_STUCK,
  SYNC_BACKLOG,
}

/** A repair the app already knows how to run safely. NONE means the fix is manual (see [AuditFinding.fix]). */
enum class AuditAutoFix { NONE, REBUILD_BALANCES, REPAIR_LINKS, FILL_PAYMENT_DATES }

/**
 * True for problems the Overview "Data check" already lists record by record (with its own fix dialog), so
 * the merged Checks panel does not show them twice. They still count toward the score and the alerts.
 */
val AuditCode.coveredByLedgerChecks: Boolean
  get() = when (this) {
    AuditCode.SALE_TOTAL_MISMATCH, AuditCode.BAD_SALE_AMOUNT, AuditCode.DUPLICATE_SALE,
    AuditCode.FUTURE_DATED, AuditCode.FUTURE_DATED_PAYMENT, AuditCode.FUTURE_DATED_EXPENSE,
    AuditCode.BAD_PAYMENT_AMOUNT, AuditCode.ORPHAN_PAYMENT, AuditCode.BAD_EXPENSE, AuditCode.DUPLICATE_EXPENSE,
    AuditCode.PRODUCTION_NO_OUTPUT, AuditCode.NEGATIVE_MATERIAL -> true
    else -> false
  }

val AuditCode.autoFix: AuditAutoFix
  get() = when (this) {
    AuditCode.STALE_CUSTOMER_TOTALS -> AuditAutoFix.REBUILD_BALANCES
    AuditCode.COLLECTION_OVER_ALLOCATED, AuditCode.COLLECTION_MISSING_SALE -> AuditAutoFix.REPAIR_LINKS
    else -> AuditAutoFix.NONE
  }

data class AuditFinding(
  val code: AuditCode,
  val area: AlertArea,
  /** HIGH = error (numbers are wrong), MEDIUM = warning (probably wrong), LOW = worth a look. */
  val severity: InsightSeverity,
  val title: String,
  val detail: String,
  /** How many records are affected. */
  val count: Int,
  /** A few affected record ids, for support and for tapping through. */
  val sampleIds: List<String>,
  val fix: String,
  val customerId: String? = null,
  /** Set when only some findings of this code can be repaired automatically (see [autoFix]). */
  val autoFixOverride: AuditAutoFix? = null,
) {
  val key: String get() = "audit|${code.name}"
  val autoFix: AuditAutoFix get() = autoFixOverride ?: code.autoFix
}

data class AuditReport(
  val findings: List<AuditFinding>,
  val recordsChecked: Int,
  /** 0..100. Each distinct problem costs points by severity (not by record count), so one bad import cannot zero it. */
  val score: Int,
  val ranAtMillis: Long,
) {
  val errors: Int get() = findings.count { it.severity == InsightSeverity.HIGH }
  /** Findings the Overview ledger checks do not already list; shown in the merged Checks panel. */
  val additional: List<AuditFinding> get() = findings.filterNot { it.code.coveredByLedgerChecks }
  val warnings: Int get() = findings.count { it.severity == InsightSeverity.MEDIUM }
  val notes: Int get() = findings.count { it.severity == InsightSeverity.LOW }

  val summary: String
    get() = when {
      findings.isEmpty() -> "Data health $score/100 · no problems found in $recordsChecked records"
      else -> "Data health $score/100 · " + listOfNotNull(
        errors.takeIf { it > 0 }?.let { "$it error${if (it == 1) "" else "s"}" },
        warnings.takeIf { it > 0 }?.let { "$it warning${if (it == 1) "" else "s"}" },
        notes.takeIf { it > 0 }?.let { "$it to review" },
      ).joinToString(", ") + " · $recordsChecked records checked"
    }

  fun toAlerts(): List<AppAlert> = findings.map { f ->
    AppAlert(
      key = f.key,
      area = f.area,
      severity = f.severity,
      title = f.title,
      detail = f.detail + " " + f.fix,
      priority = priorityOf(f),
      isAudit = true,
      customerId = f.customerId,
      fix = f.fix,
    )
  }

  private fun priorityOf(f: AuditFinding): Double {
    val w = when (f.severity) {
      InsightSeverity.HIGH -> 3.0
      InsightSeverity.MEDIUM -> 2.0
      InsightSeverity.LOW -> 1.0
    }
    return w * 10.0 + kotlin.math.min(f.count, 50) / 10.0
  }
}

/**
 * Deterministic integrity checks over the whole local database. It never changes data: it reports what looks wrong,
 * why it matters and what to do. Where the app already has a rule (live balances, stock snapshot, supplier links)
 * the audit calls that same code so the two can never disagree.
 */
object DataAuditEngine {

  private const val DAY = BuyerInsightEngine.MS_PER_DAY

  fun audit(
    input: AuditInput,
    nowMillis: Long,
    zoneOffsetMillis: Long = BuyerInsightEngine.localOffsetMillis(nowMillis),
  ): AuditReport {
    val out = mutableListOf<AuditFinding>()
    val customers = input.customers.filter { !it.isDeleted }
    val sales = input.sales.filter { !it.isDeleted }
    val entities = input.paymentEntities.filter { !it.isDeleted }
    val payments = input.paymentTransactions.filter { !it.isDeleted }
    val expenses = input.expenses.filter { !it.isDeleted }
    val batches = input.batches.filter { !it.isDeleted }
    val production = input.production.filter { !it.isDeleted }

    salesChecks(input, customers, sales, out, nowMillis, zoneOffsetMillis)
    paymentChecks(input, entities, payments, out, nowMillis, zoneOffsetMillis)
    expenseChecks(expenses, out, nowMillis, zoneOffsetMillis)
    factoryChecks(batches, input.rawMaterials.filter { !it.isDeleted }, input.purchases.filter { !it.isDeleted }, out)
    productionChecks(production, sales, input, out, nowMillis)
    dailyLedgerChecks(input.dailyLedger.filter { !it.isDeleted }, out)
    syncChecks(input.outbox, out, nowMillis)

    val checked = customers.size + sales.size + entities.size + payments.size + expenses.size + batches.size +
      production.size + input.rawMaterials.count { !it.isDeleted } + input.purchases.count { !it.isDeleted } +
      input.stockTransfers.count { !it.isDeleted } + input.paymentTransfers.count { !it.isDeleted } +
      input.dailyLedger.count { !it.isDeleted }

    val sorted = out.sortedWith(compareByDescending<AuditFinding> { it.severity.ordinal }.thenByDescending { it.count })
    val penalty = sorted.fold(0) { acc, f ->
      acc + when (f.severity) {
        InsightSeverity.HIGH -> 12
        InsightSeverity.MEDIUM -> 4
        InsightSeverity.LOW -> 1
      }
    }
    return AuditReport(sorted, checked, (100 - penalty).coerceIn(0, 100), nowMillis)
  }

  // ------------------------------------------------------------------ sales & customers

  private fun salesChecks(
    input: AuditInput,
    customers: List<CustomerEntity>,
    sales: List<SaleTransactionEntity>,
    out: MutableList<AuditFinding>,
    now: Long,
    off: Long,
  ) {
    // Balances are matched by name, so two customers with one name share one ledger.
    val dup = customers.groupBy { SarimLinkEngine.liveKey(it.name, it.isRepCustomer) }.filter { it.value.size > 1 }
    if (dup.isNotEmpty()) {
      out += finding(
        AuditCode.DUPLICATE_CUSTOMER, AlertArea.DATA, InsightSeverity.MEDIUM,
        "${plural(dup.size, "customer name")} used twice",
        "Balances are matched by name, so duplicates share one ledger: ${dup.values.take(3).joinToString { it.first().name }}.",
        dup.values.flatten().map { it.id },
        "Rename or merge the duplicate customers.",
      )
    }

    // Stored totals that no longer match the rows. Screens show the live figure; this flags rows that would sync stale.
    if (input.sales.isNotEmpty()) {
      val healed = SarimLinkEngine.withLiveDebt(customers, input.sales, input.settlements)
      // Only the owed balance is judged: it is what the "Recalculate customer balances" repair rewrites, and what
      // matters for money. Stored quantity / sale / received totals are display caches that the screens recompute.
      val stale = customers.zip(healed).filter { (a, b) -> abs(a.currentCredit - b.currentCredit) > 1.0 }
      if (stale.isNotEmpty()) {
        val worst = stale.maxByOrNull { (a, b) -> abs(a.currentCredit - b.currentCredit) }!!
        val big = stale.any { (a, b) -> abs(a.currentCredit - b.currentCredit) >= 100.0 }
        out += finding(
          AuditCode.STALE_CUSTOMER_TOTALS, AlertArea.RECEIVABLES, if (big) InsightSeverity.MEDIUM else InsightSeverity.LOW,
          "${plural(stale.size, "customer")} with an out-of-date stored balance",
          "For example ${worst.first.name}: stored balance ${SarimFormat.formatRs(worst.first.currentCredit)}, " +
            "live ${SarimFormat.formatRs(worst.second.currentCredit)}. Screens already show the live figure.",
          stale.map { it.first.id },
          "Tap Recalculate customer balances to refresh the stored balances.",
          customerId = worst.first.id,
        )
      }
    }

    val liveIds = customers.map { it.id }.toSet()
    val liveKeys = customers.map { SarimLinkEngine.liveKey(it.name, it.isRepCustomer) }.toSet()
    val orphans = sales.filter {
      // Rep return and rep transfer rows are named after the rep, who is not a customer.
      !it.isMerged && !it.isRepReturn && !it.isRepTransfer && it.customerName.isNotBlank() && it.customerId !in liveIds &&
        SarimLinkEngine.liveKey(it.customerName, it.isRepSale) !in liveKeys
    }
    if (orphans.isNotEmpty()) {
      out += finding(
        AuditCode.ORPHAN_SALE, AlertArea.SALES, InsightSeverity.MEDIUM,
        "${plural(orphans.size, "ledger row")} for customers that no longer exist",
        "Their money still counts in totals but belongs to no customer page: ${orphans.map { it.customerName }.distinct().take(3).joinToString()}.",
        orphans.map { it.id },
        "Restore the customer from the recycle bin or correct the rows.",
      )
    }

    val mismatch = sales.filter {
      it.mode == "SALE" && !it.isMerged && !it.isRepReturn && !it.isRepTransfer && it.quantityKg > 0.0 && it.pricePerKg > 0.0 &&
        abs(it.quantityKg * it.pricePerKg - it.totalValue) > max(1.0, 0.005 * it.totalValue)
    }
    if (mismatch.isNotEmpty()) {
      val s = mismatch.first()
      out += finding(
        AuditCode.SALE_TOTAL_MISMATCH, AlertArea.SALES, InsightSeverity.MEDIUM,
        "${plural(mismatch.size, "sale")} where quantity x rate is not the total",
        "For example ${s.customerName}: ${SarimFormat.formatKg(s.quantityKg)} x ${SarimFormat.formatRs(s.pricePerKg)} " +
          "is ${SarimFormat.formatRs(s.quantityKg * s.pricePerKg)} but the total says ${SarimFormat.formatRs(s.totalValue)}.",
        mismatch.map { it.id },
        "Open each sale and save it again so the total is recalculated.",
        customerId = s.customerId,
      )
    }

    val overpaid = sales.filter { it.mode == "SALE" && it.partialPaymentReceived > it.totalValue + 1.0 }
    if (overpaid.isNotEmpty()) {
      out += finding(
        AuditCode.OVERPAID_CREDIT, AlertArea.RECEIVABLES, InsightSeverity.HIGH,
        "${plural(overpaid.size, "credit sale")} paid more than its total",
        "Part-payments recorded exceed the sale value, which understates what customers owe.",
        overpaid.map { it.id },
        "Correct the part-payment on each sale.",
        customerId = overpaid.first().customerId,
      )
    }

    val undated = sales.filter { it.mode == "SALE" && it.paymentType == "CREDIT" && it.creditReceived && it.creditReceivedDate.isNullOrBlank() }
    if (undated.isNotEmpty()) {
      // A date can be filled in safely only when the sale was settled by a Calculator settlement that has a date.
      val calcDates = input.settlements.filter { !it.isDeleted && it.dateStr.isNotBlank() }.associate { it.id to it.dateStr }
      val fillable = undated.count { it.usedInCalcId?.let(calcDates::containsKey) == true }
      out += finding(
        AuditCode.CREDIT_WITHOUT_DATE, AlertArea.RECEIVABLES, InsightSeverity.LOW,
        "${plural(undated.size, "settled credit sale")} without a payment date",
        "These are marked paid but the day the money came in was not saved, so the app cannot learn how long each customer takes to pay. " +
          "It does not change any balance." + if (fillable > 0) " $fillable can be dated from their Calculator settlement." else "",
        undated.map { it.id },
        if (fillable > 0) "Tap Fill payment dates for the ones with a settlement; edit the rest and add the day they paid." else "Edit the sale and add the day it was paid.",
        autoFix = if (fillable > 0) AuditAutoFix.FILL_PAYMENT_DATES else null,
      )
    }

    val dupSales = sales.filter { it.mode == "SALE" || it.mode == "COLLECTION" }
      .groupBy { listOf(it.customerId, it.mode, floorDay(it.dateEpoch + off), it.quantityKg, it.pricePerKg, it.totalValue) }
      .values.filter { g -> g.size > 1 && (g.maxOf { it.createdAt } - g.minOf { it.createdAt }) < 10 * 60_000L }
    if (dupSales.isNotEmpty()) {
      val g = dupSales.first()
      out += finding(
        AuditCode.DUPLICATE_SALE, AlertArea.SALES, InsightSeverity.MEDIUM,
        "${plural(dupSales.size, "possible double entry", "possible double entries")} in sales",
        "For example ${g.first().customerName} has ${g.size} identical ${g.first().mode.lowercase()} rows saved within minutes of each other.",
        dupSales.flatten().map { it.id },
        "Check each pair; delete the extra row if it was saved twice.",
        customerId = g.first().customerId,
      )
    }

    val badAmount = sales.filter {
      !it.isMerged && (
        it.totalValue < 0.0 || it.quantityKg < 0.0 || it.pricePerKg < 0.0 ||
          (it.mode == "SALE" && !it.isRepReturn && !it.isRepTransfer && it.quantityKg <= 0.0 && it.totalValue <= 0.0) ||
          (it.mode == "COLLECTION" && it.totalValue <= 0.0 && it.collectedAmount <= 0.0 && it.amountReceived <= 0.0)
        )
    }
    if (badAmount.isNotEmpty()) {
      out += finding(
        AuditCode.BAD_SALE_AMOUNT, AlertArea.SALES, InsightSeverity.HIGH,
        "${plural(badAmount.size, "ledger row")} with a zero or negative amount",
        "Empty or negative sales and collections distort balances and reports.",
        badAmount.map { it.id },
        "Edit or delete these rows.",
        customerId = badAmount.first().customerId,
      )
    }

    // Collections: what is allocated to sales must not exceed what was collected, and must point at real sales.
    val saleIds = input.sales.filter { !it.isDeleted }.map { it.id }.toSet()
    val overAlloc = mutableListOf<SaleTransactionEntity>()
    val missingTarget = mutableListOf<SaleTransactionEntity>()
    sales.filter { it.mode == "COLLECTION" || it.isCollection }.forEach { c ->
      val allocs = runCatching { JsonCodecs.decodeAllocations(c.allocationsJson) }.getOrDefault(emptyList())
      if (allocs.isEmpty()) return@forEach
      val cash = when {
        c.collectedAmount > 0.0 -> c.collectedAmount
        c.amountReceived > 0.0 -> c.amountReceived
        else -> c.totalValue
      }
      if (allocs.sumOf { it.amount } > cash + c.expiredValue + c.expiredAllocated + 1.0) overAlloc += c
      if (allocs.any { it.saleId.isNotBlank() && it.saleId !in saleIds }) missingTarget += c
    }
    if (overAlloc.isNotEmpty()) {
      out += finding(
        AuditCode.COLLECTION_OVER_ALLOCATED, AlertArea.COLLECTIONS, InsightSeverity.HIGH,
        "${plural(overAlloc.size, "collection")} allocated more than was collected",
        "More credit was marked as paid than the cash received, so balances are understated.",
        overAlloc.map { it.id },
        "Open the collection and fix the allocation.",
        customerId = overAlloc.first().customerId,
      )
    }
    if (missingTarget.isNotEmpty()) {
      out += finding(
        AuditCode.COLLECTION_MISSING_SALE, AlertArea.COLLECTIONS, InsightSeverity.MEDIUM,
        "${plural(missingTarget.size, "collection")} pointing at sales that no longer exist",
        "The cash is recorded but the sale it paid off was deleted or never synced.",
        missingTarget.map { it.id },
        "Re-allocate the collection to a current sale.",
        customerId = missingTarget.first().customerId,
      )
    }

    val horizon = now + 2 * DAY
    val future = sales.filter { it.dateEpoch > horizon }
    if (future.isNotEmpty()) {
      out += finding(
        AuditCode.FUTURE_DATED, AlertArea.DATA, InsightSeverity.MEDIUM,
        "${plural(future.size, "ledger row")} dated in the future",
        "Future dates usually mean a mistyped day or a wrong phone clock, and they hide from today's reports.",
        future.map { it.id },
        "Correct the date.",
        customerId = future.first().customerId,
      )
    }
  }

  // ------------------------------------------------------------------ payments

  private fun paymentChecks(
    input: AuditInput,
    entities: List<PaymentEntityRecord>,
    payments: List<PaymentTransactionEntity>,
    out: MutableList<AuditFinding>,
    now: Long,
    off: Long,
  ) {
    val entityIds = entities.map { it.id }.toSet()
    val orphanTx = payments.filter { !it.entityId.isNullOrBlank() && it.entityId !in entityIds }
    if (orphanTx.isNotEmpty()) {
      out += finding(
        AuditCode.ORPHAN_PAYMENT, AlertArea.PAYMENTS, InsightSeverity.MEDIUM,
        "${plural(orphanTx.size, "payment")} for a supplier or party that no longer exists",
        "These amounts count in totals but show on no party statement.",
        orphanTx.map { it.id },
        "Restore the party from the recycle bin or re-assign the payments.",
      )
    }

    val byId = payments.associateBy { it.id }
    // A transfer is one PaymentTransferEntity (single-document sync); it no longer owns two payment rows. Only
    // legacy transfers still have out/in rows, and those must agree. Without rows, both parties must still exist.
    val brokenTransfers = input.paymentTransfers.filter { !it.isDeleted }.filter { t ->
      val o = byId[t.outDocId]
      val i = byId[t.inDocId]
      val legacyPairBroken = (o != null || i != null) &&
        (o == null || i == null || abs(o.amount - t.amount) > 0.01 || abs(i.amount - t.amount) > 0.01)
      val invalid = !t.amount.isFinite() || t.amount <= 0.0 || t.fromEntityId == t.toEntityId
      val missingParty = o == null && i == null && (t.fromEntityId !in entityIds || t.toEntityId !in entityIds)
      legacyPairBroken || invalid || missingParty
    }
    if (brokenTransfers.isNotEmpty()) {
      out += finding(
        AuditCode.BROKEN_PAYMENT_TRANSFER, AlertArea.PAYMENTS, InsightSeverity.HIGH,
        "${plural(brokenTransfers.size, "payment transfer")} missing a side or with unequal amounts",
        "A transfer must debit one party and credit another by the same amount; otherwise both balances are wrong.",
        brokenTransfers.map { it.id },
        "Open the transfer and save it again, or delete and re-enter it.",
      )
    }

    val gaps = runCatching {
      SarimLinkEngine.supplierEntityGaps(input.rawMaterials.filter { !it.isDeleted }, input.purchases.filter { !it.isDeleted }, entities)
    }.getOrDefault(emptySet())
    if (gaps.isNotEmpty()) {
      out += finding(
        AuditCode.SUPPLIER_LINK_GAPS, AlertArea.PAYMENTS, InsightSeverity.MEDIUM,
        "${plural(gaps.size, "supplier link")} to repair",
        "Some materials or purchase lots name a supplier that has no matching payee, so their payables are not tracked.",
        gaps.toList(),
        "Run the supplier repair from Payments.",
      )
    }

    val dupPay = payments.filter { it.type != "EXPENSE" && !it.isMerged }
      .groupBy { listOf(it.entityId, it.type, floorDay(it.dateEpoch + off), it.amount) }
      .values.filter { g -> g.size > 1 && (g.maxOf { it.createdAt } - g.minOf { it.createdAt }) < 10 * 60_000L }
    if (dupPay.isNotEmpty()) {
      out += finding(
        AuditCode.DUPLICATE_PAYMENT, AlertArea.PAYMENTS, InsightSeverity.MEDIUM,
        plural(dupPay.size, "possible double payment entry", "possible double payment entries"),
        "Identical payments for the same party were saved within minutes of each other.",
        dupPay.flatten().map { it.id },
        "Check each pair and delete the extra one if it was saved twice.",
      )
    }

    val bad = payments.filter { it.amount <= 0.0 && !it.isMerged }
    if (bad.isNotEmpty()) {
      out += finding(
        AuditCode.BAD_PAYMENT_AMOUNT, AlertArea.PAYMENTS, InsightSeverity.HIGH,
        "${plural(bad.size, "payment")} with a zero or negative amount",
        "These rows change no balance but clutter statements and reports.",
        bad.map { it.id },
        "Edit or delete them.",
      )
    }

    val future = payments.filter { it.dateEpoch > now + 2 * DAY }
    if (future.isNotEmpty()) {
      out += finding(
        AuditCode.FUTURE_DATED_PAYMENT, AlertArea.DATA, InsightSeverity.MEDIUM,
        "${plural(future.size, "payment")} dated in the future",
        "Check the date or the phone clock.",
        future.map { it.id },
        "Correct the date.",
      )
    }
  }

  private fun expenseChecks(expenses: List<ExpenseRecordEntity>, out: MutableList<AuditFinding>, now: Long, off: Long) {
    val bad = expenses.filter { it.amount <= 0.0 && !it.isMerged }
    if (bad.isNotEmpty()) {
      out += finding(
        AuditCode.BAD_EXPENSE, AlertArea.EXPENSES, InsightSeverity.MEDIUM,
        "${plural(bad.size, "expense")} with a zero or negative amount",
        "They add nothing to the totals but show in reports.",
        bad.map { it.id },
        "Edit or delete them.",
      )
    }
    val dup = expenses.filter { !it.isMerged }
      .groupBy { listOf(it.name.trim().lowercase(), floorDay(it.dateEpoch + off), it.amount) }
      .values.filter { g -> g.size > 1 && (g.maxOf { it.createdAt } - g.minOf { it.createdAt }) < 10 * 60_000L }
    if (dup.isNotEmpty()) {
      out += finding(
        AuditCode.DUPLICATE_EXPENSE, AlertArea.EXPENSES, InsightSeverity.MEDIUM,
        plural(dup.size, "possible double expense entry", "possible double expense entries"),
        "For example ${dup.first().first().name} was saved ${dup.first().size} times with the same amount.",
        dup.flatten().map { it.id },
        "Delete the extra entry if it was saved twice.",
      )
    }
    val future = expenses.count { it.dateEpoch > now + 2 * DAY }
    if (future > 0) {
      out += finding(
        AuditCode.FUTURE_DATED_EXPENSE, AlertArea.DATA, InsightSeverity.LOW,
        "${plural(future, "expense")} dated in the future",
        "Check the date or the phone clock.",
        emptyList(),
        "Correct the date.",
      )
    }
  }

  // ------------------------------------------------------------------ factory & stock

  private fun factoryChecks(
    batches: List<FactoryBatchEntity>,
    materials: List<RawMaterialEntity>,
    purchases: List<RawMaterialPurchaseEntity>,
    out: MutableList<AuditFinding>,
  ) {
    val noOutput = batches.filter { it.outputKg <= 0.0 }
    if (noOutput.isNotEmpty()) {
      out += finding(
        AuditCode.BATCH_NO_OUTPUT, AlertArea.FACTORY, InsightSeverity.HIGH,
        "${plural(noOutput.size, "factory batch")} with no output",
        "A batch that consumed materials but produced nothing makes every cost per kg wrong.",
        noOutput.map { it.id },
        "Enter the produced quantity or delete the batch.",
      )
    }
    val mismatch = batches.filter { abs(it.materialsCost + it.additionalCost - it.totalCost) > max(1.0, 0.005 * it.totalCost) }
    if (mismatch.isNotEmpty()) {
      out += finding(
        AuditCode.BATCH_COST_MISMATCH, AlertArea.FACTORY, InsightSeverity.MEDIUM,
        "${plural(mismatch.size, "batch")} where cumulative production charges diverge from total cost",
        "Batch cost feeds production cost per kg and profit.",
        mismatch.map { it.id },
        "Open the batch and save it again so costs are recalculated.",
      )
    }
    val negMaterial = materials.filter { it.collectedKg < 0.0 }.map { it.id } + purchases.filter { it.totalPayable < 0.0 }.map { it.id }
    if (negMaterial.isNotEmpty()) {
      out += finding(
        AuditCode.NEGATIVE_MATERIAL, AlertArea.FACTORY, InsightSeverity.MEDIUM,
        "${plural(negMaterial.size, "raw material or purchase")} with a negative quantity or payable",
        "Negative stock or payables are usually an over-consumed batch or a mistyped purchase.",
        negMaterial,
        "Check the material's purchases and the batches that used it.",
      )
    }
  }

  private fun productionChecks(
    production: List<ProductionEntryEntity>,
    sales: List<SaleTransactionEntity>,
    input: AuditInput,
    out: MutableList<AuditFinding>,
    now: Long,
  ) {
    val noOutput = production.filter { !it.isReturn && !it.isMerged && it.netWeightKg <= 0.0 }
    if (noOutput.isNotEmpty()) {
      out += finding(
        AuditCode.PRODUCTION_NO_OUTPUT, AlertArea.PRODUCTION, InsightSeverity.HIGH,
        "${plural(noOutput.size, "production entry", "production entries")} with no net weight",
        "Production with zero net weight cannot be sold and breaks the stock check.",
        noOutput.map { it.id },
        "Fix the gross and container weights.",
      )
    }
    val weight = production.filter { !it.isMerged && abs(it.grossWeightKg - it.containerWeightKg - it.netWeightKg) > 0.05 && it.grossWeightKg > 0.0 }
    if (weight.isNotEmpty()) {
      out += finding(
        AuditCode.PRODUCTION_WEIGHT_MISMATCH, AlertArea.PRODUCTION, InsightSeverity.MEDIUM,
        "${plural(weight.size, "production entry", "production entries")} where tare-adjusted weight diverges from net weight",
        "The net weight drives stock and cost, so a wrong net skews both.",
        weight.map { it.id },
        "Open the entry and save it again.",
      )
    }

    // Days where a store sold more than it produced, received back or got by transfer.
    val liveTransfers = input.stockTransfers.filter { !it.isDeleted }
    val settlements = input.settlements.filter { !it.isDeleted }
    val days = sales
      .filter { it.mode == "SALE" && !it.isRepSale && !it.isRepReturn && !it.isRepTransfer && it.storeKey.isNotBlank() }
      .map { it.storeKey to it.supplyDate.ifBlank { it.dateStr } }
      .distinct()
    val short = days.mapNotNull { (store, day) ->
      val snap = SarimStockCheck.snapshot(store, day, production, sales, settlements, liveTransfers)
      if (snap.availableKg < -0.5) Triple(store, day, snap.availableKg) else null
    }
    if (short.isNotEmpty()) {
      val (store, day, kg) = short.maxByOrNull { -it.third }!!
      val onDay = sales.filter {
        it.mode == "SALE" && !it.isRepSale && !it.isRepReturn && !it.isRepTransfer && it.storeKey == store &&
          it.supplyDate.ifBlank { it.dateStr } == day
      }
      // A sale supplied on a different day than it was entered is the usual cause: the stock check counts it on the supply day.
      val shifted = onDay.filter { it.dateStr.isNotBlank() && it.supplyDate.isNotBlank() && it.dateStr != it.supplyDate }
      val sample = (shifted.ifEmpty { onDay }).sortedByDescending { it.quantityKg }.take(3)
      val sampleText = sample.joinToString("; ") {
        "${it.customerName} ${SarimFormat.formatKg(it.quantityKg)} (sold ${it.dateStr.ifBlank { "?" }}" +
          (if (it.supplyDate.isNotBlank()) ", supply ${it.supplyDate}" else "") + ")"
      }
      val spare = nearbySurplus(store, day, production, sales, settlements, liveTransfers)
      val plan = shortagePlan(short, production, sales, settlements, liveTransfers)
      out += finding(
        AuditCode.STOCK_SOLD_OVER, AlertArea.STOCK, InsightSeverity.MEDIUM,
        "${plural(short.size, "store-day")} sold more than was available",
        "Worst: $store on $day by ${SarimFormat.formatKg(-kg)}. Sales counted on that day: $sampleText." +
          (spare?.let { " $store has ${SarimFormat.formatKg(it.second)} unsold on ${it.first}, so a supply date may be one day off." }
            ?: " Either production is missing or a sale is on the wrong store.") +
          (if (shifted.isNotEmpty()) " ${shifted.size} of them were supplied on a different day than they were sold." else "") +
          (if (plan.isNotEmpty()) "\n\nAll ${plural(short.size, "store-day")}, with a move that does not create a new shortage:\n" + plan.joinToString("\n") else ""),
        short.map { "${it.first}@${it.second}" },
        "Apply every move listed above in one pass (each was checked against the other days), or add the missing production.",
        customerId = sample.firstOrNull()?.customerId,
      )
    }
  }

  /**
   * One line per short store-day: which sale(s) to move to which nearby day. Stock is per day (no carry-over), so a
   * move only counts if the target day still has room; spare/short kg are updated as moves are planned, which is
   * why following the plan in one pass never just shifts the shortage to the next day.
   */
  internal fun shortagePlan(
    short: List<Triple<String, String, Double>>,
    production: List<ProductionEntryEntity>,
    sales: List<SaleTransactionEntity>,
    settlements: List<CalculatorSettlementEntity>,
    transfers: List<StockTransferEntity>,
    maxLines: Int = 8,
  ): List<String> {
    val avail = HashMap<String, Double>()
    fun availOf(store: String, day: String): Double =
      avail.getOrPut("$store@$day") { SarimStockCheck.snapshot(store, day, production, sales, settlements, transfers).availableKg }
    fun supplyDay(t: SaleTransactionEntity) = t.supplyDate.ifBlank { t.dateStr }
    val lines = mutableListOf<String>()
    short.sortedBy { it.second }.forEach { (store, day, _) ->
      var gap = -availOf(store, day)
      if (gap <= 0.5) return@forEach // an earlier planned move already covers this day
      val base = com.example.platform.PlatformTime.parsePattern(day, "yyyy-MM-dd", utc = true, lenient = false)
      val candidates = sales
        .filter {
          it.mode == "SALE" && !it.isRepSale && !it.isRepReturn && !it.isRepTransfer &&
            it.storeKey == store && supplyDay(it) == day && it.quantityKg > 0.0
        }
        .sortedWith(compareBy({ if (it.quantityKg >= gap) 0 else 1 }, { if (it.quantityKg >= gap) it.quantityKg else -it.quantityKg }))
      val moves = mutableListOf<String>()
      if (base != null) {
        for (sale in candidates) {
          if (gap <= 0.5) break
          val target = listOf(-1L, 1L, -2L, 2L, -3L, 3L)
            .map { com.example.platform.PlatformTime.formatPattern(base + it * DAY, "yyyy-MM-dd", utc = true) }
            .firstOrNull { availOf(store, it) >= sale.quantityKg }
            ?: continue
          avail["$store@$day"] = availOf(store, day) + sale.quantityKg
          avail["$store@$target"] = availOf(store, target) - sale.quantityKg
          gap -= sale.quantityKg
          moves += "move ${sale.customerName} ${SarimFormat.formatKg(sale.quantityKg)} to $target"
        }
      }
      val shortKg = SarimFormat.formatKg(-SarimStockCheck.snapshot(store, day, production, sales, settlements, transfers).availableKg)
      lines += when {
        moves.isEmpty() -> "• $store $day (short $shortKg): no day within 3 days has room, so production is missing or the sale is on the wrong store."
        gap > 0.5 -> "• $store $day (short $shortKg): " + moves.joinToString(", ") + "; still short ${SarimFormat.formatKg(gap)} after that, so production is missing."
        else -> "• $store $day (short $shortKg): " + moves.joinToString(", ") + "."
      }
    }
    return if (lines.size > maxLines) lines.take(maxLines) + "• …and ${lines.size - maxLines} more" else lines
  }

  private fun floorDay(ms: Long): Long {
    val q = ms / DAY
    val r = ms % DAY
    return if (ms < 0L && r != 0L) q - 1L else q
  }

  /** The nearest day within 3 days (before or after) on which [store] ended with unsold stock, if any. */
  private fun nearbySurplus(
    store: String,
    day: String,
    production: List<ProductionEntryEntity>,
    sales: List<SaleTransactionEntity>,
    settlements: List<CalculatorSettlementEntity>,
    transfers: List<StockTransferEntity>,
  ): Pair<String, Double>? {
    val base = com.example.platform.PlatformTime.parsePattern(day, "yyyy-MM-dd", utc = true, lenient = false) ?: return null
    for (d in listOf(-1L, 1L, -2L, 2L, -3L, 3L)) {
      val other = com.example.platform.PlatformTime.formatPattern(base + d * DAY, "yyyy-MM-dd", utc = true)
      val left = SarimStockCheck.snapshot(store, other, production, sales, settlements, transfers).availableKg
      if (left > 0.5) return other to left
    }
    return null
  }

  private fun dailyLedgerChecks(rows: List<DailyLedgerEntity>, out: MutableList<AuditFinding>) {
    val bad = rows.filter { it.amount <= 0.0 || (it.type == "TRANSFER" && it.toMode.isBlank()) }
    if (bad.isNotEmpty()) {
      out += finding(
        AuditCode.DAILY_LEDGER_BAD, AlertArea.DATA, InsightSeverity.MEDIUM,
        "${plural(bad.size, "daily ledger entry", "daily ledger entries")} with no amount or no destination",
        "Cash-book entries need a positive amount, and transfers need a target account.",
        bad.map { it.id },
        "Edit or delete them.",
      )
    }
  }

  // ------------------------------------------------------------------ sync

  private fun syncChecks(outbox: List<OutboxStat>, out: MutableList<AuditFinding>, now: Long) {
    if (outbox.isEmpty()) return
    val stuck = outbox.filter { it.attempts >= 5 }
    val oldest = outbox.minOf { it.createdAt }
    val ageDays = (now - oldest) / DAY
    if (stuck.isNotEmpty() || ageDays >= 3) {
      out += finding(
        AuditCode.SYNC_STUCK, AlertArea.SYNC, if (stuck.isNotEmpty() && ageDays >= 3) InsightSeverity.HIGH else InsightSeverity.MEDIUM,
        "${plural(outbox.size, "change")} waiting to sync" + if (stuck.isNotEmpty()) ", ${stuck.size} failing repeatedly" else "",
        "The oldest has waited $ageDays days. Until it syncs, other devices and the cloud copy do not have it.",
        emptyList(),
        "Connect to the internet and tap sync; if it keeps failing, check the failed-operations list in Settings.",
        count = outbox.size,
      )
    } else if (outbox.size >= 50) {
      out += finding(
        AuditCode.SYNC_BACKLOG, AlertArea.SYNC, InsightSeverity.LOW,
        "${plural(outbox.size, "change")} waiting to sync",
        "A large queue usually clears itself once the device is online.",
        emptyList(),
        "Tap sync when you have a connection.",
        count = outbox.size,
      )
    }
  }

  // ------------------------------------------------------------------ helpers

  private fun finding(
    code: AuditCode,
    area: AlertArea,
    severity: InsightSeverity,
    title: String,
    detail: String,
    ids: List<String>,
    fix: String,
    customerId: String? = null,
    count: Int = ids.size,
    autoFix: AuditAutoFix? = null,
  ) = AuditFinding(code, area, severity, title, detail, count, ids.take(5), fix, customerId, autoFix)

  private fun plural(n: Int, noun: String, many: String = noun + "s"): String = if (n == 1) "1 $noun" else "$n $many"
}
