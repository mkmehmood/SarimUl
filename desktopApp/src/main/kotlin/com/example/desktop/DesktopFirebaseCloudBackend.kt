package com.example.desktop

import com.example.data.local.AppAccountEntity
import com.example.data.local.ApprovalRequestEntity
import com.example.data.local.DeletionTombstoneEntity
import com.example.data.local.NdappOutboxEntity
import com.example.data.model.AccountSessionInfo
import com.example.data.model.RolesHelper
import com.example.data.remote.AdminAccountPrepareResult
import com.example.data.remote.AdminPasswordUpdateResult
import com.example.data.remote.CloudBackend
import com.example.data.remote.LiveConfigDocCloudState
import com.example.data.remote.LiveFirestoreDiagnostics
import com.example.data.remote.LoginRateLimiter
import com.example.data.remote.PendingSubmitItem
import com.example.data.remote.RealtimeSyncCallbacks
import com.example.data.remote.SarimPushNotifier
import com.example.data.remote.SarimPushNotifierClient
import com.example.data.remote.SarimFirestorePullMappers
import com.example.data.remote.SarimFirestoreSchema
import com.example.data.remote.SessionCheckResult
import com.example.data.remote.SyncUser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.Properties
import java.util.concurrent.atomic.AtomicInteger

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

private data class DesktopAuthSession(
  val uid: String,
  val email: String,
  val displayName: String,
  val idToken: String,
  val refreshToken: String,
  val expiresAtMs: Long,
  val providers: List<String> = listOf("password"),
) {
  fun toSyncUser(): DesktopSyncUser = DesktopSyncUser(
    uid = uid,
    displayName = displayName.takeIf { it.isNotBlank() },
    email = email.takeIf { it.isNotBlank() },
  )
}

private class HttpStatusException(
  val statusCode: Int,
  val rawBody: String,
  val firebaseErrorCode: String,
  override val message: String,
) : RuntimeException(message)

/**
 * Full Firebase Auth + Firestore REST implementation of [CloudBackend] for Compose Desktop,
 * providing real online/offline parity with Android [FirebaseSyncManager] and using the Room
 * database layer as the sole offline data store.
 */
