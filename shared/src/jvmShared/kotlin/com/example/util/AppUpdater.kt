package com.example.util

import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** One release of the app found on GitHub. */
data class UpdateInfo(
  val latestSha: String,
  val assetName: String,
  val assetUrl: String,
  val size: Long,
  val checksumsUrl: String?,
  val checksumsName: String?,
)

sealed interface UpdateState {
  data object Idle : UpdateState
  data object Checking : UpdateState
  data object UpToDate : UpdateState
  /** The release is still being published (the tag moved but the files are not all uploaded yet). */
  data object Publishing : UpdateState
  data class Available(val info: UpdateInfo) : UpdateState
  data class Downloading(val info: UpdateInfo, val done: Long, val total: Long) : UpdateState
  /** Downloaded and verified; [note] says what happened when installing was attempted. */
  data class Ready(val info: UpdateInfo, val file: File, val note: String = "") : UpdateState
  data class Failed(val message: String) : UpdateState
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
}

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

  data class Asset(val name: String, val url: String, val size: Long, val updatedAt: String)
  data class Release(val body: String, val assets: List<Asset>)

  fun parseRelease(json: String): Release? = runCatching {
    val o = JSONObject(json)
    val arr = o.getJSONArray("assets")
    Release(
      body = o.optString("body"),
      assets = (0 until arr.length()).map { i ->
        val a = arr.getJSONObject(i)
        Asset(a.getString("name"), a.getString("browser_download_url"), a.optLong("size"), a.optString("updated_at"))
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

  fun formatMb(bytes: Long): String = String.format(java.util.Locale.US, "%.1f MB", bytes / 1_048_576.0)
}

/**
 * Checks the repository's rolling "latest" release, downloads the file for this device, verifies it and
 * hands it to the platform installer. Shared by Android and desktop.
 */
object AppUpdater {
  @Volatile var platform: UpdatePlatform? = null
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
  val state: StateFlow<UpdateState> = _state.asStateFlow()

  val currentSha: String get() = platform?.currentSha ?: "dev"
  val isConfigured: Boolean get() = platform != null
  /** Local builds have no commit to compare with, so they are never prompted automatically. */
  val canAutoCheck: Boolean get() = platform?.currentSha?.let { it.length >= 7 && it != "dev" } == true

  private fun get(url: String, accept: String = "application/vnd.github+json"): String {
    val c = URL(url).openConnection() as HttpURLConnection
    c.connectTimeout = 15_000
    c.readTimeout = 30_000
    c.setRequestProperty("Accept", accept)
    c.setRequestProperty("User-Agent", "Sarim-Updater")
    c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
    try {
      if (c.responseCode !in 200..299) error("GitHub answered ${c.responseCode}")
      return c.inputStream.bufferedReader().use { it.readText() }
    } finally { c.disconnect() }
  }

  /** Looks for a newer build. Safe to call repeatedly; ignores calls while busy. */
  suspend fun check(): UpdateState {
    val p = platform ?: return UpdateState.Failed("Updates are not set up on this device.").also { _state.value = it }
    val busy = _state.value
    if (busy is UpdateState.Checking || busy is UpdateState.Downloading) return busy
    _state.value = UpdateState.Checking
    val result = withContext(Dispatchers.IO) {
      runCatching<UpdateState> {
        val ref = AppUpdateLogic.parseTagRef(get("${AppUpdateLogic.API}/git/ref/tags/${AppUpdateLogic.TAG}"))
          ?: error("Could not read the latest version.")
        val latest = if (ref.isAnnotatedTag) {
          AppUpdateLogic.parseTagObjectCommit(get(ref.objectUrl)) ?: error("Could not read the latest version.")
        } else ref.sha
        if (!AppUpdateLogic.updateAvailable(p.currentSha, latest)) return@runCatching UpdateState.UpToDate
        val release = AppUpdateLogic.parseRelease(get("${AppUpdateLogic.API}/releases/tags/${AppUpdateLogic.TAG}"))
          ?: error("Could not read the latest release.")
        val asset = release.assets.firstOrNull { it.name == p.assetName }
          ?: error("The latest release has no ${p.assetName} yet.")
        if (!AppUpdateLogic.isPublished(release, latest, asset)) return@runCatching UpdateState.Publishing
        val sums = release.assets.firstOrNull { it.name == p.checksumsName }
        UpdateState.Available(UpdateInfo(latest, asset.name, asset.url, asset.size, sums?.url, sums?.name))
      }.getOrElse { UpdateState.Failed(it.message ?: "Could not check for updates.") }
    }
    _state.value = result
    return result
  }

  /** Downloads and verifies the file, then starts the installer. Runs in the background. */
  fun downloadAndInstall() {
    val current = _state.value
    val info = (current as? UpdateState.Available)?.info ?: (current as? UpdateState.Ready)?.info ?: return
    if (current is UpdateState.Ready) { install(); return }
    scope.launch {
      val p = platform ?: return@launch
      runCatching {
        val dir = File(p.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.filter { it.name != info.assetName && it.name != info.assetName + ".part" }?.forEach { it.delete() }
        val target = File(dir, info.assetName)
        val expected = info.checksumsUrl?.let { url ->
          runCatching { AppUpdateLogic.parseChecksums(get(url, "*/*"))[info.assetName] }.getOrNull()
        }
        if (target.isFile && expected != null && sha256(target) == expected) return@runCatching target
        val part = File(dir, info.assetName + ".part").also { it.delete() }
        val c = URL(info.assetUrl).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 60_000
        c.setRequestProperty("User-Agent", "Sarim-Updater")
        try {
          if (c.responseCode !in 200..299) error("Download failed (${c.responseCode}).")
          val total = c.contentLengthLong.takeIf { it > 0 } ?: info.size
          var done = 0L
          var lastTick = 0L
          _state.value = UpdateState.Downloading(info, 0, total)
          c.inputStream.use { input ->
            FileOutputStream(part).use { out ->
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
          if (info.size > 0 && done != info.size) error("The download was incomplete. Try again.")
        } finally { c.disconnect() }
        if (expected != null && sha256(part) != expected) { part.delete(); error("The downloaded file failed its safety check. Try again.") }
        target.delete()
        if (!part.renameTo(target)) error("Could not save the update.")
        target
      }.onSuccess { file ->
        _state.value = UpdateState.Ready(info, file)
        install()
      }.onFailure { e ->
        _state.value = UpdateState.Failed(e.message ?: "Download failed.")
      }
    }
  }

  /** Starts the system installer for a file that is already downloaded. */
  fun install() {
    val ready = _state.value as? UpdateState.Ready ?: return
    val p = platform ?: return
    val note = runCatching { p.install(ready.file) }.getOrElse { it.message ?: "Could not start the installer." }
    _state.value = ready.copy(note = note.orEmpty())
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
