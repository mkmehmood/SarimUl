package com.example.util

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import com.example.util.security.SafeFileNames

/** One release of the app found on GitHub. */
data class UpdateInfo(
  val latestSha: String,
  val assetName: String,
  val assetUrl: String,
  val size: Long,
  val checksumsUrl: String?,
  val checksumsName: String?,
  /** api.github.com asset urls; the only ones that work for a private repository (they need the token). */
  val assetApiUrl: String = "",
  val checksumsApiUrl: String = "",
)

sealed interface UpdateState {
  data object Idle : UpdateState
  data object Checking : UpdateState
  data object UpToDate : UpdateState
  /** The release is still being published (the tag moved but the files are not all uploaded yet). */
  data object Publishing : UpdateState
  data class Available(val info: UpdateInfo) : UpdateState
  /** [waiting] is non-empty while the connection is down and the download is about to retry by itself. */
  data class Downloading(val info: UpdateInfo, val done: Long, val total: Long, val waiting: String = "") : UpdateState
  /**
   * Downloaded and verified; [note] says what happened when installing was attempted.
   * [awaitingPermission] is true while the user is in the system screen that allows installing from this app.
   */
  data class Ready(
    val info: UpdateInfo,
    val file: File,
    val note: String = "",
    val awaitingPermission: Boolean = false,
  ) : UpdateState
  /** [resumeInfo] is set when part of the file is already saved, so the download can carry on where it stopped. */
  data class Failed(val message: String, val resumeInfo: UpdateInfo? = null) : UpdateState
}

/** What differs between Android and desktop: which file to fetch, where to keep it and how to install it. */
interface UpdatePlatform {
  /** Commit the running build was made from ("dev" for local builds). */
  val currentSha: String
  /** Name of the release file for this device, e.g. GullZubair-Sarim-release.apk. */
  val assetName: String
  /** Name of the checksum list that covers [assetName]. */
  val checksumsName: String
  val cacheDir: File
  /** Hands the file to the system installer. Returns null when started, or a message for the user. */
  fun install(file: File): String?
  /** Private-repository read token, or null for a public repository. */
  val authToken: String? get() = null
  /** True while the system still has to be told that this app may install updates. */
  fun needsInstallPermission(): Boolean = false
  /** Last look at a downloaded file before installing. Returns a message when it must not be installed. */
  fun validate(file: File): String? = null
}

/** A non-success answer from the server. */
class HttpStatusException(val code: Int, message: String) : RuntimeException(message)

/** Pure parsing and decisions, kept apart from network code so they can be tested. */
object AppUpdateLogic {
  const val REPO = "mkmehmood/SarimUl"
  const val TAG = "latest"
  const val API = "https://api.github.com/repos/$REPO"

  /** Commit sha a tag ref points to, or the annotated tag object's url when it has to be followed. */
  data class TagRef(val sha: String, val isAnnotatedTag: Boolean, val objectUrl: String)

  fun parseTagRef(json: String): TagRef? = runCatching {
    val o = JSONObject(json).getJSONObject("object")
    TagRef(o.getString("sha"), o.optString("type") == "tag", o.optString("url"))
  }.getOrNull()

  fun parseTagObjectCommit(json: String): String? =
    runCatching { JSONObject(json).getJSONObject("object").getString("sha") }.getOrNull()

  /** True when both shas name the same commit (either may be abbreviated). */
  fun sameCommit(a: String, b: String): Boolean {
    val x = a.trim().lowercase()
    val y = b.trim().lowercase()
    if (x.length < 7 || y.length < 7) return false
    return x.startsWith(y) || y.startsWith(x)
  }

  data class Asset(val name: String, val url: String, val size: Long, val updatedAt: String, val apiUrl: String = "")
  data class Release(val body: String, val assets: List<Asset>)

  fun parseRelease(json: String): Release? = runCatching {
    val o = JSONObject(json)
    val arr = o.getJSONArray("assets")
    Release(
      body = o.optString("body"),
      assets = (0 until arr.length()).map { i ->
        val a = arr.getJSONObject(i)
        Asset(a.getString("name"), a.getString("browser_download_url"), a.optLong("size"), a.optString("updated_at"), a.optString("url"))
      },
    )
  }.getOrNull()

