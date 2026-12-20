package com.example.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.LocalSarimPalette
import com.example.util.SarimFormat

/** One dated figure set that feeds [PeriodBreakdownCard]: kilograms plus two money amounts (e.g. sold / received). */
data class PeriodEntry(val dateEpoch: Long, val kg: Double, val first: Double, val second: Double)

private class PeriodTotals(var kg: Double = 0.0, var first: Double = 0.0, var second: Double = 0.0) {
  fun add(e: PeriodEntry) {
    kg += e.kg
    first += e.first
    second += e.second
  }
}

private class MonthNode(val key: String, val total: PeriodTotals, val days: List<Pair<String, PeriodTotals>>)
private class YearNode(val key: String, val total: PeriodTotals, val months: List<MonthNode>)

private val MONTH_NAMES = listOf(
  "January", "February", "March", "April", "May", "June",
  "July", "August", "September", "October", "November", "December",
)

private fun monthLabel(key: String): String {
  val m = key.substring(5, 7).toIntOrNull() ?: return key
  return "${MONTH_NAMES.getOrElse(m - 1) { key }} ${key.substring(0, 4)}"
}

private fun dayLabel(key: String): String {
  val m = key.substring(5, 7).toIntOrNull() ?: return key
  val d = key.substring(8, 10).toIntOrNull() ?: return key
  return "$d ${MONTH_NAMES.getOrElse(m - 1) { "" }.take(3)} ${key.substring(0, 4)}"
}

/** Groups entries into year > month > day totals, newest first. Undated rows are left out. */
private fun buildPeriods(entries: List<PeriodEntry>): List<YearNode> {
  val dated = entries.filter { it.dateEpoch > 0L }
    .filter { it.kg != 0.0 || it.first != 0.0 || it.second != 0.0 }
    .map { SarimFormat.dateInput(it.dateEpoch) to it }
  val byYear = dated.groupBy { it.first.substring(0, 4) }
  return byYear.keys.sortedDescending().map { year ->
    val yRows = byYear.getValue(year)
    val yTotal = PeriodTotals().also { t -> yRows.forEach { t.add(it.second) } }
    val byMonth = yRows.groupBy { it.first.substring(0, 7) }
    val months = byMonth.keys.sortedDescending().map { month ->
      val mRows = byMonth.getValue(month)
      val mTotal = PeriodTotals().also { t -> mRows.forEach { t.add(it.second) } }
      val byDay = mRows.groupBy { it.first }
      val days = byDay.keys.sortedDescending().map { day ->
        day to PeriodTotals().also { t -> byDay.getValue(day).forEach { t.add(it.second) } }
      }
      MonthNode(month, mTotal, days)
    }
    YearNode(year, yTotal, months)
  }
}

/**
 * Reference-only breakdown: one row per year, tap to open its months, tap a month to open its days. Every row shows the
 * kilograms (when [showKg]) and the two amounts, for example "619.15 kg sold" and "Sold 2,56,000 · Received 2,00,340".
 */
@Composable
fun PeriodBreakdownCard(
  entries: List<PeriodEntry>,
  firstLabel: String,
  secondLabel: String,
  hide: Boolean,
  modifier: Modifier = Modifier,
  showKg: Boolean = true,
  title: String = "Year, month and day breakdown",
  testTag: String = "period_breakdown",
) {
  val palette = LocalSarimPalette.current
  val years = remember(entries) { buildPeriods(entries) }
  if (years.isEmpty()) return
  val open = remember { mutableStateMapOf<String, Boolean>() }

  SarimCard(modifier = modifier.fillMaxWidth().testTag(testTag)) {
    Text(title, color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
    Text("For reference only", color = palette.textMuted, fontSize = 11.5.sp)
    Column(Modifier.fillMaxWidth().padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      years.forEach { y ->
        val yKey = "y:${y.key}"
        val yOpen = open[yKey] == true
        PeriodRow(y.key, y.total, 0.dp, true, yOpen, showKg, firstLabel, secondLabel, hide, "${testTag}_$yKey") { open[yKey] = !yOpen }
        if (yOpen) {
          y.months.forEach { m ->
            val mKey = "m:${m.key}"
            val mOpen = open[mKey] == true
            PeriodRow(monthLabel(m.key), m.total, 14.dp, true, mOpen, showKg, firstLabel, secondLabel, hide, "${testTag}_$mKey") { open[mKey] = !mOpen }
            if (mOpen) {
              m.days.forEach { (day, total) ->
                PeriodRow(dayLabel(day), total, 28.dp, false, false, showKg, firstLabel, secondLabel, hide, "${testTag}_d:$day", null)
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun PeriodRow(
  label: String,
  total: PeriodTotals,
  indent: Dp,
  expandable: Boolean,
  expanded: Boolean,
  showKg: Boolean,
  firstLabel: String,
  secondLabel: String,
  hide: Boolean,
  tag: String,
  onClick: (() -> Unit)?,
) {
  val palette = LocalSarimPalette.current
  val rowModifier = Modifier
    .fillMaxWidth()
    .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
    .testTag(tag)
    .padding(start = indent, top = 6.dp, bottom = 6.dp)
  Column(rowModifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
      Text(label, color = palette.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
      if (expandable) Text(if (expanded) "▾" else "▸", color = palette.textMuted, fontSize = 14.sp)
    }
    if (showKg) {
      Text(
        if (hide) "•••• kg sold" else "${SarimFormat.formatKg(total.kg)} sold",
        color = palette.cyan,
        fontSize = 12.5.sp,
        fontWeight = FontWeight.Medium,
      )
    }
    Text(
      "$firstLabel ${SarimFormat.formatRs(total.first, false, hide)} · $secondLabel ${SarimFormat.formatRs(total.second, false, hide)}",
      color = palette.textMuted,
      fontSize = 12.5.sp,
    )
  }
}
