package com.example

import com.example.contract.ContractBackendHarness
import com.example.data.local.SarimDao
import com.example.data.remote.AndroidFirebaseGateway
import com.example.data.remote.sync.CloudBackend
import com.example.data.remote.FirebaseSyncManager
import com.example.data.remote.GatewayAuthException
import com.example.data.remote.GatewayAuthUser
import com.example.data.remote.GatewayBatchOp
import com.example.data.remote.GatewayCollectionSnapshot
import com.example.data.remote.GatewayDeleteField
import com.example.data.remote.GatewayDocChange
import com.example.data.remote.GatewayDocSnapshot
import com.example.data.remote.GatewayServerTimestamp
import com.example.data.remote.GatewayTimestamp
import com.google.firebase.Timestamp
import com.google.firebase.auth.ActionCodeSettings
import java.util.Date
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

internal class FakeAndroidFirebaseGateway : AndroidFirebaseGateway {
  data class AuthRecord(
    val uid: String,
    val email: String,
    var password: String,
    var displayName: String,
    var disabled: Boolean = false,
    val providerIds: MutableList<String> = mutableListOf("password"),
  )

  private val authByEmail = ConcurrentHashMap<String, AuthRecord>()
  private val authByUid = ConcurrentHashMap<String, AuthRecord>()
  private val oobCodes = ConcurrentHashMap<String, String>() // code -> email
  private val docs = ConcurrentHashMap<String, MutableMap<String, Any>>()

  private val uidSeq = AtomicInteger(100)
  private val oobSeq = AtomicInteger(1)

  @Volatile private var signedInUid: String? = null

  private data class DocSub(
    val path: String,
    val cb: (GatewayDocSnapshot?, Throwable?) -> Unit,
  )

  private data class ColSub(
    val collectionPath: String,
    val whereField: String?,
    val whereValue: String?,
    val cb: (GatewayCollectionSnapshot?, Throwable?) -> Unit,
  )

  private val docSubs = CopyOnWriteArrayList<DocSub>()
  private val colSubs = CopyOnWriteArrayList<ColSub>()

  override val isConfigured: Boolean = true
  override val projectId: String = "sarim-contract-test"

  fun seedAuthUser(
    uid: String,
    email: String,
    password: String,
    displayName: String,
    disabled: Boolean,
    providerIds: List<String>,
  ) {
    val cleanEmail = email.trim().lowercase()
    val rec = AuthRecord(
      uid = uid,
      email = cleanEmail,
      password = password,
      displayName = displayName,
      disabled = disabled,
      providerIds = providerIds.toMutableList(),
    )
    authByEmail[cleanEmail] = rec
    authByUid[uid] = rec
  }

  fun issueOobCode(email: String): String {
    val code = "oob_${oobSeq.getAndIncrement()}"
    oobCodes[code] = email.trim().lowercase()
    return code
  }

  fun forceCurrentUser(
    uid: String,
    email: String,
    displayName: String,
    providerIds: List<String>,
  ) {
    val cleanEmail = email.trim().lowercase()
    if (!authByUid.containsKey(uid)) {
      seedAuthUser(uid, cleanEmail, "", displayName, false, providerIds)
    } else {
      authByUid[uid]?.let {
        it.providerIds.clear()
        it.providerIds.addAll(providerIds)
      }
    }
    signedInUid = uid
  }

  private fun normalizeValue(v: Any?): Any? = when (v) {
    null -> null
    GatewayServerTimestamp -> Timestamp(Date())
    is GatewayTimestamp -> Timestamp(Date(v.epochMillis))
    is Date -> Timestamp(v)
    is Int -> v.toLong()
    is Map<*, *> -> v.entries.mapNotNull { (k, mv) ->
      val key = k?.toString() ?: return@mapNotNull null
      val nv = normalizeValue(mv) ?: return@mapNotNull null
      key to nv
    }.toMap(linkedMapOf())
    is Iterable<*> -> v.mapNotNull { normalizeValue(it) }
    else -> v
  }

  fun seedDoc(path: String, data: Map<String, Any?>) {
    val normalized = linkedMapOf<String, Any>()
    for ((k, v) in data) {
      val nv = normalizeValue(v)
      if (nv != null) normalized[k] = nv
    }
    docs[path] = normalized
    notifyWatchersForPath(path, normalized, removed = false)
  }

