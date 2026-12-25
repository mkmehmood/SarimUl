package com.example

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Layout rules for standalone screens and histories, checked on the source:
 * - Save / Delete buttons sit above the history and below the entry form.
 * - Raw material purchase / distribution history is per material and only shown once a material is selected.
 * - History collapse chevrons have no background and every history starts collapsed.
 */
class HistoryLayoutTest {

  private val uiRoot = "shared/src/commonMain/kotlin/com/example/ui"

  private fun source(relative: String): String {
    var dir: File? = File("").absoluteFile
    while (dir != null) {
      val f = File(dir, relative)
      if (f.isFile) return f.readText()
      dir = dir.parentFile
    }
    throw AssertionError("Source file not found: $relative")
  }

  private fun assertButtonsBeforeHistory(file: String, buttonMarker: String, historyMarker: String) {
    val src = source("$uiRoot/$file")
    val button = src.indexOf(buttonMarker)
    val history = src.indexOf(historyMarker)
    assertTrue("$file: '$buttonMarker' not found", button >= 0)
    assertTrue("$file: '$historyMarker' not found", history >= 0)
    assertTrue("$file: buttons must come before the history", button < history)
  }

  @Test
  fun entityScreenButtonsAboveEditHistory() =
    assertButtonsBeforeHistory("screens/RecordsScreens.kt", "save_entity_btn", "EditHistoryCard(")

  @Test
  fun customerEditButtonsAboveEditHistory() =
    assertButtonsBeforeHistory("screens/CustomerDetailScreens.kt", "save_customer_btn", "EditHistoryCard(")

  @Test
  fun formulaEditButtonsAboveEditHistory() =
    assertButtonsBeforeHistory("screens/FormulaStoreAndEditScreens.kt", "save_formula_btn", "FormulaEditHistorySection(")

  @Test
  fun rawMaterialHistoryIsPerMaterial() {
    val src = source("$uiRoot/screens/RecordsScreens.kt")
    assertFalse("purchase history must not list every material", src.contains("state.purchases.filter { !it.isDeleted && (matchedMaterial == null"))
    assertFalse("distribution history must not list every material", src.contains("distributions.filter { !it.isDeleted && (matchedMaterial == null || it.materialId == matchedMaterial.id) }\n            .sortedByDescending"))
    assertTrue("history is gated on a selected material", src.contains("if (matchedMaterial == null) {"))
    assertTrue("buttons stay above the history", src.indexOf("actionButtons()") < src.indexOf("Select a material above to see its"))
  }

  @Test
  fun chevronHasNoBackgroundAndHistoriesStartCollapsed() {
    val src = source("$uiRoot/components/ledger/AccordionHistory.kt")
    val chevron = src.substring(src.indexOf("private fun HistoryChevron"), src.indexOf("fun SarimCollapsibleDropdownSection"))
    assertFalse("chevron must not draw a background", chevron.contains(".background("))
    assertTrue(src.contains("openState[yKey] ?: expandAll"))
    assertTrue(src.contains("openState[mKey] ?: expandAll"))
    assertTrue(src.contains("openState[dKey] ?: expandAll"))
    assertTrue(source("$uiRoot/components/ledger/EditHistoryCard.kt").contains("var expanded by remember { mutableStateOf(false) }"))
  }

  @Test
  fun ledgerPartyFieldSuggestsSavedNamesAndShowsPostingTarget() {
    val src = source("$uiRoot/screens/DailyLedgerScreen.kt")
    val field = src.substring(src.indexOf("savedPartyNames"), src.indexOf("dl_forget_typed_party_btn"))
    assertTrue(field.contains("SarimSearchFieldWithDropdown("))
    assertTrue(field.contains("state.customers"))
    assertTrue(field.contains("state.paymentEntities"))
    assertTrue(field.contains("SarimLinkEngine.resolveLedgerTarget("))
  }

  @Test
  fun customerRepAndEntityDetailLedgersStayOpen() {
    assertTrue(source("$uiRoot/screens/CustomerDetailScreens.kt").contains("expandAll = true"))
    assertTrue(source("$uiRoot/screens/EntityAndExpenseDetailScreens.kt").contains("expandAll = true"))
  }
}
