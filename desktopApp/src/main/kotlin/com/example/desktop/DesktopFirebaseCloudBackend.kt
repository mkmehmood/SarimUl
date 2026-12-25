package com.example.desktop

import com.example.data.remote.firestore.SarimAuthSession
import com.example.data.remote.firestore.SarimAuthSessionStore
import com.example.data.remote.firestore.SarimFirebaseEndpoints
import com.example.data.remote.firestore.SarimFirebaseRestConfig
import com.example.data.remote.firestore.SarimFirestoreRestClient
import com.example.data.remote.notifications.SarimPushNotifier
import com.example.data.remote.notifications.SarimPushNotifierClient
import com.example.data.remote.sync.SyncUser
import com.example.util.OwnerFilePermissions
import java.io.File
import java.util.Properties

data class DesktopSyncUser(
  override val uid: String,
  override val displayName: String?,
  override val email: String?,
) : SyncUser

data class FirebaseEndpoints(
  val firestoreOrigin: String = "https://firestore.googleapis.com",
  val identityToolkitOrigin: String = "https://identitytoolkit.googleapis.com",
  val secureTokenOrigin: String = "https://securetoken.googleapis.com",
)

/**
 * File-backed [SarimAuthSessionStore] for Compose Desktop (`~/.sarim/auth_session.properties`),
 * restricted to owner-only POSIX permissions.
 */
class DesktopAuthSessionStore(
  private val home: File = File(System.getProperty("user.home"), ".sarim"),
) : SarimAuthSessionStore {
  private val sessionFile = File(home, "auth_session.properties")

  override fun load(): SarimAuthSession? = runCatching {
    if (!sessionFile.exists()) return null
    val p = Properties()
    sessionFile.inputStream().use { p.load(it) }
    val uid = p.getProperty("uid")?.trim().orEmpty()
    val refresh = p.getProperty("refreshToken")?.trim().orEmpty()
    if (uid.isBlank() || refresh.isBlank()) return null
    val providers = p.getProperty("providers")
      ?.split(",")
      ?.map { it.trim() }
      ?.filter { it.isNotBlank() }
      ?.takeIf { it.isNotEmpty() }
      ?: listOf("password")
    SarimAuthSession(
      uid = uid,
      email = p.getProperty("email")?.trim()?.lowercase().orEmpty(),
      displayName = p.getProperty("displayName")?.trim().orEmpty(),
      idToken = p.getProperty("idToken")?.trim().orEmpty(),
      refreshToken = refresh,
      expiresAtMs = p.getProperty("expiresAt")?.toLongOrNull() ?: 0L,
      providers = providers,
    )
  }.getOrNull()

  override fun save(session: SarimAuthSession?) {
    if (session == null) {
      if (sessionFile.exists()) sessionFile.delete()
      return
    }
    OwnerFilePermissions.restrictDir(home)
    val p = Properties().apply {
      setProperty("uid", session.uid)
      setProperty("email", session.email)
      setProperty("displayName", session.displayName)
      setProperty("idToken", session.idToken)
      setProperty("refreshToken", session.refreshToken)
      setProperty("expiresAt", session.expiresAtMs.toString())
      setProperty("providers", session.providers.joinToString(","))
    }
    sessionFile.outputStream().use { p.store(it, "Sarim desktop Firebase auth session") }
    OwnerFilePermissions.restrictFile(sessionFile)
  }
}

/**
 * Thin Compose Desktop wrapper around the single shared Ktor-based [SarimFirestoreRestClient]
 * in `commonMain`, ensuring Desktop and iOS run the exact same cloud sync engine.
 */
class DesktopFirebaseCloudBackend(
  config: DesktopFirebaseConfig = DesktopFirebaseConfig.load(),
  home: File = File(System.getProperty("user.home"), ".sarim"),
  onNetworkObserved: (Boolean) -> Unit = {},
  onSelfPasswordUpdated: (uid: String, newPassword: String) -> Unit = { _, _ -> },
  offlinePasswordVerifier: (uid: String, password: String) -> Boolean? = { _, _ -> null },
  pushNotifier: SarimPushNotifierClient = SarimPushNotifier.defaultClient,
  endpoints: FirebaseEndpoints = FirebaseEndpoints(),
  pollIntervalMs: Long = 4_000L,
  fullScanIntervalMs: Long = 600_000L,
) : SarimFirestoreRestClient(
  config = SarimFirebaseRestConfig(apiKey = config.apiKey, projectId = config.projectId),
  sessionStore = DesktopAuthSessionStore(home),
  onNetworkObserved = onNetworkObserved,
  onSelfPasswordUpdated = onSelfPasswordUpdated,
  offlinePasswordVerifier = offlinePasswordVerifier,
  pushNotifier = pushNotifier,
  endpoints = SarimFirebaseEndpoints(
    firestoreOrigin = endpoints.firestoreOrigin,
    identityToolkitOrigin = endpoints.identityToolkitOrigin,
    secureTokenOrigin = endpoints.secureTokenOrigin,
  ),
  pollIntervalMs = pollIntervalMs,
  fullScanIntervalMs = fullScanIntervalMs,
)