  fun readDoc(path: String): Map<String, Any?>? = docs[path]?.toMap()

  fun deleteDoc(path: String) {
    val removed = docs.remove(path) != null
    if (removed) {
      notifyWatchersForPath(path, emptyMap(), removed = true)
    }
  }

  fun listDocsMap(collectionPath: String): Map<String, Map<String, Any>> {
    val prefix = "$collectionPath/"
    return docs.entries
      .filter { (p, _) -> p.startsWith(prefix) && !p.removePrefix(prefix).contains('/') }
      .associate { (p, d) -> p.removePrefix(prefix) to d.toMap() }
  }

  fun resetAll() {
    authByEmail.clear()
    authByUid.clear()
    oobCodes.clear()
    docs.clear()
    docSubs.clear()
    colSubs.clear()
    signedInUid = null
  }

  private fun deepField(data: Map<String, Any>, fieldPath: String): Any? {
    var cur: Any? = data
    for (part in fieldPath.split(".")) {
      cur = (cur as? Map<*, *>)?.get(part) ?: return null
    }
    return cur
  }

  private fun notifyWatchersForPath(path: String, data: Map<String, Any>, removed: Boolean) {
    docSubs.filter { it.path == path }.forEach { sub ->
      sub.cb(
        GatewayDocSnapshot(
          id = path.substringAfterLast('/'),
          exists = !removed,
          data = if (removed) emptyMap() else data.toMap(),
          isFromCache = false,
          hasPendingWrites = false,
        ),
        null,
      )
    }
    val parentCol = path.substringBeforeLast('/', "")
    val docId = path.substringAfterLast('/')
    if (parentCol.isNotBlank() && docId.isNotBlank()) {
      colSubs.filter { it.collectionPath == parentCol }.forEach { sub ->
        val matches: (Map<String, Any>) -> Boolean = { d ->
          if (sub.whereField.isNullOrBlank() || sub.whereValue == null) true
          else deepField(d, sub.whereField)?.toString() == sub.whereValue
        }
        val currentDocs = listDocsMap(parentCol).entries
          .filter { (_, d) -> matches(d) }
          .map { (id, d) -> id to d.mapValues { it.value!! } }
        val inQueryNow = !removed && matches(data)
        val changes = if (removed || !inQueryNow) {
          listOf(GatewayDocChange(id = docId, data = data, removed = true))
        } else {
          listOf(GatewayDocChange(id = docId, data = data, removed = false))
        }
        sub.cb(
          GatewayCollectionSnapshot(
            docs = currentDocs,
            changes = changes,
            isFromCache = false,
            hasPendingWrites = false,
          ),
          null,
        )
      }
    }
  }

  private fun AuthRecord.toUser() = GatewayAuthUser(
    uid = uid,
    displayName = displayName.ifBlank { null },
    email = email,
    providerIds = providerIds.toList(),
  )

  override fun currentGatewayUser(): GatewayAuthUser? = signedInUid?.let { authByUid[it]?.toUser() }

  override suspend fun signInWithEmailPassword(email: String, password: String): GatewayAuthUser {
    val clean = email.trim().lowercase()
    val rec = authByEmail[clean] ?: throw GatewayAuthException("ERROR_USER_NOT_FOUND", "User not found")
    if (rec.disabled) throw GatewayAuthException("ERROR_USER_DISABLED", "Account disabled")
    if ("password" !in rec.providerIds || rec.password != password) {
      throw GatewayAuthException("ERROR_INVALID_CREDENTIAL", "Invalid credential")
    }
    signedInUid = rec.uid
    return rec.toUser()
  }

  override fun signOut() {
    signedInUid = null
  }

  override suspend fun reauthenticateCurrentUser(email: String, password: String) {
    val uid = signedInUid ?: throw GatewayAuthException("ERROR_USER_NOT_FOUND", "Not signed in")
    val rec = authByUid[uid] ?: throw GatewayAuthException("ERROR_USER_NOT_FOUND", "Not signed in")
    if (!rec.email.equals(email.trim(), ignoreCase = true) || rec.password != password) {
      throw GatewayAuthException("ERROR_WRONG_PASSWORD", "Wrong password")
    }
  }

  override suspend fun updateCurrentUserPassword(newPassword: String) {
    val uid = signedInUid ?: throw GatewayAuthException("ERROR_USER_NOT_FOUND", "Not signed in")
    val rec = authByUid[uid] ?: throw GatewayAuthException("ERROR_USER_NOT_FOUND", "Not signed in")
    rec.password = newPassword
    if ("password" !in rec.providerIds) rec.providerIds += "password"
  }