  /** The short commit the release notes say the build is from, e.g. "(`da9ebf0`)". */
  fun shaInReleaseBody(body: String): String? =
    Regex("""\(`([0-9a-f]{7,40})`\)""").find(body)?.groupValues?.get(1)

  /**
   * The release is complete for this device when its notes name the tagged commit and, for desktop files
   * (which are attached after the Android build), the file is not older than the Android APK.
   */
  fun isPublished(release: Release, tagSha: String, asset: Asset): Boolean {
    val bodySha = shaInReleaseBody(release.body) ?: return false
    if (!sameCommit(bodySha, tagSha)) return false
    val apkTime = release.assets.filter { it.name.endsWith(".apk") }.maxOfOrNull { it.updatedAt }
    return asset.name.endsWith(".apk") || apkTime == null || asset.updatedAt >= apkTime
  }

  /** "sha256  file" lines, as written by sha256sum. */
  fun parseChecksums(text: String): Map<String, String> =
    text.lineSequence().mapNotNull { line ->
      val parts = line.trim().split(Regex("\\s+"), limit = 2)
      if (parts.size == 2 && parts[0].length == 64) parts[1].trimStart('*') to parts[0].lowercase() else null
    }.toMap()

  fun updateAvailable(currentSha: String, latestSha: String): Boolean = !sameCommit(currentSha, latestSha)

  /** Wait before retry number [attempt] (0-based): 1, 2, 4, 8, 16, then 20 seconds. */
  fun backoffMs(attempt: Int): Long = (1_000L shl attempt.coerceIn(0, 5)).coerceAtMost(20_000L)

  /** True for failures worth trying again: dropped or slow connections and busy servers. */
  fun isRetryable(e: Throwable): Boolean = when (e) {
    is HttpStatusException -> e.code == 408 || e.code == 429 || e.code >= 500
    is IOException -> true
    else -> false
  }

  /** True when the device simply could not reach the server. */
  fun isNetworkProblem(e: Throwable): Boolean =
    e is UnknownHostException || e is ConnectException || e is NoRouteToHostException || e is SocketTimeoutException ||
      (e is IOException && e !is java.io.FileNotFoundException)

  /** Only sends bearer tokens over HTTPS directly to api.github.com — never to redirect targets. */
  fun shouldSendToken(url: String): Boolean =
    runCatching {
      val parsed = URI.create(url).toURL()
      parsed.protocol.equals("https", ignoreCase = true) && parsed.host.equals("api.github.com", ignoreCase = true)
    }.getOrDefault(false)

  /** Rejects non-HTTPS download or redirect targets to block downgrade and local-file scheme attacks. */
  fun isSafeUpdateUrl(url: String): Boolean =
    runCatching {
      val parsed = URI.create(url).toURL()
      parsed.protocol.equals("https", ignoreCase = true) && !parsed.host.isNullOrBlank()
    }.getOrDefault(false)

  /** Rejects asset filenames containing traversal tokens or path separators. */
  fun isSafeAssetFileName(name: String): Boolean =
    runCatching { SafeFileNames.resolveInsideDir(File("."), name) }.isSuccess

  /** With a token the api.github.com asset url must be used; without one the public download link. */
  fun downloadUrl(browserUrl: String, apiUrl: String, token: String?): String =
    if (!token.isNullOrBlank() && apiUrl.isNotBlank()) apiUrl else browserUrl

  /** Start byte of a "Content-Range: bytes 100-999/1000" header. */
  fun contentRangeStart(header: String?): Long? =
    Regex("""bytes\s+(\d+)-""").find(header.orEmpty())?.groupValues?.get(1)?.toLongOrNull()

  /** Identifies one build of one file, so a half-finished download is never resumed into a different release. */
  fun cacheKey(info: UpdateInfo): String = "${info.latestSha}:${info.size}"

