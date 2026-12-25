package com.example.data.remote

import android.app.Activity
import android.content.Context
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import com.example.data.local.AppAccountEntity
import com.example.data.local.ApprovalRequestEntity
import com.example.data.local.DeletionTombstoneEntity
import com.example.data.local.NdappOutboxEntity
import com.example.data.model.AccountSessionInfo
import com.example.data.model.RolesHelper
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.Companion.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.Timestamp
import com.google.firebase.auth.ActionCodeSettings
import com.google.firebase.auth.AuthCredential
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthRecentLoginRequiredException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.MemoryCacheSettings
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.Source
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.Date
import java.util.concurrent.atomic.AtomicInteger
import com.example.data.remote.firestore.SarimFirestorePullMappers
import com.example.data.remote.firestore.SarimFirestoreSchema
import com.example.data.remote.sync.AdminAccountPrepareResult
import com.example.data.remote.sync.AdminPasswordUpdateResult
import com.example.data.remote.sync.CloudBackend
import com.example.data.remote.sync.LiveConfigDocCloudState
import com.example.data.remote.sync.LiveFirestoreDiagnostics
import com.example.data.remote.sync.PendingSubmitItem
import com.example.data.remote.sync.RealtimeSyncCallbacks
import com.example.data.remote.sync.SessionCheckResult
import com.example.data.remote.sync.SyncUser

enum class OperationType(val value: String) {
  CREATE("create"),
  UPDATE("update"),
  DELETE("delete"),
  LIST("list"),
  GET("get"),
  WRITE("write"),
}

sealed interface UnifiedAuthOutcome {
  data class Success(
    val user: FirebaseUser,
    val passwordLinkedNow: Boolean = false,
  ) : UnifiedAuthOutcome
  data class Cancelled(val message: String) : UnifiedAuthOutcome
  data class Failure(val message: String) : UnifiedAuthOutcome
}

private sealed interface GoogleTokenAcquireResult {
  data class Success(val idToken: String, val email: String) : GoogleTokenAcquireResult
  data object Cancelled : GoogleTokenAcquireResult
  data class Failure(val message: String, val noCredential: Boolean = false) : GoogleTokenAcquireResult
}

fun handleFirestoreError(exception: Throwable, operationType: OperationType, path: String?): String {
  val causes = generateSequence(exception) { it.cause }
  val rootError = causes.firstOrNull { it is FirebaseFirestoreException }
    ?: causes.firstOrNull { it !is CancellationException }
    ?: exception

  val currentUser = runCatching { Firebase.auth }.getOrNull()?.currentUser

  val providerInfoList = currentUser?.providerData?.map { provider ->
    JSONObject().apply {
      put("providerId", provider.providerId)
      put("email", provider.email)
    }
  } ?: emptyList()

  val authInfoJson = JSONObject().apply {
    put("userId", com.example.util.security.SensitiveRedactor.redactUid(currentUser?.uid))
    put("email", com.example.util.security.SensitiveRedactor.redactEmail(currentUser?.email))
    put("emailVerified", currentUser?.isEmailVerified)
    put("tenantId", currentUser?.tenantId)
    put("providerInfo", JSONArray(providerInfoList.map { obj ->
      JSONObject().apply {
        put("providerId", obj.optString("providerId"))
        put("email", com.example.util.security.SensitiveRedactor.redactEmail(obj.optString("email")))
      }
    }))
  }

  val errorInfoJson = JSONObject().apply {
    put("error", com.example.util.security.SensitiveRedactor.sanitizeLogMessage(rootError.message ?: rootError.toString()))
    put("operationType", operationType.value)
    put("path", path)
    put("authInfo", authInfoJson)
  }

  val jsonString = errorInfoJson.toString()
  Log.e("FirestoreError", "Firestore Error: $jsonString")
  return jsonString
}

fun FirebaseAuth.authStateFlow(): Flow<FirebaseUser?> = callbackFlow {
  val listener = FirebaseAuth.AuthStateListener { auth -> trySend(auth.currentUser) }
  addAuthStateListener(listener)
  awaitClose { removeAuthStateListener(listener) }
}

