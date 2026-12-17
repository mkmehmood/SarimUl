package com.example.util

import com.example.data.remote.NotificationTarget

/**
 * Shared classification and formatting logic for user workspace action notifications
 * (matching web `notify.js` rules).
 */
data class SarimActionDescriptor(
  val title: String,
  val body: String,
  val category: String,
  val colorHex: Int,
  val failed: Boolean,
  val inferredTarget: NotificationTarget?,
)

/** Title + body shown on the device for one saved / deleted / updated action (web `notify.js` wording). */
data class SarimToastNote(val title: String, val body: String)

/**
 * Port of the web `notify.js` toast rules.
 * - [isActionToast]: a success message about a save / delete / update. These are shown as ONE device notification
 *   and no in-app toast ("one surface per action"). Every other message stays an in-app toast only.
 * - [describe]: friendly title + body (explanation table, otherwise Saved / Deleted / Updated / Record recovered).
 */
object SarimToastNotes {
  private val ACTION_RE = Regex(
    "\\b(saved?|delet\\w*|remov\\w*|updat\\w*|edit\\w*|record\\w*|added|add|creat\\w*|restor\\w*|recover\\w*|transfer\\w*|settl\\w*|collect\\w*|reconcil\\w*|merg\\w*|clos\\w*|clear\\w*|chang\\w*|submitted|applied)\\b",
    RegexOption.IGNORE_CASE,
  )
  private val NOT_ACTION_RE = Regex(
    "saved to|saved as|copied|shared|downloaded|uploaded|exported|\\bpdf\\b|\\bimage\\b|loading|syncing|preparing|generating|opening|checking|connecting|welcome|offline|back online",
    RegexOption.IGNORE_CASE,
  )
  private val FAILURE_RE = Regex(
    "\\b(failed|could not|couldn't|cannot|can't|unable|error|not saved|invalid|denied)\\b",
    RegexOption.IGNORE_CASE,
  )
  private val TAGS_RE = Regex("<[^>]*>")
  private val SPACES_RE = Regex("\\s+")
  private val LEADING_JUNK_RE = Regex("^[^\\p{L}\\p{N}\"'(]+")

  fun clean(message: String): String {
    var t = message.replace(TAGS_RE, " ").replace(SPACES_RE, " ").trim()
    t = t.replace(LEADING_JUNK_RE, "").trim()
    return if (t.length > 180) t.take(177) + "\u2026" else t
  }

  fun isActionToast(message: String): Boolean {
    val t = clean(message)
    return t.length >= 4 && ACTION_RE.containsMatchIn(t) && !NOT_ACTION_RE.containsMatchIn(t) && !FAILURE_RE.containsMatchIn(t)
  }

  private class Row(val re: Regex, val make: (MatchResult) -> SarimToastNote)

  private fun row(pattern: String, make: (MatchResult) -> SarimToastNote) = Row(Regex(pattern, RegexOption.IGNORE_CASE), make)

  // Rows of the web `_EXPLAIN` table that describe successful actions, in the same order.
  private val ROWS = listOf(
    row("transaction saved!\\s*(\\d+) sales entries reconciled") { m ->
      val n = m.groupValues[1]
      SarimToastNote("Payment saved", "The payment was recorded and $n related sales ${if (n == "1") "entry was" else "entries were"} marked as settled.")
    },
    row("material saved successfully") { SarimToastNote("Raw material saved", "Raw material inventory was updated with the new stock and cost.") },
    row("^(.+?) added as user$") { m -> SarimToastNote("New user added", "${m.groupValues[1]} was added as a user.") },
    row("^(.+?) added$") { m -> SarimToastNote("New entry added", "${m.groupValues[1]} was added successfully.") },
    row("location confirmed for (.+?) after") { m -> SarimToastNote("Customer location confirmed", "${m.groupValues[1]}\u2019s location was saved after 3 consistent visits.") },
    row("unlinked from (.+)") { m -> SarimToastNote("Supplier unlinked", "The material is no longer linked to ${m.groupValues[1]}.") },
    row("linked to (.+)") { m -> SarimToastNote("Supplier linked", "The material is now linked to ${m.groupValues[1]}.") },
  )

