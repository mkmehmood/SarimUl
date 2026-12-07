package com.example.desktop

import java.lang.management.ManagementFactory
import java.util.Locale

data class DesktopIntegrityReport(
  val isTrusted: Boolean,
  val reasons: List<String>,
)

internal data class DesktopIntegritySignals(
  val isPackagedRelease: Boolean,
  val isTestRunner: Boolean,
  val jvmInputArgs: List<String>,
)

/**
 * Runtime integrity and anti-debugger/agent guard for packaged Compose Desktop releases.
 * Dev runs (`gradle run`) and unit-test JVMs are allowed so development & CI remain seamless,
 * while packaged distributions (`jpackage.app-path`) block JDWP debugging and runtime agents.
 */
object DesktopIntegrityGuard {
  private val DEBUG_AGENT_PREFIXES = listOf(
    "-agentlib:jdwp",
    "-xdebug",
    "-xrunjdwp",
    "-javaagent:",
    "-agentlib:",
    "-agentpath:",
  )

  fun verify(): DesktopIntegrityReport {
    val jvmArgs = runCatching { ManagementFactory.getRuntimeMXBean().inputArguments }.getOrDefault(emptyList())
    val isPackaged = !System.getProperty("jpackage.app-path").isNullOrBlank()
    val isTest = isRunningUnderTestRunner()
    return evaluatePolicy(
      DesktopIntegritySignals(
        isPackagedRelease = isPackaged,
        isTestRunner = isTest,
        jvmInputArgs = jvmArgs,
      ),
    )
  }

  internal fun evaluatePolicy(signals: DesktopIntegritySignals): DesktopIntegrityReport {
    if (signals.isTestRunner || !signals.isPackagedRelease) {
      return DesktopIntegrityReport(isTrusted = true, reasons = emptyList())
    }
    val reasons = mutableListOf<String>()
    val suspicious = signals.jvmInputArgs.filter { arg ->
      val lower = arg.trim().lowercase(Locale.US)
      DEBUG_AGENT_PREFIXES.any { prefix -> lower.startsWith(prefix) }
    }
    if (suspicious.isNotEmpty()) {
      reasons += "Unauthorized JVM debugger or instrumentation agent attached"
    }
    return DesktopIntegrityReport(
      isTrusted = reasons.isEmpty(),
      reasons = reasons,
    )
  }

  private fun isRunningUnderTestRunner(): Boolean {
    val stack = Thread.currentThread().stackTrace
    return stack.any { f ->
      val cls = f.className
      cls.startsWith("org.junit.") || cls.startsWith("worker.org.gradle.") || cls.startsWith("kotlin.test.")
    }
  }
}