  fun describeHttp(code: Int, hasToken: Boolean): String = when (code) {
    401 -> "The update server refused the sign-in. Ask the administrator to renew the update access token."
    403, 429 -> "The update server is limiting requests right now. Try again in a few minutes."
    404 -> if (hasToken) "The update was not found on the server." else
      "The update server could not be reached. If the repository is private, the app needs an update access token."
    in 500..599 -> "The update server is busy ($code). Try again shortly."
    else -> "The update server answered $code."
  }

  /** A short message a shop owner can act on. */
  fun describe(e: Throwable): String = when (e) {
    is UnknownHostException, is ConnectException, is NoRouteToHostException ->
      "No internet connection. Check your network and try again."
    is SocketTimeoutException -> "The connection is very slow. Try again when the signal is better."
    is HttpStatusException -> e.message ?: "The update server answered ${e.code}."
    is IOException -> "The connection was interrupted. Try again."
    else -> e.message ?: "Could not complete the update."
  }

  fun formatMb(bytes: Long): String = String.format(java.util.Locale.US, "%.1f MB", bytes / 1_048_576.0)
}

/**
 * Checks the repository's rolling "latest" release, downloads the file for this device, verifies it and
 * hands it to the platform installer. Shared by Android and desktop.
 *
 * Built for weak connections: downloads resume from the bytes already saved, retry by themselves with a growing
 * pause, and a finished download is kept (and offered again offline) until it has been installed.
 */
object AppUpdater {
  @Volatile var platform: UpdatePlatform? = null
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
  val state: StateFlow<UpdateState> = _state.asStateFlow()

  /** Answers GitHub already sent, by url. A "304 Not Modified" reply costs almost no data and no rate limit. */
  private val etags = ConcurrentHashMap<String, Pair<String, String>>()

  private const val CONNECT_MS = 20_000
  private const val READ_MS = 45_000
  private const val API_ATTEMPTS = 3
  private const val DOWNLOAD_ATTEMPTS = 8
  private const val SAVED = "saved.json"

  val currentSha: String get() = platform?.currentSha ?: "dev"
  val isConfigured: Boolean get() = platform != null
  /** Local builds have no commit to compare with, so they are never prompted automatically. */
  val canAutoCheck: Boolean get() = platform?.currentSha?.let { it.length >= 7 && it != "dev" } == true

  private val hasToken: Boolean get() = !platform?.authToken.isNullOrBlank()
  private fun updatesDir(p: UpdatePlatform) = File(p.cacheDir, "updates").apply { mkdirs() }

