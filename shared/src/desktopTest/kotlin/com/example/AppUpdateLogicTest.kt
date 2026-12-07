package com.example

import com.example.util.AppUpdateLogic as L
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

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
    val light = L.parseTagRef("""{"ref":"refs/tags/latest","object":{"sha":"$sha","type":"commit","url":"u"}}""")
    assertNotNull(light); assertEquals(sha, light.sha); assertFalse(light.isAnnotatedTag)
    val tag = L.parseTagRef("""{"object":{"sha":"abc1234","type":"tag","url":"https://x/tags/abc"}}""")
    assertNotNull(tag); assertTrue(tag.isAnnotatedTag); assertEquals("https://x/tags/abc", tag.objectUrl)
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
}
