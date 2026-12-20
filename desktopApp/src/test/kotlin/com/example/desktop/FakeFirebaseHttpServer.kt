package com.example.desktop

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.example.contract.ContractBackendHarness
import com.example.data.local.SarimDao
import com.example.data.local.SarimDatabase
import com.example.data.remote.CloudBackend
import com.example.data.remote.SarimPushNotifierClient
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

internal class FakeFirebaseHttpServer(
  private val projectId: String = "sarim-contract-test",
  private val apiKey: String = "fake-api-key",
) : AutoCloseable {

  data class AuthUser(
    val uid: String,
    val email: String,
    var password: String,
    var displayName: String,
    var disabled: Boolean = false,
    val providers: MutableList<String> = mutableListOf("password"),
  )

  private val authByEmail = ConcurrentHashMap<String, AuthUser>()
  private val authByUid = ConcurrentHashMap<String, AuthUser>()
  private val idTokenToUid = ConcurrentHashMap<String, String>()
  private val refreshTokenToUid = ConcurrentHashMap<String, String>()
  private val oobCodes = ConcurrentHashMap<String, String>()
  private val docs = ConcurrentHashMap<String, JSONObject>() // relPath -> fields JSONObject

  private val seq = AtomicInteger(100)
  private val executor = Executors.newCachedThreadPool()
  private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
    executor = this@FakeFirebaseHttpServer.executor
    createContext("/") { ex -> handleExchange(ex) }
    start()
  }

  val origin: String = "http://127.0.0.1:${server.address.port}"
  val endpoints = FirebaseEndpoints(origin, origin, origin)
  val config = DesktopFirebaseConfig(apiKey = apiKey, projectId = projectId)

  private fun docRootPrefix(): String = "projects/$projectId/databases/(default)/documents"

  fun seedAuthUser(
    uid: String,
    email: String,
    password: String,
    displayName: String,
    disabled: Boolean,
    providerIds: List<String>,
  ) {
    val clean = email.trim().lowercase()
    val u = AuthUser(uid, clean, password, displayName, disabled, providerIds.toMutableList())
    authByEmail[clean] = u
    authByUid[uid] = u
  }

  fun issueTokens(uid: String): Pair<String, String> {
    val idTok = "id_${uid}_${seq.getAndIncrement()}"
    val refTok = "ref_${uid}_${seq.getAndIncrement()}"
    idTokenToUid[idTok] = uid
    refreshTokenToUid[refTok] = uid
    return idTok to refTok
  }

  fun issueOobCode(email: String): String {
    val code = "oob_${seq.getAndIncrement()}"
    oobCodes[code] = email.trim().lowercase()
    return code
  }

  fun seedDoc(path: String, data: Map<String, Any?>) {
    val fields = JSONObject()
    data.forEach { (k, v) ->
      if (v != null) {
        fields.put(k, JSONObject(com.example.data.remote.SarimFirestoreValueCodec.encodeValue(v).toString()))
      }
    }
    docs[path] = fields
  }

  fun readDoc(path: String): Map<String, Any?>? =
    docs[path]?.let { com.example.data.remote.SarimFirestoreValueCodec.decodeFields(com.example.platform.SarimJsonObject(it.toString())) }

  fun deleteDoc(path: String) {
    docs.remove(path)
  }

  fun listDocsMap(collectionPath: String): Map<String, Map<String, Any?>> {
    val prefix = "$collectionPath/"
    return docs.entries
      .filter { (p, _) -> p.startsWith(prefix) && !p.removePrefix(prefix).contains('/') }
      .associate { (p, fields) ->
        p.removePrefix(prefix) to com.example.data.remote.SarimFirestoreValueCodec.decodeFields(com.example.platform.SarimJsonObject(fields.toString()))
      }
  }

  fun resetAll() {
    authByEmail.clear()
    authByUid.clear()
    idTokenToUid.clear()
    refreshTokenToUid.clear()
    oobCodes.clear()
    docs.clear()
  }

  override fun close() {
    runCatching { server.stop(0) }
    runCatching { executor.shutdownNow() }
  }

  private fun sendJson(ex: HttpExchange, status: Int, body: String) {
    val bytes = body.toByteArray(StandardCharsets.UTF_8)
    ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
    ex.sendResponseHeaders(status, bytes.size.toLong())
    ex.responseBody.use { it.write(bytes) }
  }

  private fun firebaseErrorJson(status: Int, code: String, statusName: String = "INVALID_ARGUMENT"): String =
    JSONObject().put(
      "error",
      JSONObject()
        .put("code", status)
        .put("message", code)
        .put("status", statusName),
    ).toString()

  private fun dec(s: String): String = URLDecoder.decode(s, StandardCharsets.UTF_8)

  private fun queryParams(rawQuery: String?): Map<String, String> {
    if (rawQuery.isNullOrBlank()) return emptyMap()
    return rawQuery.split("&").mapNotNull { part ->
      val idx = part.indexOf('=')
      if (idx <= 0) null
      else dec(part.substring(0, idx)) to dec(part.substring(idx + 1))
    }.toMap()
  }

  private fun handleExchange(ex: HttpExchange) {
    try {
      val method = ex.requestMethod
      val path = ex.requestURI.rawPath
      val body = ex.requestBody.bufferedReader(StandardCharsets.UTF_8).readText()
      val query = queryParams(ex.requestURI.rawQuery)

      when {
        path == "/v1/accounts:signInWithPassword" && method == "POST" -> handleSignIn(ex, body)
        path == "/v1/accounts:signUp" && method == "POST" -> handleSignUp(ex, body)
        path == "/v1/accounts:update" && method == "POST" -> handleUpdateAccount(ex, body)
        path == "/v1/accounts:sendOobCode" && method == "POST" -> handleSendOobCode(ex, body)
        path == "/v1/accounts:resetPassword" && method == "POST" -> handleResetPassword(ex, body)
        path == "/v1/token" && method == "POST" -> handleRefreshToken(ex, body)
        path == "/v1/${docRootPrefix()}:commit" && method == "POST" -> handleCommit(ex, body)
        path.startsWith("/v1/${docRootPrefix()}") && path.endsWith(":runQuery") && method == "POST" ->
          handleRunQuery(ex, path, body)
        path.startsWith("/v1/${docRootPrefix()}/") && method == "GET" ->
          handleFirestoreGet(ex, path, query)
        else -> sendJson(ex, 404, firebaseErrorJson(404, "NOT_FOUND", "NOT_FOUND"))
      }
    } catch (e: Throwable) {
      sendJson(ex, 500, firebaseErrorJson(500, e.message ?: "INTERNAL", "INTERNAL"))
    }
  }

  private fun handleSignIn(ex: HttpExchange, body: String) {
    val json = JSONObject(body)
    val email = json.optString("email").trim().lowercase()
    val password = json.optString("password")
    val rec = authByEmail[email]
    if (rec == null) {
      sendJson(ex, 400, firebaseErrorJson(400, "EMAIL_NOT_FOUND"))
      return
    }
    if (rec.disabled) {
      sendJson(ex, 400, firebaseErrorJson(400, "USER_DISABLED"))
      return
    }
    if ("password" !in rec.providers || rec.password != password) {
      sendJson(ex, 400, firebaseErrorJson(400, "INVALID_LOGIN_CREDENTIALS"))
      return
    }
    val (idTok, refTok) = issueTokens(rec.uid)
    sendJson(
      ex,
      200,
      JSONObject()
        .put("localId", rec.uid)
        .put("email", rec.email)
        .put("displayName", rec.displayName)
        .put("idToken", idTok)
        .put("refreshToken", refTok)
        .put("expiresIn", "3600")
        .toString(),
    )
  }

  private fun handleSignUp(ex: HttpExchange, body: String) {
    val json = JSONObject(body)
    val email = json.optString("email").trim().lowercase()
    val password = json.optString("password")
    if (authByEmail.containsKey(email)) {
      sendJson(ex, 400, firebaseErrorJson(400, "EMAIL_EXISTS"))
      return
    }
    val uid = "u_gen_${seq.getAndIncrement()}"
    seedAuthUser(uid, email, password, "", false, listOf("password"))
    val (idTok, refTok) = issueTokens(uid)
    sendJson(
      ex,
      200,
      JSONObject()
        .put("localId", uid)
        .put("email", email)
        .put("idToken", idTok)
        .put("refreshToken", refTok)
        .put("expiresIn", "3600")
        .toString(),
    )
  }

  private fun handleUpdateAccount(ex: HttpExchange, body: String) {
    val json = JSONObject(body)
    val idTok = json.optString("idToken")
    val newPass = json.optString("password")
    val uid = idTokenToUid[idTok]
    val rec = uid?.let { authByUid[it] }
    if (rec == null) {
      sendJson(ex, 400, firebaseErrorJson(400, "INVALID_ID_TOKEN"))
      return
    }
    rec.password = newPass
    if ("password" !in rec.providers) rec.providers += "password"
    val (newId, newRef) = issueTokens(rec.uid)
    sendJson(
      ex,
      200,
      JSONObject()
        .put("localId", rec.uid)
        .put("email", rec.email)
        .put("idToken", newId)
        .put("refreshToken", newRef)
        .put("expiresIn", "3600")
        .toString(),
    )
  }

  private fun handleSendOobCode(ex: HttpExchange, body: String) {
    val json = JSONObject(body)
    val email = json.optString("email").trim().lowercase()
    if (!authByEmail.containsKey(email)) {
      sendJson(ex, 400, firebaseErrorJson(400, "EMAIL_NOT_FOUND"))
      return
    }
    issueOobCode(email)
    sendJson(ex, 200, JSONObject().put("email", email).toString())
  }

  private fun handleResetPassword(ex: HttpExchange, body: String) {
    val json = JSONObject(body)
    val code = json.optString("oobCode")
    val email = oobCodes[code]
    if (email == null) {
      sendJson(ex, 400, firebaseErrorJson(400, "INVALID_OOB_CODE"))
      return
    }
    val newPass = json.optString("newPassword", "")
    if (newPass.isNotBlank()) {
      oobCodes.remove(code)
      val rec = authByEmail[email]
      if (rec != null) {
        rec.password = newPass
        if ("password" !in rec.providers) rec.providers += "password"
      }
    }
    sendJson(ex, 200, JSONObject().put("email", email).toString())
  }

  private fun handleRefreshToken(ex: HttpExchange, body: String) {
    val params = queryParams(body)
    val refTok = params["refresh_token"].orEmpty()
    val uid = refreshTokenToUid[refTok]
    if (uid == null) {
      sendJson(ex, 400, firebaseErrorJson(400, "INVALID_REFRESH_TOKEN"))
      return
    }
    val (newId, newRef) = issueTokens(uid)
    sendJson(
      ex,
      200,
      JSONObject()
        .put("id_token", newId)
        .put("refresh_token", newRef)
        .put("expires_in", "3600")
        .toString(),
    )
  }

  private fun extractRelPath(fullDocName: String): String {
    val prefix = "${docRootPrefix()}/"
    val raw = fullDocName.removePrefix(prefix)
    return raw.split("/").joinToString("/") { dec(it) }
  }

  private fun cloneFields(obj: JSONObject): JSONObject = JSONObject(obj.toString())

  private fun getNestedField(fields: JSONObject, dotPath: String): Any? {
    val parts = dotPath.split(".")
    var curMap = fields
    for (i in 0 until parts.size - 1) {
      val v = curMap.optJSONObject(parts[i]) ?: return null
      curMap = v.optJSONObject("mapValue")?.optJSONObject("fields") ?: return null
    }
    return curMap.opt(parts.last())
  }

  private fun setNestedField(fields: JSONObject, dotPath: String, value: Any) {
    val parts = dotPath.split(".")
    var curMap = fields
    for (i in 0 until parts.size - 1) {
      val seg = parts[i]
      val existing = curMap.optJSONObject(seg)?.optJSONObject("mapValue")?.optJSONObject("fields")
      val nextMap = existing ?: JSONObject().also { child ->
        curMap.put(seg, JSONObject().put("mapValue", JSONObject().put("fields", child)))
      }
      curMap = nextMap
    }
    curMap.put(parts.last(), value)
  }

  private fun removeNestedField(fields: JSONObject, dotPath: String) {
    val parts = dotPath.split(".")
    var curMap = fields
    for (i in 0 until parts.size - 1) {
      val v = curMap.optJSONObject(parts[i]) ?: return
      curMap = v.optJSONObject("mapValue")?.optJSONObject("fields") ?: return
    }
    curMap.remove(parts.last())
  }

  private fun applyTransforms(fields: JSONObject, transforms: JSONArray?) {
    if (transforms == null) return
    val nowIso = DateTimeFormatter.ISO_INSTANT.format(Instant.now())
    for (i in 0 until transforms.length()) {
      val tr = transforms.getJSONObject(i)
      val fp = tr.getString("fieldPath")
      if (tr.optString("setToServerValue") == "REQUEST_TIME") {
        setNestedField(fields, fp, JSONObject().put("timestampValue", nowIso))
      }
    }
  }

  private fun handleCommit(ex: HttpExchange, body: String) {
    val root = JSONObject(body)
    val writes = root.optJSONArray("writes") ?: JSONArray()
    for (i in 0 until writes.length()) {
      val w = writes.getJSONObject(i)
      when {
        w.has("delete") -> {
          val rel = extractRelPath(w.getString("delete"))
          docs.remove(rel)
        }
        w.has("transform") -> {
          val trObj = w.getJSONObject("transform")
          val rel = extractRelPath(trObj.getString("document"))
          val fields = docs[rel]?.let { cloneFields(it) } ?: JSONObject()
          applyTransforms(fields, trObj.optJSONArray("fieldTransforms"))
          docs[rel] = fields
        }
        w.has("update") -> {
          val upd = w.getJSONObject("update")
          val rel = extractRelPath(upd.getString("name"))
          val incomingFields = upd.optJSONObject("fields") ?: JSONObject()
          val outFields = if (w.has("updateMask")) {
            val base = docs[rel]?.let { cloneFields(it) } ?: JSONObject()
            val maskArr = w.getJSONObject("updateMask").optJSONArray("fieldPaths") ?: JSONArray()
            for (mIdx in 0 until maskArr.length()) {
              val fp = maskArr.getString(mIdx)
              val v = getNestedField(incomingFields, fp)
              if (v != null) {
                setNestedField(base, fp, v)
              } else {
                removeNestedField(base, fp)
              }
            }
            base
          } else {
            cloneFields(incomingFields)
          }
          applyTransforms(outFields, w.optJSONArray("updateTransforms"))
          docs[rel] = outFields
        }
      }
    }
    sendJson(ex, 200, JSONObject().put("writeResults", JSONArray()).toString())
  }

  private fun handleRunQuery(ex: HttpExchange, path: String, body: String) {
    val rawPrefix = path.removePrefix("/v1/").removeSuffix(":runQuery")
    val parentRel = rawPrefix.removePrefix(docRootPrefix()).trim('/')
      .takeIf { it.isNotBlank() }
      ?.split("/")
      ?.joinToString("/") { dec(it) }
    val sq = JSONObject(body).getJSONObject("structuredQuery")
    val colId = sq.getJSONArray("from").getJSONObject(0).getString("collectionId")
    val colPath = if (parentRel.isNullOrBlank()) colId else "$parentRel/$colId"

    val ff = sq.optJSONObject("where")?.optJSONObject("fieldFilter")
    val fieldPath = ff?.optJSONObject("field")?.optString("fieldPath")
    val op = ff?.optString("op")?.takeIf { it.isNotBlank() } ?: "EQUAL"
    val valueObj = ff?.optJSONObject("value")
    val stringVal = if (valueObj?.has("stringValue") == true) valueObj.optString("stringValue") else null
    val intVal = if (valueObj?.has("integerValue") == true) valueObj.optString("integerValue").toLongOrNull() else null

    val prefix = "$colPath/"
    val results = JSONArray()
    docs.entries
      .filter { (p, _) -> p.startsWith(prefix) && !p.removePrefix(prefix).contains('/') }
      .sortedBy { it.key }
      .forEach { (p, fields) ->
        val matches = if (fieldPath.isNullOrBlank() || (stringVal == null && intVal == null)) {
          true
        } else {
          val decoded = com.example.data.remote.SarimFirestoreValueCodec.decodeFields(
            com.example.platform.SarimJsonObject(fields.toString()),
          )
          var cur: Any? = decoded
          for (seg in fieldPath.split(".")) {
            cur = (cur as? Map<*, *>)?.get(seg)
          }
          when {
            op == "GREATER_THAN_OR_EQUAL" && intVal != null -> (cur as? Number)?.toLong()?.let { it >= intVal } == true
            stringVal != null -> cur?.toString() == stringVal
            intVal != null -> (cur as? Number)?.toLong() == intVal
            else -> false
          }
        }
        if (matches) {
          results.put(
            JSONObject().put(
              "document",
              JSONObject()
                .put("name", "${docRootPrefix()}/$p")
                .put("fields", fields),
            ),
          )
        }
      }
    sendJson(ex, 200, results.toString())
  }

  private fun handleFirestoreGet(ex: HttpExchange, path: String, query: Map<String, String>) {
    val rawRel = path.removePrefix("/v1/${docRootPrefix()}/")
    val segments = rawRel.split("/").map { dec(it) }.filter { it.isNotBlank() }
    val relPath = segments.joinToString("/")

    if (segments.size % 2 == 0) {
      val fields = docs[relPath]
      if (fields == null) {
        sendJson(ex, 404, firebaseErrorJson(404, "NOT_FOUND", "NOT_FOUND"))
      } else {
        sendJson(
          ex,
          200,
          JSONObject()
            .put("name", "${docRootPrefix()}/$relPath")
            .put("fields", fields)
            .toString(),
        )
      }
    } else {
      val pageSize = query["pageSize"]?.toIntOrNull()?.coerceAtLeast(1) ?: 300
      val offset = query["pageToken"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0
      val prefix = "$relPath/"
      val matching = docs.entries
        .filter { (p, _) -> p.startsWith(prefix) && !p.removePrefix(prefix).contains('/') }
        .sortedBy { it.key }
      val page = matching.drop(offset).take(pageSize)
      val arr = JSONArray()
      page.forEach { (p, fields) ->
        arr.put(
          JSONObject()
            .put("name", "${docRootPrefix()}/$p")
            .put("fields", fields),
        )
      }
      val resp = JSONObject().put("documents", arr)
      if (offset + page.size < matching.size) {
        resp.put("nextPageToken", (offset + page.size).toString())
      }
      sendJson(ex, 200, resp.toString())
    }
  }
}

