package com.example.desktop

import com.example.data.local.AppPrefs
import com.example.data.local.UserPrefs
import com.example.data.model.AccountSessionInfo
import com.example.data.model.AppThemeMode
import com.example.data.model.HapticIntensity
import com.example.data.model.OverviewPanel
import com.example.data.model.SoundIntensity
import com.example.security.SarimLockSecretCodec
import com.example.util.OwnerFilePermissions
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.Properties
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** [AppPrefs] persisted to ~/.sarim/prefs.properties with owner-only permissions. */
class DesktopPrefs(home: File = File(System.getProperty("user.home"), ".sarim")) : AppPrefs {
  private val file = File(home, "prefs.properties")
  private val props = Properties().also { p ->
    runCatching { if (file.exists()) file.inputStream().use { p.load(it) } }
  }
  private val state = MutableStateFlow(load())
  override val prefsFlow: Flow<UserPrefs> = state.asStateFlow()

  private inline fun <reified E : Enum<E>> enumOf(key: String, default: E): E =
    props.getProperty(key)?.let { n -> enumValues<E>().firstOrNull { it.name == n } } ?: default

  private fun load(): UserPrefs = UserPrefs(
    themeMode = enumOf("themeMode", AppThemeMode.DARK),
    hapticIntensity = enumOf("haptic", HapticIntensity.MEDIUM),
    soundIntensity = enumOf("sound", SoundIntensity.STANDARD),
    fingerprintLockEnabled = props.getProperty("fingerprintLock")?.toBooleanStrictOrNull() ?: false,
    savedEmail = props.getProperty("savedEmail").orEmpty(),
    activeOverviewPanel = enumOf("overviewPanel", OverviewPanel.ANALYTICS),
    lastSyncMillis = props.getProperty("lastSync")?.toLongOrNull() ?: 0L,
    offlineModeActive = props.getProperty("offline")?.toBooleanStrictOrNull() ?: false,
    snippets = props.getProperty("snippets").orEmpty().split('\u001F').filter { it.isNotBlank() },
    cachedSessionJson = props.getProperty("sessionJson").orEmpty(),
    sessionStartMillis = props.getProperty("sessionStart")?.toLongOrNull() ?: 0L,
    lastHandledYearCloseSignal = props.getProperty("yearClose")?.toLongOrNull() ?: 0L,
  )

  private fun persistProps() {
    runCatching {
      OwnerFilePermissions.restrictDir(file.parentFile)
      file.outputStream().use { props.store(it, "Sarim desktop preferences") }
      OwnerFilePermissions.restrictFile(file)
    }
  }

  private fun put(key: String, value: String, update: (UserPrefs) -> UserPrefs) {
    props.setProperty(key, value)
    persistProps()
    state.value = update(state.value)
  }

  override suspend fun setLastSync(millis: Long) = put("lastSync", millis.toString()) { it.copy(lastSyncMillis = millis) }

  override suspend fun cycleTheme(current: AppThemeMode) {
    val all = AppThemeMode.entries
    val next = all[(all.indexOf(current) + 1) % all.size]
    put("themeMode", next.name) { it.copy(themeMode = next) }
  }

  override suspend fun setHaptic(intensity: HapticIntensity) = put("haptic", intensity.name) { it.copy(hapticIntensity = intensity) }
  override suspend fun setSound(intensity: SoundIntensity) = put("sound", intensity.name) { it.copy(soundIntensity = intensity) }
  override suspend fun setFingerprintLock(enabled: Boolean) = put("fingerprintLock", enabled.toString()) { it.copy(fingerprintLockEnabled = enabled) }
  override suspend fun setSavedEmail(email: String) = put("savedEmail", email) { it.copy(savedEmail = email) }
  override suspend fun setOverviewPanel(panel: OverviewPanel) = put("overviewPanel", panel.name) { it.copy(activeOverviewPanel = panel) }
  override suspend fun setOfflineMode(active: Boolean) = put("offline", active.toString()) { it.copy(offlineModeActive = active) }
  override suspend fun saveSnippets(list: List<String>) = put("snippets", list.joinToString("\u001F")) { it.copy(snippets = list) }

