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

    private const val COLOR_GREEN = 0xFF10B981.toInt()
    private const val COLOR_CYAN = 0xFF06B6D4.toInt()
    private const val COLOR_AMBER = 0xFFF59E0B.toInt()
    private const val COLOR_RED = 0xFFEF4444.toInt()

    private val ACTION_WORDS = listOf(
      "saved", "added", "deleted", "removed", "updated", "recorded", "created",
      "restored", "transferred", "repaired", "synced", "backed up", "exported",
      "shared", "sent", "approved", "discarded", "suspended", "reinstated",
      "enabled", "cleaned", "failed", "could not", "couldn't", "error", "unable",
    )
    private val NOISE = listOf("copied", "loading", "syncing", "signed in", "welcome", "refreshing")

    fun isActionMessage(msg: String): Boolean {
      val m = msg.lowercase()
      return NOISE.none { it in m } && ACTION_WORDS.any { it in m }
    }

    fun friendlyFailure(msg: String): String {
      val m = msg.lowercase()
      return when {
        "permission" in m || "denied" in m -> "That change wasn't allowed on your account."
        "network" in m || "offline" in m || "unavailable" in m -> "No connection. Your change is saved on this device and will upload automatically."
        else -> msg.take(140)
      }
    }

    fun describeAction(
      message: String,
      explicitFailed: Boolean = false,
      explicitTitle: String? = null,
    ): ActionDescriptor {
      val clean = message.trim()
      val lower = clean.lowercase()
      val failed = explicitFailed || listOf("failed", "could not", "couldn't", "error", "unable").any { it in lower }

      val (category, inferredTarget) = when {
        "recycle bin" in lower -> "Recycle Bin" to com.example.data.remote.NotificationTarget("view", "recycle-bin")
        "rep " in lower || "rep customer" in lower -> "Rep Sales" to com.example.data.remote.NotificationTarget("view", "tab:rep")
        "sale" in lower || "collection" in lower || "money out" in lower || "customer" in lower ->
          "Sales" to com.example.data.remote.NotificationTarget("view", "tab:sales")
        "ledger" in lower -> "Daily Ledger" to com.example.data.remote.NotificationTarget("view", "daily-ledger")
        "calculator" in lower || "settlement" in lower || "mix" in lower ->
          "Calculator" to com.example.data.remote.NotificationTarget("view", "tab:calc")
        "factory" in lower || "batch" in lower || "formula" in lower || "material" in lower || "purchase" in lower ->
          "Factory" to com.example.data.remote.NotificationTarget("view", "tab:factory")
        "production" in lower || "transfer" in lower || "return" in lower ->
          "Production" to com.example.data.remote.NotificationTarget("view", "tab:prod")
        "payment" in lower || "expense" in lower || "entity" in lower || "transaction" in lower ->
          "Payments" to com.example.data.remote.NotificationTarget("view", "tab:payments")
        "approval" in lower || "approved" in lower || "discarded" in lower ->
          "Approvals" to com.example.data.remote.NotificationTarget("view", "approvals")
        "account" in lower || "role" in lower || "suspend" in lower || "reinstate" in lower || "password" in lower ->
          "App Accounts" to null
        "link" in lower || "repair" in lower || "dedup" in lower || "duplicate" in lower || "timestamp" in lower ->
          "Data Check" to null
        "backup" in lower || "restore" in lower || "year close" in lower ->
          "Backup & Restore" to null
        "sync" in lower || "cloud" in lower || "upload" in lower ->
          "Cloud Sync" to null
        "biometric" in lower || "lock" in lower ->
          "Security" to null
        else -> "Workspace" to null
      }

      val isDelete = listOf("deleted", "removed", "discarded", "suspended", "recycle bin").any { it in lower }
      val isRepairOrUpdate = listOf("repaired", "updated", "restored", "reinstated", "transferred", "synced", "cleaned").any { it in lower }

      val title = when {
        !explicitTitle.isNullOrBlank() -> explicitTitle.trim()
        failed -> when (category) {
          "Cloud Sync" -> "Sync Failed"
          "Backup & Restore" -> "Backup Action Failed"
          else -> "$category Failed"
        }
        "recycle bin" in lower -> "Moved to Recycle Bin"
        "repaired" in lower -> "Data Links Repaired"
        "transferred" in lower -> "Stock Transferred"
        "restored" in lower -> "$category Restored"
        "suspended" in lower -> "Account Suspended"
        "reinstated" in lower -> "Account Reinstated"
        "approved" in lower -> "Request Approved"
        "discarded" in lower -> "Request Discarded"
        "deleted" in lower || "removed" in lower -> "$category Record Deleted"
        "updated" in lower -> "$category Updated"
        "recorded" in lower -> "$category Recorded"
        "added" in lower || "created" in lower -> "$category Added"
        "saved" in lower -> "$category Saved"
        "shared" in lower || "exported" in lower -> "$category Shared"
        "enabled" in lower -> "$category Enabled"
        else -> "$category Complete"
      }

      val body = if (failed) friendlyFailure(clean) else clean.take(160)
      val color = when {
        failed -> COLOR_RED
        isDelete -> COLOR_AMBER
        isRepairOrUpdate -> COLOR_CYAN
        else -> COLOR_GREEN
      }

      return ActionDescriptor(
        title = title,
        body = body,
        category = category,
        colorHex = color,
        failed = failed,
        inferredTarget = inferredTarget,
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