  fun explain(text: String): SarimToastNote? {
    for (r in ROWS) {
      val m = r.re.find(text) ?: continue
      return runCatching { r.make(m) }.getOrNull() ?: continue
    }
    return null
  }

  fun genericNote(text: String): SarimToastNote {
    val title = when {
      Regex("delet|remov|clear", RegexOption.IGNORE_CASE).containsMatchIn(text) -> "Deleted"
      Regex("updat|edit|chang|apply|applied", RegexOption.IGNORE_CASE).containsMatchIn(text) -> "Updated"
      Regex("restor|recover", RegexOption.IGNORE_CASE).containsMatchIn(text) -> "Record recovered"
      else -> "Saved"
    }
    return SarimToastNote(title, text.replace(Regex("\\s*[!.]+$"), "") + ".")
  }

  /** Note for an action toast, or null when [message] is not a save / delete / update confirmation. */
  fun describe(message: String): SarimToastNote? {
    if (!isActionToast(message)) return null
    val t = clean(message)
    return explain(t) ?: genericNote(t)
  }
}

object SarimActionClassifier {
  const val COLOR_GREEN = 0xFF2E7D5B.toInt()
  const val COLOR_CYAN = 0xFF2D7A85.toInt()
  const val COLOR_AMBER = 0xFFC4822B.toInt()
  const val COLOR_RED = 0xFFC75446.toInt()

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
      "network" in m || "offline" in m || "unavailable" in m ->
        "No connection. Your change is saved on this device and will upload automatically."
      else -> msg.take(140)
    }
  }

  fun describeAction(
    message: String,
    explicitFailed: Boolean = false,
    explicitTitle: String? = null,
  ): SarimActionDescriptor {
    val clean = message.trim()
    val lower = clean.lowercase()
    val failed = explicitFailed || listOf("failed", "could not", "couldn't", "error", "unable").any { it in lower }

    val (category, inferredTarget) = when {
      "recycle bin" in lower -> "Recycle Bin" to NotificationTarget("view", "recycle-bin")
      "rep " in lower || "rep customer" in lower -> "Rep Sales" to NotificationTarget("view", "tab:rep")
      "sale" in lower || "collection" in lower || "money out" in lower || "customer" in lower ->
        "Sales" to NotificationTarget("view", "tab:sales")
      "ledger" in lower -> "Daily Ledger" to NotificationTarget("view", "daily-ledger")
      "calculator" in lower || "settlement" in lower || "mix" in lower ->
        "Calculator" to NotificationTarget("view", "tab:calc")
      "factory" in lower || "batch" in lower || "formula" in lower || "material" in lower || "purchase" in lower ->
        "Factory" to NotificationTarget("view", "tab:factory")
      "production" in lower || "transfer" in lower || "return" in lower ->
        "Production" to NotificationTarget("view", "tab:prod")
      "payment" in lower || "expense" in lower || "entity" in lower || "transaction" in lower ->
        "Payments" to NotificationTarget("view", "tab:payments")
      "approval" in lower || "approved" in lower || "discarded" in lower ->
        "Approvals" to NotificationTarget("view", "approvals")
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

    return SarimActionDescriptor(
      title = title,
      body = body,
      category = category,
      colorHex = color,
      failed = failed,
      inferredTarget = inferredTarget,
    )
  }
}

/** One classified user action queued for batched notification delivery. */
data class SarimActionItem(
  val title: String,
  val body: String,
  val category: String,
  val colorHex: Int,
  val failed: Boolean,
  val target: NotificationTarget?,
  /** Generic save/delete/update confirmation derived from a status message (merged away by an explaining event). */
  val isToast: Boolean = false,
)

/** Batched, rate-limited notification summary ready for Android NotificationCompat or Desktop SystemTray. */
data class SarimBatchedActionNotification(
  val title: String,
  val contentText: String,
  val summaryText: String,
  val subText: String,
  val accentColor: Int,
  val failedCount: Int,
  val items: List<SarimActionItem>,
  val singleTarget: NotificationTarget?,
)

