// ANDROID-ONLY: Periodic WorkManager background worker (Desktop uses scheduled executor; iOS runs while active).
package com.example.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.data.ai.BuyerInsightsRunner
import com.example.data.local.PreferencesManager
import com.example.data.local.SarimDatabaseProvider
import com.example.data.model.RolesHelper
import com.example.data.model.UserRole
import com.example.data.remote.FirebaseSyncManager
import com.example.notifications.BuyerInsightNotifier
import kotlinx.coroutines.CancellationException
import java.util.Calendar
import java.util.concurrent.TimeUnit

/**
 * Runs the on-device buyer-behaviour model while the app is closed. It needs no network: it reads only the
 * local database, updates what the model has learned, and posts any new high-importance insight.
 * Admin accounts only (the insights use money figures), and it stays out of the way while the app is open
 * because the app runs the same model itself then.
 */
class BuyerInsightsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

  override suspend fun doWork(): Result {
    if (AppForeground.visible.get()) return Result.success()
    val app = applicationContext
    return try {
      val share = app.getSharedPreferences("sarim_share", Context.MODE_PRIVATE)
      if (!share.getBoolean(BuyerInsightsRunner.FLAG_ALERTS, true)) return Result.success()
      if (FirebaseSyncManager(app).currentUser() == null) return Result.success() // signed out

      val session = PreferencesManager(app).readCachedAccountSession()
      val roles = session?.let { RolesHelper.toUserRoleSet(it.roles, it.legacy) } ?: setOf(UserRole.ADMIN)
      if (UserRole.ADMIN !in roles) return Result.success()

      val quiet = BuyerInsightsRunner.isQuietHour(Calendar.getInstance().get(Calendar.HOUR_OF_DAY))
      val dao = SarimDatabaseProvider.getInstance(app).dao()
      val result = BuyerInsightsRunner(dao).run(allowNotify = !quiet)
      BuyerInsightNotifier.show(app, result.plan)
      BuyerInsightNotifier.showApp(app, result.appPlan)
      Result.success()
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      Result.success() // try again at the next period
    }
  }

  companion object {
    private const val PERIODIC = "sarim_buyer_insights_periodic"

    /** Every 3 hours, survives app close and reboot. No network constraint: everything is local. */
    fun schedulePeriodic(context: Context) {
      val req = PeriodicWorkRequestBuilder<BuyerInsightsWorker>(3, TimeUnit.HOURS).build()
      WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, req)
    }

    fun cancel(context: Context) {
      WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
    }
  }
}
