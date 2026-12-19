package com.example.ui.navigation

import com.example.platform.epochMillis

import com.example.data.model.MainTab
import com.example.data.model.StandaloneScreen
/**
 * Limited memory of where the person was, so a relaunch after Android reclaims the app (or a relock) puts them
 * back on the tab or detail screen they had open. Only safe, read-oriented screens are remembered: forms,
 * restore/close-year and other one-shot flows are deliberately forgotten, and memory expires after [MAX_AGE_MS].
 */
object NavMemory {
  /** How long a remembered location stays valid. */
  const val MAX_AGE_MS: Long = 15 * 60 * 1000L

  sealed interface Target {
    data class Tab(val tab: MainTab) : Target
    data class Screen(val screen: StandaloneScreen) : Target
  }

  private fun enc(s: String) = com.example.platform.SarimUrlCodec.encode(s)
  private fun dec(s: String) = com.example.platform.SarimUrlCodec.decode(s)

  /** Compact text for the current location, or null when it should not be remembered. */
  fun encode(tab: MainTab, screen: StandaloneScreen?): String? = when (screen) {
    null -> "tab:${tab.name}"
    StandaloneScreen.Settings -> "settings"
    StandaloneScreen.Approvals -> "approvals"
    StandaloneScreen.DailyLedger -> "ledger"
    is StandaloneScreen.CustomerDetails -> "customer:${enc(screen.customerId)}"
    is StandaloneScreen.RepCustomerDetails -> "rep:${enc(screen.customerId)}"
    is StandaloneScreen.EntityDetails -> "entity:${enc(screen.entityId)}"
    is StandaloneScreen.ExpenseDetails -> "expense:${enc(screen.expenseName)}"
    else -> null
  }

  fun decode(raw: String): Target? {
    val kind = raw.substringBefore(':')
    val arg = raw.substringAfter(':', "").let { if (it.isEmpty()) null else runCatching { dec(it) }.getOrNull() }
    return when (kind) {
      "tab" -> MainTab.entries.firstOrNull { it.name == arg }?.let { Target.Tab(it) }
      "settings" -> Target.Screen(StandaloneScreen.Settings)
      "approvals" -> Target.Screen(StandaloneScreen.Approvals)
      "ledger" -> Target.Screen(StandaloneScreen.DailyLedger)
      "customer" -> arg?.takeIf { it.isNotBlank() }?.let { Target.Screen(StandaloneScreen.CustomerDetails(it)) }
      "rep" -> arg?.takeIf { it.isNotBlank() }?.let { Target.Screen(StandaloneScreen.RepCustomerDetails(it)) }
      "entity" -> arg?.takeIf { it.isNotBlank() }?.let { Target.Screen(StandaloneScreen.EntityDetails(it)) }
      "expense" -> arg?.takeIf { it.isNotBlank() }?.let { Target.Screen(StandaloneScreen.ExpenseDetails(it)) }
      else -> null
    }
  }

  fun isFresh(savedAtMs: Long, nowMs: Long = epochMillis()): Boolean =
    savedAtMs > 0L && nowMs - savedAtMs in 0..MAX_AGE_MS
}
