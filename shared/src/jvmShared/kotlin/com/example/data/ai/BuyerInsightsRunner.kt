package com.example.data.ai

import com.example.data.local.KvStoreEntity
import com.example.data.local.SarimDao

data class BuyerRunResult(
  val analysis: BuyerAnalysis,
  val plan: BuyerNotificationPlan,
)

/**
 * Reads the local ledger, runs [BuyerInsightEngine], remembers what it learned and picks what to notify.
 * Used by the app (while open) and by the Android background worker. Purely local: it reads and writes
 * only this device's database, and the model row is a local `config` key that is never synced.
 */
class BuyerInsightsRunner(private val dao: SarimDao) {

  suspend fun run(
    nowMillis: Long = System.currentTimeMillis(),
    allowNotify: Boolean,
  ): BuyerRunResult {
    val state = BuyerModelState.decode(runCatching { dao.getKvByUserKey(KEY)?.value }.getOrNull())
    val analysis = BuyerInsightEngine.analyze(
      customers = dao.getAllCustomers(),
      sales = dao.getAllSales(),
      nowMillis = nowMillis,
      state = state,
    )
    val today = BuyerInsightEngine.dayIndex(nowMillis, BuyerInsightEngine.localOffsetMillis(nowMillis))
    val (plan, finalState) = BuyerNotificationPlanner.plan(analysis.insights, analysis.nextState, today, allowNotify)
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
    return BuyerRunResult(analysis, plan)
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