  override suspend fun linkCurrentUserPassword(email: String, password: String) {
    val uid = signedInUid ?: throw GatewayAuthException("ERROR_USER_NOT_FOUND", "Not signed in")
    val rec = authByUid[uid] ?: throw GatewayAuthException("ERROR_USER_NOT_FOUND", "Not signed in")
    rec.password = password
    if ("password" !in rec.providerIds) rec.providerIds += "password"
  }

  override suspend fun reloadCurrentUserProviders(): List<String> =
    signedInUid?.let { authByUid[it]?.providerIds?.toList() }.orEmpty()

  override suspend fun getCurrentUserIdToken(): String? = signedInUid?.let { "fake_token_$it" }

  override suspend fun createOrAdoptSecondaryAccount(email: String, password: String): Pair<String, Boolean> {
    val clean = email.trim().lowercase()
    val existing = authByEmail[clean]
    if (existing != null) {
      if (existing.password != password) {
        throw GatewayAuthException("ERROR_EMAIL_COLLISION_WRONG_PASSWORD", "Email already in use")
      }
      return existing.uid to true
    }
    val uid = "u_gen_${uidSeq.getAndIncrement()}"
    seedAuthUser(uid, clean, password, "", false, listOf("password"))
    return uid to false
  }

  override suspend fun updateSecondaryAccountPassword(
    email: String,
    currentPassword: String,
    newPassword: String,
    expectedUid: String?,
  ): GatewayAuthUser {
    val clean = email.trim().lowercase()
    val rec = authByEmail[clean] ?: throw GatewayAuthException("ERROR_USER_NOT_FOUND", "Not found")
    if (rec.password != currentPassword) {
      throw GatewayAuthException("ERROR_WRONG_PASSWORD", "Wrong password")
    }
    if (!expectedUid.isNullOrBlank() && rec.uid != expectedUid) {
      return rec.toUser()
    }
    rec.password = newPassword
    return rec.toUser()
  }

  override suspend fun sendPasswordReset(email: String, settings: ActionCodeSettings?) {
    val clean = email.trim().lowercase()
    if (!authByEmail.containsKey(clean)) {
      throw GatewayAuthException("ERROR_USER_NOT_FOUND", "No user")
    }
    issueOobCode(clean)
  }

  override suspend fun verifyPasswordResetCode(code: String): String =
    oobCodes[code] ?: throw GatewayAuthException("ERROR_INVALID_ACTION_CODE", "Invalid oob code")

  override suspend fun confirmPasswordReset(code: String, newPassword: String) {
    val email = oobCodes.remove(code) ?: throw GatewayAuthException("ERROR_INVALID_ACTION_CODE", "Invalid oob code")
    val rec = authByEmail[email] ?: throw GatewayAuthException("ERROR_USER_NOT_FOUND", "No user")
    rec.password = newPassword
    if ("password" !in rec.providerIds) rec.providerIds += "password"
  }

  override suspend fun getDocument(path: String): GatewayDocSnapshot {
    val d = docs[path]
    return GatewayDocSnapshot(
      id = path.substringAfterLast('/'),
      exists = d != null,
      data = d?.toMap().orEmpty(),
    )
  }

  override suspend fun listCollection(collectionPath: String): List<Pair<String, Map<String, Any>>> =
    listDocsMap(collectionPath).entries.map { (id, d) -> id to d.mapValues { it.value!! } }

  override suspend fun queryCollectionEquals(
    collectionPath: String,
    fieldPath: String,
    equalValue: String,
  ): List<Pair<String, Map<String, Any>>> =
    listDocsMap(collectionPath).entries
      .filter { (_, d) ->
        @Suppress("UNCHECKED_CAST")
        deepField(d as Map<String, Any>, fieldPath)?.toString() == equalValue
      }
      .map { (id, d) -> id to d.mapValues { it.value!! } }

  override suspend fun queryCollectionSince(
    collectionPath: String,
    fieldPath: String,
    minValue: Long,
  ): List<Pair<String, Map<String, Any>>> =
    listDocsMap(collectionPath).entries
      .filter { (_, d) ->
        @Suppress("UNCHECKED_CAST")
        val raw = deepField(d as Map<String, Any>, fieldPath)
        val num = when (raw) {
          is Number -> raw.toLong()
          else -> null
        }
        num != null && num >= minValue
      }
      .map { (id, d) -> id to d.mapValues { it.value!! } }