class DesktopFirebaseCloudBackend(
  private val config: DesktopFirebaseConfig = DesktopFirebaseConfig.load(),
  private val home: File = File(System.getProperty("user.home"), ".sarim"),
  private val onNetworkObserved: (Boolean) -> Unit = {},
  private val onSelfPasswordUpdated: (uid: String, newPassword: String) -> Unit = { _, _ -> },
  private val offlinePasswordVerifier: (uid: String, password: String) -> Boolean? = { _, _ -> null },
  private val pushNotifier: SarimPushNotifierClient = SarimPushNotifier.defaultClient,
  private val endpoints: FirebaseEndpoints = FirebaseEndpoints(),
  private val pollIntervalMs: Long = 4_000L,
) : CloudBackend {

  private val http = HttpClient.newBuilder()
    .connectTimeout(Duration.ofSeconds(10))
    .build()

  private val sessionFile = File(home, "auth_session.properties")
  private val sessionLock = Any()
  private val tokenRefreshMutex = Mutex()
  private val listenerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  @Volatile private var authSession: DesktopAuthSession? = loadPersistedSession()
  private val _authStateFlow = MutableStateFlow<SyncUser?>(authSession?.toSyncUser())
  val authStateFlow: StateFlow<SyncUser?> = _authStateFlow.asStateFlow()

  @Volatile private var cachedWorkspaceUid: Pair<String, String>? = null
  @Volatile private var lastEmitPingAt: Long = 0L
  @Volatile private var lastSeenPingTs: Long = 0L
  @Volatile private var listenerJob: Job? = null
  @Volatile override var onQuotaEvent: ((reads: Int, writes: Int) -> Unit)? = null

  val isFirebaseConfigured: Boolean
    get() = config.isConfigured

  private fun recordQuota(reads: Int = 0, writes: Int = 0) {
    if (reads > 0 || writes > 0) {
      onQuotaEvent?.invoke(reads, writes)
    }
  }

  private fun firestoreOrigin(): String = endpoints.firestoreOrigin.trimEnd('/')
  private fun identityToolkitOrigin(): String = endpoints.identityToolkitOrigin.trimEnd('/')
  private fun secureTokenOrigin(): String = endpoints.secureTokenOrigin.trimEnd('/')

  private fun docRoot(): String = "projects/${config.projectId}/databases/(default)/documents"
  private fun firestoreBaseUrl(): String = "${firestoreOrigin()}/v1/${docRoot()}"
  private fun enc(segment: String): String =
    URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20")

  // =====================================================================
  // Session Persistence & Firebase Auth REST
  // =====================================================================

  private fun loadPersistedSession(): DesktopAuthSession? = runCatching {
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
    DesktopAuthSession(
      uid = uid,
      email = p.getProperty("email")?.trim()?.lowercase().orEmpty(),
      displayName = p.getProperty("displayName")?.trim().orEmpty(),
      idToken = p.getProperty("idToken")?.trim().orEmpty(),
      refreshToken = refresh,
      expiresAtMs = p.getProperty("expiresAt")?.toLongOrNull() ?: 0L,
      providers = providers,
    )
  }.getOrNull()

  private fun persistSession(session: DesktopAuthSession?) {
    synchronized(sessionLock) {
      authSession = session
      runCatching {
        if (session == null) {
          if (sessionFile.exists()) sessionFile.delete()
        } else {
          com.example.util.OwnerFilePermissions.restrictDir(home)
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
          com.example.util.OwnerFilePermissions.restrictFile(sessionFile)
        }
      }
      _authStateFlow.value = session?.toSyncUser()
    }
  }

  override fun currentSyncUser(): SyncUser? = synchronized(sessionLock) { authSession?.toSyncUser() }

  fun signOut() {
    stopRealtimeListeners()
    cachedWorkspaceUid = null
    lastSeenPingTs = 0L
    lastEmitPingAt = 0L
    persistSession(null)
    LoginRateLimiter.recordSuccess()
  }

  internal fun reloadSessionFromDisk() {
    synchronized(sessionLock) {
      val loaded = loadPersistedSession()
      authSession = loaded
      _authStateFlow.value = loaded?.toSyncUser()
      cachedWorkspaceUid = null
    }
  }

  private suspend fun httpRequest(
    method: String,
    url: String,
    body: String? = null,
    bearerToken: String? = null,
    formEncoded: Boolean = false,
  ): Pair<Int, String> = withContext(Dispatchers.IO) {
    if (!com.example.util.SafeExternalUrls.isHttpsOrLocalTest(url, allowLoopbackHttp = true)) {
      throw IOException("Blocked insecure non-HTTPS request.")
    }
    val builder = HttpRequest.newBuilder()
      .uri(URI.create(url))
      .timeout(Duration.ofSeconds(15))
    if (bearerToken != null) {
      builder.header("Authorization", "Bearer $bearerToken")
    }
    when (method) {
      "GET" -> builder.GET()
      "DELETE" -> builder.DELETE()
      "POST", "PATCH" -> {
        builder.header(
          "Content-Type",
          if (formEncoded) "application/x-www-form-urlencoded" else "application/json; charset=utf-8",
        )
        builder.method(method, HttpRequest.BodyPublishers.ofString(body ?: "{}"))
      }
      else -> builder.method(method, HttpRequest.BodyPublishers.ofString(body ?: ""))
    }
    try {
      val resp = http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
      onNetworkObserved(true)
      resp.statusCode() to resp.body()
    } catch (e: IOException) {
      onNetworkObserved(false)
      throw e
    }
  }

  private fun parseFirebaseError(status: Int, body: String): HttpStatusException {
    val obj = runCatching { JSONObject(body) }.getOrNull()
    val err = obj?.optJSONObject("error")
    val rawMsg = err?.optString("message")?.trim().orEmpty()
    val statusStr = err?.optString("status")?.trim().orEmpty()
    val code = rawMsg.substringBefore(" :").trim().ifBlank { statusStr }
    return HttpStatusException(
      statusCode = status,
      rawBody = body,
      firebaseErrorCode = code,
      message = rawMsg.ifBlank { "HTTP $status" },
    )
  }

  private fun mapAuthErrorMessage(code: String, fallback: String): String = when {
    code == "INVALID_EMAIL" -> "Please enter a valid email address."
    code in setOf("INVALID_PASSWORD", "EMAIL_NOT_FOUND", "INVALID_LOGIN_CREDENTIALS", "INVALID_CREDENTIAL") ->
      "Invalid email or password. Verify your credentials or contact the administrator."
    code == "EMAIL_EXISTS" -> "An account already exists with this email."
    code.startsWith("WEAK_PASSWORD") -> "Password must be at least 6 characters."
    code == "USER_DISABLED" -> "This dealer account has been disabled."
    code == "OPERATION_NOT_ALLOWED" -> "Email/Password sign-in is disabled in Firebase Console for this project."
    code == "TOO_MANY_ATTEMPTS_TRY_LATER" -> "Too many attempts. Please wait a moment and try again."
    code == "EXPIRED_OOB_CODE" -> "This password reset link has expired. Request a new reset email."
    code == "INVALID_OOB_CODE" -> "This password reset link is invalid or was already used. Request a new reset email."
    else -> fallback.ifBlank { "Authentication failed." }
  }

  override suspend fun signInWithCredentials(email: String, password: String): Result<SyncUser> =
    signInWithEmailPassword(email, password)

  suspend fun signInWithEmailPassword(email: String, password: String): Result<SyncUser> {
    if (!isFirebaseConfigured) {
      return Result.failure(IllegalStateException("Firebase is not configured. Check app/google-services.json."))
    }
    if (LoginRateLimiter.isLockedOut()) {
      return Result.failure(IllegalStateException(LoginRateLimiter.lockoutMessage()))
    }
    val backoff = LoginRateLimiter.backoffMs()
    if (backoff > 0L) {
      delay(backoff)
      if (LoginRateLimiter.isLockedOut()) {
        return Result.failure(IllegalStateException(LoginRateLimiter.lockoutMessage()))
      }
    }
    val cleanEmail = email.trim().lowercase()
    return try {
      val payload = JSONObject()
        .put("email", cleanEmail)
        .put("password", password)
        .put("returnSecureToken", true)
        .toString()
      val (status, resp) = httpRequest(
        method = "POST",
        url = "${identityToolkitOrigin()}/v1/accounts:signInWithPassword?key=${config.apiKey}",
        body = payload,
      )
      if (status !in 200..299) {
        val err = parseFirebaseError(status, resp)
        if (err.firebaseErrorCode != "USER_DISABLED") {
          LoginRateLimiter.recordFailure()
        }
        val msg = if (LoginRateLimiter.isLockedOut()) {
          LoginRateLimiter.lockoutMessage(accountLocked = true)
        } else {
          mapAuthErrorMessage(err.firebaseErrorCode, err.message)
        }
        return Result.failure(IllegalStateException(msg))
      }
      val json = JSONObject(resp)
      val expiresSec = json.optString("expiresIn", "3600").toLongOrNull() ?: 3600L
      val session = DesktopAuthSession(
        uid = json.getString("localId"),
        email = json.optString("email", cleanEmail).lowercase(),
        displayName = json.optString("displayName", ""),
        idToken = json.getString("idToken"),
        refreshToken = json.getString("refreshToken"),
        expiresAtMs = System.currentTimeMillis() + (expiresSec * 1000L),
        providers = listOf("password"),
      )
      cachedWorkspaceUid = null
      persistSession(session)
      LoginRateLimiter.recordSuccess()
      Result.success(session.toSyncUser())
    } catch (e: CancellationException) {
      throw e
    } catch (_: IOException) {
      Result.failure(IllegalStateException("Internet connection is required to sign in."))
    } catch (e: Exception) {
      Result.failure(IllegalStateException(e.localizedMessage ?: "Sign-in failed."))
    }
  }

  private suspend fun ensureValidIdToken(forceRefresh: Boolean = false): String = tokenRefreshMutex.withLock {
    val cur = authSession ?: throw IllegalStateException("User must be signed in before syncing with Firestore.")
    if (!forceRefresh && cur.idToken.isNotBlank() && System.currentTimeMillis() < cur.expiresAtMs - 60_000L) {
      return@withLock cur.idToken
    }
    if (!isFirebaseConfigured) {
      throw IllegalStateException("Firebase is not configured.")
    }
    val form = "grant_type=refresh_token&refresh_token=${enc(cur.refreshToken)}"
    val (status, body) = httpRequest(
      method = "POST",
      url = "${secureTokenOrigin()}/v1/token?key=${config.apiKey}",
      body = form,
      formEncoded = true,
    )
    if (status !in 200..299) {
      val err = parseFirebaseError(status, body)
      if (err.firebaseErrorCode in setOf("TOKEN_EXPIRED", "USER_DISABLED", "USER_NOT_FOUND", "INVALID_REFRESH_TOKEN")) {
        persistSession(null)
        cachedWorkspaceUid = null
      }
      throw err
    }
    val json = JSONObject(body)
    val expiresSec = json.optString("expires_in", "3600").toLongOrNull() ?: 3600L
    val refreshed = cur.copy(
      idToken = json.getString("id_token"),
      refreshToken = json.optString("refresh_token", cur.refreshToken),
      expiresAtMs = System.currentTimeMillis() + (expiresSec * 1000L),
    )
    persistSession(refreshed)
    refreshed.idToken
  }

  private suspend fun firestoreAuthedRequest(
    method: String,
    url: String,
    body: String? = null,
  ): Pair<Int, String> {
    var token = ensureValidIdToken(forceRefresh = false)
    var res = httpRequest(method, url, body, bearerToken = token)
    if (res.first == 401) {
      token = ensureValidIdToken(forceRefresh = true)
      res = httpRequest(method, url, body, bearerToken = token)
    }
    return res
  }

  private suspend fun getDocumentOrNull(relPath: String): MutableMap<String, Any>? {
    val encodedPath = relPath.split("/").joinToString("/") { enc(it) }
    val url = "${firestoreBaseUrl()}/$encodedPath"
    val (status, body) = firestoreAuthedRequest("GET", url)
    if (status == 404) return null
    if (status !in 200..299) throw parseFirebaseError(status, body)
    return FirestoreValueCodec.decodeFields(JSONObject(body).optJSONObject("fields"))
  }

  private suspend fun commitWrites(writes: List<JSONObject>) {
    if (writes.isEmpty()) return
    val url = "${firestoreBaseUrl()}:commit"
    val payload = JSONObject().put("writes", JSONArray(writes)).toString()
    val (status, body) = firestoreAuthedRequest("POST", url, payload)
    if (status !in 200..299) throw parseFirebaseError(status, body)
  }

  private suspend fun runSingleFieldEqualityQuery(
    parentRelPath: String?,
    collectionId: String,
    fieldPath: String,
    equalValue: String,
  ): List<Pair<String, MutableMap<String, Any>>> {
    val parentPrefix = if (parentRelPath.isNullOrBlank()) docRoot() else "${docRoot()}/${parentRelPath.split("/").joinToString("/") { enc(it) }}"
    val url = "${firestoreOrigin()}/v1/$parentPrefix:runQuery"
    val queryObj = JSONObject().put(
      "structuredQuery",
      JSONObject()
        .put("from", JSONArray().put(JSONObject().put("collectionId", collectionId)))
        .put(
          "where",
          JSONObject().put(
            "fieldFilter",
            JSONObject()
              .put("field", JSONObject().put("fieldPath", fieldPath))
              .put("op", "EQUAL")
              .put("value", JSONObject().put("stringValue", equalValue)),
          ),
        ),
    )
    val (status, body) = firestoreAuthedRequest("POST", url, queryObj.toString())
    if (status !in 200..299) throw parseFirebaseError(status, body)
    val arr = JSONArray(body)
    val results = mutableListOf<Pair<String, MutableMap<String, Any>>>()
    for (i in 0 until arr.length()) {
      val row = arr.optJSONObject(i) ?: continue
      val doc = row.optJSONObject("document") ?: continue
      results += FirestoreValueCodec.decodeDocument(doc)
    }
    return results
  }

  private fun requireUserId(): String {
    val uid = synchronized(sessionLock) { authSession?.uid }
    if (uid.isNullOrBlank()) {
      throw IllegalStateException("User must be signed in before syncing with Firestore.")
    }
    return uid
  }

  override fun clearCachedWorkspace() {
    cachedWorkspaceUid = null
  }

  override suspend fun resolveWorkspaceRootUid(): String {
    val uid = requireUserId()
    cachedWorkspaceUid?.let { (forUid, ownerUid) ->
      if (forUid == uid) return ownerUid
    }
    val resolved = try {
      val doc = getDocumentOrNull("users/$uid")
      val owner = doc?.get("ownerUid")?.toString()?.trim()
      if (!owner.isNullOrBlank() && owner != uid) owner else uid
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      uid
    }
    cachedWorkspaceUid = uid to resolved
    return resolved
  }

  override suspend fun checkUserApprovedAndLoadSession(user: SyncUser, isOnline: Boolean): SessionCheckResult {
    if (!isOnline || !isFirebaseConfigured) {
      return SessionCheckResult.OfflineFallback
    }
    val uid = user.uid
    val email = (user.email ?: "").trim().lowercase()
    return try {
      val response = withTimeoutOrNull(8_000L) {
        firestoreAuthedRequest("GET", "${firestoreBaseUrl()}/users/${enc(uid)}")
      } ?: return SessionCheckResult.OfflineFallback
      val (status, body) = response
      when {
        status == 404 -> {
          signOut()
          SessionCheckResult.Denied(
            "No workspace profile is linked to this sign-in ($email). Contact the administrator."
          )
        }
        status == 403 -> {
          signOut()
          SessionCheckResult.Denied("Access denied. You do not have permission to use this app.")
        }
        status == 401 -> {
          if (authSession == null) {
            SessionCheckResult.Denied("Your sign-in session expired. Please sign in again.")
          } else {
            SessionCheckResult.OfflineFallback
          }
        }
        status !in 200..299 -> SessionCheckResult.OfflineFallback
        else -> {
          val fields = FirestoreValueCodec.decodeFields(JSONObject(body).optJSONObject("fields"))
          verifyUserDocAndPatchLogin(uid, email, user.displayName.orEmpty(), fields)
        }
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: HttpStatusException) {
      when {
        e.firebaseErrorCode == "USER_DISABLED" -> {
          signOut()
          SessionCheckResult.Denied("This dealer account has been disabled.")
        }
        e.statusCode == 403 -> {
          signOut()
          SessionCheckResult.Denied("Access denied. You do not have permission to use this app.")
        }
        e.statusCode == 401 || (e.statusCode == 400 && authSession == null) -> {
          if (authSession == null) {
            SessionCheckResult.Denied("Your sign-in session expired. Please sign in again.")
          } else {
            SessionCheckResult.OfflineFallback
          }
        }
        else -> SessionCheckResult.OfflineFallback
      }
    } catch (_: Exception) {
      SessionCheckResult.OfflineFallback
    }
  }

  private suspend fun verifyUserDocAndPatchLogin(
    uid: String,
    email: String,
    fallbackName: String,
    data: Map<String, Any?>,
  ): SessionCheckResult {
    if (data["approved"] == false) {
      signOut()
      return SessionCheckResult.Denied(
        "Access denied. Your account has been suspended. Contact the administrator."
      )
    }
    val info = RolesHelper.accountInfoFromDoc(
      data = data,
      uid = uid,
      email = email,
      fallbackDisplayName = fallbackName,
    )
    cachedWorkspaceUid = uid to (info.ownerUid?.takeIf { it.isNotBlank() } ?: uid)

    runCatching {
      val fullName = "${docRoot()}/users/${enc(uid)}"
      val existingProviders = (data["authProviders"] as? List<*>)
        ?.mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotBlank() } }
        .orEmpty()
      val sessionProviders = synchronized(sessionLock) { authSession?.providers }.orEmpty()
      val mergedProviders = (existingProviders + sessionProviders).ifEmpty { listOf("password") }.distinct()
      synchronized(sessionLock) {
        authSession?.takeIf { it.uid == uid }?.let { cur ->
          if (cur.providers != mergedProviders) {
            persistSession(cur.copy(providers = mergedProviders))
          }
        }
      }
      val patch = mapOf(
        "authProviders" to mergedProviders,
        "lastLoginAt" to System.currentTimeMillis(),
      )
      commitWrites(listOf(FirestoreValueCodec.buildCommitWrite(fullName, patch, merge = true)))
    }
    return SessionCheckResult.Allowed(info)
  }

  override suspend fun verifyCurrentUserPassword(password: String): Result<Unit> {
    if (!isFirebaseConfigured) return Result.success(Unit)
    val session = synchronized(sessionLock) { authSession } ?: return Result.success(Unit)
    if ("password" !in session.providers) return Result.success(Unit)
    val email = session.email.takeIf { it.isNotBlank() } ?: return Result.success(Unit)
    return try {
      val payload = JSONObject()
        .put("email", email)
        .put("password", password)
        .put("returnSecureToken", true)
        .toString()
      val (status, resp) = httpRequest(
        method = "POST",
        url = "${identityToolkitOrigin()}/v1/accounts:signInWithPassword?key=${config.apiKey}",
        body = payload,
      )
      if (status in 200..299) {
        if (session.uid.isNotBlank()) onSelfPasswordUpdated(session.uid, password)
        Result.success(Unit)
      } else {
        val err = parseFirebaseError(status, resp)
        val msg = if (err.firebaseErrorCode in setOf("INVALID_PASSWORD", "INVALID_LOGIN_CREDENTIALS", "INVALID_CREDENTIAL")) {
          "The confirmation password does not match your account password."
        } else {
          mapAuthErrorMessage(err.firebaseErrorCode, err.message)
        }
        Result.failure(IllegalStateException(msg))
      }
    } catch (e: CancellationException) {
      throw e
    } catch (_: IOException) {
      when (offlinePasswordVerifier(session.uid, password)) {
        true -> Result.success(Unit)
        false -> Result.failure(IllegalStateException("The confirmation password does not match your account password."))
        null -> Result.failure(IllegalStateException("Internet connection is required to verify your account password."))
      }
    } catch (e: Exception) {
      Result.failure(IllegalStateException(e.localizedMessage ?: "Unable to verify password."))
    }
  }

  override suspend fun sendPasswordReset(email: String): Result<Unit> {
    if (!isFirebaseConfigured) {
      return Result.failure(IllegalStateException("Firebase is not configured. Password reset requires cloud auth."))
    }
    val address = email.trim()
    return try {
      val payload = JSONObject()
        .put("requestType", "PASSWORD_RESET")
        .put("email", address)
        .toString()
      val (status, resp) = httpRequest(
        method = "POST",
        url = "${identityToolkitOrigin()}/v1/accounts:sendOobCode?key=${config.apiKey}",
        body = payload,
      )
      if (status in 200..299) Result.success(Unit)
      else {
        val err = parseFirebaseError(status, resp)
        Result.failure(IllegalStateException(mapAuthErrorMessage(err.firebaseErrorCode, err.message)))
      }
    } catch (e: CancellationException) {
      throw e
    } catch (_: IOException) {
      Result.failure(IllegalStateException("Internet connection is required to send a password reset email."))
    } catch (e: Exception) {
      Result.failure(IllegalStateException(e.localizedMessage ?: "Failed to send password reset email."))
    }
  }

  override suspend fun verifyPasswordResetCode(code: String): Result<String> {
    if (!isFirebaseConfigured) return Result.failure(IllegalStateException("Firebase is not configured."))
    return try {
      val (status, resp) = httpRequest(
        method = "POST",
        url = "${identityToolkitOrigin()}/v1/accounts:resetPassword?key=${config.apiKey}",
        body = JSONObject().put("oobCode", code).toString(),
      )
      if (status !in 200..299) {
        val err = parseFirebaseError(status, resp)
        return Result.failure(IllegalStateException(mapAuthErrorMessage(err.firebaseErrorCode, err.message)))
      }
      val email = JSONObject(resp).optString("email", "")
      Result.success(email)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(IllegalStateException(e.localizedMessage ?: "Invalid password reset code."))
    }
  }

  override suspend fun confirmPasswordReset(code: String, newPassword: String): Result<Unit> {
    if (!isFirebaseConfigured) return Result.failure(IllegalStateException("Firebase is not configured."))
    return try {
      val (status, resp) = httpRequest(
        method = "POST",
        url = "${identityToolkitOrigin()}/v1/accounts:resetPassword?key=${config.apiKey}",
        body = JSONObject().put("oobCode", code).put("newPassword", newPassword).toString(),
      )
      if (status !in 200..299) {
        val err = parseFirebaseError(status, resp)
        return Result.failure(IllegalStateException(mapAuthErrorMessage(err.firebaseErrorCode, err.message)))
      }
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(IllegalStateException(e.localizedMessage ?: "Failed to update password."))
    }
  }

  override suspend fun registerPushToken(): Result<Unit> = Result.success(Unit)
  override suspend fun removePushToken() {}

  // =====================================================================
  // Admin Accounts Management
  // =====================================================================

  private suspend fun readAccountsIndex(wsUid: String): MutableList<Map<String, Any?>> {
    return try {
      val doc = getDocumentOrNull("users/$wsUid/${SarimFirestoreSchema.COL_SETTINGS}/accounts") ?: return mutableListOf()
      val raw = doc["accounts"] as? List<*> ?: return mutableListOf()
      raw.mapNotNull { item ->
        @Suppress("UNCHECKED_CAST")
        (item as? Map<String, Any?>)?.toMap()
      }.toMutableList()
    } catch (_: Exception) {
      mutableListOf()
    }
  }

  private suspend fun writeAccountsIndex(wsUid: String, entries: List<Map<String, Any?>>) {
    val fullName = "${docRoot()}/users/${enc(wsUid)}/${SarimFirestoreSchema.COL_SETTINGS}/accounts"
    val write = FirestoreValueCodec.buildCommitWrite(
      fullDocName = fullName,
      data = mapOf("accounts" to entries, "updatedAt" to System.currentTimeMillis()),
      merge = true,
    )
    commitWrites(listOf(write))
  }

  private suspend fun patchAccountsIndex(wsUid: String, uid: String, entry: Map<String, Any?>?) {
    val list = readAccountsIndex(wsUid).filter { it["uid"]?.toString() != uid }.toMutableList()
    if (entry != null) list.add(entry)
    writeAccountsIndex(wsUid, list)
  }

  override suspend fun loadWorkspaceAccounts(wsUid: String): Result<List<AppAccountEntity>> {
    if (!isFirebaseConfigured) return Result.failure(IllegalStateException("Firebase is not configured."))
    return try {
      val selfUid = requireUserId()
      val ownerDoc = runCatching { getDocumentOrNull("users/$wsUid") }.getOrNull()
      val meDoc = runCatching { getDocumentOrNull("users/$selfUid") }.getOrNull()
      val indexed = readAccountsIndex(wsUid)
      val ownedDocs = runCatching {
        runSingleFieldEqualityQuery(
          parentRelPath = null,
          collectionId = "users",
          fieldPath = "ownerUid",
          equalValue = wsUid,
        )
      }.getOrDefault(emptyList())

      val byUid = linkedMapOf<String, AppAccountEntity>()
      indexed.forEach { a ->
        val u = a["uid"]?.toString()?.trim().orEmpty()
        if (u.isNotBlank()) {
          byUid[u] = SarimFirestorePullMappers.mapToAppAccount(u, a).copy(approved = a["approved"] != false)
        }
      }
      val live = hashSetOf<String>()
      if (ownerDoc != null) {
        byUid[wsUid] = SarimFirestorePullMappers.mapToAppAccount(wsUid, ownerDoc)
        live.add(wsUid)
      }
      if (meDoc != null) {
        byUid[selfUid] = SarimFirestorePullMappers.mapToAppAccount(selfUid, meDoc)
        live.add(selfUid)
      }
      ownedDocs.forEach { (id, d) ->
        byUid[id] = SarimFirestorePullMappers.mapToAppAccount(id, d)
        live.add(id)
      }

      val staleUids = byUid.keys.filter { it !in live }
      staleUids.forEach { staleUid ->
        val snap = runCatching {
          val (st, b) = firestoreAuthedRequest("GET", "${firestoreBaseUrl()}/users/${enc(staleUid)}")
          st to b
        }.getOrNull()
        if (snap != null) {
          if (snap.first in 200..299) {
            val d = FirestoreValueCodec.decodeFields(JSONObject(snap.second).optJSONObject("fields"))
            byUid[staleUid] = SarimFirestorePullMappers.mapToAppAccount(staleUid, d)
          } else if (snap.first == 404) {
            byUid.remove(staleUid)
          }
        }
      }
      Result.success(byUid.values.sortedBy { it.email.lowercase() })
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  override suspend fun prepareAdminAccount(
    email: String,
    password: String,
    name: String,
    roles: List<String>,
    wsUid: String,
  ): Result<AdminAccountPrepareResult> {
    if (!isFirebaseConfigured) {
      return Result.failure(IllegalStateException("Firebase is not configured. Cloud account management requires Firebase."))
    }
    val cleanEmail = email.trim().lowercase()
    val cleanRoles = RolesHelper.cleanRoles(roles)
    var uid = ""
    var adopted = false

    try {
      val (createStatus, createResp) = httpRequest(
        method = "POST",
        url = "${identityToolkitOrigin()}/v1/accounts:signUp?key=${config.apiKey}",
        body = JSONObject()
          .put("email", cleanEmail)
          .put("password", password)
          .put("returnSecureToken", true)
          .toString(),
      )
      if (createStatus in 200..299) {
        uid = JSONObject(createResp).getString("localId")
      } else {
        val createErr = parseFirebaseError(createStatus, createResp)
        if (createErr.firebaseErrorCode == "EMAIL_EXISTS") {
          val (signInStatus, signInResp) = httpRequest(
            method = "POST",
            url = "${identityToolkitOrigin()}/v1/accounts:signInWithPassword?key=${config.apiKey}",
            body = JSONObject()
              .put("email", cleanEmail)
              .put("password", password)
              .put("returnSecureToken", true)
              .toString(),
          )
          if (signInStatus in 200..299) {
            uid = JSONObject(signInResp).getString("localId")
            adopted = true
          } else {
            return Result.success(
              AdminAccountPrepareResult.Blocked(
                title = "Email Already Registered",
                message = "This email already has a login, and the password you entered does not match it. Enter that login's current password to add it to your workspace.",
              )
            )
          }
        } else {
          return Result.success(
            AdminAccountPrepareResult.Blocked(
              title = "Could Not Create Login",
              message = mapAuthErrorMessage(createErr.firebaseErrorCode, createErr.message),
            )
          )
        }
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      return Result.success(
        AdminAccountPrepareResult.Blocked(
          title = "Could Not Create Login",
          message = e.localizedMessage ?: "Failed to create login.",
        )
      )
    }

    if (adopted) {
      val existing = runCatching { getDocumentOrNull("users/$uid") }.getOrNull()
      val knownUids = readAccountsIndex(wsUid).mapNotNull { it["uid"]?.toString() }.toSet()
      val (canAdopt, _) = RolesHelper.canAdoptAccount(existing, uid, wsUid, knownUids)
      if (!canAdopt) {
        return Result.success(
          AdminAccountPrepareResult.Blocked(
            title = "Belongs to Another Workspace",
            message = "This login is part of a different workspace, so it cannot be added here.",
          )
        )
      }
      return Result.success(AdminAccountPrepareResult.NeedsAdoptConfirm(uid, cleanEmail, name.trim(), cleanRoles))
    }

    return Result.success(AdminAccountPrepareResult.Ready(uid, cleanEmail, name.trim(), cleanRoles))
  }

  override suspend fun finalizeAdminAccount(
    uid: String,
    email: String,
    name: String,
    roles: List<String>,
    wsUid: String,
  ): Result<AppAccountEntity> {
    if (!isFirebaseConfigured) return Result.failure(IllegalStateException("Firebase is not configured."))
    val cleanEmail = email.trim().lowercase()
    val cleanName = name.trim()
    val cleanRoles = RolesHelper.cleanRoles(roles)
    val actorEmail = synchronized(sessionLock) { authSession?.email.orEmpty() }
    val now = System.currentTimeMillis()
    return try {
      val userDoc = linkedMapOf<String, Any?>(
        "email" to cleanEmail,
        "displayName" to cleanName,
        "roles" to cleanRoles,
        "approved" to true,
        "createdBy" to actorEmail,
        "role" to null,
        "updatedAt" to now,
        "createdAt" to now,
      )
      if (uid != wsUid) {
        userDoc["ownerUid"] = wsUid
      }
      commitWrites(listOf(FirestoreValueCodec.buildCommitWrite("${docRoot()}/users/${enc(uid)}", userDoc, merge = true)))

      val indexEntry = linkedMapOf<String, Any?>(
        "uid" to uid,
        "email" to cleanEmail,
        "name" to cleanName,
        "roles" to cleanRoles,
        "approved" to true,
        "createdAt" to now,
        "createdBy" to actorEmail,
      )
      if (uid != wsUid) indexEntry["ownerUid"] = wsUid
      patchAccountsIndex(wsUid, uid, indexEntry)

      Result.success(
        AppAccountEntity(
          id = uid,
          uid = uid,
          email = cleanEmail,
          name = cleanName,
          rolesCsv = cleanRoles.joinToString(",") { it.uppercase() },
          syncPending = false,
          createdAt = now,
          approved = true,
          ownerUid = if (uid != wsUid) wsUid else "",
          createdBy = actorEmail,
        )
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  override suspend fun adminUpdateRegisteredAccountPassword(
    context: Any,
    credentialManager: Any,
    targetAcct: AppAccountEntity,
    currentPassword: String,
    newPassword: String,
  ): AdminPasswordUpdateResult {
    if (!isFirebaseConfigured) {
      return AdminPasswordUpdateResult.Failure("Firebase is not configured. Cloud account management requires Firebase.")
    }
    if (newPassword.length < 6) {
      return AdminPasswordUpdateResult.Failure("New password must be at least 6 characters.")
    }
    val targetUid = targetAcct.uid.ifBlank { targetAcct.id }
    val targetEmail = targetAcct.email.trim().lowercase()
    if (targetEmail.isBlank()) {
      return AdminPasswordUpdateResult.Failure("This registered account does not have an email address.")
    }
    val selfSession = synchronized(sessionLock) { authSession }
    if (selfSession != null && targetUid == selfSession.uid) {
      return try {
        val activeToken = if (currentPassword.isNotBlank() && "password" in selfSession.providers) {
          val (sStatus, sResp) = httpRequest(
            method = "POST",
            url = "${identityToolkitOrigin()}/v1/accounts:signInWithPassword?key=${config.apiKey}",
            body = JSONObject().put("email", targetEmail).put("password", currentPassword).put("returnSecureToken", true).toString(),
          )
          if (sStatus !in 200..299) {
            return AdminPasswordUpdateResult.Failure(
              "Could not verify current password. Use Google Sign-In or send a password reset email."
            )
          }
          JSONObject(sResp).getString("idToken")
        } else {
          ensureValidIdToken(false)
        }
        val (uStatus, uResp) = httpRequest(
          method = "POST",
          url = "${identityToolkitOrigin()}/v1/accounts:update?key=${config.apiKey}",
          body = JSONObject()
            .put("idToken", activeToken)
            .put("password", newPassword)
            .put("returnSecureToken", true)
            .toString(),
        )
        if (uStatus in 200..299) {
          val json = JSONObject(uResp)
          val expiresSec = json.optString("expiresIn", "3600").toLongOrNull() ?: 3600L
          val newId = json.optString("idToken", "")
          val newRefresh = json.optString("refreshToken", "")
          val updatedProviders = (selfSession.providers + "password").distinct()
          persistSession(
            selfSession.copy(
              idToken = newId.ifBlank { selfSession.idToken },
              refreshToken = newRefresh.ifBlank { selfSession.refreshToken },
              expiresAtMs = if (newId.isNotBlank()) System.currentTimeMillis() + expiresSec * 1000L else selfSession.expiresAtMs,
              providers = updatedProviders,
            )
          )
          runCatching {
            val fullName = "${docRoot()}/users/${enc(targetUid)}"
            commitWrites(
              listOf(
                FirestoreValueCodec.buildCommitWrite(
                  fullName,
                  mapOf("authProviders" to updatedProviders, "lastLoginAt" to System.currentTimeMillis()),
                  merge = true,
                )
              )
            )
          }
          onSelfPasswordUpdated(targetUid, newPassword)
          AdminPasswordUpdateResult.Updated
        } else {
          val err = parseFirebaseError(uStatus, uResp)
          if (err.firebaseErrorCode == "CREDENTIAL_TOO_OLD_LOGIN_AGAIN") {
            AdminPasswordUpdateResult.NeedsResetEmail(
              "Enter your current password or send a Firebase password reset email to $targetEmail."
            )
          } else {
            AdminPasswordUpdateResult.Failure(mapAuthErrorMessage(err.firebaseErrorCode, err.message))
          }
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        AdminPasswordUpdateResult.Failure(e.localizedMessage ?: "Unable to update password.")
      }
    }

    if (currentPassword.isBlank()) {
      return AdminPasswordUpdateResult.NeedsResetEmail(
        "Enter ${targetAcct.name.ifBlank { targetEmail }}'s current password to update it directly, or send them a Firebase password reset email."
      )
    }

    return try {
      val (sStatus, sResp) = httpRequest(
        method = "POST",
        url = "${identityToolkitOrigin()}/v1/accounts:signInWithPassword?key=${config.apiKey}",
        body = JSONObject().put("email", targetEmail).put("password", currentPassword).put("returnSecureToken", true).toString(),
      )
      if (sStatus !in 200..299) {
        val err = parseFirebaseError(sStatus, sResp)
        return if (err.firebaseErrorCode in setOf("INVALID_PASSWORD", "EMAIL_NOT_FOUND", "INVALID_LOGIN_CREDENTIALS", "INVALID_CREDENTIAL")) {
          AdminPasswordUpdateResult.NeedsResetEmail(
            "Could not verify the current password for $targetEmail (or the user signs in via Google). Send a Firebase password reset email instead?"
          )
        } else {
          AdminPasswordUpdateResult.Failure(mapAuthErrorMessage(err.firebaseErrorCode, err.message))
        }
      }
      val signInJson = JSONObject(sResp)
      val secUid = signInJson.optString("localId", "")
      if (targetUid.isNotBlank() && secUid != targetUid) {
        return AdminPasswordUpdateResult.NeedsResetEmail(
          "$targetEmail uses a separate Google Sign-In profile. Send a password reset email instead?"
        )
      }
      val secIdToken = signInJson.getString("idToken")
      val (uStatus, uResp) = httpRequest(
        method = "POST",
        url = "${identityToolkitOrigin()}/v1/accounts:update?key=${config.apiKey}",
        body = JSONObject().put("idToken", secIdToken).put("password", newPassword).put("returnSecureToken", false).toString(),
      )
      if (uStatus in 200..299) {
        AdminPasswordUpdateResult.Updated
      } else {
        val err = parseFirebaseError(uStatus, uResp)
        AdminPasswordUpdateResult.Failure(mapAuthErrorMessage(err.firebaseErrorCode, err.message))
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      AdminPasswordUpdateResult.Failure(e.localizedMessage ?: "Unable to update password.")
    }
  }

  override suspend fun adminUpdateAccountRoles(
    targetAcct: AppAccountEntity,
    nextRoles: List<String>,
    wsUid: String,
  ): Result<Unit> {
    if (!isFirebaseConfigured) return Result.failure(IllegalStateException("Firebase is not configured."))
    val cleanRoles = RolesHelper.cleanRoles(nextRoles)
    val targetUid = targetAcct.uid.ifBlank { targetAcct.id }
    return try {
      val patch = mapOf<String, Any?>("roles" to cleanRoles, "role" to null)
      commitWrites(listOf(FirestoreValueCodec.buildCommitWrite("${docRoot()}/users/${enc(targetUid)}", patch, merge = true)))
      val indexEntry = linkedMapOf<String, Any?>(
        "uid" to targetUid,
        "email" to targetAcct.email.lowercase(),
        "name" to targetAcct.name,
        "roles" to cleanRoles,
        "approved" to targetAcct.approved,
        "createdAt" to targetAcct.createdAt,
      )
      if (targetUid != wsUid) {
        indexEntry["ownerUid"] = targetAcct.ownerUid.ifBlank { wsUid }
      }
      patchAccountsIndex(wsUid, targetUid, indexEntry)
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  override suspend fun adminToggleAccountApproval(
    targetAcct: AppAccountEntity,
    newApproved: Boolean,
    wsUid: String,
  ): Result<Unit> {
    if (!isFirebaseConfigured) return Result.failure(IllegalStateException("Firebase is not configured."))
    val targetUid = targetAcct.uid.ifBlank { targetAcct.id }
    val actorEmail = synchronized(sessionLock) { authSession?.email.orEmpty() }
    return try {
      val update = linkedMapOf<String, Any?>("approved" to newApproved)
      if (!newApproved) {
        update["forceLogout"] = mapOf("at" to System.currentTimeMillis(), "by" to actorEmail)
      }
      commitWrites(listOf(FirestoreValueCodec.buildCommitWrite("${docRoot()}/users/${enc(targetUid)}", update, merge = true)))
      val cleanRoles = RolesHelper.parseRolesCsv(targetAcct.rolesCsv)
      val indexEntry = linkedMapOf<String, Any?>(
        "uid" to targetUid,
        "email" to targetAcct.email.lowercase(),
        "name" to targetAcct.name,
        "roles" to cleanRoles,
        "approved" to newApproved,
        "createdAt" to targetAcct.createdAt,
      )
      if (targetUid != wsUid) indexEntry["ownerUid"] = targetAcct.ownerUid.ifBlank { wsUid }
      patchAccountsIndex(wsUid, targetUid, indexEntry)
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  override suspend fun adminRemoveAccount(targetAcct: AppAccountEntity, wsUid: String): Result<Unit> {
    if (!isFirebaseConfigured) return Result.failure(IllegalStateException("Firebase is not configured."))
    val targetUid = targetAcct.uid.ifBlank { targetAcct.id }
    val actorEmail = synchronized(sessionLock) { authSession?.email.orEmpty() }
    val now = System.currentTimeMillis()
    return try {
      val fullName = "${docRoot()}/users/${enc(targetUid)}"
      val mark = mapOf<String, Any?>(
        "approved" to false,
        "removedAt" to now,
        "removedBy" to actorEmail,
        "forceLogout" to mapOf("at" to now, "by" to actorEmail),
      )
      commitWrites(listOf(FirestoreValueCodec.buildCommitWrite(fullName, mark, merge = true)))
      commitWrites(listOf(FirestoreValueCodec.buildCommitDelete(fullName)))
      patchAccountsIndex(wsUid, targetUid, null)
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  // =====================================================================
  // Sync Ping & Collection Push / Pull / Pending / Approvals
  // =====================================================================

  override suspend fun emitSyncUpdate(collections: Collection<String>) {
    if (!isFirebaseConfigured || authSession == null || collections.isEmpty()) return
    val now = System.currentTimeMillis()
    if (now - lastEmitPingAt <= 2000L) return
    lastEmitPingAt = now
    runCatching {
      val rootUid = resolveWorkspaceRootUid()
      val fullName = "${docRoot()}/users/${enc(rootUid)}"
      val payload = mapOf<String, Any?>(
        "lastWrite" to mapOf(
          "ts" to FirestoreServerTimestamp,
          "collections" to collections.distinct(),
        )
      )
      commitWrites(listOf(FirestoreValueCodec.buildCommitWrite(fullName, payload, merge = true)))
    }
  }

  override suspend fun commitCollectionChanges(
    collection: String,
    deleteIds: List<String>,
    writes: List<Map<String, Any?>>,
  ): Result<Int> = try {
    val rootUid = resolveWorkspaceRootUid()
    val colPath = "${docRoot()}/users/${enc(rootUid)}/${enc(collection)}"
    val ops = ArrayList<JSONObject>(deleteIds.size + writes.size)
    deleteIds.filter { it.isNotBlank() }.forEach { id ->
      ops += FirestoreValueCodec.buildCommitDelete("$colPath/${enc(id)}")
    }
    writes.forEach { w ->
      val id = w["id"]?.toString().orEmpty()
      if (id.isNotBlank()) {
        ops += FirestoreValueCodec.buildCommitWrite("$colPath/${enc(id)}", w, merge = false)
      }
    }
    ops.chunked(400).forEach { chunk -> commitWrites(chunk) }
    recordQuota(writes = ops.size)
    Result.success(ops.size)
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    Result.failure(e)
  }

  override suspend fun purgeDeletionTombstones(): Result<Int> = try {
    val rootUid = resolveWorkspaceRootUid()
    val (rawCount, docs) = listCollectionRawDocs(rootUid, SarimFirestoreSchema.COL_DELETIONS)
    val colPath = "${docRoot()}/users/${enc(rootUid)}/${enc(SarimFirestoreSchema.COL_DELETIONS)}"
    val deletes = docs.map { (id, _) -> FirestoreValueCodec.buildCommitDelete("$colPath/${enc(id)}") }
    deletes.chunked(400).forEach { chunk -> commitWrites(chunk) }
    recordQuota(reads = rawCount.coerceAtLeast(1), writes = deletes.size)
    Result.success(deletes.size)
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    Result.failure(e)
  }

  override suspend fun submitPendingBatch(
    items: List<PendingSubmitItem>,
    whoUid: String,
    whoName: String,
    whoEmail: String,
  ): Result<Int> {
    if (items.isEmpty()) return Result.success(0)
    return try {
      val rootUid = resolveWorkspaceRootUid()
      val now = System.currentTimeMillis()
      val writes = items.map { item ->
        val pid = SarimFirestoreSchema.pendingId(item.collection, item.docId)
        val payload = SarimFirestoreSchema.buildPendingDocMap(
          collection = item.collection,
          docId = item.docId,
          action = item.action,
          data = item.data,
          whoUid = whoUid,
          whoName = whoName,
          whoEmail = whoEmail,
          nowMs = now,
          isEdit = item.isEdit,
        ).toMutableMap()
        payload["submittedAt"] = FirestoreServerTimestamp
        FirestoreValueCodec.buildCommitWrite(
          fullDocName = "${docRoot()}/users/${enc(rootUid)}/${enc(SarimFirestoreSchema.COL_PENDING)}/${enc(pid)}",
          data = payload,
          merge = false,
        )
      }
      writes.chunked(350).forEach { chunk -> commitWrites(chunk) }
      recordQuota(writes = writes.size)
      if (writes.isNotEmpty()) {
        val firstPid = SarimFirestoreSchema.pendingId(items.first().collection, items.first().docId)
        listenerScope.launch {
          runCatching { pushNotifier.notifyAdmins({ ensureValidIdToken(false) }, firstPid) }
        }
      }
      Result.success(writes.size)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  override suspend fun commitApprovalsBatch(
    items: List<ApprovalRequestEntity>,
    deciderUid: String,
    deciderName: String,
  ): Result<Int> {
    if (items.isEmpty()) return Result.success(0)
    return try {
      val rootUid = resolveWorkspaceRootUid()
      val baseDocPath = "${docRoot()}/users/${enc(rootUid)}"
      val decider = mapOf("uid" to deciderUid, "name" to deciderName)
      var count = 0
      items.chunked(130).forEach { chunk ->
        val writes = ArrayList<JSONObject>(chunk.size * 3)
        chunk.forEach { req ->
          val col = req.targetCollection.trim()
          val docId = req.docId.trim()
          if (col.isNotBlank() && docId.isNotBlank()) {
            val targetPath = "$baseDocPath/${enc(col)}/${enc(docId)}"
            val delPath = "$baseDocPath/${enc(SarimFirestoreSchema.COL_DELETIONS)}/${enc(docId)}"
            if (req.action == "delete") {
              writes += FirestoreValueCodec.buildCommitDelete(targetPath)
              writes += FirestoreValueCodec.buildCommitWrite(
                fullDocName = delPath,
                data = mapOf(
                  "id" to docId,
                  "recordId" to docId,
                  "collection" to col,
                  "recordType" to col,
                  "deletedAt" to FirestoreServerTimestamp,
                  "expiresAt" to FirestoreTimestampValue(System.currentTimeMillis() + SarimFirestoreSchema.TOMBSTONE_EXPIRY_MS),
                  "deleted_by" to deciderName.ifBlank { "Admin" },
                  "deletion_version" to "2.0",
                ),
                merge = true,
              )
            } else {
              val rawMap = runCatching {
                SarimFirestoreSchema.jsonObjectToMap(com.example.platform.SarimJsonObject(req.payloadJson))
              }.getOrDefault(emptyMap()).toMutableMap()
              rawMap["id"] = docId
              rawMap["approvedBy"] = deciderName.ifBlank { "Admin" }
              rawMap["updatedAt"] = FirestoreServerTimestamp
              writes += FirestoreValueCodec.buildCommitWrite(targetPath, rawMap, merge = true)
              writes += FirestoreValueCodec.buildCommitDelete(delPath)
            }
          }
          writes += FirestoreValueCodec.buildCommitWrite(
            fullDocName = "$baseDocPath/${enc(SarimFirestoreSchema.COL_PENDING)}/${enc(req.id)}",
            data = mapOf(
              "status" to "approved",
              "decidedBy" to decider,
              "decidedAt" to FirestoreServerTimestamp,
            ),
            merge = true,
          )
          count++
        }
        commitWrites(writes)
      }
      recordQuota(writes = count * 3)
      Result.success(count)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  override suspend fun discardApprovalsBatch(
    items: List<ApprovalRequestEntity>,
    deciderUid: String,
    deciderName: String,
  ): Result<Int> {
    if (items.isEmpty()) return Result.success(0)
    return try {
      val rootUid = resolveWorkspaceRootUid()
      val baseDocPath = "${docRoot()}/users/${enc(rootUid)}"
      val decider = mapOf("uid" to deciderUid, "name" to deciderName)
      val writes = items.map { req ->
        FirestoreValueCodec.buildCommitWrite(
          fullDocName = "$baseDocPath/${enc(SarimFirestoreSchema.COL_PENDING)}/${enc(req.id)}",
          data = mapOf(
            "status" to "discarded",
            "decidedBy" to decider,
            "decidedAt" to FirestoreServerTimestamp,
          ),
          merge = true,
        )
      }
      writes.chunked(350).forEach { chunk -> commitWrites(chunk) }
      recordQuota(writes = writes.size)
      Result.success(writes.size)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  override suspend fun deleteOwnPendingDoc(pendingId: String) {
    val rootUid = runCatching { resolveWorkspaceRootUid() }.getOrNull() ?: return
    runCatching {
      val fullName = "${docRoot()}/users/${enc(rootUid)}/${enc(SarimFirestoreSchema.COL_PENDING)}/${enc(pendingId)}"
      commitWrites(listOf(FirestoreValueCodec.buildCommitDelete(fullName)))
    }
  }

  override suspend fun fetchSingleCloudDoc(collection: String, docId: String): Result<Map<String, Any>?> = try {
    val rootUid = resolveWorkspaceRootUid()
    val doc = getDocumentOrNull("users/$rootUid/$collection/$docId")
    recordQuota(reads = 1)
    Result.success(doc)
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    Result.failure(e)
  }

  override suspend fun pushCollectionBatch(
    collectionName: String,
    docs: List<Pair<String, Map<String, Any?>>>,
  ): Result<Int> {
    if (docs.isEmpty()) return Result.success(0)
    return try {
      val rootUid = resolveWorkspaceRootUid()
      val colPath = "${docRoot()}/users/${enc(rootUid)}/${enc(collectionName)}"
      val writes = docs.map { (docId, rawMap) ->
        val payload = rawMap.toMutableMap()
        if (!payload.containsKey("updatedAt")) {
          payload["updatedAt"] = FirestoreServerTimestamp
        }
        FirestoreValueCodec.buildCommitWrite("$colPath/${enc(docId)}", payload, merge = true)
      }
      writes.chunked(400).forEach { chunk -> commitWrites(chunk) }
      recordQuota(writes = writes.size)
      Result.success(writes.size)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  override suspend fun pushSingletonDoc(
    collectionName: String,
    docId: String,
    data: Map<String, Any?>,
  ): Result<Unit> = try {
    val rootUid = resolveWorkspaceRootUid()
    val fullName = "${docRoot()}/users/${enc(rootUid)}/${enc(collectionName)}/${enc(docId)}"
    commitWrites(listOf(FirestoreValueCodec.buildCommitWrite(fullName, data, merge = true)))
    recordQuota(writes = 1)
    Result.success(Unit)
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    Result.failure(e)
  }

  override suspend fun fetchSingletonDoc(collectionName: String, docId: String): Result<Map<String, Any>?> = try {
    val rootUid = resolveWorkspaceRootUid()
    val doc = getDocumentOrNull("users/$rootUid/$collectionName/$docId")
    recordQuota(reads = 1)
    Result.success(doc)
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    Result.failure(e)
  }

  private suspend fun listCollectionRawDocs(
    rootUid: String,
    collectionName: String,
  ): Pair<Int, List<Pair<String, Map<String, Any>>>> {
    val items = mutableListOf<Pair<String, Map<String, Any>>>()
    var pageToken: String? = null
    var rawCount = 0
    do {
      val tokenParam = pageToken?.let { "&pageToken=${enc(it)}" }.orEmpty()
      val url = "${firestoreBaseUrl()}/users/${enc(rootUid)}/${enc(collectionName)}?pageSize=300$tokenParam"
      val (status, body) = firestoreAuthedRequest("GET", url)
      if (status == 404) break
      if (status !in 200..299) throw parseFirebaseError(status, body)
      val root = JSONObject(body)
      val arr = root.optJSONArray("documents")
      if (arr != null) {
        for (i in 0 until arr.length()) {
          val (id, data) = FirestoreValueCodec.decodeDocument(arr.getJSONObject(i))
          rawCount++
          if (!SarimFirestoreSchema.bool(data["_placeholder"])) {
            items += id to data
          }
        }
      }
      pageToken = root.optString("nextPageToken", "").takeIf { it.isNotBlank() }
    } while (pageToken != null)
    return rawCount to items
  }

  override suspend fun fetchCollectionDocs(collectionName: String): Result<List<Pair<String, Map<String, Any>>>> = try {
    val rootUid = resolveWorkspaceRootUid()
    val (rawCount, items) = listCollectionRawDocs(rootUid, collectionName)
    recordQuota(reads = rawCount.coerceAtLeast(1))
    Result.success(items)
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    Result.failure(e)
  }

  override suspend fun fetchOwnPendingDocs(selfUid: String): Result<List<Pair<String, Map<String, Any>>>> = try {
    val rootUid = resolveWorkspaceRootUid()
    val docs = runSingleFieldEqualityQuery(
      parentRelPath = "users/$rootUid",
      collectionId = SarimFirestoreSchema.COL_PENDING,
      fieldPath = "submittedBy.uid",
      equalValue = selfUid,
    )
    recordQuota(reads = docs.size.coerceAtLeast(1))
    Result.success(docs)
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    Result.failure(e)
  }

  override suspend fun pushDeletionTombstones(tombstones: List<DeletionTombstoneEntity>): Result<Int> {
    if (tombstones.isEmpty()) return Result.success(0)
    return try {
      val rootUid = resolveWorkspaceRootUid()
      val singletonCollections = setOf(
        SarimFirestoreSchema.COL_FORMULAS,
        SarimFirestoreSchema.COL_DAILY_LEDGER,
        SarimFirestoreSchema.COL_STORES,
      )
      val baseDocPath = "${docRoot()}/users/${enc(rootUid)}"
      var count = 0
      tombstones.chunked(200).forEach { chunk ->
        val writes = ArrayList<JSONObject>(chunk.size * 2)
        chunk.forEach { d ->
          val expiresMs = if (d.expiresAt > 0L) d.expiresAt else (d.deletedAt + SarimFirestoreSchema.TOMBSTONE_EXPIRY_MS)
          val payload = linkedMapOf<String, Any?>(
            "id" to d.id,
            "recordId" to d.recordId,
            "collection" to d.collection,
            "recordType" to d.recordType,
            "deletedAt" to FirestoreTimestampValue(d.deletedAt),
            "expiresAt" to FirestoreTimestampValue(expiresMs),
            "tombstoned_at" to d.deletedAt,
            "deleted_by" to d.deletedBy.ifBlank { "Admin" },
            "deletion_version" to d.deletionVersion.ifBlank { "2.0" },
          )
          d.displayName?.let { payload["displayName"] = it }
          d.displayDetail?.let { payload["displayDetail"] = it }
          d.displayAmount?.let { payload["displayAmount"] = it }
          d.groupId?.let { payload["_groupId"] = it }
          val snapJson = d.snapshotJson
          if (!snapJson.isNullOrBlank()) {
            runCatching {
              SarimFirestoreSchema.jsonObjectToMap(com.example.platform.SarimJsonObject(snapJson)).filterValues { it != null }
            }.getOrNull()?.let { snapMap -> payload["snapshot"] = snapMap }
          }
          writes += FirestoreValueCodec.buildCommitWrite(
            fullDocName = "$baseDocPath/${enc(SarimFirestoreSchema.COL_DELETIONS)}/${enc(d.id)}",
            data = payload,
            merge = true,
          )
          if (d.collection.isNotBlank() && d.collection != "unknown" && d.collection !in singletonCollections) {
            writes += FirestoreValueCodec.buildCommitDelete("$baseDocPath/${enc(d.collection)}/${enc(d.recordId)}")
          }
          count++
        }
        commitWrites(writes)
      }
      recordQuota(writes = count * 2)
      Result.success(count)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  override suspend fun drainOutboxOp(
    op: NdappOutboxEntity,
    isGated: Boolean,
    whoUid: String,
    whoName: String,
    whoEmail: String,
    isEdit: Boolean,
  ): Result<Unit> {
    val rootUid = try {
      resolveWorkspaceRootUid()
    } catch (e: Exception) {
      return Result.failure(e)
    }
    if (op.collection.isBlank() || op.docId.isBlank()) return Result.success(Unit)
    val selfUser = synchronized(sessionLock) { authSession }
    if (isGated) {
      if (!SarimFirestoreSchema.isGatedCollection(op.collection)) {
        return Result.success(Unit)
      }
      val opPayload = op.payload
      val dataMap = if (op.action == "delete" || opPayload.isNullOrBlank()) {
        null
      } else {
        SarimFirestoreSchema.jsonObjectToMap(com.example.platform.SarimJsonObject(opPayload))
      }
      return submitPendingBatch(
        items = listOf(
          PendingSubmitItem(
            collection = op.collection,
            docId = op.docId,
            action = if (op.action == "delete") "delete" else "set",
            data = dataMap,
            isEdit = isEdit,
          )
        ),
        whoUid = whoUid.ifBlank { selfUser?.uid.orEmpty() },
        whoName = whoName.ifBlank { selfUser?.displayName.orEmpty() },
        whoEmail = whoEmail.ifBlank { selfUser?.email.orEmpty() },
      ).map { Unit }
    }

    val fullName = "${docRoot()}/users/${enc(rootUid)}/${enc(op.collection)}/${enc(op.docId)}"
    return try {
      val write = when (op.action) {
        "delete" -> FirestoreValueCodec.buildCommitDelete(fullName)
        else -> {
          val opPayload = op.payload
          val rawMap = if (!opPayload.isNullOrBlank()) {
            SarimFirestoreSchema.jsonObjectToMap(com.example.platform.SarimJsonObject(opPayload)).toMutableMap()
          } else {
            mutableMapOf()
          }
          if (!rawMap.containsKey("updatedAt")) {
            rawMap["updatedAt"] = FirestoreServerTimestamp
          }
          FirestoreValueCodec.buildCommitWrite(fullName, rawMap, merge = true)
        }
      }
      commitWrites(listOf(write))
      recordQuota(writes = 1)
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  override suspend fun fetchLiveDatabaseDiagnostics(wsUid: String): Result<LiveFirestoreDiagnostics> {
    if (!isFirebaseConfigured || authSession == null || wsUid.isBlank()) {
      return Result.failure(IllegalStateException("Not authenticated"))
    }
    return try {
      val colCounts = linkedMapOf<String, Int>()
      val cols = SarimFirestoreSchema.RECORD_COLLECTIONS + listOf(SarimFirestoreSchema.COL_DELETIONS, SarimFirestoreSchema.COL_PHOTOS)
      val totalReads = AtomicInteger(0)
      cols.forEach { colName ->
        val rawResult = runCatching { listCollectionRawDocs(wsUid, colName) }.getOrNull()
        if (rawResult != null) {
          val (rawCount, docs) = rawResult
          colCounts[colName] = docs.size
          totalReads.addAndGet(rawCount.coerceAtLeast(1))
        }
      }
      val configPaths = listOf(
        "settings/config",
        "settings/team",
        "settings/yearCloseSignal",
        "formulas/config",
        "categories/list",
        "stores/list",
        "account/info",
      )
      val cfgStates = linkedMapOf<String, LiveConfigDocCloudState>()
      configPaths.forEach { p ->
        val data = runCatching { getDocumentOrNull("users/$wsUid/$p") }.getOrNull()
        totalReads.incrementAndGet()
        if (data != null) {
          val previews = data.entries.associate { (k, v) ->
            k to when (v) {
              is List<*> -> "${v.size} item(s)"
              is Map<*, *> -> "${v.size} key(s)"
              else -> v.toString().take(36)
            }
          }
          cfgStates[p] = LiveConfigDocCloudState(
            exists = true,
            presentFields = data.keys.toSet(),
            fieldPreviews = previews,
          )
        } else {
          cfgStates[p] = LiveConfigDocCloudState(exists = false)
        }
      }
      recordQuota(reads = totalReads.get())
      Result.success(LiveFirestoreDiagnostics(collectionCounts = colCounts, configDocs = cfgStates))
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  // =====================================================================
  // Live Sync Poller (mirrors Android Snapshot Listeners)
  // =====================================================================

  override fun stopRealtimeListeners() {
    listenerJob?.cancel()
    listenerJob = null
  }

  override fun startRealtimeListeners(
    selfUid: String,
    wsUid: String,
    selfEmail: String,
    isAdmin: Boolean,
    isGated: Boolean,
    callbacks: RealtimeSyncCallbacks,
  ) {
    stopRealtimeListeners()
    if (!isFirebaseConfigured || selfUid.isBlank() || wsUid.isBlank()) return

    val sharedRoot = selfUid == wsUid
    var lastSessionSig = ""
    var lastAdminPendingSig = ""
    val seenResolvedPending = hashSetOf<String>()
    val singletonSigs = hashMapOf<String, String>()
    var prevDeletionSigs: Map<String, String>? = null
    var prevPhotoSigs: Map<String, String>? = null
    val prevRecordSigs = hashMapOf<String, Map<String, String>>()
    var tickCount = 0

    fun docSignature(doc: Map<String, Any?>): String =
      doc.entries.sortedBy { it.key }.joinToString("|") { (k, v) -> "$k=${v?.toString()?.hashCode() ?: 0}" }

    fun mapSignatures(docs: List<Pair<String, Map<String, Any>>>): Map<String, String> =
      docs.associate { (id, data) -> id to docSignature(data) }

    fun handlePing(data: Map<String, Any?>) {
      val lw = data["lastWrite"] as? Map<*, *> ?: return
      val pingTs = SarimFirestoreSchema.parseEpoch(lw["ts"])
      if (pingTs > lastSeenPingTs + 1000L) {
        lastSeenPingTs = pingTs
        if (lastEmitPingAt == 0L || kotlin.math.abs(pingTs - lastEmitPingAt) > 3000L) {
          val cols = (lw["collections"] as? List<*>)?.mapNotNull { it?.toString() }.orEmpty()
          callbacks.onRemotePing(cols)
        }
      }
    }

    listenerJob = listenerScope.launch {
      while (isActive) {
        if (callbacks.isCurrentlyOnline() && authSession != null) {
          tickCount++
          // 1. Watch self profile (suspension / removal / forceLogout / role updates / ping)
          runCatching {
            val (status, body) = firestoreAuthedRequest("GET", "${firestoreBaseUrl()}/users/${enc(selfUid)}")
            if (status == 404 && callbacks.isCurrentlyOnline()) {
              callbacks.onForceSignOut("Your account has been removed. Signing out…")
              return@launch
            }
            if (status in 200..299) {
              val data = FirestoreValueCodec.decodeFields(JSONObject(body).optJSONObject("fields"))
              val fl = data["forceLogout"] as? Map<*, *>
              val forceAt = fl?.get("at")?.let { SarimFirestoreSchema.parseEpoch(it) } ?: 0L
              val sessionStart = callbacks.getSessionStartMillis()
              if (forceAt > 0L && sessionStart > 0L && forceAt > sessionStart) {
                callbacks.onForceSignOut("Your account access has been revoked. Signing out…")
                return@launch
              }
              if (data["approved"] == false) {
                callbacks.onForceSignOut("Your account has been suspended. Signing out…")
                return@launch
              }
              val updated = RolesHelper.accountInfoFromDoc(data = data, uid = selfUid, email = selfEmail)
              val sig = "${updated.name}|${updated.roles.joinToString(",")}|${updated.ownerUid}|${updated.legacy}|${updated.approved}"
              if (sig != lastSessionSig) {
                lastSessionSig = sig
                callbacks.onSessionDocChanged(updated)
              }
              if (sharedRoot) {
                handlePing(data)
              }
            }
          }

          // 2. Watch workspace root lastWrite ping when non-owner member
          if (!sharedRoot) {
            runCatching {
              getDocumentOrNull("users/$wsUid")?.let { handlePing(it) }
            }
          }

          // 3. Pending approvals (every 2nd tick = ~8s)
          if (tickCount % 2 == 1) {
            if (isGated) {
              runCatching {
                val ownDocs = runSingleFieldEqualityQuery(
                  parentRelPath = "users/$wsUid",
                  collectionId = SarimFirestoreSchema.COL_PENDING,
                  fieldPath = "submittedBy.uid",
                  equalValue = selfUid,
                )
                ownDocs.forEach { (id, data) ->
                  SarimFirestorePullMappers.mapToApproval(id, data)?.let { mapped ->
                    if ((mapped.status == "APPROVED" || mapped.status == "DISCARDED") && seenResolvedPending.add("$id:${mapped.status}")) {
                      callbacks.onOwnPendingResolved(mapped)
                    }
                  }
                }
              }
            } else if (isAdmin) {
              runCatching {
                val pendingDocs = runSingleFieldEqualityQuery(
                  parentRelPath = "users/$wsUid",
                  collectionId = SarimFirestoreSchema.COL_PENDING,
                  fieldPath = "status",
                  equalValue = "pending",
                )
                val list = pendingDocs.mapNotNull { (id, data) ->
                  SarimFirestorePullMappers.mapToApproval(id, data)
                }.sortedBy { it.createdAt }
                val sig = list.joinToString(";") { "${it.id}:${it.updatedAt}:${it.status}" }
                if (sig != lastAdminPendingSig) {
                  lastAdminPendingSig = sig
                  callbacks.onAdminPendingSnapshot(list)
                }
              }
            }
          }

          // 4. Settings, Team, Stores, Formulas, Daily Ledger, Categories, YearCloseSignal every 3rd tick (~12s)
          if (tickCount % 3 == 0) {
            val singletonSpecs: List<Pair<String, (Map<String, Any>) -> Unit>> = listOf(
              "${SarimFirestoreSchema.COL_SETTINGS}/config" to callbacks::onSettingsConfigDoc,
              "${SarimFirestoreSchema.COL_SETTINGS}/team" to callbacks::onTeamDoc,
              "${SarimFirestoreSchema.COL_SETTINGS}/yearCloseSignal" to callbacks::onYearCloseSignal,
              "${SarimFirestoreSchema.COL_STORES}/list" to callbacks::onStoresDoc,
              "${SarimFirestoreSchema.COL_FORMULAS}/config" to callbacks::onFormulasDoc,
              "${SarimFirestoreSchema.COL_DAILY_LEDGER}/entries" to callbacks::onDailyLedgerDoc,
              "${SarimFirestoreSchema.COL_CATEGORIES}/list" to { d -> callbacks.onCategoryDoc(SarimFirestoreSchema.COL_CATEGORIES, d) },
              "${SarimFirestoreSchema.COL_FIELD_EXP_CATS}/list" to { d -> callbacks.onCategoryDoc(SarimFirestoreSchema.COL_FIELD_EXP_CATS, d) },
              "${SarimFirestoreSchema.COL_COMM_CATS}/list" to { d -> callbacks.onCategoryDoc(SarimFirestoreSchema.COL_COMM_CATS, d) },
            )
            singletonSpecs.forEach { (relPath, deliver) ->
              if (!callbacks.isCurrentlyOnline() || authSession == null) return@forEach
              runCatching {
                getDocumentOrNull("users/$wsUid/$relPath")?.let { doc ->
                  val sig = docSignature(doc)
                  if (singletonSigs[relPath] != sig) {
                    singletonSigs[relPath] = sig
                    deliver(doc)
                  }
                }
              }
            }
          }

          // 5. Deletions, Photos, and Record Collections diff check every 6th tick (~24s)
          if (tickCount % 6 == 0) {
            runCatching {
              val (_, docs) = listCollectionRawDocs(wsUid, SarimFirestoreSchema.COL_DELETIONS)
              val cur = mapSignatures(docs)
              val prev = prevDeletionSigs
              val upserts = if (prev == null) docs else docs.filter { (id, _) -> prev[id] != cur[id] }
              val removed = if (prev == null) emptyList() else prev.keys.filter { it !in cur }
              prevDeletionSigs = cur
              if (upserts.isNotEmpty() || removed.isNotEmpty()) {
                callbacks.onDeletionsSnapshot(upserts, removed)
              }
            }
            runCatching {
              val (_, docs) = listCollectionRawDocs(wsUid, SarimFirestoreSchema.COL_PHOTOS)
              val cur = mapSignatures(docs)
              val prev = prevPhotoSigs
              val upserts = if (prev == null) docs else docs.filter { (id, _) -> prev[id] != cur[id] }
              prevPhotoSigs = cur
              if (upserts.isNotEmpty()) {
                callbacks.onPhotosSnapshot(upserts)
              }
            }
            SarimFirestoreSchema.RECORD_COLLECTIONS.forEach { col ->
              if (!callbacks.isCurrentlyOnline() || authSession == null) return@forEach
              runCatching {
                val (_, docs) = listCollectionRawDocs(wsUid, col)
                val cur = mapSignatures(docs)
                val prev = prevRecordSigs[col]
                val removed = if (prev == null) emptyList() else prev.keys.filter { it !in cur }
                val changed = prev == null || removed.isNotEmpty() || cur.size != prev.size || cur.any { (id, s) -> prev[id] != s }
                prevRecordSigs[col] = cur
                if (changed) {
                  callbacks.onRecordCollectionSnapshot(col, docs, removed)
                }
              }
            }
          }
        }
        delay(pollIntervalMs.coerceAtLeast(10L))
      }
    }
  }
}
