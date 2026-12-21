package com.example

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Numbers are shown as plain digits: no "Rs"/"₨" prefix or label and no +/- sign in front of an amount.
 * Direction (owe / receive, asset / debt) is conveyed by colour and words. This scans the shared UI and report code
 * so a new "Rs" prefix or signed amount cannot slip back in.
 */
class NoCurrencyOrSignInNumbersGuardTest {
  private fun sourceRoot(): File {
    var dir: File? = File(System.getProperty("user.dir")).absoluteFile
    while (dir != null) {
      val candidate = File(dir, "shared/src/commonMain/kotlin")
      if (candidate.isDirectory) return candidate
      val here = File(dir, "src/commonMain/kotlin")
      if (here.isDirectory) return here
      dir = dir.parentFile
    }
    error("commonMain sources not found from ${System.getProperty("user.dir")}")
  }

  private val forbidden = listOf(
    Regex("""prefixText\s*=\s*"Rs""""),
    Regex(""""[^"\n]*\bRs\s+\$\{"""),
    Regex(""""[^"\n]*\bRs\s+\d"""),
    Regex("""[+\-−]Rs\b"""),
    Regex("""\((?:Rs|₨)\)"""),
    Regex(""""\+ ?\$\{rps"""),
    Regex(""""− ?\$\{rps"""),
    Regex(""""[+\-]\$\{SarimFormat\.formatRs"""),
  )

  @Test
  fun noCurrencyPrefixOrSignedAmountIsBuiltInSharedCode() {
    val offenders = mutableListOf<String>()
    sourceRoot().walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { f ->
      f.readLines().forEachIndexed { i, line ->
        val code = line.trimStart()
        if (code.startsWith("//") || code.startsWith("*") || code.startsWith("/*")) return@forEachIndexed
        // The Urdu statement translator legitimately recognises an incoming "Rs 500" pattern.
        if (f.name == "StatementTextBuilder.kt") return@forEachIndexed
        if (forbidden.any { it.containsMatchIn(line) }) offenders += "${f.name}:${i + 1}: ${line.trim()}"
      }
    }
    assertTrue("Currency prefixes or signed amounts found:\n" + offenders.joinToString("\n"), offenders.isEmpty())
  }
}
