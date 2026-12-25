package com.example.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.example.R
import com.example.data.remote.SarimPush
import com.example.util.feedback.SarimActionClassifier
import com.example.util.feedback.SarimBatchedActionNotification
import com.example.util.feedback.SarimOwnActionBatcher
import com.example.util.SarimLocalTxEvent

/**
 * Expressive system notifications for the user's own actions
 * (saved / updated / repaired / deleted / failed).
 * Messages are de-duplicated, batched into InboxStyle when multiple actions occur together,
 * rate limited (burst of 4 per 30s), muted during initial startup, and deep-linked to the
 * relevant screen when tapped.
 */
class OwnActionNotifier(context: Context) {
  private val app = context.applicationContext
  private val handler = Handler(Looper.getMainLooper())
  private val batcher = SarimOwnActionBatcher(
    scheduleFlush = { delayMs, flushFn ->
      val r = Runnable { flushFn() }
      handler.postDelayed(r, delayMs)
      AutoCloseable { handler.removeCallbacks(r) }
    },
    onFlush = ::postBatchNotification,
  )

  data class ActionDescriptor(
    val title: String,
    val body: String,
    val category: String,
    val colorHex: Int,
    val failed: Boolean,
    val inferredTarget: com.example.data.remote.notifications.NotificationTarget?,
  )

  companion object {
    const val CHANNEL_ID = "own_actions"
    private const val GROUP_TAG = "own-actions"

    fun isActionMessage(msg: String): Boolean = SarimActionClassifier.isActionMessage(msg)

    fun friendlyFailure(msg: String): String = SarimActionClassifier.friendlyFailure(msg)

    fun describeAction(
      message: String,
      explicitFailed: Boolean = false,
      explicitTitle: String? = null,
    ): ActionDescriptor = SarimActionClassifier.describeAction(message, explicitFailed, explicitTitle).let {
      ActionDescriptor(
        title = it.title,
        body = it.body,
        category = it.category,
        colorHex = it.colorHex,
        failed = it.failed,
        inferredTarget = it.inferredTarget,
      )
    }
  }

  fun notifyStatus(message: String, target: com.example.data.remote.notifications.NotificationTarget? = null) {
    batcher.notifyStatus(message, target)
  }

  fun notifyLocalTransaction(event: com.example.util.SarimLocalTxEvent) {
    if (SarimPush.canPostNotifications(app)) batcher.notifyEvent(event)
  }

  /** Action toast as one device notification; false = show it in-app instead (see SarimPlatform). */
  fun tryNotifyStatus(message: String, target: com.example.data.remote.notifications.NotificationTarget? = null): Boolean =
    SarimPush.canPostNotifications(app) && batcher.tryNotifyStatus(message, target)

  fun notifyFailure(title: String, body: String, target: com.example.data.remote.notifications.NotificationTarget? = null) {
    batcher.notifyFailure(title, body, target)
  }

  private fun postBatchNotification(batch: SarimBatchedActionNotification) {
    if (!SarimPush.canPostNotifications(app)) return
    ensureChannel()

    val first = batch.items.first()
    val combinedBody = batch.items.joinToString("\n") { "${it.title}: ${it.body}" }
    val pi = PendingIntent.getActivity(
      app,
      combinedBody.hashCode(),
      SarimPush.activityTapIntent(app, batch.singleTarget),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    val builder = NotificationCompat.Builder(app, CHANNEL_ID)
      .setSmallIcon(R.drawable.ic_launcher_monochrome)
      .setContentTitle(batch.title)
      .setContentText(batch.contentText)
      .setSubText(batch.subText)
      .setColor(batch.accentColor)
      .setCategory(if (batch.failedCount > 0) NotificationCompat.CATEGORY_ERROR else NotificationCompat.CATEGORY_STATUS)
      .setPriority(NotificationCompat.PRIORITY_DEFAULT)
      .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
      .setAutoCancel(true)
      .setContentIntent(pi)

    if (batch.items.size == 1) {
      builder.setStyle(
        NotificationCompat.BigTextStyle()
          .setBigContentTitle(first.title)
          .bigText(first.body)
          .setSummaryText(if (first.failed) "The action could not be completed" else "All done")
      )
    } else {
      val inbox = NotificationCompat.InboxStyle()
        .setBigContentTitle(batch.title)
        .setSummaryText(batch.summaryText)
      batch.items.take(5).forEach { inbox.addLine("${it.title} — ${it.body}") }
      builder.setStyle(inbox)
    }

    val now = System.currentTimeMillis()
    runCatching { NotificationManagerCompat.from(app).notify(GROUP_TAG, (now and 0x7FFFFFFF).toInt(), builder.build()) }
  }

  private fun ensureChannel() {
    val mgr = app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
    mgr.createNotificationChannel(
      NotificationChannel(CHANNEL_ID, "Workspace Actions", NotificationManager.IMPORTANCE_DEFAULT).apply {
        description = "Expressive confirmations for records you saved, updated, repaired, or deleted"
      }
    )
  }
}
