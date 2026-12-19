package com.example

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The customer ledger (CustomerDetailScreens.kt), the Sales tab and the Rep tab show no
 * status pills (PAID / PENDING / SETTLED / PARTIAL / COLLECTION / MONEY OUT / REP RETURN /
 * RECONCILED RET / TRANSFER) and no record badges (EDITED / MERGED / created-by / rep /
 * transfer / OLD DEBT) on their history rows. These checks keep them from coming back.
 */
class HistoryPillsRemovedTest {

  private val uiRoot = "shared/src/commonMain/kotlin/com/example/ui"

  /** Unit tests run with the module dir (app/) as cwd; walk up to the repo root. */
  private fun source(relative: String): String {
    var dir: File? = File("").absoluteFile
    while (dir != null) {
      val f = File(dir, relative)
      if (f.isFile) return f.readText()
      dir = dir.parentFile
    }
    throw AssertionError("Source file not found: $relative")
  }

  /** Text of every `name(...)` call in [src], parentheses balanced. */
  private fun callsOf(name: String, src: String): List<String> {
    val calls = mutableListOf<String>()
    var from = 0
    while (true) {
      val start = src.indexOf("$name(", from)
      if (start < 0) break
      var i = start + "$name(".length
      var depth = 1
      while (i < src.length && depth > 0) {
        when (src[i]) { '(' -> depth++; ')' -> depth-- }
        i++
      }
      calls += src.substring(start, i)
      from = i
    }
    return calls
  }

  private fun assertNoPills(file: String) {
    val calls = callsOf("HistoryRecordDisplay", source("$uiRoot/$file"))
    assertTrue("$file should build history rows with HistoryRecordDisplay", calls.isNotEmpty())
    calls.forEach { call ->
      assertFalse("$file history rows must not set a status pill:\n$call", Regex("""\bchipText\s*=""").containsMatchIn(call))
      assertFalse("$file history rows must not set a pill colour:\n$call", Regex("""\bchipColor\s*=""").containsMatchIn(call))
      assertFalse("$file history rows must not set record badges:\n$call", Regex("""\bbadges\s*=""").containsMatchIn(call))
    }
  }

  @Test
  fun customerLedgerRowsHaveNoPillsOrBadges() = assertNoPills("screens/CustomerDetailScreens.kt")

  @Test
  fun customerLedgerNoLongerBuildsStatusPillLabels() {
    val full = source("$uiRoot/screens/CustomerDetailScreens.kt")
    // The balance stamp on the header summary card is not a history-row pill.
    val src = callsOf("LedgerSummaryCard", full).fold(full) { rest, card -> rest.replace(card, "") }
    listOf("\"RECONCILED RET\"", "\"REP RETURN\"", "\"MONEY OUT\"", "\"PAID\"", "\"PENDING\"", "\"SETTLED\"", "\"PARTIAL (").forEach {
      assertFalse("Customer ledger should not build the $it pill", src.contains(it))
    }
    assertFalse("Customer ledger should not build record badges", src.contains("recordBadges("))
  }

  @Test
  fun customerLedgerEntryDetailsHaveNoPartialPaymentLines() {
    val src = source("$uiRoot/screens/CustomerDetailScreens.kt")
    listOf("\"Paid so far\"", "\"Remaining due\"", "partialPaymentReceived").forEach {
      assertFalse("Customer ledger entry details should not include $it", src.contains(it))
    }
  }

  @Test
  fun salesTabRowsHaveNoPillsOrBadges() = assertNoPills("tabs/SalesTab.kt")

  @Test
  fun repTabRowsHaveNoPillsOrBadges() = assertNoPills("tabs/RepSalesTab.kt")

  @Test
  fun manualMarkPaidButtonsAreRemovedFromUi() {
    listOf("tabs/SalesTab.kt", "tabs/RepSalesTab.kt", "screens/CustomerDetailScreens.kt").forEach { rel ->
      val src = source("$uiRoot/$rel")
      assertFalse("$rel must not contain manual Mark Paid button", src.contains("Mark Paid"))
      assertFalse("$rel must not contain manual Mark Unpaid button", src.contains("Mark Unpaid"))
    }
  }
}
