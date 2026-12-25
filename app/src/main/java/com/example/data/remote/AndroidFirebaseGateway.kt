package com.example.data.remote

import android.content.Context
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseOptions
import com.google.firebase.Timestamp
import com.google.firebase.auth.ActionCodeSettings
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthRecentLoginRequiredException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import java.util.Date
import com.example.data.remote.sync.SyncUser

internal data class GatewayAuthUser(
  override val uid: String,
  override val displayName: String?,
  override val email: String?,
  val providerIds: List<String> = listOf("password"),
) : SyncUser

internal class GatewayAuthException(
  val errorCode: String?,
  override val message: String,
  cause: Throwable? = null,
) : RuntimeException(message, cause)

internal class GatewayNetworkException(
  override val message: String,
  cause: Throwable? = null,
) : RuntimeException(message, cause)

internal class GatewayRecentLoginRequiredException(
  override val message: String = "Recent login required",
  cause: Throwable? = null,
) : RuntimeException(message, cause)

internal class GatewayFirestoreException(
  val isPermissionDenied: Boolean,
  override val message: String,
  cause: Throwable? = null,
) : RuntimeException(message, cause)

internal data object GatewayDeleteField
internal data object GatewayServerTimestamp
internal data class GatewayTimestamp(val epochMillis: Long)

internal data class GatewayDocSnapshot(
  val id: String,
  val exists: Boolean,
  val data: Map<String, Any>,
  val isFromCache: Boolean = false,
  val hasPendingWrites: Boolean = false,
)

internal data class GatewayDocChange(
  val id: String,
  val data: Map<String, Any>,
  val removed: Boolean,
)

internal data class GatewayCollectionSnapshot(
  val docs: List<Pair<String, Map<String, Any>>>,
  val changes: List<GatewayDocChange>,
  val isFromCache: Boolean = false,
  val hasPendingWrites: Boolean = false,
)

internal sealed interface GatewayBatchOp {
  data class Set(val path: String, val data: Map<String, Any?>, val merge: Boolean) : GatewayBatchOp
  data class Delete(val path: String) : GatewayBatchOp
}

internal interface AndroidFirebaseGateway {
  val isConfigured: Boolean
  val projectId: String?

  fun currentGatewayUser(): GatewayAuthUser?
  suspend fun signInWithEmailPassword(email: String, password: String): GatewayAuthUser
  fun signOut()
  suspend fun reauthenticateCurrentUser(email: String, password: String)
  suspend fun updateCurrentUserPassword(newPassword: String)
  suspend fun linkCurrentUserPassword(email: String, password: String)
  suspend fun reloadCurrentUserProviders(): List<String>
  suspend fun getCurrentUserIdToken(): String?

  suspend fun createOrAdoptSecondaryAccount(
    email: String,
    password: String,
  ): Pair<String, Boolean> // (uid, adopted)

  suspend fun updateSecondaryAccountPassword(
    email: String,
    currentPassword: String,
    newPassword: String,
    expectedUid: String?,
  ): GatewayAuthUser

  suspend fun sendPasswordReset(email: String, settings: ActionCodeSettings?)
  suspend fun verifyPasswordResetCode(code: String): String
  suspend fun confirmPasswordReset(code: String, newPassword: String)

  suspend fun getDocument(path: String): GatewayDocSnapshot
  suspend fun listCollection(collectionPath: String): List<Pair<String, Map<String, Any>>>
  suspend fun queryCollectionEquals(
    collectionPath: String,
    fieldPath: String,
    equalValue: String,
  ): List<Pair<String, Map<String, Any>>>
  suspend fun queryCollectionSince(
    collectionPath: String,
    fieldPath: String,
    minValue: Long,
  ): List<Pair<String, Map<String, Any>>>

  suspend fun commitBatch(ops: List<GatewayBatchOp>)
  fun notifyAdminsInBackground(pendingId: String)

  fun listenDocument(
    path: String,
    onEvent: (GatewayDocSnapshot?, Throwable?) -> Unit,
  ): () -> Unit

  fun listenCollection(
    collectionPath: String,
    whereField: String? = null,
    whereValue: String? = null,
    onEvent: (GatewayCollectionSnapshot?, Throwable?) -> Unit,
  ): () -> Unit
}