internal class DesktopContractHarness : ContractBackendHarness {
  private val server = FakeFirebaseHttpServer()
  private val homeDir: File = Files.createTempDirectory("sarim-desktop-contract-home").toFile()
  private var nextPort = 0

  override val backend: DesktopFirebaseCloudBackend = DesktopFirebaseCloudBackend(
    config = server.config,
    home = homeDir,
    pushNotifier = SarimPushNotifierClient(postFn = { _, _ -> 200 }),
    endpoints = server.endpoints,
    pollIntervalMs = 25L,
    fullScanIntervalMs = 150L,
  )

  override fun createDao(name: String): Pair<SarimDao, () -> Unit> {
    val dir = Files.createTempDirectory("sarim-desktop-dao-$name-${nextPort++}")
    val dbFile = dir.resolve("db.sqlite").toFile()
    val db = Room.databaseBuilder<SarimDatabase>(name = dbFile.absolutePath)
      .setDriver(BundledSQLiteDriver())
      .setQueryCoroutineContext(Dispatchers.IO)
      .fallbackToDestructiveMigration(dropAllTables = true)
      .build()
    return db.dao() to {
      runCatching { db.close() }
      runCatching { dir.toFile().deleteRecursively() }
    }
  }

  override fun seedAuthUser(
    uid: String,
    email: String,
    password: String,
    displayName: String,
    disabled: Boolean,
    providerIds: List<String>,
  ) = server.seedAuthUser(uid, email, password, displayName, disabled, providerIds)

