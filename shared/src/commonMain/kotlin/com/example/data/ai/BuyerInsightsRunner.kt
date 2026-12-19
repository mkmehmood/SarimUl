package com.example.data.ai

import com.example.platform.epochMillis

import com.example.data.local.KvStoreEntity
import com.example.data.local.SarimDao

data class BuyerRunResult(
  val analysis: BuyerAnalysis,
  val plan: BuyerNotificationPlan,
  /** Whole-app trends (sales, collections, reps, factory, expenses, margins), most important first. */
  val business: List<AppAlert> = emptyList(),
  /** Result of the data audit over every record type. */
  val audit: AuditReport? = null,
  /** What to notify for [business] and [audit]; buyer notifications stay in [plan]. */
  val appPlan: AlertPlan<AppAlert> = AlertPlan(emptyList(), emptyList()),
)

/**
 * Reads the local ledger, runs [BuyerInsightEngine], remembers what it learned and picks what to notify.
 * Used by the app (while open) and by the Android background worker. Purely local: it reads and writes
 * only this device's database, and the model row is a local `config` key that is never synced.
 */
class BuyerInsightsRunner(private val dao: SarimDao) {

  suspend fun run(
    nowMillis: Long = epochMillis(),
    allowNotify: Boolean,
  ): BuyerRunResult {
    val state = BuyerModelState.decode(runCatching { dao.getKvByUserKey(KEY)?.value }.getOrNull())
    val customers = dao.getAllCustomers()
    val sales = dao.getAllSales()
    val analysis = BuyerInsightEngine.analyze(
      customers = customers,
      sales = sales,
      nowMillis = nowMillis,
      state = state,
    )
    val offset = BuyerInsightEngine.localOffsetMillis(nowMillis)
    val today = BuyerInsightEngine.dayIndex(nowMillis, offset)
    val (plan, buyerState) = BuyerNotificationPlanner.plan(analysis.insights, analysis.nextState, today, allowNotify)

    // Whole-app pass. A failure in one table must not take the buyer model down with it, so it is isolated.
    val appResult = runCatching {
      val input = AuditInput(
        customers = customers,
        sales = sales,
        settlements = dao.getAllSettlements(),
        paymentEntities = dao.getAllPaymentEntities(),
        paymentTransactions = dao.getAllPaymentTransactions(),
        paymentTransfers = dao.getAllPaymentTransfers(),
        expenses = dao.getAllExpenses(),
        rawMaterials = dao.getAllRawMaterials(),
        purchases = dao.getAllPurchases(),
        batches = dao.getAllFactoryBatches(),
        production = dao.getAllProductionEntries(),
        stockTransfers = dao.getAllStockTransfers(),
        dailyLedger = dao.getAllDailyLedger(),
        outbox = dao.getOutboxMetaAll().map { OutboxStat(it.attempts, it.createdAt) },
      )
      val report = DataAuditEngine.audit(input, nowMillis, offset)
      val business = BusinessInsightEngine.analyze(input, nowMillis, offset)
      val alerts = (business + report.toAlerts()).sortedByDescending { it.priority }
      val (appPlan, marks) = AlertPlanner.planApp(alerts, buyerState.notified, today, allowNotify)
      Triple(Triple(business, report, appPlan), marks, alerts)
    }.getOrNull()

    val finalState = if (appResult != null) buyerState.copy(notified = appResult.second) else buyerState
    runCatching {
      dao.upsertKv(
        KvStoreEntity(
          fullKey = KEY,
          userKey = KEY,
          collection = "local_ai",
          rowType = "config",
          value = finalState.encode(),
          ts = nowMillis,
          createdAt = nowMillis,
        )
      )
    }
    val (parts, _, _) = appResult ?: return BuyerRunResult(analysis, plan)
    return BuyerRunResult(analysis, plan, parts.first, parts.second, parts.third)
  }

  companion object {
    const val KEY = "ai.buyerModel.v1"
    /** Platform flag (see `SarimPlatform.getFlag`) for the alert switch; on by default. */
    const val FLAG_ALERTS = "buyerInsightAlerts"
    const val QUIET_START_HOUR = 22
    const val QUIET_END_HOUR = 7

    fun isQuietHour(hourOfDay: Int): Boolean = hourOfDay >= QUIET_START_HOUR || hourOfDay < QUIET_END_HOUR
  }
}