  /** Opens [url], following redirects by hand so the access token is never forwarded to another host. */
  private fun open(url: String, accept: String, rangeFrom: Long = 0, etag: String? = null): HttpURLConnection {
    val token = platform?.authToken?.takeIf { it.isNotBlank() }
    var current = url
    repeat(6) {
      if (!AppUpdateLogic.isSafeUpdateUrl(current)) throw IOException("Blocked non-HTTPS update connection.")
      val c = URI.create(current).toURL().openConnection() as HttpURLConnection
      c.instanceFollowRedirects = false
      c.connectTimeout = CONNECT_MS
      c.readTimeout = READ_MS
      c.setRequestProperty("Accept", accept)
      c.setRequestProperty("User-Agent", "Sarim-Updater")
      c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
      // Byte ranges only make sense on the raw file, not on a compressed copy of it.
      c.setRequestProperty("Accept-Encoding", "identity")
      if (token != null && AppUpdateLogic.shouldSendToken(current)) c.setRequestProperty("Authorization", "Bearer $token")
      if (etag != null) c.setRequestProperty("If-None-Match", etag)
      if (rangeFrom > 0) c.setRequestProperty("Range", "bytes=$rangeFrom-")
      val code = c.responseCode
      if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
        val location = c.getHeaderField("Location")
        c.disconnect()
        if (location.isNullOrBlank()) throw IOException("The server sent a broken redirect.")
        val next = URI.create(current).resolve(location).toURL().toString()
        if (!AppUpdateLogic.isSafeUpdateUrl(next)) throw IOException("Blocked insecure redirect during update.")
        current = next
      } else {
        return c
      }
    }
    throw IOException("Too many redirects.")
  }

  /** Runs [block], retrying connection problems after a growing pause. [onWait] is told before each pause. */
  private suspend fun <T> withRetry(
    attempts: Int,
    onWait: (attempt: Int, waitMs: Long) -> Unit = { _, _ -> },
    block: suspend (attempt: Int) -> T,
  ): T {
    var last: Throwable? = null
    for (attempt in 0 until attempts) {
      try {
        return block(attempt)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Throwable) {
        last = e
        if (!AppUpdateLogic.isRetryable(e) || attempt == attempts - 1) throw e
        val wait = AppUpdateLogic.backoffMs(attempt)
        onWait(attempt, wait)
        delay(wait)
      }
    }
    throw last ?: IOException("Could not reach the update server.")
  }

  private suspend fun getText(url: String, accept: String = "application/vnd.github+json"): String =
    withRetry(API_ATTEMPTS) {
      val cached = etags[url]
      val c = open(url, accept, etag = cached?.first)
      try {
        val code = c.responseCode
        when {
          code == 304 && cached != null -> cached.second
          code in 200..299 -> {
            val text = c.inputStream.bufferedReader().use { it.readText() }
            c.getHeaderField("ETag")?.let { etags[url] = it to text }
            text
          }
          else -> throw HttpStatusException(code, AppUpdateLogic.describeHttp(code, hasToken))
        }
      } finally { c.disconnect() }
    }

  /** Looks for a newer build. Safe to call repeatedly; ignores calls while busy. */
  suspend fun check(): UpdateState {
    val p = platform ?: return UpdateState.Failed("Updates are not set up on this device.").also { _state.value = it }
    val busy = _state.value
    if (busy is UpdateState.Checking || busy is UpdateState.Downloading) return busy
    _state.value = UpdateState.Checking
    val result = withContext(Dispatchers.IO) {
      try {
        val ref = AppUpdateLogic.parseTagRef(getText("${AppUpdateLogic.API}/git/ref/tags/${AppUpdateLogic.TAG}"))
          ?: error("Could not read the latest version.")
        val latest = if (ref.isAnnotatedTag) {
          AppUpdateLogic.parseTagObjectCommit(getText(ref.objectUrl)) ?: error("Could not read the latest version.")
        } else ref.sha
        if (!AppUpdateLogic.updateAvailable(p.currentSha, latest)) {
          // Installed already: the saved installer is no longer needed.
          runCatching { updatesDir(p).deleteRecursively() }
          UpdateState.UpToDate
        } else {
          val release = AppUpdateLogic.parseRelease(getText("${AppUpdateLogic.API}/releases/tags/${AppUpdateLogic.TAG}"))
            ?: error("Could not read the latest release.")
          val asset = release.assets.firstOrNull { it.name == p.assetName }
            ?: error("The latest release has no ${p.assetName} yet.")
          if (!AppUpdateLogic.isPublished(release, latest, asset)) {
            UpdateState.Publishing
          } else {
            val sums = release.assets.firstOrNull { it.name == p.checksumsName }
            UpdateState.Available(
              UpdateInfo(
                latestSha = latest, assetName = asset.name, assetUrl = asset.url, size = asset.size,
                checksumsUrl = sums?.url, checksumsName = sums?.name,
                assetApiUrl = asset.apiUrl, checksumsApiUrl = sums?.apiUrl.orEmpty(),
              ),
            )
          }
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Throwable) {
        offlineFallback(p, e)
      }
    }
    _state.value = result
    return result
  }

  /** With no connection, an update that was already downloaded and verified can still be installed. */
  private fun offlineFallback(p: UpdatePlatform, e: Throwable): UpdateState {
    if (AppUpdateLogic.isNetworkProblem(e)) {
      readSavedUpdate(p)?.let { (info, file) ->
        return UpdateState.Ready(info, file, "No connection, but an update you already downloaded is ready to install.")
      }
    }
    return UpdateState.Failed(AppUpdateLogic.describe(e))
  }

  private fun readSavedUpdate(p: UpdatePlatform): Pair<UpdateInfo, File>? = try {
    val dir = updatesDir(p)
    val j = JSONObject(SafeFileNames.resolveInsideDir(dir, SAVED).readText())
    val info = UpdateInfo(j.getString("sha"), j.getString("asset"), j.optString("url"), j.optLong("size"), null, null)
    if (!AppUpdateLogic.isSafeAssetFileName(info.assetName)) return null
    val file = SafeFileNames.resolveInsideDir(dir, info.assetName)
    val okFile = SafeFileNames.resolveInsideDir(dir, info.assetName + ".ok")
    val good = info.assetName == p.assetName &&
      AppUpdateLogic.updateAvailable(p.currentSha, info.latestSha) &&
      file.isFile && (info.size <= 0 || file.length() == info.size) &&
      okFile.let { it.isFile && it.readText() == AppUpdateLogic.cacheKey(info) }
    if (good) info to file else null
  } catch (e: Exception) { null }

  /** Downloads and verifies the file, then starts the installer. Runs in the background. */
  fun downloadAndInstall() {
    val current = _state.value
    if (current is UpdateState.Ready) { install(); return }
    val info = (current as? UpdateState.Available)?.info ?: return
    _state.value = UpdateState.Downloading(info, 0, info.size)
    scope.launch {
      val p = platform ?: return@launch
      try {
        val file = download(p, info)
        _state.value = UpdateState.Ready(info, file)
        install()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Throwable) {
        val saved = File(updatesDir(p), info.assetName + ".part").let { it.isFile && it.length() > 0 }
        _state.value = UpdateState.Failed(
          AppUpdateLogic.describe(e) + if (saved) " What was already downloaded is saved." else "",
          resumeInfo = if (saved) info else null,
        )
      }
    }
  }

  /** Carries on a download that stopped, from the bytes already saved. */
  fun resumeDownload(info: UpdateInfo) {
    if (_state.value is UpdateState.Downloading) return
    _state.value = UpdateState.Available(info)
    downloadAndInstall()
  }

  private suspend fun download(p: UpdatePlatform, info: UpdateInfo): File {
    val dir = updatesDir(p)
    require(AppUpdateLogic.isSafeAssetFileName(info.assetName)) { "Unsafe update package filename." }
    // Keep only this release's files (finished file, partial file and their markers).
    dir.listFiles()?.filter { !it.name.startsWith(info.assetName) && it.name != SAVED }?.forEach { it.delete() }
    val target = SafeFileNames.resolveInsideDir(dir, info.assetName)
    val okFile = SafeFileNames.resolveInsideDir(dir, info.assetName + ".ok")
    val part = SafeFileNames.resolveInsideDir(dir, info.assetName + ".part")
    val partKey = SafeFileNames.resolveInsideDir(dir, info.assetName + ".part.key")
    val key = AppUpdateLogic.cacheKey(info)
    val token = p.authToken

    // The checksum list is small but is needed; on a bad connection it is retried like the download itself.
    val expected: String? = info.checksumsUrl?.let { url ->
      val text = getText(AppUpdateLogic.downloadUrl(url, info.checksumsApiUrl, token), "application/octet-stream")
      AppUpdateLogic.parseChecksums(text)[info.assetName]
    }

    // A verified copy from an earlier attempt (installer cancelled, app closed) is used as it is.
    if (target.isFile) {
      val good = if (expected != null) sha256(target) == expected
      else okFile.isFile && okFile.readText() == key && (info.size <= 0 || target.length() == info.size)
      if (good && p.validate(target) == null) return target
      target.delete(); okFile.delete()
    }
    File(dir, SAVED).delete()

    // Resume only a partial file that belongs to exactly this release.
    val resumable = part.isFile && partKey.isFile && partKey.readText() == key
    if (!resumable) { part.delete(); partKey.writeText(key) }
    if (info.size > 0) {
      val need = info.size - part.length() + 16L * 1024 * 1024
      val free = dir.usableSpace
      if (free in 1 until need) {
        error("Not enough free storage for the update. Free up about ${AppUpdateLogic.formatMb(need)} and try again.")
      }
    }

    val url = AppUpdateLogic.downloadUrl(info.assetUrl, info.assetApiUrl, token)
    var lastTick = 0L
    withRetry(
      DOWNLOAD_ATTEMPTS,
      onWait = { attempt, waitMs ->
        _state.value = UpdateState.Downloading(
          info, part.length(), info.size,
          waiting = "Connection lost. Trying again in ${(waitMs + 999) / 1000}s (${attempt + 1} of $DOWNLOAD_ATTEMPTS)…",
        )
      },
    ) {
      // Android may empty its cache folders when storage runs low, even in the middle of a download.
      updatesDir(p)
      if (!partKey.isFile) { part.delete(); partKey.writeText(key) }
      var have = part.length()
      if (info.size > 0 && have > info.size) { part.delete(); have = 0L }
      if (info.size > 0 && have == info.size) return@withRetry Unit
      val c = open(url, "application/octet-stream", rangeFrom = have)
      try {
        val code = c.responseCode
        val append = when (code) {
          206 -> {
            if (AppUpdateLogic.contentRangeStart(c.getHeaderField("Content-Range")) != have) {
              part.delete()
              throw IOException("The server resumed at the wrong place.")
            }
            true
          }
          200 -> false // the server ignored the range, so the whole file is coming again
          416 -> { part.delete(); throw IOException("The saved part did not match; starting again.") }
          else -> throw HttpStatusException(code, AppUpdateLogic.describeHttp(code, hasToken))
        }
        var done = if (append) have else 0L
        val len = c.contentLengthLong
        val total = if (info.size > 0) info.size else if (len > 0) done + len else 0L
        _state.value = UpdateState.Downloading(info, done, total)
        c.inputStream.use { input ->
          FileOutputStream(part, append).use { out ->
            val buf = ByteArray(64 * 1024)
            while (true) {
              val n = input.read(buf)
              if (n < 0) break
              out.write(buf, 0, n)
              done += n
              val now = System.currentTimeMillis()
              if (now - lastTick > 200) { lastTick = now; _state.value = UpdateState.Downloading(info, done, total) }
            }
          }
        }
        if (total > 0 && part.length() != total) throw IOException("The connection dropped before the download finished.")
      } finally { c.disconnect() }
      Unit
    }

    if (expected != null && sha256(part) != expected) {
      part.delete(); partKey.delete()
      error("The downloaded file failed its safety check. Try again.")
    }
    target.delete()
    if (!part.renameTo(target)) error("Could not save the update.")
    partKey.delete()
    p.validate(target)?.let { message -> target.delete(); error(message) }
    okFile.writeText(key)
    File(dir, SAVED).writeText(
      JSONObject().put("sha", info.latestSha).put("asset", info.assetName).put("url", info.assetUrl).put("size", info.size).toString(),
    )
    return target
  }

  /** Starts the system installer for a file that is already downloaded. */
  fun install() {
    val ready = _state.value as? UpdateState.Ready ?: return
    val p = platform ?: return
    val problem = runCatching { p.validate(ready.file) }.getOrNull()
    if (problem != null) {
      ready.file.delete()
      File(ready.file.path + ".ok").delete()
      _state.value = UpdateState.Failed(problem)
      return
    }
    val waiting = runCatching { p.needsInstallPermission() }.getOrDefault(false)
    val note = runCatching { p.install(ready.file) }.getOrElse { it.message ?: "Could not start the installer." }
    _state.value = ready.copy(note = note.orEmpty(), awaitingPermission = waiting)
  }

  /** Call when the app comes back to the front: carries on installing once the user has allowed it. */
  fun resumePendingInstall() {
    val ready = _state.value as? UpdateState.Ready ?: return
    val p = platform ?: return
    if (ready.awaitingPermission && !runCatching { p.needsInstallPermission() }.getOrDefault(true)) install()
  }

  fun reset() { if (_state.value !is UpdateState.Downloading) _state.value = UpdateState.Idle }

  private fun sha256(f: File): String {
    val md = MessageDigest.getInstance("SHA-256")
    f.inputStream().use { s ->
      val buf = ByteArray(64 * 1024)
      while (true) { val n = s.read(buf); if (n < 0) break; md.update(buf, 0, n) }
    }
    return md.digest().joinToString("") { "%02x".format(it) }
  }
}