  override fun issuePasswordResetCode(email: String): String = server.issueOobCode(email)
  override fun seedCloudDoc(path: String, data: Map<String, Any?>) = server.seedDoc(path, data)
  override fun readCloudDoc(path: String): Map<String, Any?>? = server.readDoc(path)
  override fun deleteCloudDoc(path: String) = server.deleteDoc(path)
  override fun listCloudDocs(collectionPath: String): Map<String, Map<String, Any?>> = server.listDocsMap(collectionPath)

  override fun forceNextSessionUser(
    uid: String,
    email: String,
    displayName: String,
    providerIds: List<String>,
  ) {
    server.seedAuthUser(uid, email, "", displayName, false, providerIds)
    val (idTok, refTok) = server.issueTokens(uid)
    homeDir.mkdirs()
    val props = java.util.Properties().apply {
      setProperty("uid", uid)
      setProperty("email", email.trim().lowercase())
      setProperty("displayName", displayName)
      setProperty("idToken", idTok)
      setProperty("refreshToken", refTok)
      setProperty("expiresAt", (System.currentTimeMillis() + 3_600_000L).toString())
      setProperty("providers", providerIds.joinToString(","))
    }
    File(homeDir, "auth_session.properties").outputStream().use { props.store(it, null) }
    backend.reloadSessionFromDisk()
  }

  override fun resetAll() {
    backend.signOut()
    server.resetAll()
    backend.clearCachedWorkspace()
  }

  override fun close() {
    backend.signOut()
    server.close()
    homeDir.deleteRecursively()
  }
}
