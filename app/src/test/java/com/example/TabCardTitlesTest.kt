package com.example

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The main tabs share one layout: the toggle group sits right under the app header, there is no big heading above the
 * card, and the card title is the tab name with the date / units / range on the same line.
 * These checks keep the old per-card titles and the stand-alone headings from coming back.
 */
class TabCardTitlesTest {

  private val tabsRoot = "shared/src/commonMain/kotlin/com/example/ui/tabs"

  /** Unit tests run with the module dir (app/) as cwd; walk up to the repo root. */
  private fun source(file: String): String {
    var dir: File? = File("").absoluteFile
    while (dir != null) {
      val f = File(dir, "$tabsRoot/$file")
      if (f.isFile) return f.readText()
      dir = dir.parentFile
    }
    throw AssertionError("Source file not found: $file")
  }

  private val oldCardTitles = listOf(
    "\"New Entry\"", "\"All Stores Overview\"", "\"New Sale\"", "\"New Transaction\"",
    "\"New Production Entry\"", "\"Transaction Manager\"", "\"Product Quantities\"",
    "\"Deliver to Rep (", "\"Rep Return (",
  )

  private fun assertNewLayout(file: String, cardTitle: String) {
    val src = source(file)
    assertTrue("$file should title its card \"$cardTitle\"", src.contains("SarimSectionHeader(") && src.contains("\"$cardTitle\""))
    oldCardTitles.forEach { assertFalse("$file still uses the old card title $it", src.contains(it)) }
    assertFalse("$file must not draw a stand-alone heading above the card", Regex("""item\s*\{\s*ShimmerHeading\(""").containsMatchIn(src))
    assertFalse("$file must not draw a stand-alone heading above the card", src.contains("ShimmerHeading(\"$cardTitle\""))
  }

  @Test fun manufacturingCardIsTitledManufacturing() {
    assertNewLayout("ProductionTab.kt", "Manufacturing")
    val src = source("ProductionTab.kt")
    // the units warning is a chip on the title line, not a callout inside the card
    assertFalse(src.contains("Formula Units Available"))
    assertTrue(src.contains("units available"))
  }

  @Test fun salesCardIsTitledSalesWithDateOnTheTitleLine() {
    assertNewLayout("SalesTab.kt", "Sales")
    assertFalse("The date field moved to the title line", source("SalesTab.kt").contains("SarimDatePickerField(\"Date\""))
  }

  @Test fun repSalesCardIsTitledRepSalesWithDateOnTheTitleLine() {
    assertNewLayout("RepSalesTab.kt", "Rep Sales")
    assertFalse(source("RepSalesTab.kt").contains("SarimDatePickerField(\"Date\", dateEpoch"))
  }

  @Test fun calculatorCardIsTitledCalculator() = assertNewLayout("CalculatorTab.kt", "Calculator")

  @Test fun factoryCardIsTitledFactoryWithDateOnTheTitleLine() {
    assertNewLayout("FactoryTab.kt", "Factory")
    assertFalse(source("FactoryTab.kt").contains("SarimDatePickerField(\"Date\""))
  }

  @Test fun paymentsCardIsTitledPaymentsWithDateOnTheTitleLine() {
    assertNewLayout("PaymentsTab.kt", "Payments")
    assertTrue(source("PaymentsTab.kt").contains("testTag = \"expense_date\""))
  }

  @Test fun overviewCardIsTitledOverview() {
    val src = source("OverviewTab.kt")
    assertTrue(src.contains("title = \"Overview\""))
    assertFalse(src.contains("ShimmerHeading(\"Overview\""))
  }

  @Test fun paymentsToggleShowsOnlyTheTransactionTypeNames() {
    val src = source("PaymentsTab.kt")
    assertFalse("The Cash In + / Cash Out − sub-labels are gone from the toggle", src.contains("subLabelOf"))
  }

  @Test fun tabNamesKeepTheShimmerStyle() {
    listOf("ProductionTab.kt", "SalesTab.kt", "RepSalesTab.kt", "CalculatorTab.kt", "FactoryTab.kt", "PaymentsTab.kt", "OverviewTab.kt")
      .forEach { assertTrue("$it should show its name with the shimmering style", source(it).contains("shimmer = true")) }
  }

  @Test fun summaryChartsLiveInOverviewOnly() {
    val chartCalls = listOf(
      "ColumnBarChart(", "DonutShareChart(", "SplitRatioBar(",
      "RingBarChart(", "RankedRingBars(", "RankedHorizontalBars(",
      "MultiLineTrendChart(", "SarimTimelineChart(", "SarimFlowBreakdown(",
    )
    listOf("ProductionTab.kt", "SalesTab.kt", "RepSalesTab.kt", "CalculatorTab.kt").forEach { file ->
      val src = source(file)
      chartCalls.forEach { call ->
        assertFalse("$file must not render summary chart $call", src.contains(call))
      }
    }
    val overview = source("OverviewTab.kt")
    listOf(
      "\"Business analytics\"",
      "SarimTimelineChart(",
      "SarimFlowBreakdown(",
      "\"Sales breakdown\"",
      "\"Rep comparison & collection\"",
      "\"Production breakdown\"",
    ).forEach { expected ->
      assertTrue("OverviewTab.kt should include $expected", overview.contains(expected))
    }
    listOf(
      "ColumnBarChart(", "DonutShareChart(", "SplitRatioBar(",
      "RingBarChart(", "RankedRingBars(", "MultiLineTrendChart(",
    ).forEach { removed ->
      assertFalse("OverviewTab.kt should not use redundant chart $removed", overview.contains(removed))
    }
  }
}
