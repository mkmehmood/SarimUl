package com.example.desktop

import com.example.data.local.AppPrefs
import com.example.data.local.UserPrefs
import com.example.data.model.AccountSessionInfo
import com.example.data.model.AppThemeMode
import com.example.data.model.HapticIntensity
import com.example.data.model.OverviewPanel
import com.example.data.model.SoundIntensity
import com.example.util.OwnerFilePermissions
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Properties
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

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
    themeMode = enumOf("themeMode", AppThemeMode.LIGHT),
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

  /** Stores a PBKDF2-HMAC-SHA256 hash of [password] bound to [uid] for offline & instant desktop App Lock unlock. */
  fun saveLockSecret(uid: String, password: String) {
    if (uid.isBlank() || password.isEmpty()) return
    val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
    val digest = pbkdf2Secret(salt, uid, password)
    val enc = Base64.getEncoder()
    props.setProperty("lockSecretUid", uid)
    props.setProperty("lockSecretAlgo", LOCK_ALGO_PBKDF2_V2)
    props.setProperty("lockSecretSalt", enc.encodeToString(salt))
    props.setProperty("lockSecretHash", enc.encodeToString(digest))
    persistProps()
  }

  fun hasLockSecret(uid: String): Boolean =
    uid.isNotBlank() &&
      props.getProperty("lockSecretUid") == uid &&
      !props.getProperty("lockSecretSalt").isNullOrBlank() &&
      !props.getProperty("lockSecretHash").isNullOrBlank()

  fun verifyLockSecret(uid: String, entered: String): Boolean {
    if (!hasLockSecret(uid) || entered.isEmpty()) return false
    val dec = Base64.getDecoder()
    val salt = runCatching { dec.decode(props.getProperty("lockSecretSalt")) }.getOrNull() ?: return false
    val expected = runCatching { dec.decode(props.getProperty("lockSecretHash")) }.getOrNull() ?: return false
    val algo = props.getProperty("lockSecretAlgo").orEmpty()
    if (algo == LOCK_ALGO_PBKDF2_V2) {
      return MessageDigest.isEqual(expected, pbkdf2Secret(salt, uid, entered))
    }
    // Transparent legacy v1 upgrade to PBKDF2-HMAC-SHA256 upon valid verification
    val legacyMatch = MessageDigest.isEqual(expected, legacySha256Secret(salt, uid, entered))
    if (legacyMatch) {
      saveLockSecret(uid, entered)
    }
    return legacyMatch
  }

  private fun pbkdf2Secret(salt: ByteArray, uid: String, secret: String): ByteArray {
    val input = (uid + "\u0000" + secret).toCharArray()
    val spec = PBEKeySpec(input, salt, PBKDF2_ITERATIONS, 256)
    return try {
      SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    } finally {
      spec.clearPassword()
    }
  }

  private fun legacySha256Secret(salt: ByteArray, uid: String, secret: String): ByteArray {
    val md = MessageDigest.getInstance("SHA-256")
    md.update(salt)
    md.update(uid.toByteArray(Charsets.UTF_8))
    md.update(0)
    md.update(secret.toByteArray(Charsets.UTF_8))
    return md.digest()
  }

  companion object {
    internal const val LOCK_ALGO_PBKDF2_V2 = "pbkdf2_v2"
    private const val PBKDF2_ITERATIONS = 120_000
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
