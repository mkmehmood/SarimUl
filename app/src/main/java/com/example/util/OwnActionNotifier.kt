package com.example.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.example.R
import com.example.data.remote.SarimPush

/**
 * Port of the web `notify.js`: expressive system notifications for the user's own actions
 * (saved / updated / repaired / deleted / failed).
 * Messages are de-duplicated, batched into InboxStyle when multiple actions occur together,
 * rate limited (burst of 4 per 30s), muted during initial startup, and deep-linked to the
 * relevant screen when tapped.
 */
class OwnActionNotifier(context: Context) {
  private val app = context.applicationContext
  private val handler = Handler(Looper.getMainLooper())
  private val startedAt = System.currentTimeMillis()
  private val queue = LinkedHashMap<String, Item>()
  private val recent = LinkedHashMap<String, Long>()
  private val posted = ArrayDeque<Long>()
  private var firstQueuedAt = 0L
  private var flushRunnable: Runnable? = null

  private data class Item(
    val title: String,
    val body: String,
    val category: String,
    val colorHex: Int,
    val failed: Boolean,
    val target: com.example.data.remote.NotificationTarget?,
  )

  data class ActionDescriptor(
    val title: String,
    val body: String,
    val category: String,
    val colorHex: Int,
    val failed: Boolean,
    val inferredTarget: com.example.data.remote.NotificationTarget?,
  )

  companion object {
    private const val DEDUPE_MS = 15_000L
    private const val QUIET_MS = 600L
    private const val MAX_WAIT_MS = 2_000L
    private const val STARTUP_QUIET_MS = 4_000L
    private const val BURST_LIMIT = 4
    private const val BURST_WINDOW_MS = 30_000L
    const val CHANNEL_ID = "own_actions"
    private const val GROUP_TAG = "own-actions"

    private const val COLOR_GREEN = SarimActionClassifier.COLOR_GREEN
    private const val COLOR_CYAN = SarimActionClassifier.COLOR_CYAN
    private const val COLOR_AMBER = SarimActionClassifier.COLOR_AMBER
    private const val COLOR_RED = SarimActionClassifier.COLOR_RED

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

  fun notifyStatus(message: String, target: com.example.data.remote.NotificationTarget? = null) {
    if (!isActionMessage(message)) return
    val d = describeAction(message)
    enqueue(
      Item(
        title = d.title,
        body = d.body,
        category = d.category,
        colorHex = d.colorHex,
        failed = d.failed,
        target = target ?: d.inferredTarget,
      )
    )
  }

  fun notifyFailure(title: String, body: String, target: com.example.data.remote.NotificationTarget? = null) {
    val d = describeAction(body.ifBlank { title }, explicitFailed = true, explicitTitle = title)
    enqueue(
      Item(
        title = d.title,
        body = d.body,
        category = d.category,
        colorHex = d.colorHex,
        failed = true,
        target = target ?: d.inferredTarget,
      )
    )
  }

  private fun enqueue(item: Item) {
    handler.post {
      val now = System.currentTimeMillis()
      if (now - startedAt < STARTUP_QUIET_MS) return@post
      recent.entries.removeAll { now - it.value > DEDUPE_MS }
      val dedupeKey = "${item.title}|${item.body}"
      if (recent.containsKey(dedupeKey)) return@post
      recent[dedupeKey] = now
      if (queue.isEmpty()) firstQueuedAt = now
      queue[dedupeKey] = item
      flushRunnable?.let { handler.removeCallbacks(it) }
      val wait = minOf(QUIET_MS, (firstQueuedAt + MAX_WAIT_MS - now).coerceAtLeast(0L))
      flushRunnable = Runnable { flush() }.also { handler.postDelayed(it, wait) }
    }
  }

  private fun flush() {
    flushRunnable = null
    val items = queue.values.toList()
    queue.clear()
    if (items.isEmpty()) return
    val now = System.currentTimeMillis()
    while (posted.isNotEmpty() && now - posted.first() > BURST_WINDOW_MS) posted.removeFirst()
    if (posted.size >= BURST_LIMIT) return
    posted.addLast(now)
    if (!SarimPush.canPostNotifications(app)) return
    ensureChannel()

    val first = items.first()
    val failedCount = items.count { it.failed }
    val title = when {
      items.size == 1 -> first.title
      failedCount == items.size -> "$failedCount actions need attention"
      failedCount > 0 -> "${items.size} updates · $failedCount failed"
      else -> "${items.size} workspace actions completed"
    }
    val subText = if (items.size == 1) first.category else items.map { it.category }.distinct().take(2).joinToString(" · ")
    val accentColor = when {
      failedCount > 0 -> COLOR_RED
      items.size == 1 -> first.colorHex
      else -> COLOR_GREEN
    }
    val target = items.singleOrNull()?.target
    val combinedBody = items.joinToString("\n") { "${it.title}: ${it.body}" }
    val pi = PendingIntent.getActivity(
      app,
      combinedBody.hashCode(),
      SarimPush.activityTapIntent(app, target),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    val builder = NotificationCompat.Builder(app, CHANNEL_ID)
      .setSmallIcon(R.drawable.ic_launcher_monochrome)
      .setContentTitle(title)
      .setContentText(if (items.size == 1) first.body else "${first.title}: ${first.body}")
      .setSubText(subText)
      .setColor(accentColor)
      .setCategory(if (failedCount > 0) NotificationCompat.CATEGORY_ERROR else NotificationCompat.CATEGORY_STATUS)
      .setPriority(NotificationCompat.PRIORITY_DEFAULT)
      .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
      .setAutoCancel(true)
      .setContentIntent(pi)

    if (items.size == 1) {
      builder.setStyle(
        NotificationCompat.BigTextStyle()
          .setBigContentTitle(first.title)
          .bigText(first.body)
          .setSummaryText(first.category)
      )
    } else {
      val inbox = NotificationCompat.InboxStyle()
        .setBigContentTitle(title)
        .setSummaryText(
          if (failedCount > 0) "$failedCount failed · ${items.size - failedCount} succeeded"
          else "All ${items.size} changes saved"
        )
      items.take(5).forEach { inbox.addLine("${it.title} — ${it.body}") }
      builder.setStyle(inbox)
    }

    runCatching { NotificationManagerCompat.from(app).notify(GROUP_TAG, (now and 0x7FFFFFFF).toInt(), builder.build()) }
  }

  private fun ensureChannel() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val mgr = app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
    mgr.createNotificationChannel(
      NotificationChannel(CHANNEL_ID, "Workspace Actions", NotificationManager.IMPORTANCE_DEFAULT).apply {
        description = "Expressive confirmations for records you saved, updated, repaired, or deleted"
      }
    )
  }
}