/**
 * Shared startup-quiet, de-duplication, batching, and burst-limiting controller used by
 * both Android [OwnActionNotifier] and Desktop [com.example.desktop.DesktopPlatform].
 */
class SarimOwnActionBatcher(
  private val clockMs: () -> Long = { System.currentTimeMillis() },
  private val scheduleFlush: (delayMs: Long, flushFn: () -> Unit) -> AutoCloseable?,
  private val onFlush: (SarimBatchedActionNotification) -> Unit,
) {
  private val lock = Any()
  private val startedAt = clockMs()
  private val queue = LinkedHashMap<String, SarimActionItem>()
  private val recent = LinkedHashMap<String, Long>()
  private val posted = ArrayDeque<Long>()
  private var firstQueuedAt = 0L
  private var pendingTimer: AutoCloseable? = null
  private var lastExplicitAt: Long? = null

  fun notifyStatus(message: String, target: NotificationTarget? = null) {
    val clean = message.trim()
    if (clean.isEmpty() || !SarimActionClassifier.isActionMessage(clean)) return
    if (explainedRecently()) return
    enqueue(buildStatusItem(clean, target))
  }

  /** Web: an explaining event notification already told the story, so the generic toast adds nothing (6 s window). */
  private fun explainedRecently(): Boolean = synchronized(lock) {
    val at = lastExplicitAt
    at != null && clockMs() - at < EXPLICIT_SUPPRESS_MS
  }

  /**
   * Web `sendDeviceNotification` event for a transaction saved on this device ("Sale recorded", "Payment updated").
   * Any generic toast notification still waiting in the queue is merged into it. False = dropped by a gate.
   */
  fun notifyEvent(event: SarimLocalTxEvent): Boolean {
    val (category, tab) = when (event.key) {
      "rep" -> "Rep Sales" to "rep"
      "sales" -> "Sales" to "sales"
      "transactions" -> "Payments" to "transactions"
      "expenses" -> "Payments" to "expenses"
      else -> "Production" to "production"
    }
    val item = SarimActionItem(
      title = event.title,
      body = event.body,
      category = category,
      colorHex = if (event.edited) SarimActionClassifier.COLOR_CYAN else SarimActionClassifier.COLOR_GREEN,
      failed = false,
      target = NotificationTarget(k = tab, id = event.id),
    )
    return synchronized(lock) {
      val accepted = enqueueChecked(item)
      if (accepted) {
        lastExplicitAt = clockMs()
        queue.entries.removeAll { it.value.isToast }
      }
      accepted
    }
  }

  /**
   * Like [notifyStatus] for web "action toasts" only (saved / deleted / updated). Returns true when a device
   * notification is queued (or an identical one was just shown); false means the caller must show the message
   * in-app instead (not an action toast, startup quiet window, or burst limit).
   */
  fun tryNotifyStatus(message: String, target: NotificationTarget? = null): Boolean {
    val clean = message.trim()
    if (clean.isEmpty() || !SarimToastNotes.isActionToast(clean)) return false
    if (explainedRecently()) return true
    return enqueueChecked(buildStatusItem(clean, target))
  }

  private fun buildStatusItem(clean: String, target: NotificationTarget?): SarimActionItem {
    val d = SarimActionClassifier.describeAction(clean)
    val note = if (d.failed) null else SarimToastNotes.describe(clean)
    return SarimActionItem(
      title = note?.title ?: d.title,
      body = note?.body ?: d.body,
      category = d.category,
      colorHex = d.colorHex,
      failed = d.failed,
      target = target ?: d.inferredTarget,
      isToast = true,
    )
  }

  fun notifyFailure(title: String, detail: String, target: NotificationTarget? = null) {
    val d = SarimActionClassifier.describeAction(detail.ifBlank { title }, explicitFailed = true, explicitTitle = title)
    enqueue(
      SarimActionItem(
        title = d.title,
        body = d.body,
        category = d.category,
        colorHex = d.colorHex,
        failed = true,
        target = target ?: d.inferredTarget,
      )
    )
  }

  fun enqueue(item: SarimActionItem) {
    enqueueChecked(item)
  }

  /** Queues [item]; false when it was dropped by the startup-quiet window or the burst limit. */
  fun enqueueChecked(item: SarimActionItem): Boolean {
    val prevTimer: AutoCloseable?
    val wait: Long
    synchronized(lock) {
      val now = clockMs()
      if (now - startedAt < STARTUP_QUIET_MS) return false
      recent.entries.removeAll { now - it.value > DEDUPE_MS }
      val dedupeKey = "${item.title}|${item.body}"
      if (recent.containsKey(dedupeKey)) return true
      while (posted.isNotEmpty() && now - posted.first() > BURST_WINDOW_MS) posted.removeFirst()
      if (posted.size >= BURST_LIMIT) return false
      recent[dedupeKey] = now
      if (queue.isEmpty()) firstQueuedAt = now
      queue[dedupeKey] = item
      prevTimer = pendingTimer
      pendingTimer = null
      wait = minOf(QUIET_MS, (firstQueuedAt + MAX_WAIT_MS - now).coerceAtLeast(0L))
    }
    runCatching { prevTimer?.close() }
    val nextTimer = scheduleFlush(wait) { flush() }
    synchronized(lock) {
      if (queue.isNotEmpty() && pendingTimer == null) {
        pendingTimer = nextTimer
      } else {
        runCatching { nextTimer?.close() }
      }
    }
    return true
  }

  fun flush() {
    val items: List<SarimActionItem>
    synchronized(lock) {
      pendingTimer = null
      items = queue.values.toList()
      queue.clear()
      if (items.isEmpty()) return
      val now = clockMs()
      while (posted.isNotEmpty() && now - posted.first() > BURST_WINDOW_MS) {
        posted.removeFirst()
      }
      if (posted.size >= BURST_LIMIT) return
      posted.addLast(now)
    }
    onFlush(formatBatch(items))
  }

  fun release() {
    val timerToClose: AutoCloseable?
    synchronized(lock) {
      queue.clear()
      timerToClose = pendingTimer
      pendingTimer = null
    }
    runCatching { timerToClose?.close() }
  }

  companion object {
    const val DEDUPE_MS = 15_000L
    const val QUIET_MS = 600L
    const val MAX_WAIT_MS = 2_000L
    const val EXPLICIT_SUPPRESS_MS = 6_000L
    const val STARTUP_QUIET_MS = 4_000L
    const val BURST_LIMIT = 4
    const val BURST_WINDOW_MS = 30_000L

    fun formatBatch(items: List<SarimActionItem>): SarimBatchedActionNotification {
      val first = items.first()
      val failedCount = items.count { it.failed }
      val title = when {
        items.size == 1 -> first.title
        failedCount == items.size -> "$failedCount actions need attention"
        failedCount > 0 -> "${items.size} updates · $failedCount failed"
        else -> "${items.size} workspace actions completed"
      }
      val subText = if (items.size == 1) {
        first.category
      } else {
        items.map { it.category }.distinct().take(2).joinToString(" · ")
      }
      val accentColor = when {
        failedCount > 0 -> SarimActionClassifier.COLOR_RED
        items.size == 1 -> first.colorHex
        else -> SarimActionClassifier.COLOR_GREEN
      }
      val summaryText = when {
        items.size == 1 -> first.category
        failedCount > 0 -> "$failedCount failed · ${items.size - failedCount} succeeded"
        else -> "All ${items.size} changes saved"
      }
      val contentText = if (items.size == 1) first.body else "${first.title}: ${first.body}"
      return SarimBatchedActionNotification(
        title = title,
        contentText = contentText,
        summaryText = summaryText,
        subText = subText,
        accentColor = accentColor,
        failedCount = failedCount,
        items = items,
        singleTarget = items.singleOrNull()?.target,
      )
    }
  }
}

