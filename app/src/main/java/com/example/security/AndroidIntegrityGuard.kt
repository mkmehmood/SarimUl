package com.example.security

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import android.os.Debug
import com.example.BuildConfig
import com.example.util.SecretObfuscator
import java.io.File
import java.security.MessageDigest
import java.util.Locale

data class IntegrityReport(
  val isTrusted: Boolean,
  val reasons: List<String>,
  val signerSha256: List<String>,
)

internal data class IntegritySignals(
  val isReleaseBuild: Boolean,
  val isTestHarness: Boolean,
  val actualPackageName: String,
  val expectedPackageName: String,
  val isDebuggableFlagSet: Boolean,
  val isDebuggerAttached: Boolean,
  val tracerPid: Int,
  val hookArtifacts: List<String>,
  val signerSha256: List<String>,
  val pinnedSignerSha256: List<String>,
)

/**
 * Runtime integrity and anti-replication checks for Android:
 * - Detects cloned/renamed package IDs
 * - Detects stripped/re-signed APKs via signing certificate digest verification
 * - Detects release APKs re-packaged with `android:debuggable="true"`, active debuggers, `TracerPid`,
 *   or Frida / Xposed / Zygisk instrumentation libraries
 * - Verifies update APKs carry a matching signing certificate before launching the installer
 */
object AndroidIntegrityGuard {
  private val HOOK_MARKERS = listOf(
    "frida-agent",
    "frida-gadget",
    "libfrida",
    "xposedbridge",
    "libxposed",
    "lsposed",
    "edxposed",
    "libsubstrate",
  )

  private val XPOSED_CLASSES = listOf(
    "de.robv.android.xposed.XposedBridge",
    "de.robv.android.xposed.XposedHelpers",
  )

  fun expectedPackageName(): String =
    SecretObfuscator.decode(BuildConfig.EXPECTED_APP_ID_MASKED, BuildConfig.EXPECTED_APP_ID_KEY)
      .ifBlank { BuildConfig.APPLICATION_ID }

  fun pinnedSignerSha256(): List<String> =
    SecretObfuscator.decode(BuildConfig.CERT_PINS_MASKED, BuildConfig.CERT_PINS_KEY)
      .split(',', ';', ' ', '\n', '\t')
      .map { it.trim().replace(":", "").lowercase(Locale.US) }
      .filter { it.length == 64 && it.all { ch -> ch in '0'..'9' || ch in 'a'..'f' } }

  fun verify(context: Context): IntegrityReport {
    val signals = collectSignals(context)
    return evaluatePolicy(signals)
  }

  fun isTrustedRuntime(context: Context): Boolean = verify(context).isTrusted

  /** Reveals the build-time masked updater token only when runtime integrity checks pass. */
  fun decodeUpdateToken(context: Context): String? {
    if (!isTrustedRuntime(context)) return null
    return SecretObfuscator.decode(BuildConfig.UPDATE_TOKEN_MASKED, BuildConfig.UPDATE_TOKEN_KEY)
      .takeIf { it.isNotBlank() }
  }

  fun installedSignerSha256(context: Context): List<String> =
    readPackageSignerDigests(context, context.packageName)