  override suspend fun commitBatch(ops: List<GatewayBatchOp>) {
    val touched = linkedListOf<Triple<String, Map<String, Any>, Boolean>>()
    ops.forEach { op ->
      when (op) {
        is GatewayBatchOp.Delete -> {
          docs.remove(op.path)
          touched += Triple(op.path, emptyMap(), true)
        }
        is GatewayBatchOp.Set -> {
          val target = if (op.merge) {
            (docs[op.path]?.toMutableMap() ?: linkedMapOf())
          } else {
            linkedMapOf()
          }
          for ((k, rawVal) in op.data) {
            if (rawVal === GatewayDeleteField || (op.merge && rawVal == null)) {
              target.remove(k)
            } else {
              val nv = normalizeValue(rawVal)
              if (nv != null) {
                target[k] = nv
              }
            }
          }
          docs[op.path] = target
          touched += Triple(op.path, target.toMap(), false)
        }
      }
    }
    touched.forEach { (p, d, rem) -> notifyWatchersForPath(p, d, rem) }
  }

  private fun <T> linkedListOf() = ArrayList<T>()

  override fun notifyAdminsInBackground(pendingId: String) = Unit

  override fun listenDocument(
    path: String,
    onEvent: (GatewayDocSnapshot?, Throwable?) -> Unit,
  ): () -> Unit {
    val sub = DocSub(path, onEvent)
    docSubs += sub
    val snap = docs[path]
    onEvent(
      GatewayDocSnapshot(
        id = path.substringAfterLast('/'),
        exists = snap != null,
        data = snap?.toMap().orEmpty(),
      ),
      null,
    )
    return { docSubs.remove(sub) }
  }

  override fun listenCollection(
    collectionPath: String,
    whereField: String?,
    whereValue: String?,
    onEvent: (GatewayCollectionSnapshot?, Throwable?) -> Unit,
  ): () -> Unit {
    val sub = ColSub(collectionPath, whereField, whereValue, onEvent)
    colSubs += sub
    val matching = if (!whereField.isNullOrBlank() && whereValue != null) {
      listDocsMap(collectionPath).entries
        .filter { (_, d) ->
          @Suppress("UNCHECKED_CAST")
          deepField(d as Map<String, Any>, whereField)?.toString() == whereValue
        }
        .map { (id, d) -> id to d.mapValues { it.value!! } }
    } else {
      listDocsMap(collectionPath).entries.map { (id, d) -> id to d.mapValues { it.value!! } }
    }
    val initialChanges = matching.map { (id, d) -> GatewayDocChange(id, d, removed = false) }
    onEvent(GatewayCollectionSnapshot(docs = matching, changes = initialChanges), null)
    return { colSubs.remove(sub) }
  }
}

internal class AndroidContractHarness : ContractBackendHarness {
  private val gateway = FakeAndroidFirebaseGateway()
  override val backend: CloudBackend = FirebaseSyncManager(gateway)

  override fun createDao(name: String): Pair<SarimDao, () -> Unit> = InMemorySarimDao() to {}

  override fun seedAuthUser(
    uid: String,
    email: String,
    password: String,
    displayName: String,
    disabled: Boolean,
    providerIds: List<String>,
  ) = gateway.seedAuthUser(uid, email, password, displayName, disabled, providerIds)

  override fun issuePasswordResetCode(email: String): String = gateway.issueOobCode(email)
  override fun seedCloudDoc(path: String, data: Map<String, Any?>) = gateway.seedDoc(path, data)
  override fun readCloudDoc(path: String): Map<String, Any?>? = gateway.readDoc(path)
  override fun deleteCloudDoc(path: String) = gateway.deleteDoc(path)
  override fun listCloudDocs(collectionPath: String): Map<String, Map<String, Any?>> = gateway.listDocsMap(collectionPath)
  override fun forceNextSessionUser(uid: String, email: String, displayName: String, providerIds: List<String>) =
    gateway.forceCurrentUser(uid, email, displayName, providerIds)

  override fun resetAll() {
    gateway.resetAll()
    backend.clearCachedWorkspace()
  }

  override fun close() {
    backend.stopRealtimeListeners()
  }
}
