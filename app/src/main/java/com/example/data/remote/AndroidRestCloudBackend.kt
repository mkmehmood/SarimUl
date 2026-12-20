package com.example.data.remote

import android.app.Application
import android.content.Context
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

/**
 * Android [SarimAuthSessionStore] kept in app-private SharedPreferences, so the shared REST engine can
 * restore the signed-in session after a restart (and from WorkManager workers) without the Firebase SDK.
 */
class AndroidAuthSessionStore(context: Context) : SarimAuthSessionStore {
  private val prefs = context.applicationContext.getSharedPreferences("sarim_rest_auth_session", Context.MODE_PRIVATE)

  override fun load(): SarimAuthSession? {
    val uid = prefs.getString("uid", null)?.trim().orEmpty()
    val refresh = prefs.getString("refreshToken", null)?.trim().orEmpty()
    if (uid.isBlank() || refresh.isBlank()) return null
    val providers = prefs.getString("providers", null)
      ?.split(",")?.map { it.trim() }?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() }
      ?: listOf("password")
    return SarimAuthSession(
      uid = uid,
      email = prefs.getString("email", "").orEmpty(),
      displayName = prefs.getString("displayName", "").orEmpty(),
      idToken = prefs.getString("idToken", "").orEmpty(),
      refreshToken = refresh,
      expiresAtMs = prefs.getLong("expiresAt", 0L),
      providers = providers,
    )
  }

  override fun save(session: SarimAuthSession?) {
    prefs.edit().apply {
      if (session == null) {
        clear()
      } else {
        putString("uid", session.uid)
        putString("email", session.email)
        putString("displayName", session.displayName)
        putString("idToken", session.idToken)
        putString("refreshToken", session.refreshToken)
        putLong("expiresAt", session.expiresAtMs)
        putString("providers", session.providers.joinToString(","))
      }
    }.apply()
  }
}

private fun androidRestConfig(app: Application): SarimFirebaseRestConfig {
  val options = FirebaseApp.getApps(app).firstOrNull()?.options
  return SarimFirebaseRestConfig(apiKey = options?.apiKey.orEmpty(), projectId = options?.projectId.orEmpty())
}

/**
 * Android entry point to the single shared Ktor-based [SarimFirestoreRestClient] (the same sync engine
 * Desktop and iOS run). Only the pieces that need Android APIs live here: the persistent session store
 * and Firebase Cloud Messaging token registration.
 *
 * Not wired into the app yet: `FirebaseSyncManager` (Firebase SDK) is still the Android default until
 * the Google "unified" sign-in and account-linking flows are ported onto this engine.
 */
class AndroidRestCloudBackend(
  private val app: Application,
  onNetworkObserved: (Boolean) -> Unit = {},
  onSelfPasswordUpdated: (uid: String, newPassword: String) -> Unit = { _, _ -> },
  offlinePasswordVerifier: (uid: String, password: String) -> Boolean? = { _, _ -> null },
  pushNotifier: SarimPushNotifierClient = SarimPushNotifier.defaultClient,
) : SarimFirestoreRestClient(
  config = androidRestConfig(app),
  sessionStore = AndroidAuthSessionStore(app),
  onNetworkObserved = onNetworkObserved,
  onSelfPasswordUpdated = onSelfPasswordUpdated,
  offlinePasswordVerifier = offlinePasswordVerifier,
  pushNotifier = pushNotifier,
) {
  override suspend fun registerPushToken(): Result<Unit> {
    val user = currentSyncUser() ?: return Result.failure(IllegalStateException("Not signed in"))
    return try {
      val rootUid = resolveWorkspaceRootUid()
      val token = FirebaseMessaging.getInstance().token.await()
      val docId = SarimPush.pushDocId(user.uid, SarimPush.deviceId(app))
      val data = mapOf(
        "uid" to user.uid,
        "token" to token,
        "platform" to "android",
        "updatedAt" to SarimServerTimestamp,
      )
      pushSingletonDoc(SarimPush.COL_FCM_TOKENS, docId, data).getOrThrow()
      SarimPush.rememberTokenRoot(app, rootUid)
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w("Push", "Could not register push token: ${e.message}")
      Result.failure(e)
    }
  }

  override suspend fun removePushToken() {
    val uid = currentSyncUser()?.uid
    if (SarimPush.tokenRoot(app) != null && uid != null) {
      runCatching {
        commitCollectionChanges(SarimPush.COL_FCM_TOKENS, listOf(SarimPush.pushDocId(uid, SarimPush.deviceId(app))), emptyList())
      }
    }
    SarimPush.rememberTokenRoot(app, null)
    runCatching { FirebaseMessaging.getInstance().deleteToken().await() }
  }
}
