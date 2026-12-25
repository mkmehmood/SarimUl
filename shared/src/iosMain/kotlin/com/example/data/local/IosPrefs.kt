package com.example.data.local

import com.example.data.model.AccountSessionInfo
import com.example.data.model.AppThemeMode
import com.example.data.model.HapticIntensity
import com.example.data.model.OverviewPanel
import com.example.data.model.SoundIntensity
import com.example.platform.IosKeychain
import com.example.security.SarimLockSecretCodec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import platform.Foundation.NSUserDefaults
import com.example.data.local.prefs.AppPrefs
import com.example.data.local.prefs.AppPrefsRules
import com.example.data.local.prefs.UserPrefs

/**
 * iOS [AppPrefs] backed by `NSUserDefaults.standardUserDefaults` (and Keychain for lock secrets),
 * sharing all rules with Android and Desktop via [AppPrefsRules].
 */
class IosPrefs(
  private val defaults: NSUserDefaults = NSUserDefaults.standardUserDefaults,
) : AppPrefs {

  private val state = MutableStateFlow(loadSnapshot())
  override val prefsFlow: Flow<UserPrefs> = state.asStateFlow()

  private fun loadSnapshot(): UserPrefs = UserPrefs(
    themeMode = AppPrefsRules.parseThemeMode(defaults.stringForKey(KEY_THEME)),
    hapticIntensity = AppPrefsRules.parseHaptic(defaults.stringForKey(KEY_HAPTIC)),
    soundIntensity = AppPrefsRules.parseSound(defaults.stringForKey(KEY_SOUND)),
    fingerprintLockEnabled = defaults.boolForKey(KEY_LOCK),
    savedEmail = defaults.stringForKey(KEY_EMAIL).orEmpty(),
    activeOverviewPanel = AppPrefsRules.parseOverviewPanel(defaults.stringForKey(KEY_PANEL)),
    lastSyncMillis = defaults.doubleForKey(KEY_LAST_SYNC).toLong(),
    offlineModeActive = defaults.boolForKey(KEY_OFFLINE),
    snippets = AppPrefsRules.decodeSnippets(defaults.stringForKey(KEY_SNIPPETS)),
    cachedSessionJson = defaults.stringForKey(KEY_SESSION_JSON).orEmpty(),
    sessionStartMillis = defaults.doubleForKey(KEY_SESSION_START).toLong(),
    lastHandledYearCloseSignal = defaults.doubleForKey(KEY_YEAR_CLOSE_TS).toLong(),
  )

  private fun refresh() {
    state.value = loadSnapshot()
  }

  override suspend fun cycleTheme(current: AppThemeMode) {
    val next = AppPrefsRules.nextThemeMode(current)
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
    defaults.setObject(AppPrefsRules.encodeSnippets(list), forKey = KEY_SNIPPETS)
    refresh()
  }

  /** Stores a PBKDF2-HMAC-SHA512 hash of [password] bound to [uid] in the iOS Keychain. */
  fun saveLockSecret(uid: String, password: String) {
    val encoded = SarimLockSecretCodec.create(uid, password) ?: return
    val payload = listOf(encoded.uid, encoded.algo, encoded.saltBase64, encoded.hashBase64).joinToString("|")
    IosKeychain.setString(KEY_LOCK_SECRET, payload)
  }

  fun hasLockSecret(uid: String): Boolean {
    if (uid.isBlank()) return false
    val parts = IosKeychain.getString(KEY_LOCK_SECRET)?.split('|') ?: return false
    return parts.size == 4 && parts[0] == uid && parts[2].isNotBlank() && parts[3].isNotBlank()
  }

  fun verifyLockSecret(uid: String, entered: String): Boolean {
    if (uid.isBlank() || entered.isEmpty()) return false
    val parts = IosKeychain.getString(KEY_LOCK_SECRET)?.split('|') ?: return false
    if (parts.size != 4 || parts[0] != uid) return false
    val record = SarimLockSecretCodec.EncodedLockSecret(
      uid = parts[0],
      algo = parts[1],
      saltBase64 = parts[2],
      hashBase64 = parts[3],
    )
    return SarimLockSecretCodec.verify(record, uid, entered)
  }

  override suspend fun saveAccountSession(info: AccountSessionInfo) {
    defaults.setObject(info.toJson(), forKey = KEY_SESSION_JSON)
    val resolvedEmail = AppPrefsRules.resolveSavedEmailOnSessionSave(
      info,
      defaults.stringForKey(KEY_EMAIL).orEmpty(),
    )
    if (resolvedEmail.isNotBlank()) defaults.setObject(resolvedEmail, forKey = KEY_EMAIL)
    refresh()
  }

  override suspend fun readCachedAccountSession(): AccountSessionInfo? {
    val raw = defaults.stringForKey(KEY_SESSION_JSON)
    return if (raw.isNullOrBlank()) null else AccountSessionInfo.fromJson(raw)
  }

  override suspend fun clearAccountSession() {
    defaults.removeObjectForKey(KEY_SESSION_JSON)
    defaults.removeObjectForKey(KEY_SESSION_START)
    defaults.setBool(false, forKey = KEY_OFFLINE)
    IosKeychain.delete(KEY_LOCK_SECRET)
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
    const val KEY_LOCK_SECRET = "sarim.lock_secret_v3"
  }
}
