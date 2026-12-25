package com.example.data.remote.notifications

/**
 * Shared notification deep-link target constants and parser used across push handlers,
 * activity feeds, and platform hosts.
 */
object SarimNotificationTargets {
  val TARGET_KEYS = setOf(
    "sales",
    "rep",
    "transactions",
    "expenses",
    "production",
    "factory",
    "clients",
    "customer",
    "entity",
    "calculator",
    "daily_ledger",
  )

  val VIEW_IDS = setOf(
    "approvals",
    "recycle-bin",
    "store-manager",
    "formula-store",
    "daily-ledger",
    "tab:sales",
    "tab:rep",
    "tab:prod",
    "tab:calc",
    "tab:factory",
    "tab:payments",
  )

  fun parseTarget(
    raw: String?,
    explicitKey: String? = null,
    explicitId: String? = null,
  ): NotificationTarget? {
    val kStr: String
    val idStr: String
    if (!explicitKey.isNullOrBlank() && !explicitId.isNullOrBlank()) {
      kStr = explicitKey.trim()
      idStr = explicitId.trim()
    } else if (!raw.isNullOrBlank()) {
      val trimmed = raw.trim()
      val idx = trimmed.indexOf(':')
      if (idx < 1) return null
      kStr = trimmed.substring(0, idx).trim()
      idStr = trimmed.substring(idx + 1).trim()
    } else {
      return null
    }
    if (idStr.isEmpty()) return null
    if (kStr == "view") {
      return if (idStr in VIEW_IDS) NotificationTarget(kStr, idStr) else null
    }
    return if (kStr in TARGET_KEYS) NotificationTarget(kStr, idStr) else null
  }
}
