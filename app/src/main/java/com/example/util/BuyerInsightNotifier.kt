package com.example.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.example.R
import com.example.data.ai.AlertPlan
import com.example.data.ai.AppAlert
import com.example.data.ai.BuyerInsight
import com.example.data.ai.BuyerNotificationPlan
import com.example.data.ai.InsightSeverity
import com.example.data.remote.NotificationTarget
import com.example.data.remote.SarimPush

/**
 * Device notifications for the on-device buyer-behaviour model.
 *
 * They use their own channel at IMPORTANCE_HIGH (heads-up, sound, shown on the lock screen) so they rank
 * above the app's other channels: "Workspace Actions" and "Team Activity" are IMPORTANCE_DEFAULT. Only the
 * approvals channel is as loud. Insights are announced once per cooldown (see BuyerNotificationPlanner),
 * so the louder channel stays rare enough to be worth the interruption.
 */
object BuyerInsightNotifier {
  const val CHANNEL_ID = "buyer_insights"
  private const val GROUP = "sarim_buyer_insights"
  private const val SUMMARY_ID = 7100
  private const val DIGEST_ID = 7101
  private const val APP_GROUP = "sarim_app_alerts"
  private const val APP_SUMMARY_ID = 7200
  private const val APP_DIGEST_ID = 7201

  fun ensureChannel(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
    mgr.createNotificationChannel(
      NotificationChannel(CHANNEL_ID, "AI Insights & Audit", NotificationManager.IMPORTANCE_HIGH).apply {
        description = "Learned from your own records: customers overdue to buy or paying late, sales and cost trends, and data problems worth fixing"
        lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
        enableVibration(true)
      }
    )
  }

  fun show(context: Context, plan: BuyerNotificationPlan) {
    if (plan.isEmpty || !SarimPush.canPostNotifications(context)) return
    val app = context.applicationContext
    ensureChannel(app)
    val mgr = NotificationManagerCompat.from(app)

    plan.individual.forEach { ins ->
      val n = builder(app, ins.title, ins.detail, "Buyer insight · ${ins.kind.label}", insightTarget(ins), ins.key.hashCode())
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setColor(colorFor(ins.severity))
        .setGroup(GROUP)
        .setStyle(NotificationCompat.BigTextStyle().setBigContentTitle(ins.title).bigText(ins.detail).setSummaryText(ins.kind.label))
        .build()
      runCatching { mgr.notify(GROUP, (ins.key.hashCode() and 0x7FFFFFFF).coerceAtLeast(100), n) }
    }

    if (plan.digest.isNotEmpty()) {
      val title = if (plan.digest.size == 1) plan.digest.first().title else "${plan.digest.size} buyer insights to review"
      val body = plan.digest.first().detail.takeIf { plan.digest.size == 1 }
        ?: plan.digest.take(3).joinToString(" · ") { it.customerName }
      val target = if (plan.digest.size == 1) insightTarget(plan.digest.first()) else null
      val inbox = NotificationCompat.InboxStyle().setBigContentTitle(title).setSummaryText("Buyer Insights")
      plan.digest.take(6).forEach { inbox.addLine("${it.customerName}: ${it.kind.label}") }
      val n = builder(app, title, body, "Buyer Insights", target, DIGEST_ID)
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setColor(colorFor(InsightSeverity.MEDIUM))
        .setGroup(GROUP)
        .setStyle(inbox)
        .build()
      runCatching { mgr.notify(GROUP, DIGEST_ID, n) }
    }

    val total = plan.individual.size + (if (plan.digest.isNotEmpty()) 1 else 0)
    if (total > 1) {
      val summary = NotificationCompat.Builder(app, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_launcher_monochrome)
        .setContentTitle("Buyer insights")
        .setContentText("$total things to look at")
        .setGroup(GROUP)
        .setGroupSummary(true)
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setAutoCancel(true)
        .build()
      runCatching { mgr.notify(GROUP, SUMMARY_ID, summary) }
    }
  }

  /** Business trends and data-audit errors from the whole app. Same channel, own group so they never replace buyer alerts. */
  fun showApp(context: Context, plan: AlertPlan<AppAlert>) {
    if (plan.isEmpty || !SarimPush.canPostNotifications(context)) return
    val app = context.applicationContext
    ensureChannel(app)
    val mgr = NotificationManagerCompat.from(app)

    plan.individual.forEach { a ->
      val sub = if (a.isAudit) "Data audit · ${a.area.label}" else "Business insight · ${a.area.label}"
      val id = (a.key.hashCode() and 0x7FFFFFFF).coerceAtLeast(100)
      val n = builder(app, a.title, a.detail, sub, appTarget(a), id)
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setColor(colorFor(a.severity))
        .setGroup(APP_GROUP)
        .setStyle(NotificationCompat.BigTextStyle().setBigContentTitle(a.title).bigText(a.detail).setSummaryText(sub))
        .build()
      runCatching { mgr.notify(APP_GROUP, id, n) }
    }

    if (plan.digest.isNotEmpty()) {
      val title = if (plan.digest.size == 1) plan.digest.first().title else "${plan.digest.size} business and data alerts"
      val body = plan.digest.first().detail.takeIf { plan.digest.size == 1 }
        ?: plan.digest.take(3).joinToString(" · ") { it.title }
      val target = if (plan.digest.size == 1) appTarget(plan.digest.first()) else null
      val inbox = NotificationCompat.InboxStyle().setBigContentTitle(title).setSummaryText("AI Insights & Audit")
      plan.digest.take(6).forEach { inbox.addLine(it.title) }
      val n = builder(app, title, body, "AI Insights & Audit", target, APP_DIGEST_ID)
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setColor(colorFor(InsightSeverity.MEDIUM))
        .setGroup(APP_GROUP)
        .setStyle(inbox)
        .build()
      runCatching { mgr.notify(APP_GROUP, APP_DIGEST_ID, n) }
    }

    val total = plan.individual.size + (if (plan.digest.isNotEmpty()) 1 else 0)
    if (total > 1) {
      val summary = NotificationCompat.Builder(app, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_launcher_monochrome)
        .setContentTitle("Business and data alerts")
        .setContentText("$total things to look at")
        .setGroup(APP_GROUP)
        .setGroupSummary(true)
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setAutoCancel(true)
        .build()
      runCatching { mgr.notify(APP_GROUP, APP_SUMMARY_ID, summary) }
    }
  }

  private fun appTarget(a: AppAlert): NotificationTarget? = a.customerId?.let { NotificationTarget("customer", it) }

  private fun builder(
    app: Context,
    title: String,
    body: String,
    subText: String,
    target: NotificationTarget?,
    requestCode: Int,
  ): NotificationCompat.Builder {
    val pi = PendingIntent.getActivity(
      app,
      requestCode,
      SarimPush.activityTapIntent(app, target),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    return NotificationCompat.Builder(app, CHANNEL_ID)
      .setSmallIcon(R.drawable.ic_launcher_monochrome)
      .setContentTitle(title)
      .setContentText(body)
      .setSubText(subText)
      .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
      .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
      .setOnlyAlertOnce(true)
      .setAutoCancel(true)
      .setContentIntent(pi)
  }

  private fun insightTarget(ins: BuyerInsight): NotificationTarget = NotificationTarget("customer", ins.customerId)

  private fun colorFor(s: InsightSeverity): Int = when (s) {
    InsightSeverity.HIGH -> 0xFFC62828.toInt()
    InsightSeverity.MEDIUM -> 0xFFC4822B.toInt()
    InsightSeverity.LOW -> 0xFF2E7D5B.toInt()
  }
}
