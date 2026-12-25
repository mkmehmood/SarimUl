package com.example.data.local.prefs

import com.example.data.model.AccountSessionInfo
import com.example.data.model.AppThemeMode
import com.example.data.model.HapticIntensity
import com.example.data.model.OverviewPanel
import com.example.data.model.SoundIntensity
import com.example.data.local.codec.JsonCodecs

/**
 * Single source of truth for preference normalization, theme cycling, snippet bounds/encoding,
 * and session save/clear rules shared by Android DataStore, Desktop properties, and iOS UserDefaults.
 */
object AppPrefsRules {
  const val MAX_SNIPPETS: Int = 30
  const val MAX_SNIPPET_LENGTH: Int = 500

  fun nextThemeMode(current: AppThemeMode): AppThemeMode = when (current) {
    AppThemeMode.DARK -> AppThemeMode.AUTO
    AppThemeMode.AUTO -> AppThemeMode.LIGHT
    AppThemeMode.LIGHT -> AppThemeMode.DARK
  }

  fun parseThemeMode(raw: String?): AppThemeMode =
    AppThemeMode.entries.firstOrNull { it.name == raw } ?: AppThemeMode.DARK

  fun parseHaptic(raw: String?): HapticIntensity =
    HapticIntensity.entries.firstOrNull { it.name == raw } ?: HapticIntensity.MEDIUM

  fun parseSound(raw: String?): SoundIntensity =
    SoundIntensity.entries.firstOrNull { it.name == raw } ?: SoundIntensity.STANDARD

  fun parseOverviewPanel(raw: String?): OverviewPanel =
    OverviewPanel.entries.firstOrNull { it.name == raw } ?: OverviewPanel.ANALYTICS

  fun normalizeSnippets(list: List<String>): List<String> =
    list.asSequence()
      .map { it.take(MAX_SNIPPET_LENGTH) }
      .filter { it.isNotBlank() }
      .take(MAX_SNIPPETS)
      .toList()

  fun encodeSnippets(list: List<String>): String =
    JsonCodecs.encodeStrings(normalizeSnippets(list))

  /**
   * Decodes snippets encoded as a JSON array; falls back to the legacy Desktop `\u001F` delimiter
   * so existing Desktop preferences upgrade transparently on next save.
   */
  fun decodeSnippets(raw: String?): List<String> {
    if (raw.isNullOrBlank()) return emptyList()
    val trimmed = raw.trim()
    val decoded = if (trimmed.startsWith("[")) {
      JsonCodecs.decodeStrings(trimmed)
    } else {
      raw.split('\u001F')
    }
    return normalizeSnippets(decoded)
  }

  fun resolveSavedEmailOnSessionSave(info: AccountSessionInfo, currentSavedEmail: String): String =
    info.email.ifBlank { currentSavedEmail }
}
