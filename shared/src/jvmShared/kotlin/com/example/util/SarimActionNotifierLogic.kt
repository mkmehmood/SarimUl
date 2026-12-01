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

object SarimActionClassifier {
  const val COLOR_GREEN = 0xFF10B981.toInt()
  const val COLOR_CYAN = 0xFF06B6D4.toInt()
  const val COLOR_AMBER = 0xFFF59E0B.toInt()
  const val COLOR_RED = 0xFFEF4444.toInt()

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
