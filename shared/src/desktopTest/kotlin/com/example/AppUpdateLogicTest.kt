package com.example

import com.example.util.AppUpdateLogic as L
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateLogicTest {
  private val sha = "da9ebf0b53bb1d63c038de1e7737a75caa5b3cec"

  @Test fun sameCommitAcceptsShortAndFullShas() {
    assertTrue(L.sameCommit(sha, "da9ebf0"))
    assertTrue(L.sameCommit("DA9EBF0", sha))
    assertFalse(L.sameCommit(sha, "2efd475"))
    assertFalse(L.sameCommit("dev", sha))
    assertFalse(L.sameCommit("", ""))
  }

  @Test fun updateIsOfferedOnlyForADifferentCommit() {
    assertTrue(L.updateAvailable("2efd475", sha))
    assertFalse(L.updateAvailable("da9ebf0", sha))
    assertTrue(L.updateAvailable("dev", sha))
  }

  @Test fun parsesLightweightAndAnnotatedTagRefs() {
    val light = L.parseTagRef("""{"ref":"refs/tags/latest","object":{"sha":"$sha","type":"commit","url":"u"}}""")!!
    assertEquals(sha, light.sha); assertFalse(light.isAnnotatedTag)
    val tag = L.parseTagRef("""{"object":{"sha":"abc1234","type":"tag","url":"https://x/tags/abc"}}""")!!
    assertTrue(tag.isAnnotatedTag); assertEquals("https://x/tags/abc", tag.objectUrl)
    assertEquals(sha, L.parseTagObjectCommit("""{"object":{"sha":"$sha","type":"commit"}}"""))
    assertNull(L.parseTagRef("not json"))
  }

  @Test fun readsTheCommitFromTheReleaseNotes() {
    assertEquals("da9ebf0", L.shaInReleaseBody("Latest Android APK build from `main` (`da9ebf0`).\n\n- **Signing**"))
    assertNull(L.shaInReleaseBody("no commit here"))
  }

  private fun release(body: String, apk: String, exe: String) = L.parseRelease(
    """{"body":${org.json.JSONObject.quote(body)},"assets":[
      {"name":"GullZubair-Sarim-release.apk","browser_download_url":"https://x/a.apk","size":10,"updated_at":"$apk"},
      {"name":"Sarim-Desktop-windows.exe","browser_download_url":"https://x/w.exe","size":20,"updated_at":"$exe"}]}""",
  )!!

  @Test fun androidReleaseIsReadyWhenTheNotesNameTheTaggedCommit() {
    val r = release("from `main` (`da9ebf0`).", "2026-12-07T02:13:16Z", "2026-12-06T10:00:00Z")
    assertTrue(L.isPublished(r, sha, r.assets[0]))
  }

  @Test fun releaseIsNotReadyWhileTheNotesStillNameAnOlderCommit() {
    val r = release("from `main` (`2efd475`).", "2026-12-07T02:13:16Z", "2026-12-07T02:15:19Z")
    assertFalse(L.isPublished(r, sha, r.assets[0]))
  }

  @Test fun desktopFileOlderThanTheApkMeansItIsStillBeingAttached() {
    val old = release("from `main` (`da9ebf0`).", "2026-12-07T02:13:16Z", "2026-12-06T10:00:00Z")
    assertFalse(L.isPublished(old, sha, old.assets[1]))
    val fresh = release("from `main` (`da9ebf0`).", "2026-12-07T02:13:16Z", "2026-12-07T02:15:19Z")
    assertTrue(L.isPublished(fresh, sha, fresh.assets[1]))
  }

  @Test fun parsesSha256sumLines() {
    val h = "a".repeat(64)
    val m = L.parseChecksums("$h  GullZubair-Sarim-release.apk\n${"B".repeat(64)} *Other.apk\nbad line\n")
    assertEquals(h, m["GullZubair-Sarim-release.apk"])
    assertEquals("b".repeat(64), m["Other.apk"])
    assertEquals(2, m.size)
  }

  @Test fun formatsDownloadSize() {
    assertEquals("24.3 MB", L.formatMb(25_463_874))
  }

  @Test fun retryWaitsGrowThenStopAtTwentySeconds() {
    assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 20_000L, 20_000L), (0..6).map { L.backoffMs(it) })
  }

  @Test fun onlyConnectionProblemsAndBusyServersAreRetried() {
    assertTrue(L.isRetryable(java.net.SocketTimeoutException()))
    assertTrue(L.isRetryable(java.io.IOException("reset")))
    assertTrue(L.isRetryable(com.example.util.HttpStatusException(503, "busy")))
    assertTrue(L.isRetryable(com.example.util.HttpStatusException(429, "slow down")))
    assertFalse(L.isRetryable(com.example.util.HttpStatusException(404, "gone")))
    assertFalse(L.isRetryable(IllegalStateException("bad file")))
  }

  @Test fun tokenGoesOnlyToTheGithubApi() {
    assertTrue(L.shouldSendToken("https://api.github.com/repos/o/r/releases/assets/1"))
    assertFalse(L.shouldSendToken("https://objects.githubusercontent.com/x?sig=1"))
    assertFalse(L.shouldSendToken("https://github.com/o/r/releases/download/latest/a.apk"))
    assertFalse(L.shouldSendToken("not a url"))
  }

  @Test fun privateRepoUsesTheApiAssetUrlOnlyWithAToken() {
    assertEquals("https://api/1", L.downloadUrl("https://browser/a.apk", "https://api/1", "tok"))
    assertEquals("https://browser/a.apk", L.downloadUrl("https://browser/a.apk", "https://api/1", null))
    assertEquals("https://browser/a.apk", L.downloadUrl("https://browser/a.apk", "", "tok"))
  }

  @Test fun readsTheStartOfAResumedRange() {
    assertEquals(1000L, L.contentRangeStart("bytes 1000-24999/25000"))
    assertNull(L.contentRangeStart("bytes */25000"))
    assertNull(L.contentRangeStart(null))
  }

  @Test fun releaseJsonKeepsTheApiAssetUrl() {
    val r = L.parseRelease("""{"body":"","assets":[{"name":"a.apk","browser_download_url":"https://b/a.apk","url":"https://api/9","size":5,"updated_at":"t"}]}""")!!
    assertEquals("https://api/9", r.assets[0].apiUrl)
  }

  @Test fun partialFilesAreOnlyResumedForTheSameRelease() {
    fun info(sha: String, size: Long) = com.example.util.UpdateInfo(sha, "a.apk", "u", size, null, null)
    assertEquals(L.cacheKey(info("da9ebf0", 10)), L.cacheKey(info("da9ebf0", 10)))
    assertFalse(L.cacheKey(info("da9ebf0", 10)) == L.cacheKey(info("2efd475", 10)))
    assertFalse(L.cacheKey(info("da9ebf0", 10)) == L.cacheKey(info("da9ebf0", 11)))
  }

  @Test fun errorsAreExplainedInPlainWords() {
    assertEquals("No internet connection. Check your network and try again.", L.describe(java.net.UnknownHostException("x")))
    assertTrue(L.describeHttp(404, hasToken = false).contains("private"))
    assertTrue(L.describeHttp(403, hasToken = true).contains("limiting"))
  }
}
