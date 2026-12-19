package com.example.data.remote

import com.example.platform.SarimJsonArray
import com.example.platform.SarimJsonObject
import platform.Foundation.NSUserDefaults

/** Persists the shared [SarimFirestoreRestClient] auth session on iOS using `NSUserDefaults`. */
class IosAuthSessionStore(
  private val defaults: NSUserDefaults = NSUserDefaults.standardUserDefaults,
) : SarimAuthSessionStore {

  override fun load(): SarimAuthSession? = runCatching {
    val raw = defaults.stringForKey(KEY_SESSION) ?: return null
    val json = SarimJsonObject(raw)
    val uid = json.optString("uid")
    val refresh = json.optString("refreshToken")
    if (uid.isBlank() || refresh.isBlank()) return null
    val providersArr = json.optJSONArray("providers")
    val providers = if (providersArr != null) {
      (0 until providersArr.length()).mapNotNull { providersArr.optString(it).takeIf(String::isNotBlank) }
    } else listOf("password")
    SarimAuthSession(
      uid = uid,
      email = json.optString("email"),
      displayName = json.optString("displayName"),
      idToken = json.optString("idToken"),
      refreshToken = refresh,
      expiresAtMs = json.optLong("expiresAtMs", 0L),
      providers = providers.ifEmpty { listOf("password") },
    )
  }.getOrNull()

  override fun save(session: SarimAuthSession?) {
    if (session == null) {
      defaults.removeObjectForKey(KEY_SESSION)
      return
    }
    val json = SarimJsonObject()
      .put("uid", session.uid)
      .put("email", session.email)
      .put("displayName", session.displayName)
      .put("idToken", session.idToken)
      .put("refreshToken", session.refreshToken)
      .put("expiresAtMs", session.expiresAtMs)
      .put("providers", SarimJsonArray(session.providers))
      .toString()
    defaults.setObject(json, forKey = KEY_SESSION)
  }

  private companion object {
    const val KEY_SESSION = "sarim.firebase_auth_session"
  }
}