class FirebaseSyncManager private constructor(
  private val appContext: Context?,
  private val _db: FirebaseFirestore?,
  private val _auth: FirebaseAuth?,
  private val customGateway: AndroidFirebaseGateway?,
) : CloudBackend {
  constructor(
    appContext: Context? = null,
    db: FirebaseFirestore? = null,
    auth: FirebaseAuth? = null,
  ) : this(
    appContext = appContext,
    _db = db ?: runCatching {
      if (appContext == null || FirebaseApp.getApps(appContext).isNotEmpty()) {
        FirebaseFirestore.getInstance().apply {
          // Keep Room as the single offline database layer: disable Firestore's persistent disk cache
          // so server pulls never serve stale Firestore SDK cache across restarts.
          runCatching {
            firestoreSettings = FirebaseFirestoreSettings.Builder()
              .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build())
              .build()
          }
        }
      } else {
        null
      }
    }.getOrNull(),
    _auth = auth ?: runCatching {
      if (appContext == null || FirebaseApp.getApps(appContext).isNotEmpty()) {
        Firebase.auth
      } else {
        null
      }
    }.getOrNull(),
    customGateway = null,
  )

  internal constructor(gateway: AndroidFirebaseGateway) : this(
    appContext = null,
    _db = null,
    _auth = null,
    customGateway = gateway,
  )

  init {
    SarimFirestoreSchema.externalEpochReader = { v -> (v as? Timestamp)?.toDate()?.time }
  }

  private val gateway: AndroidFirebaseGateway = customGateway ?: RealAndroidFirebaseGateway(
    appContext = appContext,
    dbProvider = { db },
    authProvider = { auth },
    isConfiguredProvider = { _db != null && _auth != null },
    rawDbProvider = { _db },
    rawAuthProvider = { _auth },
  )

  val isFirebaseConfigured: Boolean
    get() = gateway.isConfigured

  private val db: FirebaseFirestore
    get() = _db ?: throw IllegalStateException("Firebase is not configured (missing google-services.json).")

  private val auth: FirebaseAuth
    get() = _auth ?: throw IllegalStateException("Firebase is not configured (missing google-services.json).")

  @Volatile private var cachedWorkspaceUid: Pair<String, String>? = null
  @Volatile private var lastEmitPingAt: Long = 0L
  @Volatile private var lastEmitPingCols: Set<String> = emptySet()
  @Volatile private var lastSeenPingTs: Long = 0L
  @Volatile private var isSigningOut: Boolean = false
  @Volatile override var onQuotaEvent: ((reads: Int, writes: Int) -> Unit)? = null
  private val authTxDepth = AtomicInteger(0)
  private val authTxPulse = MutableSharedFlow<FirebaseUser?>(extraBufferCapacity = 8)
  private val activeListeners = mutableListOf<() -> Unit>()
  private val listenerLock = Any()

  private fun recordQuota(reads: Int = 0, writes: Int = 0) {
    if (reads > 0 || writes > 0) {
      onQuotaEvent?.invoke(reads, writes)
    }
  }

  fun currentUser(): FirebaseUser? = _auth?.currentUser

  override fun currentSyncUser(): SyncUser? =
    if (customGateway != null) customGateway.currentGatewayUser()
    else _auth?.currentUser?.let { FirebaseSyncUser(it) }

  override suspend fun checkUserApprovedAndLoadSession(user: SyncUser, isOnline: Boolean): SessionCheckResult {
    return if (user is FirebaseSyncUser && customGateway == null) {
      checkUserApprovedAndLoadSession(user.raw, isOnline)
    } else {
      val providers = (user as? GatewayAuthUser)?.providerIds ?: gateway.currentGatewayUser()?.providerIds ?: listOf("password")
      checkUserApprovedAndLoadSessionInternal(
        uid = user.uid,
        rawEmail = user.email,
        fallbackDisplayName = user.displayName ?: "",
        providers = providers,
        isOnline = isOnline,
      )
    }
  }

  override suspend fun adminUpdateRegisteredAccountPassword(
    context: Any,
    credentialManager: Any,
    targetAcct: AppAccountEntity,
    currentPassword: String,
    newPassword: String,
  ): AdminPasswordUpdateResult =
    if (customGateway == null) {
      adminUpdateRegisteredAccountPassword(
        context as Context, credentialManager as CredentialManager, targetAcct, currentPassword, newPassword,
      )
    } else {
      adminUpdateRegisteredAccountPasswordViaGateway(targetAcct, currentPassword, newPassword)
    }

  fun currentAuthProviders(): Set<String> =
    if (customGateway != null) {
      customGateway.currentGatewayUser()?.providerIds?.toSet().orEmpty()
    } else {
      _auth?.currentUser?.providerData
        ?.mapNotNull { it.providerId.takeIf { pid -> pid.isNotBlank() && pid != "firebase" } }
        ?.toSet()
        ?: emptySet()
    }

  fun authStateFlow(): Flow<FirebaseUser?> {
    val a = _auth ?: return flowOf(null)
    val baseFlow = callbackFlow {
      val listener = FirebaseAuth.AuthStateListener { firebaseAuth ->
        if (authTxDepth.get() == 0) {
          trySend(firebaseAuth.currentUser)
        }
      }
      a.addAuthStateListener(listener)
      awaitClose { a.removeAuthStateListener(listener) }
    }
    return merge(baseFlow, authTxPulse)
  }

  private suspend fun <T> runAuthTransaction(block: suspend () -> T): T {
    authTxDepth.incrementAndGet()
    return try {
      block()
    } finally {
      if (authTxDepth.decrementAndGet() <= 0) {
        authTxDepth.set(0)
        authTxPulse.tryEmit(_auth?.currentUser)
      }
    }
  }

  private fun resolveWebClientId(context: Context): String? {
    val resId = context.resources.getIdentifier("default_web_client_id", "string", context.packageName)
    val generated = if (resId == 0) null else runCatching { context.getString(resId) }.getOrNull()?.takeIf { it.isNotBlank() }
    // The google-services plugin skips this resource when google-services.json lacks a web OAuth client; the build then
    // supplies the ID through BuildConfig instead.
    return generated ?: com.example.BuildConfig.GOOGLE_WEB_CLIENT_ID.takeIf { it.isNotBlank() }
  }

  private fun requireUserId(): String {
    val uid = currentSyncUser()?.uid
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
      val userDoc = gateway.getDocument("users/$uid")
      val owner = userDoc.data["ownerUid"]?.toString()?.trim()
      if (!owner.isNullOrBlank() && owner != uid) owner else uid
    } catch (_: Exception) {
      uid
    }
    cachedWorkspaceUid = uid to resolved
    return resolved
  }

  /**
   * Checks the signed-in user is approved, applies the Google user and loads the account session.
   */
  suspend fun checkUserApprovedAndLoadSession(
    user: FirebaseUser,
    isOnline: Boolean,
  ): SessionCheckResult {
    val providers = user.providerData.mapNotNull { it.providerId.takeIf { pid -> pid.isNotBlank() } }
    return checkUserApprovedAndLoadSessionInternal(
      uid = user.uid,
      rawEmail = user.email,
      fallbackDisplayName = user.displayName ?: "",
      providers = providers,
      isOnline = isOnline,
    )
  }

  private suspend fun checkUserApprovedAndLoadSessionInternal(
    uid: String,
    rawEmail: String?,
    fallbackDisplayName: String,
    providers: List<String>,
    isOnline: Boolean,
  ): SessionCheckResult {
    val email = (rawEmail ?: "").trim().lowercase()
    if (!isOnline) {
      return SessionCheckResult.OfflineFallback
    }
    return try {
      val snap = withTimeoutOrNull(8_000L) {
        gateway.getDocument("users/$uid")
      } ?: return SessionCheckResult.OfflineFallback

      if (!snap.exists) {
        gateway.signOut()
        cachedWorkspaceUid = null
        return SessionCheckResult.Denied(
          "No workspace profile is linked to this sign-in ($email). If you normally sign in with Email & Password, enter your password above and tap Sign in to link both methods, or contact the administrator."
        )
      }
      val data = snap.data
      if (data["approved"] == false) {
        gateway.signOut()
        cachedWorkspaceUid = null
        return SessionCheckResult.Denied(
          "Access denied. Your account has been suspended. Contact the administrator."
        )
      }
      val info = RolesHelper.accountInfoFromDoc(
        data = data,
        uid = uid,
        email = email,
        fallbackDisplayName = fallbackDisplayName,
      )
      cachedWorkspaceUid = uid to (info.ownerUid?.takeIf { it.isNotBlank() } ?: uid)

      // Update authProviders + lastLoginAt on self doc (permitted by Firestore rules lines 70-73)
      runCatching {
        gateway.commitBatch(
          listOf(
            GatewayBatchOp.Set(
              path = "users/$uid",
              data = mapOf(
                "authProviders" to providers,
                "lastLoginAt" to System.currentTimeMillis(),
              ),
              merge = true,
            )
          )
        )
      }
      SessionCheckResult.Allowed(info)
    } catch (e: CancellationException) {
      throw e
    } catch (e: GatewayFirestoreException) {
      if (e.isPermissionDenied) {
        gateway.signOut()
        cachedWorkspaceUid = null
        SessionCheckResult.Denied("Access denied. You do not have permission to use this app.")
      } else {
        SessionCheckResult.OfflineFallback
      }
    } catch (_: Exception) {
      SessionCheckResult.OfflineFallback
    }
  }

  private fun hasPasswordProvider(user: FirebaseUser?): Boolean =
    user?.providerData?.any { it.providerId == EmailAuthProvider.PROVIDER_ID } == true

  private suspend fun acquireGoogleIdToken(
    context: Context,
    credentialManager: CredentialManager,
    silentFirst: Boolean,
    targetEmail: String? = null,
  ): GoogleTokenAcquireResult {
    val clientId = resolveWebClientId(context)
      ?: return GoogleTokenAcquireResult.Failure("Google Sign-In configuration missing: default_web_client_id not found")

    if (silentFirst) {
      try {
        val googleIdOption = GetGoogleIdOption.Builder()
          .setFilterByAuthorizedAccounts(true)
          .setServerClientId(clientId)
          .setAutoSelectEnabled(true)
          .build()
        val silentRequest = GetCredentialRequest.Builder().addCredentialOption(googleIdOption).build()
        val cred = credentialManager.getCredential(context, silentRequest).credential
        if (cred is CustomCredential && cred.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
          val idCred = GoogleIdTokenCredential.createFrom(cred.data)
          val idEmail = idCred.id.trim().lowercase()
          if (targetEmail.isNullOrBlank() || idEmail.equals(targetEmail.trim(), ignoreCase = true)) {
            return GoogleTokenAcquireResult.Success(idCred.idToken, idEmail)
          }
        }
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        // Fall back to interactive account picker
      }
    }

    val activity = context as? Activity
      ?: return GoogleTokenAcquireResult.Failure("Activity context required for Google Sign-In")
    val signInOption = GetSignInWithGoogleOption.Builder(serverClientId = clientId).build()
    val interactiveRequest = GetCredentialRequest.Builder().addCredentialOption(signInOption).build()
    return try {
      val cred = credentialManager.getCredential(activity, interactiveRequest).credential
      if (cred is CustomCredential && cred.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
        val idCred = GoogleIdTokenCredential.createFrom(cred.data)
        GoogleTokenAcquireResult.Success(idCred.idToken, idCred.id.trim().lowercase())
      } else {
        GoogleTokenAcquireResult.Failure("Unexpected credential type")
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: GetCredentialCancellationException) {
      Log.w("Auth", "Google Sign-In flow cancelled or dismissed: ${e.message}", e)
      GoogleTokenAcquireResult.Cancelled
    } catch (e: NoCredentialException) {
      Log.w("Auth", "No Google credential available on device: ${e.message}")
      GoogleTokenAcquireResult.Failure("No Google account found on this device", noCredential = true)
    } catch (e: Exception) {
      Log.e("Auth", "Google Sign-In failed", e)
      GoogleTokenAcquireResult.Failure(e.localizedMessage ?: "Google sign-in failed")
    }
  }

  /**
   * When Firebase Console allows separate UIDs per provider, signing in with Google can land on a
   * brand-new UID without a `/users/{uid}` profile while an Email/Password account holds the real
   * workspace profile. If a password was supplied and matches the existing `/users/{canonicalUid}`
   * account for the same email, delete the empty orphan UID and link Google directly onto the
   * canonical account so both paths load the exact same data forever.
   */
  private suspend fun consolidateOrphanGoogleAccountIfNeeded(
    signedUser: FirebaseUser,
    googleCred: AuthCredential,
    hintPassword: String,
  ): FirebaseUser {
    val email = signedUser.email?.trim()?.lowercase().orEmpty()
    if (email.isBlank() || hintPassword.length < 6) return signedUser
    val existingSnap = runCatching {
      withTimeoutOrNull(6_000L) { db.collection("users").document(signedUser.uid).get(Source.SERVER).await() }
    }.getOrNull() ?: return signedUser
    if (existingSnap.exists()) return signedUser

    val secondary = runCatching { getOrCreateSecondaryAuth() }.getOrNull() ?: return signedUser
    return try {
      val secRes = runCatching {
        secondary.signInWithEmailAndPassword(email, hintPassword).await()
      }.getOrNull()
      val canonicalUid = secRes?.user?.uid
      if (canonicalUid.isNullOrBlank() || canonicalUid == signedUser.uid) {
        signedUser
      } else {
        val canonicalSnap = runCatching {
          withTimeoutOrNull(6_000L) { db.collection("users").document(canonicalUid).get(Source.SERVER).await() }
        }.getOrNull()
        if (canonicalSnap != null && canonicalSnap.exists()) {
          // Only delete the empty Auth shell after verifying it has no Firestore user profile and canonical exists.
          val onlyGoogleOrEmpty = signedUser.providerData.none {
            it.providerId == EmailAuthProvider.PROVIDER_ID
          }
          if (onlyGoogleOrEmpty) {
            runCatching { signedUser.delete().await() }
            val canonicalRes = auth.signInWithEmailAndPassword(email, hintPassword).await()
            val canonicalUser = canonicalRes.user ?: return signedUser
            runCatching { canonicalUser.linkWithCredential(googleCred).await() }
            runCatching { canonicalUser.reload().await() }
            canonicalUser
          } else {
            signedUser
          }
        } else {
          signedUser
        }
      }
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      signedUser
    } finally {
      runCatching { secondary.signOut() }
    }
  }

  /**
   * Ensures Email/Password is linked (or synced) on the authenticated FirebaseUser whenever the user
   * proves ownership of the matching email via Google Sign-In, so either login path works equally.
   */
  private suspend fun ensurePasswordProviderSynced(
    user: FirebaseUser,
    targetEmail: String,
    password: String,
  ): Boolean {
    val cleanUserEmail = user.email?.trim()?.lowercase().orEmpty()
    if (cleanUserEmail.isBlank() || password.length < 6) return false
    if (targetEmail.isNotBlank() && !cleanUserEmail.equals(targetEmail.trim(), ignoreCase = true)) {
      return false
    }
    return try {
      if (!hasPasswordProvider(user)) {
        val emailCred = EmailAuthProvider.getCredential(cleanUserEmail, password)
        user.linkWithCredential(emailCred).await()
      } else {
        user.updatePassword(password).await()
      }
      runCatching { user.reload().await() }
      true
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w("Auth", "Could not sync password credential onto ${user.uid}: ${e.message}")
      false
    }
  }

  fun attemptAutoSignIn(
    context: Context,
    credentialManager: CredentialManager,
    scope: CoroutineScope,
    onAuthSuccess: () -> Unit,
    onUnauthenticated: () -> Unit,
  ) {
    if (isSigningOut) {
      onUnauthenticated()
      return
    }
    val activeAuth = _auth
    if (activeAuth == null) {
      onUnauthenticated()
      return
    }
    if (activeAuth.currentUser != null) {
      onAuthSuccess()
      return
    }
    val clientId = resolveWebClientId(context)
    if (clientId == null) {
      onUnauthenticated()
      return
    }
    val googleIdOption = GetGoogleIdOption.Builder()
      .setFilterByAuthorizedAccounts(true)
      .setServerClientId(clientId)
      .setAutoSelectEnabled(true)
      .build()
    val request = GetCredentialRequest.Builder().addCredentialOption(googleIdOption).build()
    scope.launch {
      try {
        val cred = credentialManager.getCredential(context, request).credential
        if (cred is CustomCredential && cred.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
          val token = GoogleIdTokenCredential.createFrom(cred.data).idToken
          runAuthTransaction {
            auth.signInWithCredential(GoogleAuthProvider.getCredential(token, null)).await()
          }
          LoginRateLimiter.recordSuccess()
          cachedWorkspaceUid = null
          onAuthSuccess()
        } else {
          onUnauthenticated()
        }
      } catch (_: Exception) {
        onUnauthenticated()
      }
    }
  }

  fun onGoogleSignInClicked(
    context: Context,
    credentialManager: CredentialManager,
    scope: CoroutineScope,
    onAuthSuccess: () -> Unit,
    onAuthError: (String) -> Unit,
    onAuthCancelled: () -> Unit = {},
    hintEmail: String = "",
    hintPassword: String = "",
  ) {
    if (!isFirebaseConfigured) {
      onAuthError("Firebase is not configured. Check app/google-services.json.")
      return
    }
    scope.launch {
      try {
        when (val tokenRes = acquireGoogleIdToken(context, credentialManager, silentFirst = false, targetEmail = null)) {
          is GoogleTokenAcquireResult.Cancelled -> onAuthCancelled()
          is GoogleTokenAcquireResult.Failure -> onAuthError(tokenRes.message)
          is GoogleTokenAcquireResult.Success -> {
            runAuthTransaction {
              val googleCred = GoogleAuthProvider.getCredential(tokenRes.idToken, null)
              val res = auth.signInWithCredential(googleCred).await()
              var signedUser = res.user ?: throw IllegalStateException("Google sign-in did not return a user account.")
              signedUser = consolidateOrphanGoogleAccountIfNeeded(signedUser, googleCred, hintPassword)
              if (hintPassword.length >= 6 &&
                (hintEmail.isBlank() || signedUser.email.equals(hintEmail.trim(), ignoreCase = true)) &&
                !hasPasswordProvider(signedUser)
              ) {
                ensurePasswordProviderSynced(signedUser, signedUser.email.orEmpty(), hintPassword)
              }
            }
            LoginRateLimiter.recordSuccess()
            cachedWorkspaceUid = null
            onAuthSuccess()
          }
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.e("Auth", "Google Sign-In failed", e)
        onAuthError(e.localizedMessage ?: "Sign in failed")
      }
    }
  }

  fun signOut(
    credentialManager: CredentialManager,
    scope: CoroutineScope,
    onSignOutComplete: () -> Unit = {},
  ) {
    isSigningOut = true
    stopRealtimeListeners()
    scope.launch {
      withContext(NonCancellable) {
        try {
          credentialManager.clearCredentialState(ClearCredentialStateRequest())
        } catch (e: Exception) {
          Log.w("Auth", "Failed to clear credential state: ${e.message}")
        } finally {
          cachedWorkspaceUid = null
          runCatching { _auth?.signOut() }
          LoginRateLimiter.recordSuccess()
          isSigningOut = false
          onSignOutComplete()
        }
      }
    }
  }

  /**
   * Unified Email/Password + Google Sign-In flow:
   * 1. Attempts Email/Password sign-in directly.
   * 2. If Firebase rejects the credentials, returns a failure message. It does NOT open the
   *    Google account popup automatically; users tap "Continue with Google" for that.
   */
  suspend fun signInUnifiedWithEmailPassword(
    context: Context,
    credentialManager: CredentialManager,
    email: String,
    password: String,
  ): UnifiedAuthOutcome {
    if (!isFirebaseConfigured) {
      return UnifiedAuthOutcome.Failure("Firebase is not configured. Check app/google-services.json.")
    }
    if (LoginRateLimiter.isLockedOut()) {
      return UnifiedAuthOutcome.Failure(LoginRateLimiter.lockoutMessage())
    }
    val cleanEmail = email.trim().lowercase()
    return try {
      runAuthTransaction {
        try {
          val res = auth.signInWithEmailAndPassword(cleanEmail, password).await()
          val user = res.user ?: return@runAuthTransaction UnifiedAuthOutcome.Failure("Sign-in did not return a user account.")
          cachedWorkspaceUid = null
          LoginRateLimiter.recordSuccess()
          UnifiedAuthOutcome.Success(user)
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          // Email/password sign-in must never open the Google account chooser on its own.
          // Google sign-in is only started by the explicit "Continue with Google" button.
          val code = (e as? FirebaseAuthException)?.errorCode
          if (e !is FirebaseNetworkException && code != "ERROR_USER_DISABLED") {
            LoginRateLimiter.recordFailure()
          }
          UnifiedAuthOutcome.Failure(
            if (LoginRateLimiter.isLockedOut()) LoginRateLimiter.lockoutMessage(accountLocked = true) else mapAuthError(e)
          )
        }
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.e("Auth", "Unified auth failed", e)
      UnifiedAuthOutcome.Failure(mapAuthError(e))
    }
  }

  override suspend fun signInWithCredentials(email: String, password: String): Result<SyncUser> {
    if (customGateway == null) {
      return signInWithEmailPassword(email, password).map { FirebaseSyncUser(it) }
    }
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
    return try {
      val user = gateway.signInWithEmailPassword(email.trim(), password)
      cachedWorkspaceUid = null
      LoginRateLimiter.recordSuccess()
      Result.success(user)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      val code = (e as? GatewayAuthException)?.errorCode
      if (e !is GatewayNetworkException && code != "ERROR_USER_DISABLED") {
        LoginRateLimiter.recordFailure()
      }
      Result.failure(
        IllegalStateException(
          if (LoginRateLimiter.isLockedOut()) LoginRateLimiter.lockoutMessage(accountLocked = true) else mapAuthError(e)
        )
      )
    }
  }

  suspend fun signInWithEmailPassword(email: String, password: String): Result<FirebaseUser> {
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
    return try {
      val res = auth.signInWithEmailAndPassword(email.trim(), password).await()
      val user = res.user ?: return Result.failure(IllegalStateException("Sign-in did not return a user account."))
      cachedWorkspaceUid = null
      LoginRateLimiter.recordSuccess()
      Result.success(user)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      val code = (e as? FirebaseAuthException)?.errorCode
      if (e !is FirebaseNetworkException && code != "ERROR_USER_DISABLED") {
        LoginRateLimiter.recordFailure()
      }
      Result.failure(
        IllegalStateException(
          if (LoginRateLimiter.isLockedOut()) LoginRateLimiter.lockoutMessage(accountLocked = true) else mapAuthError(e)
        )
      )
    }
  }

  suspend fun linkOrUpdateCurrentUserPassword(
    context: Context,
    credentialManager: CredentialManager,
    newPassword: String,
    currentPassword: String = "",
  ): Result<Set<String>> {
    if (!isFirebaseConfigured) {
      return Result.failure(IllegalStateException("Firebase is not configured."))
    }
    val user = _auth?.currentUser
      ?: return Result.failure(IllegalStateException("You must be signed in to update your password."))
    val email = user.email?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
      ?: return Result.failure(IllegalStateException("Your account does not have an email address."))
    if (newPassword.length < 6) {
      return Result.failure(IllegalStateException("Password must be at least 6 characters."))
    }
    return try {
      runAuthTransaction {
        if (currentPassword.isNotBlank() && hasPasswordProvider(user)) {
          val preAuth = runCatching {
            user.reauthenticate(EmailAuthProvider.getCredential(email, currentPassword)).await()
          }
          if (preAuth.isFailure) {
            throw IllegalStateException("Could not verify current password. Use Google Sign-In or send a password reset email.")
          }
        }
        suspend fun applyChange(target: FirebaseUser) {
          if (hasPasswordProvider(target)) {
            target.updatePassword(newPassword).await()
          } else {
            val emailCred = EmailAuthProvider.getCredential(email, newPassword)
            target.linkWithCredential(emailCred).await()
          }
        }
        try {
          applyChange(user)
        } catch (_: FirebaseAuthRecentLoginRequiredException) {
          var reauthenticated = false
          if (currentPassword.isNotBlank() && hasPasswordProvider(user)) {
            val reauthRes = runCatching {
              user.reauthenticate(EmailAuthProvider.getCredential(email, currentPassword)).await()
            }
            if (reauthRes.isSuccess) {
              reauthenticated = true
            }
          }
          if (!reauthenticated) {
            when (val tokenRes = acquireGoogleIdToken(context, credentialManager, silentFirst = false, targetEmail = email)) {
              is GoogleTokenAcquireResult.Success -> {
                user.reauthenticate(GoogleAuthProvider.getCredential(tokenRes.idToken, null)).await()
              }
              is GoogleTokenAcquireResult.Cancelled -> throw IllegalStateException("Google verification was cancelled.")
              is GoogleTokenAcquireResult.Failure -> {
                if (currentPassword.isNotBlank()) {
                  throw IllegalStateException("Could not verify current password. Use Google Sign-In or send a password reset email.")
                }
                throw IllegalStateException(tokenRes.message)
              }
            }
          }
          applyChange(user)
        }
        runCatching { user.reload().await() }
        val providers = currentAuthProviders().toList()
        runCatching {
          db.collection("users").document(user.uid).set(
            mapOf("authProviders" to providers, "lastLoginAt" to System.currentTimeMillis()),
            SetOptions.merge(),
          ).await()
        }
        Result.success(providers.toSet())
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(IllegalStateException(mapAuthError(e)))
    }
  }

  /**
   * Updates the login password for any Registered Account in App Accounts:
   * - For the currently signed-in account (`targetUid == auth.currentUser?.uid`): updates/links password
   *   directly on the active session (with current-password or Google reauthentication if needed).
   * - For another registered account: signs into the isolated `_adminCreate` secondary Auth instance
   *   using the supplied current password and applies `updatePassword(newPassword)`, or returns
   *   `NeedsResetEmail` when the current password is unknown / Google-only so the admin can dispatch
   *   a reset email in one tap.
   */
  suspend fun adminUpdateRegisteredAccountPassword(
    context: Context,
    credentialManager: CredentialManager,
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

    val selfUid = _auth?.currentUser?.uid.orEmpty()
    if (targetUid == selfUid && selfUid.isNotBlank()) {
      val selfRes = linkOrUpdateCurrentUserPassword(
        context = context,
        credentialManager = credentialManager,
        newPassword = newPassword,
        currentPassword = currentPassword,
      )
      return selfRes.fold(
        onSuccess = { AdminPasswordUpdateResult.Updated },
        onFailure = { AdminPasswordUpdateResult.Failure(it.message ?: "Unable to update password.") },
      )
    }

    if (currentPassword.isBlank()) {
      return AdminPasswordUpdateResult.NeedsResetEmail(
        "Enter ${targetAcct.name.ifBlank { targetEmail }}'s current password to update it directly, or send them a Firebase password reset email."
      )
    }

    val secondaryAuth = try {
      getOrCreateSecondaryAuth()
    } catch (e: Exception) {
      return AdminPasswordUpdateResult.Failure(e.localizedMessage ?: "Unable to initialize secondary auth session.")
    }

    return try {
      val cred = try {
        secondaryAuth.signInWithEmailAndPassword(targetEmail, currentPassword).await()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        val code = (e as? FirebaseAuthException)?.errorCode
        return if (code in setOf("ERROR_INVALID_CREDENTIAL", "ERROR_WRONG_PASSWORD", "ERROR_USER_NOT_FOUND", "ERROR_OPERATION_NOT_ALLOWED")) {
          AdminPasswordUpdateResult.NeedsResetEmail(
            "Could not verify the current password for $targetEmail (or the user signs in via Google). Send a Firebase password reset email instead?"
          )
        } else {
          AdminPasswordUpdateResult.Failure(mapAuthError(e))
        }
      }
      val secUser = cred.user
        ?: return AdminPasswordUpdateResult.Failure("Account session could not be opened.")
      if (targetUid.isNotBlank() && secUser.uid != targetUid) {
        return AdminPasswordUpdateResult.NeedsResetEmail(
          "$targetEmail uses a separate Google Sign-In profile. Send a password reset email instead?"
        )
      }
      secUser.updatePassword(newPassword).await()
      AdminPasswordUpdateResult.Updated
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      AdminPasswordUpdateResult.Failure(mapAuthError(e))
    } finally {
      runCatching { secondaryAuth.signOut() }
    }
  }

  private suspend fun adminUpdateRegisteredAccountPasswordViaGateway(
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

    val selfUser = gateway.currentGatewayUser()
    if (selfUser != null && targetUid == selfUser.uid) {
      val email = (selfUser.email ?: targetEmail).trim().lowercase()
      return try {
        val hasPassword = "password" in selfUser.providerIds
        if (hasPassword && currentPassword.isNotBlank()) {
          try {
            gateway.reauthenticateCurrentUser(email, currentPassword)
          } catch (e: CancellationException) {
            throw e
          } catch (_: Exception) {
            return AdminPasswordUpdateResult.Failure(
              "Could not verify current password. Use Google Sign-In or send a password reset email."
            )
          }
        }
        suspend fun applyChange() {
          if (hasPassword) {
            gateway.updateCurrentUserPassword(newPassword)
          } else {
            gateway.linkCurrentUserPassword(email, newPassword)
          }
        }
        try {
          applyChange()
        } catch (_: GatewayRecentLoginRequiredException) {
          if (currentPassword.isBlank()) {
            return AdminPasswordUpdateResult.NeedsResetEmail(
              "Enter your current password or send a Firebase password reset email to $email."
            )
          }
          gateway.reauthenticateCurrentUser(email, currentPassword)
          applyChange()
        }
        val providers = gateway.reloadCurrentUserProviders()
        runCatching {
          gateway.commitBatch(
            listOf(
              GatewayBatchOp.Set(
                path = "users/${selfUser.uid}",
                data = mapOf("authProviders" to providers, "lastLoginAt" to System.currentTimeMillis()),
                merge = true,
              )
            )
          )
        }
        AdminPasswordUpdateResult.Updated
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        AdminPasswordUpdateResult.Failure(mapAuthError(e))
      }
    }

    if (currentPassword.isBlank()) {
      return AdminPasswordUpdateResult.NeedsResetEmail(
        "Enter ${targetAcct.name.ifBlank { targetEmail }}'s current password to update it directly, or send them a Firebase password reset email."
      )
    }

    return try {
      val secUser = gateway.updateSecondaryAccountPassword(
        email = targetEmail,
        currentPassword = currentPassword,
        newPassword = newPassword,
        expectedUid = targetUid.takeIf { it.isNotBlank() },
      )
      if (targetUid.isNotBlank() && secUser.uid != targetUid) {
        AdminPasswordUpdateResult.NeedsResetEmail(
          "$targetEmail uses a separate Google Sign-In profile. Send a password reset email instead?"
        )
      } else {
        AdminPasswordUpdateResult.Updated
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      val code = (e as? GatewayAuthException)?.errorCode
      if (code in setOf("ERROR_INVALID_CREDENTIAL", "ERROR_WRONG_PASSWORD", "ERROR_USER_NOT_FOUND", "ERROR_OPERATION_NOT_ALLOWED")) {
        AdminPasswordUpdateResult.NeedsResetEmail(
          "Could not verify the current password for $targetEmail (or the user signs in via Google). Send a Firebase password reset email instead?"
        )
      } else {
        AdminPasswordUpdateResult.Failure(mapAuthError(e))
      }
    }
  }

  override suspend fun verifyCurrentUserPassword(password: String): Result<Unit> {
    if (!isFirebaseConfigured) return Result.success(Unit)
    val user = gateway.currentGatewayUser() ?: return Result.success(Unit)
    val usesPassword = "password" in user.providerIds
    val email = user.email?.takeIf { it.isNotBlank() }
    if (!usesPassword || email == null) return Result.success(Unit)
    return try {
      gateway.reauthenticateCurrentUser(email, password)
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      val code = (e as? GatewayAuthException)?.errorCode ?: (e as? FirebaseAuthException)?.errorCode
      val msg = if (code in setOf("ERROR_WRONG_PASSWORD", "ERROR_INVALID_CREDENTIAL")) {
        "The confirmation password does not match your account password."
      } else {
        mapAuthError(e)
      }
      Result.failure(IllegalStateException(msg))
    }
  }

  private val APP_PACKAGE = "com.gullzubair.sarim"

  /**
   * Sends the reset email. The link is built so that tapping it opens this app (Android App Link on the
   * project's Firebase Hosting domain) instead of the browser; if the project is not set up for in-app links
   * the plain reset email is sent so the reset still works.
   */
  override suspend fun sendPasswordReset(email: String): Result<Unit> {
    if (!isFirebaseConfigured) {
      return Result.failure(IllegalStateException("Firebase is not configured. Password reset requires cloud auth."))
    }
    val address = email.trim()
    return try {
      val settings = if (customGateway == null) resetActionCodeSettings() else null
      gateway.sendPasswordReset(address, settings)
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(IllegalStateException(mapAuthError(e)))
    }
  }

  private fun resetActionCodeSettings(): ActionCodeSettings? {
    val projectId = gateway.projectId?.takeIf { it.isNotBlank() } ?: return null
    val domain = "$projectId.firebaseapp.com"
    return runCatching {
      ActionCodeSettings.newBuilder()
        .setUrl("https://$domain")
        .setHandleCodeInApp(true)
        .setAndroidPackageName(APP_PACKAGE, true, null)
        .setLinkDomain(domain)
        .build()
    }.getOrNull()
  }

  /** Checks the `oobCode` from a reset link and returns the account email it belongs to. */
  override suspend fun verifyPasswordResetCode(code: String): Result<String> {
    if (!isFirebaseConfigured) return Result.failure(IllegalStateException("Firebase is not configured."))
    return try {
      Result.success(gateway.verifyPasswordResetCode(code))
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(IllegalStateException(mapAuthError(e)))
    }
  }

  /** Sets the new password for the account the `oobCode` belongs to. */
  override suspend fun confirmPasswordReset(code: String, newPassword: String): Result<Unit> {
    if (!isFirebaseConfigured) return Result.failure(IllegalStateException("Firebase is not configured."))
    return try {
      gateway.confirmPasswordReset(code, newPassword)
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(IllegalStateException(mapAuthError(e)))
    }
  }

  private fun mapAuthError(e: Exception): String {
    val code = (e as? GatewayAuthException)?.errorCode ?: (e as? FirebaseAuthException)?.errorCode
    return when (code) {
      "ERROR_INVALID_EMAIL" -> "Please enter a valid email address."
      "ERROR_WRONG_PASSWORD", "ERROR_INVALID_CREDENTIAL" -> "Incorrect email or password. If you usually sign in with Google, enter your email and password above, then tap Continue with Google once to link them. After that both methods work."
      "ERROR_USER_NOT_FOUND" -> "No password sign-in found for that email. Enter your email and password, then tap Continue with Google once to link them, or contact the administrator."
      "ERROR_EMAIL_ALREADY_IN_USE" -> "An account already exists with this email. Sign in to link your methods."
      "ERROR_WEAK_PASSWORD" -> "Password must be at least 6 characters."
      "ERROR_USER_DISABLED" -> "This dealer account has been disabled."
      "ERROR_OPERATION_NOT_ALLOWED" -> "Email/Password sign-in is disabled in Firebase Console for this project. Use Continue with Google."
      "ERROR_TOO_MANY_REQUESTS" -> "Too many attempts. Please wait a moment and try again."
      "ERROR_EXPIRED_ACTION_CODE" -> "This password reset link has expired. Request a new reset email."
      "ERROR_INVALID_ACTION_CODE" -> "This password reset link is invalid or was already used. Request a new reset email."
      else -> e.localizedMessage ?: e.message ?: "Authentication failed."
    }
  }

  // =====================================================================
  // App Accounts Management (Secondary FirebaseApp _adminCreate + /users + settings/accounts)
  // =====================================================================

  private fun getOrCreateSecondaryAuth(): FirebaseAuth {
    val ctx = appContext
      ?: throw IllegalStateException("Application context required to manage accounts.")
    val existing = FirebaseApp.getApps(ctx).firstOrNull { it.name == "_adminCreate" }
    val secondaryApp = existing ?: run {
      val opts = FirebaseOptions.fromResource(ctx) ?: FirebaseApp.getInstance().options
      FirebaseApp.initializeApp(ctx, opts, "_adminCreate")
    }
    return FirebaseAuth.getInstance(secondaryApp)
  }

  private suspend fun readAccountsIndex(wsUid: String): MutableList<Map<String, Any?>> {
    return try {
      val snap = gateway.getDocument("users/$wsUid/${SarimFirestoreSchema.COL_SETTINGS}/accounts")
      val raw = if (snap.exists) snap.data["accounts"] as? List<*> else null
      if (raw == null) return mutableListOf()
      raw.mapNotNull { item ->
        @Suppress("UNCHECKED_CAST")
        (item as? Map<String, Any?>)?.toMap()
      }.toMutableList()
    } catch (_: Exception) {
      mutableListOf()
    }
  }

  private suspend fun writeAccountsIndex(wsUid: String, entries: List<Map<String, Any?>>) {
    gateway.commitBatch(
      listOf(
        GatewayBatchOp.Set(
          path = "users/$wsUid/${SarimFirestoreSchema.COL_SETTINGS}/accounts",
          data = mapOf(
            "accounts" to entries,
            "updatedAt" to System.currentTimeMillis(),
          ),
          merge = true,
        )
      )
    )
  }

  private suspend fun patchAccountsIndex(wsUid: String, uid: String, entry: Map<String, Any?>?) {
    val list = readAccountsIndex(wsUid).filter { it["uid"]?.toString() != uid }.toMutableList()
    if (entry != null) list.add(entry)
    writeAccountsIndex(wsUid, list)
  }

  override suspend fun loadWorkspaceAccounts(wsUid: String): Result<List<AppAccountEntity>> {
    if (!isFirebaseConfigured) {
      return Result.failure(IllegalStateException("Firebase is not configured."))
    }
    return try {
      val selfUid = requireUserId()
      val ownerSnap = runCatching { gateway.getDocument("users/$wsUid") }.getOrNull()
      val meSnap = runCatching { gateway.getDocument("users/$selfUid") }.getOrNull()
      val indexed = readAccountsIndex(wsUid)
      val ownedDocs = runCatching {
        gateway.queryCollectionEquals("users", "ownerUid", wsUid)
      }.getOrNull()

      val byUid = linkedMapOf<String, AppAccountEntity>()
      indexed.forEach { a ->
        val u = a["uid"]?.toString()?.trim().orEmpty()
        if (u.isNotBlank()) {
          byUid[u] = SarimFirestorePullMappers.mapToAppAccount(u, a).copy(approved = a["approved"] != false)
        }
      }
      val live = hashSetOf<String>()
      fun takeSnap(docSnap: GatewayDocSnapshot?) {
        if (docSnap != null && docSnap.exists) {
          byUid[docSnap.id] = SarimFirestorePullMappers.mapToAppAccount(docSnap.id, docSnap.data)
          live.add(docSnap.id)
        }
      }
      takeSnap(ownerSnap)
      takeSnap(meSnap)
      ownedDocs?.forEach { (id, d) ->
        byUid[id] = SarimFirestorePullMappers.mapToAppAccount(id, d)
        live.add(id)
      }

      val staleUids = byUid.keys.filter { it !in live }
      staleUids.forEach { staleUid ->
        val snap = runCatching { gateway.getDocument("users/$staleUid") }.getOrNull()
        if (snap != null) {
          if (snap.exists) {
            byUid[staleUid] = SarimFirestorePullMappers.mapToAppAccount(staleUid, snap.data)
          } else {
            byUid.remove(staleUid)
          }
        }
      }
      val sorted = byUid.values.sortedBy { it.email.lowercase() }
      Result.success(sorted)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.LIST, "users/$wsUid/settings/accounts")
      Result.failure(e)
    }
  }

  /**
   * Step 1 of App Account creation/adoption matching `_adminAddAccountRaw()` in `app-accounts.screen.html`.
   */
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

    val (uid, adopted) = try {
      gateway.createOrAdoptSecondaryAccount(cleanEmail, password)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      val code = (e as? GatewayAuthException)?.errorCode
      if (code == "ERROR_EMAIL_COLLISION_WRONG_PASSWORD") {
        return Result.success(
          AdminAccountPrepareResult.Blocked(
            title = "Email Already Registered",
            message = "This email already has a login, and the password you entered does not match it. Enter that login's current password to add it to your workspace.",
          )
        )
      }
      return Result.success(
        AdminAccountPrepareResult.Blocked(
          title = "Could Not Create Login",
          message = mapAuthError(e),
        )
      )
    }

    if (adopted) {
      val existing = runCatching {
        gateway.getDocument("users/$uid").let { if (it.exists) it.data else null }
      }.getOrNull()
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

  /**
   * Step 2 of App Account creation/adoption: writes `/users/{uid}` and `/users/{wsUid}/settings/accounts`.
   */
  override suspend fun finalizeAdminAccount(
    uid: String,
    email: String,
    name: String,
    roles: List<String>,
    wsUid: String,
  ): Result<AppAccountEntity> {
    if (!isFirebaseConfigured) {
      return Result.failure(IllegalStateException("Firebase is not configured."))
    }
    val cleanEmail = email.trim().lowercase()
    val cleanName = name.trim()
    val cleanRoles = RolesHelper.cleanRoles(roles)
    val actorEmail = currentSyncUser()?.email ?: ""
    val now = System.currentTimeMillis()
    return try {
      val userDoc = linkedMapOf<String, Any?>(
        "email" to cleanEmail,
        "displayName" to cleanName,
        "roles" to cleanRoles,
        "approved" to true,
        "createdBy" to actorEmail,
        "role" to GatewayDeleteField,
        "updatedAt" to now,
        "createdAt" to now,
      )
      if (uid != wsUid) {
        userDoc["ownerUid"] = wsUid
      }
      gateway.commitBatch(listOf(GatewayBatchOp.Set("users/$uid", userDoc, merge = true)))

      val indexEntry = linkedMapOf<String, Any?>(
        "uid" to uid,
        "email" to cleanEmail,
        "name" to cleanName,
        "roles" to cleanRoles,
        "approved" to true,
        "createdAt" to now,
        "createdBy" to actorEmail,
      )
      if (uid != wsUid) {
        indexEntry["ownerUid"] = wsUid
      }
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
      handleFirestoreError(e, OperationType.WRITE, "users/$uid")
      Result.failure(e)
    }
  }

  override suspend fun adminUpdateAccountRoles(
    targetAcct: AppAccountEntity,
    nextRoles: List<String>,
    wsUid: String,
  ): Result<Unit> {
    if (!isFirebaseConfigured) {
      return Result.failure(IllegalStateException("Firebase is not configured."))
    }
    val cleanRoles = RolesHelper.cleanRoles(nextRoles)
    val targetUid = targetAcct.uid.ifBlank { targetAcct.id }
    return try {
      gateway.commitBatch(
        listOf(
          GatewayBatchOp.Set(
            path = "users/$targetUid",
            data = mapOf(
              "roles" to cleanRoles,
              "role" to GatewayDeleteField,
            ),
            merge = true,
          )
        )
      )

      val indexEntry = linkedMapOf<String, Any?>(
        "uid" to targetUid,
        "email" to targetAcct.email.lowercase(),
        "name" to targetAcct.name,
        "roles" to cleanRoles,
        "approved" to targetAcct.approved,
        "createdAt" to targetAcct.createdAt,
      )
      if (targetUid != wsUid && targetAcct.ownerUid.isNotBlank()) {
        indexEntry["ownerUid"] = targetAcct.ownerUid
      } else if (targetUid != wsUid) {
        indexEntry["ownerUid"] = wsUid
      }
      patchAccountsIndex(wsUid, targetUid, indexEntry)
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, "users/$targetUid")
      Result.failure(e)
    }
  }

  override suspend fun adminToggleAccountApproval(
    targetAcct: AppAccountEntity,
    newApproved: Boolean,
    wsUid: String,
  ): Result<Unit> {
    if (!isFirebaseConfigured) {
      return Result.failure(IllegalStateException("Firebase is not configured."))
    }
    val targetUid = targetAcct.uid.ifBlank { targetAcct.id }
    val actorEmail = currentSyncUser()?.email ?: ""
    return try {
      val update = linkedMapOf<String, Any?>("approved" to newApproved)
      if (!newApproved) {
        update["forceLogout"] = mapOf("at" to System.currentTimeMillis(), "by" to actorEmail)
      }
      gateway.commitBatch(listOf(GatewayBatchOp.Set("users/$targetUid", update, merge = true)))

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
      handleFirestoreError(e, OperationType.UPDATE, "users/$targetUid")
      Result.failure(e)
    }
  }

  override suspend fun adminRemoveAccount(
    targetAcct: AppAccountEntity,
    wsUid: String,
  ): Result<Unit> {
    if (!isFirebaseConfigured) {
      return Result.failure(IllegalStateException("Firebase is not configured."))
    }
    val targetUid = targetAcct.uid.ifBlank { targetAcct.id }
    val actorEmail = currentSyncUser()?.email ?: ""
    val now = System.currentTimeMillis()
    return try {
      gateway.commitBatch(
        listOf(
          GatewayBatchOp.Set(
            path = "users/$targetUid",
            data = mapOf(
              "approved" to false,
              "removedAt" to now,
              "removedBy" to actorEmail,
              "forceLogout" to mapOf("at" to now, "by" to actorEmail),
            ),
            merge = true,
          )
        )
      )
      gateway.commitBatch(listOf(GatewayBatchOp.Delete("users/$targetUid")))
      patchAccountsIndex(wsUid, targetUid, null)
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.DELETE, "users/$targetUid")
      Result.failure(e)
    }
  }

  // =====================================================================
  // Sync Ping & Collection Push / Pull / Pending / Approvals
  // =====================================================================

  override suspend fun emitSyncUpdate(collections: Collection<String>) {
    if (!isFirebaseConfigured || currentSyncUser() == null || collections.isEmpty()) return
    val distinctCols = collections.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    if (distinctCols.isEmpty()) return
    val now = System.currentTimeMillis()
    if (now - lastEmitPingAt <= 200L && distinctCols == lastEmitPingCols) return
    lastEmitPingAt = now
    lastEmitPingCols = distinctCols
    try {
      val rootUid = resolveWorkspaceRootUid()
      gateway.commitBatch(
        listOf(
          GatewayBatchOp.Set(
            path = "users/$rootUid",
            data = mapOf(
              "lastWrite" to mapOf(
                "ts" to GatewayServerTimestamp,
                "collections" to distinctCols.toList(),
              )
            ),
            merge = true,
          )
        )
      )
    } catch (_: Exception) {
      // Ping failures are non-fatal
    }
  }

  private val pushScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  /** Admin devices only : store this device's FCM token for the workspace. */
  override suspend fun registerPushToken(): Result<Unit> {
    val ctx = appContext ?: return Result.failure(IllegalStateException("No context"))
    return try {
      val user = _auth?.currentUser ?: return Result.failure(IllegalStateException("Not signed in"))
      val rootUid = resolveWorkspaceRootUid()
      val token = FirebaseMessaging.getInstance().token.await()
      val docId = SarimPush.pushDocId(user.uid, SarimPush.deviceId(ctx))
      db.collection("users").document(rootUid).collection(SarimPush.COL_FCM_TOKENS).document(docId)
        .set(SarimPush.tokenDocMap(user.uid, token)).await()
      SarimPush.rememberTokenRoot(ctx, rootUid)
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w("Push", "Could not register push token: ${e.message}")
      Result.failure(e)
    }
  }

  /** Call before signing out so a signed-out device stops getting alerts. */
  override suspend fun removePushToken() {
    val ctx = appContext ?: return
    val root = SarimPush.tokenRoot(ctx) ?: return
    val uid = _auth?.currentUser?.uid
    if (uid != null) {
      runCatching {
        db.collection("users").document(root).collection(SarimPush.COL_FCM_TOKENS)
          .document(SarimPush.pushDocId(uid, SarimPush.deviceId(ctx))).delete().await()
      }
    }
    SarimPush.rememberTokenRoot(ctx, null)
    runCatching { FirebaseMessaging.getInstance().deleteToken().await() }
  }

  private fun notifyAdminsInBackground(pendingId: String) {
    if (customGateway != null) {
      customGateway.notifyAdminsInBackground(pendingId)
      return
    }
    pushScope.launch {
      runCatching {
        SarimPush.notifyAdmins({ gateway.getCurrentUserIdToken() }, pendingId)
      }
    }
  }

  private fun sanitizeForFirestore(v: Any?): Any? = when (v) {
    is Double -> if (v.isNaN() || v.isInfinite()) 0.0 else v
    is Float -> if (v.isNaN() || v.isInfinite()) 0.0 else v.toDouble()
    is Map<*, *> -> v.entries.associate { it.key.toString() to sanitizeForFirestore(it.value) }
    is Collection<*> -> v.map { sanitizeForFirestore(it) }
    else -> v
  }

  /**
   * Year close / restore: delete [deleteIds] and write [writes] in
   * batches of 400. Documents are written exactly as given, so flags such as `isMerged` survive.
   */
  override suspend fun commitCollectionChanges(
    collection: String,
    deleteIds: List<String>,
    writes: List<Map<String, Any?>>,
  ): Result<Int> {
    var path = "users/${currentSyncUser()?.uid ?: "unauthenticated"}/$collection"
    return try {
      val rootUid = resolveWorkspaceRootUid()
      path = "users/$rootUid/$collection"
      val colPath = "users/$rootUid/$collection"
      val ops = ArrayList<GatewayBatchOp>(deleteIds.size + writes.size)
      deleteIds.filter { it.isNotBlank() }.forEach { id ->
        ops += GatewayBatchOp.Delete("$colPath/$id")
      }
      writes.forEach { w ->
        val id = w["id"]?.toString().orEmpty()
        if (id.isNotBlank()) {
          @Suppress("UNCHECKED_CAST")
          ops += GatewayBatchOp.Set("$colPath/$id", sanitizeForFirestore(w) as Map<String, Any?>, merge = false)
        }
      }
      ops.chunked(400).forEach { chunk -> gateway.commitBatch(chunk) }
      recordQuota(writes = ops.size)
      Result.success(ops.size)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.WRITE, path)
      Result.failure(e)
    }
  }

  /** Year close hard-deletes tombstones. */
  override suspend fun purgeDeletionTombstones(): Result<Int> {
    var path = "users/${currentSyncUser()?.uid ?: "unauthenticated"}/${SarimFirestoreSchema.COL_DELETIONS}"
    return try {
      val rootUid = resolveWorkspaceRootUid()
      path = "users/$rootUid/${SarimFirestoreSchema.COL_DELETIONS}"
      val docs = gateway.listCollection(path)
      val ops = docs.map { (id, _) -> GatewayBatchOp.Delete("$path/$id") }
      ops.chunked(400).forEach { chunk -> gateway.commitBatch(chunk) }
      recordQuota(reads = docs.size.coerceAtLeast(1), writes = docs.size)
      Result.success(docs.size)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.WRITE, path)
      Result.failure(e)
    }
  }

  override suspend fun submitPendingBatch(
    items: List<PendingSubmitItem>,
    whoUid: String,
    whoName: String,
    whoEmail: String,
  ): Result<Int> {
    if (items.isEmpty()) return Result.success(0)
    var path = "users/${currentSyncUser()?.uid ?: "unauthenticated"}/pending"
    return try {
      val rootUid = resolveWorkspaceRootUid()
      path = "users/$rootUid/pending"
      val now = System.currentTimeMillis()
      val ops = items.map { item ->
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
        payload["submittedAt"] = GatewayServerTimestamp
        GatewayBatchOp.Set("users/$rootUid/${SarimFirestoreSchema.COL_PENDING}/$pid", payload, merge = false)
      }
      ops.chunked(350).forEach { chunk -> gateway.commitBatch(chunk) }
      recordQuota(writes = ops.size)
      if (ops.isNotEmpty()) notifyAdminsInBackground(SarimFirestoreSchema.pendingId(items.first().collection, items.first().docId))
      Result.success(ops.size)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.WRITE, path)
      Result.failure(e)
    }
  }

  override suspend fun commitApprovalsBatch(
    items: List<ApprovalRequestEntity>,
    deciderUid: String,
    deciderName: String,
  ): Result<Int> {
    if (items.isEmpty()) return Result.success(0)
    var path = "users/${currentSyncUser()?.uid ?: "unauthenticated"}/pending"
    return try {
      val rootUid = resolveWorkspaceRootUid()
      path = "users/$rootUid/pending"
      val decider = mapOf("uid" to deciderUid, "name" to deciderName)
      var count = 0

      // 3 writes per item -> max 130 items (~390 ops) per Firestore batch
      items.chunked(130).forEach { chunk ->
        val ops = ArrayList<GatewayBatchOp>(chunk.size * 3)
        chunk.forEach { req ->
          val col = req.targetCollection.trim()
          val docId = req.docId.trim()
          if (col.isNotBlank() && docId.isNotBlank()) {
            val targetPath = "users/$rootUid/$col/$docId"
            val delPath = "users/$rootUid/${SarimFirestoreSchema.COL_DELETIONS}/$docId"
            if (req.action == "delete") {
              ops += GatewayBatchOp.Delete(targetPath)
              ops += GatewayBatchOp.Set(
                path = delPath,
                data = mapOf(
                  "id" to docId,
                  "recordId" to docId,
                  "collection" to col,
                  "recordType" to col,
                  "deletedAt" to GatewayServerTimestamp,
                  "expiresAt" to GatewayTimestamp(System.currentTimeMillis() + SarimFirestoreSchema.TOMBSTONE_EXPIRY_MS),
                  "deleted_by" to deciderName.ifBlank { "Admin" },
                  "deletion_version" to "2.0",
                ),
                merge = true,
              )
            } else {
              val rawMap = runCatching {
                SarimFirestoreSchema.jsonObjectToMap(com.example.platform.SarimJsonObject(req.payloadJson))
              }.getOrDefault(emptyMap())
                .toGatewayMergePayload()
              rawMap["id"] = docId
              rawMap["approvedBy"] = deciderName.ifBlank { "Admin" }
              rawMap["updatedAt"] = GatewayServerTimestamp
              ops += GatewayBatchOp.Set(targetPath, rawMap, merge = true)
              ops += GatewayBatchOp.Delete(delPath)
            }
          }
          ops += GatewayBatchOp.Set(
            path = "users/$rootUid/${SarimFirestoreSchema.COL_PENDING}/${req.id}",
            data = mapOf(
              "status" to "approved",
              "decidedBy" to decider,
              "decidedAt" to GatewayServerTimestamp,
            ),
            merge = true,
          )
          count++
        }
        gateway.commitBatch(ops)
      }
      recordQuota(writes = count * 3)
      Result.success(count)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.WRITE, path)
      Result.failure(e)
    }
  }

  override suspend fun discardApprovalsBatch(
    items: List<ApprovalRequestEntity>,
    deciderUid: String,
    deciderName: String,
  ): Result<Int> {
    if (items.isEmpty()) return Result.success(0)
    var path = "users/${currentSyncUser()?.uid ?: "unauthenticated"}/pending"
    return try {
      val rootUid = resolveWorkspaceRootUid()
      path = "users/$rootUid/pending"
      val decider = mapOf("uid" to deciderUid, "name" to deciderName)
      val ops = items.map { req ->
        GatewayBatchOp.Set(
          path = "users/$rootUid/${SarimFirestoreSchema.COL_PENDING}/${req.id}",
          data = mapOf(
            "status" to "discarded",
            "decidedBy" to decider,
            "decidedAt" to GatewayServerTimestamp,
          ),
          merge = true,
        )
      }
      ops.chunked(350).forEach { chunk -> gateway.commitBatch(chunk) }
      recordQuota(writes = ops.size)
      Result.success(ops.size)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.WRITE, path)
      Result.failure(e)
    }
  }

  override suspend fun deleteOwnPendingDoc(pendingId: String) {
    val rootUid = runCatching { resolveWorkspaceRootUid() }.getOrNull() ?: return
    runCatching {
      gateway.commitBatch(listOf(GatewayBatchOp.Delete("users/$rootUid/${SarimFirestoreSchema.COL_PENDING}/$pendingId")))
    }
  }

  override suspend fun fetchSingleCloudDoc(collection: String, docId: String): Result<Map<String, Any>?> {
    var path = "users/${currentSyncUser()?.uid ?: "unauthenticated"}/$collection/$docId"
    return try {
      val rootUid = resolveWorkspaceRootUid()
      path = "users/$rootUid/$collection/$docId"
      val snap = gateway.getDocument(path)
      recordQuota(reads = 1)
      Result.success(if (snap.exists) snap.data else null)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.GET, path)
      Result.failure(e)
    }
  }

  private fun Map<String, Any?>.toGatewayMergePayload(): MutableMap<String, Any> {
    val out = linkedMapOf<String, Any>()
    for ((k, v) in this) {
      out[k] = v ?: GatewayDeleteField
    }
    return out
  }

  override suspend fun pushCollectionBatch(
    collectionName: String,
    docs: List<Pair<String, Map<String, Any?>>>,
  ): Result<Int> {
    if (docs.isEmpty()) return Result.success(0)
    var path = "users/${currentSyncUser()?.uid ?: "unauthenticated"}/$collectionName"
    return try {
      val rootUid = resolveWorkspaceRootUid()
      path = "users/$rootUid/$collectionName"
      val ops = docs.map { (docId, rawMap) ->
        val payload = rawMap.toGatewayMergePayload()
        if (!payload.containsKey("updatedAt")) {
          payload["updatedAt"] = System.currentTimeMillis()
        }
        GatewayBatchOp.Set("users/$rootUid/$collectionName/$docId", payload, merge = true)
      }
      ops.chunked(400).forEach { chunk -> gateway.commitBatch(chunk) }
      recordQuota(writes = ops.size)
      Result.success(ops.size)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.WRITE, path)
      Result.failure(e)
    }
  }

  override suspend fun pushSingletonDoc(
    collectionName: String,
    docId: String,
    data: Map<String, Any?>,
  ): Result<Unit> {
    var path = "users/${currentSyncUser()?.uid ?: "unauthenticated"}/$collectionName/$docId"
    return try {
      val rootUid = resolveWorkspaceRootUid()
      path = "users/$rootUid/$collectionName/$docId"
      val payload = data.toGatewayMergePayload()
      gateway.commitBatch(listOf(GatewayBatchOp.Set(path, payload, merge = true)))
      recordQuota(writes = 1)
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.WRITE, path)
      Result.failure(e)
    }
  }

  override suspend fun fetchSingletonDoc(
    collectionName: String,
    docId: String,
  ): Result<Map<String, Any>?> {
    var path = "users/${currentSyncUser()?.uid ?: "unauthenticated"}/$collectionName/$docId"
    return try {
      val rootUid = resolveWorkspaceRootUid()
      path = "users/$rootUid/$collectionName/$docId"
      val snap = gateway.getDocument(path)
      recordQuota(reads = 1)
      Result.success(if (snap.exists) snap.data else null)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.GET, path)
      Result.failure(e)
    }
  }

  override suspend fun fetchWorkspaceRootMeta(): Result<Map<String, Any>?> {
    var path = "users/${currentSyncUser()?.uid ?: "unauthenticated"}"
    return try {
      val rootUid = resolveWorkspaceRootUid()
      path = "users/$rootUid"
      val snap = gateway.getDocument(path)
      recordQuota(reads = 1)
      Result.success(if (snap.exists) snap.data else null)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.GET, path)
      Result.failure(e)
    }
  }

  override suspend fun fetchCollectionDocs(collectionName: String): Result<List<Pair<String, Map<String, Any>>>> {
    var path = "users/${currentSyncUser()?.uid ?: "unauthenticated"}/$collectionName"
    return try {
      val rootUid = resolveWorkspaceRootUid()
      path = "users/$rootUid/$collectionName"
      val raw = gateway.listCollection(path)
      val items = raw.filter { (_, data) -> !SarimFirestoreSchema.bool(data["_placeholder"]) }
      recordQuota(reads = raw.size.coerceAtLeast(1))
      Result.success(items)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.LIST, path)
      Result.failure(e)
    }
  }

  override suspend fun fetchCollectionDocsSince(
    collectionName: String,
    sinceEpochMs: Long,
    updatedField: String,
  ): Result<List<Pair<String, Map<String, Any>>>> {
    var path = "users/${currentSyncUser()?.uid ?: "unauthenticated"}/$collectionName"
    return try {
      val rootUid = resolveWorkspaceRootUid()
      path = "users/$rootUid/$collectionName"
      val raw = gateway.queryCollectionSince(
        collectionPath = path,
        fieldPath = updatedField,
        minValue = sinceEpochMs.coerceAtLeast(0L),
      )
      val items = raw.filter { (_, data) -> !SarimFirestoreSchema.bool(data["_placeholder"]) }
      recordQuota(reads = raw.size.coerceAtLeast(1))
      Result.success(items)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.LIST, path)
      Result.failure(e)
    }
  }

  override suspend fun fetchOwnPendingDocs(selfUid: String): Result<List<Pair<String, Map<String, Any>>>> {
    var path = "users/${currentSyncUser()?.uid ?: "unauthenticated"}/pending"
    return try {
      val rootUid = resolveWorkspaceRootUid()
      path = "users/$rootUid/pending"
      val items = gateway.queryCollectionEquals(
        collectionPath = "users/$rootUid/${SarimFirestoreSchema.COL_PENDING}",
        fieldPath = "submittedBy.uid",
        equalValue = selfUid,
      )
      recordQuota(reads = items.size.coerceAtLeast(1))
      Result.success(items)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.LIST, path)
      Result.failure(e)
    }
  }

  override suspend fun pushDeletionTombstones(tombstones: List<DeletionTombstoneEntity>): Result<Int> {
    if (tombstones.isEmpty()) return Result.success(0)
    var path = "users/${currentSyncUser()?.uid ?: "unauthenticated"}/deletions"
    return try {
      val rootUid = resolveWorkspaceRootUid()
      path = "users/$rootUid/deletions"
      val singletonCollections = setOf(
        SarimFirestoreSchema.COL_FORMULAS,
        SarimFirestoreSchema.COL_DAILY_LEDGER,
        SarimFirestoreSchema.COL_STORES,
      )
      var count = 0
      tombstones.chunked(200).forEach { chunk ->
        val ops = ArrayList<GatewayBatchOp>(chunk.size * 2)
        chunk.forEach { d ->
          val expiresMs = if (d.expiresAt > 0L) d.expiresAt else (d.deletedAt + SarimFirestoreSchema.TOMBSTONE_EXPIRY_MS)
          val payload = linkedMapOf<String, Any>(
            "id" to d.id,
            "recordId" to d.recordId,
            "collection" to d.collection,
            "recordType" to d.recordType,
            "deletedAt" to GatewayTimestamp(d.deletedAt),
            "expiresAt" to GatewayTimestamp(expiresMs),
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
            }.getOrNull()?.let { snapMap ->
              payload["snapshot"] = snapMap
            }
          }
          ops += GatewayBatchOp.Set("users/$rootUid/${SarimFirestoreSchema.COL_DELETIONS}/${d.id}", payload, merge = true)
          if (d.collection.isNotBlank() && d.collection != "unknown" && d.collection !in singletonCollections) {
            ops += GatewayBatchOp.Delete("users/$rootUid/${d.collection}/${d.recordId}")
          }
          count++
        }
        gateway.commitBatch(ops)
      }
      recordQuota(writes = count * 2)
      Result.success(count)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.DELETE, path)
      Result.failure(e)
    }
  }

  /**
   * Drains the outbox, with gated-session routing into `/pending`.
   */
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
    val selfUser = currentSyncUser()
    if (isGated) {
      if (!SarimFirestoreSchema.isGatedCollection(op.collection)) {
        // Non-admins cannot write to admin-only singletons (stores/formulas/daily_ledger/settings/deletions).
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

    val docPath = "users/$rootUid/${op.collection}/${op.docId}"
    return try {
      val batchOp = when (op.action) {
        "delete" -> GatewayBatchOp.Delete(docPath)
        else -> {
          val opPayload = op.payload
          val rawMap = if (!opPayload.isNullOrBlank()) {
            SarimFirestoreSchema.jsonObjectToMap(com.example.platform.SarimJsonObject(opPayload)).toGatewayMergePayload()
          } else {
            mutableMapOf()
          }
          if (!rawMap.containsKey("updatedAt")) {
            rawMap["updatedAt"] = System.currentTimeMillis()
          }
          GatewayBatchOp.Set(docPath, rawMap, merge = true)
        }
      }
      gateway.commitBatch(listOf(batchOp))
      recordQuota(writes = 1)
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.WRITE, docPath)
      Result.failure(e)
    }
  }

  override suspend fun fetchLiveDatabaseDiagnostics(wsUid: String): Result<LiveFirestoreDiagnostics> {
    if (!isFirebaseConfigured || currentSyncUser() == null || wsUid.isBlank()) {
      return Result.failure(IllegalStateException("Not authenticated"))
    }
    return try {
      val colCounts = linkedMapOf<String, Int>()
      val cols = SarimFirestoreSchema.RECORD_COLLECTIONS + listOf(SarimFirestoreSchema.COL_DELETIONS, SarimFirestoreSchema.COL_PHOTOS)
      var totalReads = 0
      cols.forEach { colName ->
        val raw = runCatching { gateway.listCollection("users/$wsUid/$colName") }.getOrNull()
        if (raw != null) {
          val count = raw.count { (_, data) -> !SarimFirestoreSchema.bool(data["_placeholder"]) }
          colCounts[colName] = count
          totalReads += raw.size.coerceAtLeast(1)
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
        val snap = runCatching { gateway.getDocument("users/$wsUid/$p") }.getOrNull()
        totalReads += 1
        if (snap != null && snap.exists) {
          val data = snap.data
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
      recordQuota(reads = totalReads)
      Result.success(
        LiveFirestoreDiagnostics(
          collectionCounts = colCounts,
          configDocs = cfgStates,
        )
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  // =====================================================================
  // Realtime Snapshot Listeners Coordinator
  // =====================================================================

  override fun stopRealtimeListeners() {
    synchronized(listenerLock) {
      activeListeners.forEach { reg -> runCatching { reg.invoke() } }
      activeListeners.clear()
    }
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

    val regs = mutableListOf<() -> Unit>()
    val sharedRoot = selfUid == wsUid

    fun handlePing(data: Map<String, Any?>, hasPendingWrites: Boolean, fromCache: Boolean) {
      if (hasPendingWrites || fromCache) return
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

    // 1. Self doc watch (account removal, suspension, forceLogout, live role updates)
    regs += gateway.listenDocument("users/$selfUid") { snap, err ->
      if (err != null) {
        Log.w("SarimSync", "self listener error: ${err.message}")
        return@listenDocument
      }
      if (snap == null) return@listenDocument
      if (!snap.exists) {
        if (!snap.isFromCache && callbacks.isCurrentlyOnline()) {
          callbacks.onForceSignOut("Your account has been removed. Signing out…")
        }
        return@listenDocument
      }
      val data = snap.data
      val fl = data["forceLogout"] as? Map<*, *>
      val forceAt = fl?.get("at")?.let { SarimFirestoreSchema.parseEpoch(it) } ?: 0L
      val sessionStart = callbacks.getSessionStartMillis()
      if (forceAt > 0L && sessionStart > 0L && forceAt > sessionStart) {
        callbacks.onForceSignOut("Your account access has been revoked. Signing out…")
        return@listenDocument
      }
      if (data["approved"] == false) {
        callbacks.onForceSignOut("Your account has been suspended. Signing out…")
        return@listenDocument
      }
      if (!snap.isFromCache) {
        val updated = RolesHelper.accountInfoFromDoc(
          data = data,
          uid = selfUid,
          email = selfEmail,
        )
        callbacks.onSessionDocChanged(updated)
      }
      if (sharedRoot) {
        handlePing(data, snap.hasPendingWrites, snap.isFromCache)
      }
    }

    // 2. Workspace root ping watch when member != owner
    if (!sharedRoot) {
      regs += gateway.listenDocument("users/$wsUid") { snap, err ->
        if (err != null || snap == null || !snap.exists) return@listenDocument
        handlePing(snap.data, snap.hasPendingWrites, snap.isFromCache)
      }
    }

    // 3. Pending / Approvals listener
    if (isGated) {
      regs += gateway.listenCollection(
        collectionPath = "users/$wsUid/${SarimFirestoreSchema.COL_PENDING}",
        whereField = "submittedBy.uid",
        whereValue = selfUid,
      ) { snap, err ->
        if (err != null || snap == null || snap.isFromCache) return@listenCollection
        snap.changes.forEach { ch ->
          if (!ch.removed) {
            SarimFirestorePullMappers.mapToApproval(ch.id, ch.data)?.let { mapped ->
              if (mapped.status == "APPROVED" || mapped.status == "DISCARDED") {
                callbacks.onOwnPendingResolved(mapped)
              }
            }
          }
        }
      }
    } else if (isAdmin) {
      regs += gateway.listenCollection(
        collectionPath = "users/$wsUid/${SarimFirestoreSchema.COL_PENDING}",
        whereField = "status",
        whereValue = "pending",
      ) { snap, err ->
        if (err != null || snap == null || snap.isFromCache) return@listenCollection
        val list = snap.docs.mapNotNull { (id, data) ->
          SarimFirestorePullMappers.mapToApproval(id, data)
        }.sortedBy { it.createdAt }
        callbacks.onAdminPendingSnapshot(list)
      }
    }

    // 4. Settings, Team & YearCloseSignal
    regs += gateway.listenDocument("users/$wsUid/${SarimFirestoreSchema.COL_SETTINGS}/config") { doc, err ->
      if (err != null || doc == null || !doc.exists || doc.hasPendingWrites || doc.isFromCache) return@listenDocument
      callbacks.onSettingsConfigDoc(doc.data)
    }

    regs += gateway.listenDocument("users/$wsUid/${SarimFirestoreSchema.COL_SETTINGS}/team") { doc, err ->
      if (err != null || doc == null || !doc.exists || doc.hasPendingWrites || doc.isFromCache) return@listenDocument
      callbacks.onTeamDoc(doc.data)
    }

    regs += gateway.listenDocument("users/$wsUid/${SarimFirestoreSchema.COL_SETTINGS}/yearCloseSignal") { doc, err ->
      if (err != null || doc == null || !doc.exists || doc.hasPendingWrites || doc.isFromCache) return@listenDocument
      callbacks.onYearCloseSignal(doc.data)
    }

    // 5. Singleton collections: stores, formulas, daily_ledger, categories
    regs += gateway.listenDocument("users/$wsUid/${SarimFirestoreSchema.COL_STORES}/list") { doc, err ->
      if (err != null || doc == null || !doc.exists || doc.hasPendingWrites || doc.isFromCache) return@listenDocument
      callbacks.onStoresDoc(doc.data)
    }

    regs += gateway.listenDocument("users/$wsUid/${SarimFirestoreSchema.COL_FORMULAS}/config") { doc, err ->
      if (err != null || doc == null || !doc.exists || doc.hasPendingWrites || doc.isFromCache) return@listenDocument
      callbacks.onFormulasDoc(doc.data)
    }

    regs += gateway.listenDocument("users/$wsUid/${SarimFirestoreSchema.COL_DAILY_LEDGER}/entries") { doc, err ->
      if (err != null || doc == null || !doc.exists || doc.hasPendingWrites || doc.isFromCache) return@listenDocument
      callbacks.onDailyLedgerDoc(doc.data)
    }

    listOf(
      SarimFirestoreSchema.COL_CATEGORIES,
      SarimFirestoreSchema.COL_FIELD_EXP_CATS,
      SarimFirestoreSchema.COL_COMM_CATS,
    ).forEach { catCol ->
      regs += gateway.listenDocument("users/$wsUid/$catCol/list") { doc, err ->
        if (err != null || doc == null || !doc.exists || doc.hasPendingWrites || doc.isFromCache) return@listenDocument
        callbacks.onCategoryDoc(catCol, doc.data)
      }
    }

    // 6. Deletions & Photos
    regs += gateway.listenCollection("users/$wsUid/${SarimFirestoreSchema.COL_DELETIONS}") { snap, err ->
      if (err != null || snap == null || snap.hasPendingWrites || snap.isFromCache) return@listenCollection
      val upserts = mutableListOf<Pair<String, Map<String, Any>>>()
      val removedIds = mutableListOf<String>()
      snap.changes.forEach { ch ->
        if (ch.removed) {
          removedIds += ch.id
        } else if (!SarimFirestoreSchema.bool(ch.data["_placeholder"])) {
          upserts += ch.id to ch.data
        }
      }
      if (upserts.isNotEmpty() || removedIds.isNotEmpty()) {
        callbacks.onDeletionsSnapshot(upserts, removedIds)
      }
    }

    regs += gateway.listenCollection("users/$wsUid/${SarimFirestoreSchema.COL_PHOTOS}") { snap, err ->
      if (err != null || snap == null || snap.hasPendingWrites || snap.isFromCache) return@listenCollection
      val upserts = snap.changes.mapNotNull { ch ->
        if (ch.removed) null else ch.id to ch.data
      }
      if (upserts.isNotEmpty()) {
        callbacks.onPhotosSnapshot(upserts)
      }
    }

    // 7. Record Collections incremental snapshots (full doc list only on initial attach, then doc deltas only)
    val initializedCols = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    SarimFirestoreSchema.RECORD_COLLECTIONS.forEach { col ->
      regs += gateway.listenCollection("users/$wsUid/$col") { snap, err ->
        if (err != null || snap == null || snap.hasPendingWrites || snap.isFromCache) return@listenCollection
        val isInitial = initializedCols.add(col)
        if (isInitial) {
          val docs = snap.docs.filter { (_, data) -> !SarimFirestoreSchema.bool(data["_placeholder"]) }
          val removed = snap.changes.filter { it.removed }.map { it.id }
          if (docs.isNotEmpty() || removed.isNotEmpty()) {
            callbacks.onRecordCollectionSnapshot(col, docs, removed)
          }
        } else {
          val upserts = mutableListOf<Pair<String, Map<String, Any>>>()
          val removed = mutableListOf<String>()
          snap.changes.forEach { ch ->
            if (ch.removed) {
              removed += ch.id
            } else if (!SarimFirestoreSchema.bool(ch.data["_placeholder"])) {
              upserts += ch.id to ch.data
            }
          }
          if (upserts.isNotEmpty() || removed.isNotEmpty()) {
            callbacks.onRecordCollectionSnapshot(col, upserts, removed)
          }
        }
      }
    }

    synchronized(listenerLock) {
      activeListeners.addAll(regs)
    }
  }
}
