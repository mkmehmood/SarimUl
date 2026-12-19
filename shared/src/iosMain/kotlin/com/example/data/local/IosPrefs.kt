package com.example.data.local

import com.example.data.model.AccountSessionInfo
import com.example.data.model.AppThemeMode
import com.example.data.model.HapticIntensity
import com.example.data.model.OverviewPanel
import com.example.data.model.SoundIntensity
import com.example.platform.SarimJsonArray
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import platform.Foundation.NSUserDefaults

/**
 * iOS [AppPrefs] backed by `NSUserDefaults.standardUserDefaults`, mirroring Android DataStore
 * and Desktop preferences.
 */
class IosPrefs(
  private val defaults: NSUserDefaults = NSUserDefaults.standardUserDefaults,
) : AppPrefs {

  private val state = MutableStateFlow(loadSnapshot())
  override val prefsFlow: Flow<UserPrefs> = state.asStateFlow()

  private fun loadSnapshot(): UserPrefs {
    val themeRaw = defaults.stringForKey(KEY_THEME)
    val hapticRaw = defaults.stringForKey(KEY_HAPTIC)
    val soundRaw = defaults.stringForKey(KEY_SOUND)
    val panelRaw = defaults.stringForKey(KEY_PANEL)
    val snippetsJson = defaults.stringForKey(KEY_SNIPPETS).orEmpty()
    val snippets = runCatching {
      val arr = SarimJsonArray(snippetsJson)
      (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
    }.getOrDefault(emptyList())

    return UserPrefs(
      themeMode = runCatching { AppThemeMode.valueOf(themeRaw ?: "") }.getOrDefault(AppThemeMode.DARK),
      hapticIntensity = runCatching { HapticIntensity.valueOf(hapticRaw ?: "") }.getOrDefault(HapticIntensity.MEDIUM),
      soundIntensity = runCatching { SoundIntensity.valueOf(soundRaw ?: "") }.getOrDefault(SoundIntensity.STANDARD),
      fingerprintLockEnabled = defaults.boolForKey(KEY_LOCK),
      savedEmail = defaults.stringForKey(KEY_EMAIL).orEmpty(),
      activeOverviewPanel = runCatching { OverviewPanel.valueOf(panelRaw ?: "") }.getOrDefault(OverviewPanel.ANALYTICS),
      lastSyncMillis = defaults.doubleForKey(KEY_LAST_SYNC).toLong(),
      offlineModeActive = defaults.boolForKey(KEY_OFFLINE),
      snippets = snippets,
      cachedSessionJson = defaults.stringForKey(KEY_SESSION_JSON).orEmpty(),
      sessionStartMillis = defaults.doubleForKey(KEY_SESSION_START).toLong(),
      lastHandledYearCloseSignal = defaults.doubleForKey(KEY_YEAR_CLOSE_TS).toLong(),
    )
  }

  private fun refresh() {
    state.value = loadSnapshot()
  }

  override suspend fun cycleTheme(current: AppThemeMode) {
    val next = when (current) {
      AppThemeMode.DARK -> AppThemeMode.LIGHT
      AppThemeMode.LIGHT -> AppThemeMode.AUTO
      AppThemeMode.AUTO -> AppThemeMode.DARK
    }
    defaults.setObject(next.name, forKey = KEY_THEME)
    refresh()
  }

  override suspend fun setHaptic(intensity: HapticIntensity) {
    defaults.setObject(intensity.name, forKey = KEY_HAPTIC)
    refresh()
  }

  override suspend fun setSound(intensity: SoundIntensity) {
    defaults.setObject(intensity.name, forKey = KEY_SOUND)
    refresh()
  }

  override suspend fun setFingerprintLock(enabled: Boolean) {
    defaults.setBool(enabled, forKey = KEY_LOCK)
    refresh()
  }

  override suspend fun setSavedEmail(email: String) {
    defaults.setObject(email, forKey = KEY_EMAIL)
    refresh()
  }

  override suspend fun setOverviewPanel(panel: OverviewPanel) {
    defaults.setObject(panel.name, forKey = KEY_PANEL)
    refresh()
  }

  override suspend fun setOfflineMode(active: Boolean) {
    defaults.setBool(active, forKey = KEY_OFFLINE)
    refresh()
  }

  override suspend fun setLastSync(millis: Long) {
    defaults.setDouble(millis.toDouble(), forKey = KEY_LAST_SYNC)
    refresh()
  }

  override suspend fun saveSnippets(list: List<String>) {
    defaults.setObject(SarimJsonArray(list).toString(), forKey = KEY_SNIPPETS)
    refresh()
  }

  override suspend fun saveAccountSession(info: AccountSessionInfo) {
    defaults.setObject(info.toJson(), forKey = KEY_SESSION_JSON)
    refresh()
  }

  override suspend fun readCachedAccountSession(): AccountSessionInfo? {
    val raw = defaults.stringForKey(KEY_SESSION_JSON)
    return if (raw.isNullOrBlank()) null else AccountSessionInfo.fromJson(raw)
  }

  override suspend fun clearAccountSession() {
    defaults.removeObjectForKey(KEY_SESSION_JSON)
    refresh()
  }

  override suspend fun setSessionStartMillis(millis: Long) {
    defaults.setDouble(millis.toDouble(), forKey = KEY_SESSION_START)
    refresh()
  }

  override suspend fun getSessionStartMillis(): Long = defaults.doubleForKey(KEY_SESSION_START).toLong()

  override suspend fun setLastHandledYearCloseSignal(ts: Long) {
    defaults.setDouble(ts.toDouble(), forKey = KEY_YEAR_CLOSE_TS)
    refresh()
  }

  override suspend fun getLastHandledYearCloseSignal(): Long = defaults.doubleForKey(KEY_YEAR_CLOSE_TS).toLong()

  private companion object {
    const val KEY_THEME = "sarim.theme_mode"
    const val KEY_HAPTIC = "sarim.haptic"
    const val KEY_SOUND = "sarim.sound"
    const val KEY_LOCK = "sarim.biometric_lock"
    const val KEY_EMAIL = "sarim.saved_email"
    const val KEY_PANEL = "sarim.overview_panel"
    const val KEY_LAST_SYNC = "sarim.last_sync_ms"
    const val KEY_OFFLINE = "sarim.offline_mode"
    const val KEY_SNIPPETS = "sarim.snippets_json"
    const val KEY_SESSION_JSON = "sarim.cached_session_json"
    const val KEY_SESSION_START = "sarim.session_start_ms"
    const val KEY_YEAR_CLOSE_TS = "sarim.year_close_ts"
  }
}