internal class RealAndroidFirebaseGateway(
  private val appContext: Context?,
  private val dbProvider: () -> FirebaseFirestore,
  private val authProvider: () -> FirebaseAuth,
  private val isConfiguredProvider: () -> Boolean,
  private val rawDbProvider: () -> FirebaseFirestore?,
  private val rawAuthProvider: () -> FirebaseAuth?,
) : AndroidFirebaseGateway {

  override val isConfigured: Boolean
    get() = isConfiguredProvider()

  override val projectId: String?
    get() = runCatching { rawAuthProvider()?.app?.options?.projectId }.getOrNull()

  private fun FirebaseUser.toGatewayUser(): GatewayAuthUser = GatewayAuthUser(
    uid = uid,
    displayName = displayName,
    email = email,
    providerIds = providerData.mapNotNull { it.providerId.takeIf { pid -> pid.isNotBlank() && pid != "firebase" } },
  )

  private fun translateAuthError(e: Exception): Exception = when (e) {
    is CancellationException -> e
    is FirebaseAuthRecentLoginRequiredException -> GatewayRecentLoginRequiredException(e.localizedMessage ?: "Recent login required", e)
    is FirebaseAuthException -> GatewayAuthException(e.errorCode, e.localizedMessage ?: e.message ?: "Authentication failed", e)
    is FirebaseNetworkException -> GatewayNetworkException(e.localizedMessage ?: "Network error", e)
    else -> e
  }

  private fun translateFirestoreError(e: Exception): Exception = when (e) {
    is CancellationException -> e
    is FirebaseFirestoreException -> GatewayFirestoreException(
      isPermissionDenied = e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED,
      message = e.localizedMessage ?: e.message ?: "Firestore error",
      cause = e,
    )
    else -> e
  }

  override fun currentGatewayUser(): GatewayAuthUser? = rawAuthProvider()?.currentUser?.toGatewayUser()

  override suspend fun signInWithEmailPassword(email: String, password: String): GatewayAuthUser {
    try {
      val res = authProvider().signInWithEmailAndPassword(email, password).await()
      val user = res.user ?: throw IllegalStateException("Sign-in did not return a user account.")
      return user.toGatewayUser()
    } catch (e: Exception) {
      throw translateAuthError(e)
    }
  }

  override fun signOut() {
    runCatching { rawAuthProvider()?.signOut() }
  }

  override suspend fun reauthenticateCurrentUser(email: String, password: String) {
    val user = authProvider().currentUser ?: throw IllegalStateException("Not signed in.")
    try {
      user.reauthenticate(EmailAuthProvider.getCredential(email, password)).await()
    } catch (e: Exception) {
      throw translateAuthError(e)
    }
  }

  override suspend fun updateCurrentUserPassword(newPassword: String) {
    val user = authProvider().currentUser ?: throw IllegalStateException("Not signed in.")
    try {
      user.updatePassword(newPassword).await()
    } catch (e: Exception) {
      throw translateAuthError(e)
    }
  }

  override suspend fun linkCurrentUserPassword(email: String, password: String) {
    val user = authProvider().currentUser ?: throw IllegalStateException("Not signed in.")
    try {
      user.linkWithCredential(EmailAuthProvider.getCredential(email, password)).await()
    } catch (e: Exception) {
      throw translateAuthError(e)
    }
  }

  override suspend fun reloadCurrentUserProviders(): List<String> {
    val user = rawAuthProvider()?.currentUser ?: return emptyList()
    runCatching { user.reload().await() }
    return user.providerData.mapNotNull { it.providerId.takeIf { pid -> pid.isNotBlank() && pid != "firebase" } }
  }

  override suspend fun getCurrentUserIdToken(): String? =
    rawAuthProvider()?.currentUser?.getIdToken(false)?.await()?.token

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

  override suspend fun createOrAdoptSecondaryAccount(email: String, password: String): Pair<String, Boolean> {
    val secondaryAuth = getOrCreateSecondaryAuth()
    try {
      try {
        val cred = secondaryAuth.createUserWithEmailAndPassword(email, password).await()
        val uid = cred.user?.uid ?: throw IllegalStateException("Account creation failed to return UID.")
        return uid to false
      } catch (_: com.google.firebase.auth.FirebaseAuthUserCollisionException) {
        try {
          val cred = secondaryAuth.signInWithEmailAndPassword(email, password).await()
          val uid = cred.user?.uid ?: throw IllegalStateException("Sign-in did not return UID.")
          return uid to true
        } catch (signInErr: Exception) {
          throw GatewayAuthException("ERROR_EMAIL_COLLISION_WRONG_PASSWORD", signInErr.localizedMessage ?: "Wrong password", signInErr)
        }
      }
    } catch (e: Exception) {
      throw translateAuthError(e)
    } finally {
      runCatching { secondaryAuth.signOut() }
    }
  }

  override suspend fun updateSecondaryAccountPassword(
    email: String,
    currentPassword: String,
    newPassword: String,
    expectedUid: String?,
  ): GatewayAuthUser {
    val secondaryAuth = getOrCreateSecondaryAuth()
    return try {
      val cred = try {
        secondaryAuth.signInWithEmailAndPassword(email, currentPassword).await()
      } catch (e: Exception) {
        throw translateAuthError(e)
      }
      val secUser = cred.user ?: throw IllegalStateException("Account session could not be opened.")
      if (!expectedUid.isNullOrBlank() && secUser.uid != expectedUid) {
        return secUser.toGatewayUser()
      }
      secUser.updatePassword(newPassword).await()
      secUser.toGatewayUser()
    } catch (e: Exception) {
      throw translateAuthError(e)
    } finally {
      runCatching { secondaryAuth.signOut() }
    }
  }

  override suspend fun sendPasswordReset(email: String, settings: ActionCodeSettings?) {
    try {
      val a = authProvider()
      if (settings != null) {
        try {
          a.sendPasswordResetEmail(email, settings).await()
        } catch (e: CancellationException) {
          throw e
        } catch (e: FirebaseAuthException) {
          when (e.errorCode) {
            "ERROR_INVALID_CONTINUE_URI", "ERROR_UNAUTHORIZED_CONTINUE_URI", "ERROR_MISSING_CONTINUE_URI",
            "ERROR_INVALID_DYNAMIC_LINK_DOMAIN", "ERROR_INVALID_HOSTING_LINK_DOMAIN", "ERROR_MISSING_ANDROID_PKG_NAME",
            -> a.sendPasswordResetEmail(email).await()
            else -> throw e
          }
        }
      } else {
        a.sendPasswordResetEmail(email).await()
      }
    } catch (e: Exception) {
      throw translateAuthError(e)
    }
  }

  override suspend fun verifyPasswordResetCode(code: String): String {
    return try {
      authProvider().verifyPasswordResetCode(code).await()
    } catch (e: Exception) {
      throw translateAuthError(e)
    }
  }

  override suspend fun confirmPasswordReset(code: String, newPassword: String) {
    try {
      authProvider().confirmPasswordReset(code, newPassword).await()
    } catch (e: Exception) {
      throw translateAuthError(e)
    }
  }

  private fun docRefForPath(path: String) = dbProvider().document(path)
  private fun colRefForPath(path: String) = dbProvider().collection(path)

  private fun convertOutgoingValue(v: Any?): Any? = when (v) {
    GatewayDeleteField -> FieldValue.delete()
    GatewayServerTimestamp -> FieldValue.serverTimestamp()
    is GatewayTimestamp -> Timestamp(Date(v.epochMillis))
    is Double -> if (v.isNaN() || v.isInfinite()) 0.0 else v
    is Float -> if (v.isNaN() || v.isInfinite()) 0.0 else v.toDouble()
    is Map<*, *> -> v.entries.associate { it.key.toString() to convertOutgoingValue(it.value) }
    is Collection<*> -> v.map { convertOutgoingValue(it) }
    else -> v
  }

  private fun convertOutgoingMap(map: Map<String, Any?>, merge: Boolean): Map<String, Any?> {
    val out = linkedMapOf<String, Any?>()
    for ((k, v) in map) {
      if (merge && v == null) {
        out[k] = FieldValue.delete()
      } else {
        out[k] = convertOutgoingValue(v)
      }
    }
    return out
  }

  override suspend fun getDocument(path: String): GatewayDocSnapshot {
    return try {
      val snap = docRefForPath(path).get(Source.SERVER).await()
      GatewayDocSnapshot(
        id = snap.id,
        exists = snap.exists(),
        data = snap.data ?: emptyMap(),
        isFromCache = snap.metadata.isFromCache,
        hasPendingWrites = snap.metadata.hasPendingWrites(),
      )
    } catch (e: Exception) {
      throw translateFirestoreError(e)
    }
  }

  override suspend fun listCollection(collectionPath: String): List<Pair<String, Map<String, Any>>> {
    return try {
      val snap = colRefForPath(collectionPath).get(Source.SERVER).await()
      snap.documents.mapNotNull { d -> d.data?.let { d.id to it } }
    } catch (e: Exception) {
      throw translateFirestoreError(e)
    }
  }

  override suspend fun queryCollectionEquals(
    collectionPath: String,
    fieldPath: String,
    equalValue: String,
  ): List<Pair<String, Map<String, Any>>> {
    return try {
      val snap = colRefForPath(collectionPath).whereEqualTo(fieldPath, equalValue).get(Source.SERVER).await()
      snap.documents.mapNotNull { d -> d.data?.let { d.id to it } }
    } catch (e: Exception) {
      throw translateFirestoreError(e)
    }
  }

  override suspend fun queryCollectionSince(
    collectionPath: String,
    fieldPath: String,
    minValue: Long,
  ): List<Pair<String, Map<String, Any>>> {
    return try {
      val snap = colRefForPath(collectionPath).whereGreaterThanOrEqualTo(fieldPath, minValue).get(Source.SERVER).await()
      snap.documents.mapNotNull { d -> d.data?.let { d.id to it } }
    } catch (e: Exception) {
      throw translateFirestoreError(e)
    }
  }

  override suspend fun commitBatch(ops: List<GatewayBatchOp>) {
    if (ops.isEmpty()) return
    try {
      val batch = dbProvider().batch()
      ops.forEach { op ->
        when (op) {
          is GatewayBatchOp.Delete -> batch.delete(docRefForPath(op.path))
          is GatewayBatchOp.Set -> {
            val converted = convertOutgoingMap(op.data, merge = op.merge)
            val ref = docRefForPath(op.path)
            if (op.merge) batch.set(ref, converted, SetOptions.merge()) else batch.set(ref, converted)
          }
        }
      }
      batch.commit().await()
    } catch (e: Exception) {
      throw translateFirestoreError(e)
    }
  }

  override fun notifyAdminsInBackground(pendingId: String) {
    // Dispatched cleanly by FirebaseSyncManager via SarimPush when real auth is active
  }

  override fun listenDocument(
    path: String,
    onEvent: (GatewayDocSnapshot?, Throwable?) -> Unit,
  ): () -> Unit {
    val db = rawDbProvider() ?: return {}
    val reg: ListenerRegistration = db.document(path).addSnapshotListener { snap: DocumentSnapshot?, err ->
      if (err != null) {
        onEvent(null, err)
        return@addSnapshotListener
      }
      if (snap == null) return@addSnapshotListener
      onEvent(
        GatewayDocSnapshot(
          id = snap.id,
          exists = snap.exists(),
          data = snap.data ?: emptyMap(),
          isFromCache = snap.metadata.isFromCache,
          hasPendingWrites = snap.metadata.hasPendingWrites(),
        ),
        null,
      )
    }
    return { runCatching { reg.remove() } }
  }

  override fun listenCollection(
    collectionPath: String,
    whereField: String?,
    whereValue: String?,
    onEvent: (GatewayCollectionSnapshot?, Throwable?) -> Unit,
  ): () -> Unit {
    val db = rawDbProvider() ?: return {}
    val base = db.collection(collectionPath)
    val query = if (!whereField.isNullOrBlank() && whereValue != null) base.whereEqualTo(whereField, whereValue) else base
    val reg = query.addSnapshotListener { snap, err ->
      if (err != null) {
        onEvent(null, err)
        return@addSnapshotListener
      }
      if (snap == null) return@addSnapshotListener
      val docs = snap.documents.mapNotNull { d -> d.data?.let { d.id to it } }
      val changes = snap.documentChanges.map { ch ->
        GatewayDocChange(
          id = ch.document.id,
          data = ch.document.data,
          removed = ch.type == DocumentChange.Type.REMOVED,
        )
      }
      onEvent(
        GatewayCollectionSnapshot(
          docs = docs,
          changes = changes,
          isFromCache = snap.metadata.isFromCache,
          hasPendingWrites = snap.metadata.hasPendingWrites(),
        ),
        null,
      )
    }
    return { runCatching { reg.remove() } }
  }
}