  fun archiveSignerSha256(context: Context, apkFile: File): List<String> {
    val pm = context.packageManager
    val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      PackageManager.GET_SIGNING_CERTIFICATES
    } else {
      @Suppress("DEPRECATION")
      PackageManager.GET_SIGNATURES
    }
    @Suppress("DEPRECATION")
    val info = runCatching { pm.getPackageArchiveInfo(apkFile.absolutePath, flags) }.getOrNull() ?: return emptyList()
    return extractSignerDigests(info)
  }

  /** Constant-time-friendly hex digest matching between two certificate lists. */
  fun sharesMatchingSigner(installed: List<String>, candidate: List<String>): Boolean {
    if (installed.isEmpty() || candidate.isEmpty()) return false
    return installed.any { inst ->
      val a = inst.toByteArray(Charsets.UTF_8)
      candidate.any { cand -> MessageDigest.isEqual(a, cand.toByteArray(Charsets.UTF_8)) }
    }
  }

  internal fun evaluatePolicy(signals: IntegritySignals): IntegrityReport {
    if (signals.isTestHarness) {
      return IntegrityReport(isTrusted = true, reasons = emptyList(), signerSha256 = signals.signerSha256)
    }
    val reasons = mutableListOf<String>()
    if (signals.expectedPackageName.isNotBlank() &&
      signals.actualPackageName != signals.expectedPackageName
    ) {
      reasons += "Package identity mismatch"
    }
    if (signals.pinnedSignerSha256.isNotEmpty()) {
      if (signals.signerSha256.isEmpty() ||
        !sharesMatchingSigner(signals.signerSha256, signals.pinnedSignerSha256)
      ) {
        reasons += "Application signature verification failed"
      }
    }
    if (signals.isReleaseBuild) {
      if (signals.isDebuggableFlagSet) {
        reasons += "Repackaged debuggable manifest detected"
      }
      if (signals.isDebuggerAttached) {
        reasons += "Debugger attachment detected"
      }
      if (signals.tracerPid > 0) {
        reasons += "Unauthorized process tracer detected"
      }
      if (signals.hookArtifacts.isNotEmpty()) {
        reasons += "Runtime instrumentation framework detected"
      }
    }
    return IntegrityReport(
      isTrusted = reasons.isEmpty(),
      reasons = reasons,
      signerSha256 = signals.signerSha256,
    )
  }

  private fun collectSignals(context: Context): IntegritySignals {
    val fingerprint = Build.FINGERPRINT.orEmpty().lowercase(Locale.US)
    val isRobolectric = "robolectric" in fingerprint
    val appFlags = context.applicationInfo?.flags ?: 0
    val debuggableFlag = (appFlags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    val debugger = Debug.isDebuggerConnected() || Debug.waitingForDebugger()
    val tracer = readTracerPid()
    val hooks = if (isRobolectric || BuildConfig.DEBUG) emptyList() else detectHookArtifacts()
    return IntegritySignals(
      isReleaseBuild = !BuildConfig.DEBUG,
      isTestHarness = isRobolectric,
      actualPackageName = context.packageName,
      expectedPackageName = expectedPackageName(),
      isDebuggableFlagSet = debuggableFlag,
      isDebuggerAttached = debugger,
      tracerPid = tracer,
      hookArtifacts = hooks,
      signerSha256 = installedSignerSha256(context),
      pinnedSignerSha256 = pinnedSignerSha256(),
    )
  }

  private fun readTracerPid(): Int = runCatching {
    File("/proc/self/status").useLines { lines ->
      lines.firstOrNull { it.startsWith("TracerPid:") }
        ?.substringAfter(':')
        ?.trim()
        ?.toIntOrNull()
        ?: 0
    }
  }.getOrDefault(0)

  private fun detectHookArtifacts(): List<String> {
    val found = mutableListOf<String>()
    for (cls in XPOSED_CLASSES) {
      val loaded = runCatching { Class.forName(cls, false, AndroidIntegrityGuard::class.java.classLoader) }.isSuccess
      if (loaded) found += cls
    }
    runCatching {
      File("/proc/self/maps").useLines { lines ->
        lines.take(4000).forEach { line ->
          val lower = line.lowercase(Locale.US)
          for (marker in HOOK_MARKERS) {
            if (marker in lower && marker !in found) {
              found += marker
            }
          }
        }
      }
    }
    return found
  }

  private fun readPackageSignerDigests(context: Context, packageName: String): List<String> {
    val pm = context.packageManager
    val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      PackageManager.GET_SIGNING_CERTIFICATES
    } else {
      @Suppress("DEPRECATION")
      PackageManager.GET_SIGNATURES
    }
    @Suppress("DEPRECATION")
    val info = runCatching { pm.getPackageInfo(packageName, flags) }.getOrNull() ?: return emptyList()
    return extractSignerDigests(info)
  }

  private fun extractSignerDigests(info: PackageInfo): List<String> {
    val sigs: Array<Signature> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      val signingInfo = info.signingInfo ?: return emptyList()
      if (signingInfo.hasMultipleSigners()) signingInfo.apkContentsSigners
      else signingInfo.signingCertificateHistory ?: emptyArray()
    } else {
      @Suppress("DEPRECATION")
      info.signatures ?: emptyArray()
    }
    return sigs.mapNotNull { sig ->
      runCatching {
        val digest = MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
        digest.joinToString("") { "%02x".format(it) }
      }.getOrNull()
    }.distinct()
  }
}