  /** Stores a PBKDF2-HMAC-SHA512 hash of [password] bound to [uid] via shared [SarimLockSecretCodec]. */
  @OptIn(ExperimentalEncodingApi::class)
  fun saveLockSecret(uid: String, password: String) {
    val encoded = SarimLockSecretCodec.create(uid, password) ?: return
    props.setProperty("lockSecretUid", encoded.uid)
    props.setProperty("lockSecretAlgo", encoded.algo)
    props.setProperty("lockSecretSalt", encoded.saltBase64)
    props.setProperty("lockSecretHash", encoded.hashBase64)
    persistProps()
  }

  fun hasLockSecret(uid: String): Boolean =
    uid.isNotBlank() &&
      props.getProperty("lockSecretUid") == uid &&
      !props.getProperty("lockSecretSalt").isNullOrBlank() &&
      !props.getProperty("lockSecretHash").isNullOrBlank()

  @OptIn(ExperimentalEncodingApi::class)
  fun verifyLockSecret(uid: String, entered: String): Boolean {
    if (!hasLockSecret(uid) || entered.isEmpty()) return false
    val saltB64 = props.getProperty("lockSecretSalt").orEmpty()
    val hashB64 = props.getProperty("lockSecretHash").orEmpty()
    val algo = props.getProperty("lockSecretAlgo").orEmpty()
    val record = SarimLockSecretCodec.EncodedLockSecret(
      uid = uid,
      algo = algo,
      saltBase64 = saltB64,
      hashBase64 = hashB64,
    )
    if (algo == SarimLockSecretCodec.ALGO_PBKDF2_SHA512_V3) {
      return SarimLockSecretCodec.verify(record, uid, entered)
    }
    // Transparent upgrade from legacy SHA-256 v1 to shared PBKDF2-HMAC-SHA512 v3 on valid unlock.
    val salt = runCatching { Base64.decode(saltB64) }.getOrNull() ?: return false
    val expected = runCatching { Base64.decode(hashB64) }.getOrNull() ?: return false
    if (algo.isEmpty() && com.example.platform.PlatformCrypto.constantTimeEquals(
        expected,
        SarimLockSecretCodec.legacySha256(salt, uid, entered),
      )
    ) {
      saveLockSecret(uid, entered)
      return true
    }
    return false
  }

  override suspend fun saveAccountSession(info: AccountSessionInfo) {
    props.setProperty("sessionJson", info.toJson())
    if (info.email.isNotBlank()) props.setProperty("savedEmail", info.email)
    persistProps()
    state.value = state.value.copy(
      cachedSessionJson = info.toJson(),
      savedEmail = info.email.ifBlank { state.value.savedEmail },
    )
  }

  override suspend fun readCachedAccountSession(): AccountSessionInfo? =
    AccountSessionInfo.fromJson(state.value.cachedSessionJson)

  override suspend fun clearAccountSession() {
    props.remove("sessionJson")
    props.remove("sessionStart")
    props.remove("lockSecretUid")
    props.remove("lockSecretAlgo")
    props.remove("lockSecretSalt")
    props.remove("lockSecretHash")
    props.setProperty("offline", "false")
    persistProps()
    state.value = state.value.copy(cachedSessionJson = "", sessionStartMillis = 0L, offlineModeActive = false)
  }

  override suspend fun setSessionStartMillis(millis: Long) = put("sessionStart", millis.toString()) { it.copy(sessionStartMillis = millis) }
  override suspend fun getSessionStartMillis(): Long = state.value.sessionStartMillis
  override suspend fun setLastHandledYearCloseSignal(ts: Long) = put("yearClose", ts.toString()) { it.copy(lastHandledYearCloseSignal = ts) }
  override suspend fun getLastHandledYearCloseSignal(): Long = state.value.lastHandledYearCloseSignal
}
