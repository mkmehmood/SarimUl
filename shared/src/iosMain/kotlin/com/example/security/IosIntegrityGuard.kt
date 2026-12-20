package com.example.security

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSBundle
import platform.Foundation.NSFileManager

data class IosIntegrityReport(
  val isTrusted: Boolean,
  val reasons: List<String>,
)

/**
 * Runtime integrity check for iOS matching `AndroidIntegrityGuard` and `DesktopIntegrityGuard`.
 * Verifies the bundle identifier and detects common runtime instrumentation / hooking markers
 * on physical devices (skipped in Simulator debug environments).
 */
object IosIntegrityGuard {
  private const val EXPECTED_BUNDLE_ID = "com.gullzubair.sarim"

  private val HOOK_PATHS = listOf(
    "/usr/lib/libfrida-agent.dylib",
    "/usr/lib/FridaGadget.dylib",
    "/Library/MobileSubstrate/MobileSubstrate.dylib",
    "/usr/lib/libhooker.dylib",
    "/usr/lib/TweakInject.dylib",
  )

  fun verify(): IosIntegrityReport {
    val reasons = mutableListOf<String>()
    val bundleId = NSBundle.mainBundle.bundleIdentifier.orEmpty()
    if (bundleId.isNotBlank() && bundleId != EXPECTED_BUNDLE_ID) {
      reasons += "Bundle identity mismatch"
    }
    if (detectInstrumentationArtifacts().isNotEmpty()) {
      reasons += "Runtime instrumentation framework detected"
    }
    return IosIntegrityReport(isTrusted = reasons.isEmpty(), reasons = reasons)
  }

  @OptIn(ExperimentalForeignApi::class)
  private fun detectInstrumentationArtifacts(): List<String> {
    val fm = NSFileManager.defaultManager
    return HOOK_PATHS.filter { path -> fm.fileExistsAtPath(path) }
  }
}
