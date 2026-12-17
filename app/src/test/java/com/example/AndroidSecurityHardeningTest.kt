package com.example

import com.example.security.AndroidIntegrityGuard
import com.example.security.IntegritySignals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidSecurityHardeningTest {

  private fun baseReleaseSignals() = IntegritySignals(
    isReleaseBuild = true,
    isTestHarness = false,
    actualPackageName = "com.gullzubair.sarim",
    expectedPackageName = "com.gullzubair.sarim",
    isDebuggableFlagSet = false,
    isDebuggerAttached = false,
    tracerPid = 0,
    hookArtifacts = emptyList(),
    signerSha256 = listOf("a".repeat(64)),
    pinnedSignerSha256 = listOf("a".repeat(64)),
  )

  @Test
  fun expectedPackageNameDecodesWithoutPlaintextMatchBypass() {
    assertEquals("com.gullzubair.sarim", AndroidIntegrityGuard.expectedPackageName())
  }

  @Test
  fun releaseBuildWithValidPackageAndSignatureIsTrusted() {
    val report = AndroidIntegrityGuard.evaluatePolicy(baseReleaseSignals())
    assertTrue(report.isTrusted)
    assertTrue(report.reasons.isEmpty())
  }

  @Test
  fun clonedPackageIdIsRejected() {
    val report = AndroidIntegrityGuard.evaluatePolicy(
      baseReleaseSignals().copy(actualPackageName = "com.clone.sarim"),
    )
    assertFalse(report.isTrusted)
    assertTrue(report.reasons.any { "Package" in it })
  }

  @Test
  fun reSignedApkWithMismatchedCertificateIsRejected() {
    val report = AndroidIntegrityGuard.evaluatePolicy(
      baseReleaseSignals().copy(signerSha256 = listOf("b".repeat(64))),
    )
    assertFalse(report.isTrusted)
    assertTrue(report.reasons.any { "signature" in it })
  }

  @Test
  fun releaseBuildWithDebuggableDebuggerTracerOrHooksIsRejected() {
    assertFalse(AndroidIntegrityGuard.evaluatePolicy(baseReleaseSignals().copy(isDebuggableFlagSet = true)).isTrusted)
    assertFalse(AndroidIntegrityGuard.evaluatePolicy(baseReleaseSignals().copy(isDebuggerAttached = true)).isTrusted)
    assertFalse(AndroidIntegrityGuard.evaluatePolicy(baseReleaseSignals().copy(tracerPid = 4219)).isTrusted)
    assertFalse(AndroidIntegrityGuard.evaluatePolicy(baseReleaseSignals().copy(hookArtifacts = listOf("frida-agent"))).isTrusted)
  }

  @Test
  fun testHarnessBypassAllowsUnitTestsToRunSafely() {
    val report = AndroidIntegrityGuard.evaluatePolicy(
      baseReleaseSignals().copy(
        isTestHarness = true,
        actualPackageName = "com.gullzubair.sarim.test",
        signerSha256 = emptyList(),
      ),
    )
    assertTrue(report.isTrusted)
  }

  @Test
  fun sharesMatchingSignerRequiresNonEmptyMatchingDigest() {
    assertTrue(AndroidIntegrityGuard.sharesMatchingSigner(listOf("abc", "def"), listOf("def")))
    assertFalse(AndroidIntegrityGuard.sharesMatchingSigner(listOf("abc"), listOf("xyz")))
    assertFalse(AndroidIntegrityGuard.sharesMatchingSigner(emptyList(), listOf("abc")))
    assertFalse(AndroidIntegrityGuard.sharesMatchingSigner(listOf("abc"), emptyList()))
  }
}
