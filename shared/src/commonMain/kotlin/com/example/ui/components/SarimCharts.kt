package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.ChartSeries
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.TabularNumberStyle
import com.example.util.SarimFormat
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

private fun safeFinite(v: Double): Double = if (v.isFinite()) v else 0.0

/** Distinct, balanced accent colors for multi-segment breakdowns (red reserved for losses/debt). */
private val ChartAccentPalette = listOf(
  Color(0xFF4CC38A), // emerald green
  Color(0xFF4DB6E8), // cyan sky
  Color(0xFFB583F0), // violet
  Color(0xFFF2B33D), // amber gold
  Color(0xFF2EC4B6), // teal
  Color(0xFFF08A4B), // warm coral
  Color(0xFF8DA2FB), // periwinkle
  Color(0xFFF0709C), // rose
)

fun sarimChartColor(index: Int): Color = ChartAccentPalette[index % ChartAccentPalette.size]

/**
 * Lightweight inline trend wave used inside the top KPI summary tiles.
 */
@Composable
fun SparklineWave(
  values: List<Double>,
  color: Color,
  modifier: Modifier = Modifier,
) {
  val safeValues = remember(values) { values.map(::safeFinite) }
  Canvas(modifier = modifier.height(26.dp).fillMaxWidth()) {
    if (safeValues.size < 2 || size.width <= 0f || size.height <= 0f) return@Canvas
    val minVal = safeValues.minOrNull() ?: 0.0
    val maxVal = safeValues.maxOrNull() ?: 1.0
    val span = (maxVal - minVal).takeIf { it > 0.0001 && it.isFinite() } ?: 1.0
    val stepX = size.width / (safeValues.size - 1).coerceAtLeast(1)
    val path = Path()
    safeValues.forEachIndexed { idx, v ->
      val x = idx * stepX
      val norm = ((v - minVal) / span).toFloat().coerceIn(0f, 1f)
      val y = size.height - (norm * (size.height * 0.8f) + size.height * 0.1f)
      if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    drawPath(
      path = path,
      color = color,
      style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
  }
}

/**
 * Unified interactive timeline chart (smooth area + line canvas) replacing stacked multi-charts and
 * chronological ring charts. Supports single-series area gradient with average baseline and
 * multi-series legend toggles with tap-to-inspect callout.
 */
@Composable
fun SarimTimelineChart(
  labels: List<String>,
  seriesList: List<ChartSeries>,
  modifier: Modifier = Modifier,
  valueFormatter: (Double) -> String = { SarimFormat.formatSouthAsian(it) },
  emptyTitle: String = "No timeline data",
  emptySubtitle: String = "Entries recorded in this range will appear here.",
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val seriesKeys = remember(seriesList) { seriesList.map { it.label } }
  var selectedIndex by remember(labels) { mutableStateOf<Int?>(null) }
  var hiddenSeries by remember(seriesKeys) { mutableStateOf(setOf<String>()) }

  val activeSeries = remember(seriesList, hiddenSeries) {
    seriesList
      .filter { it.label !in hiddenSeries }
      .map { s -> s.copy(values = s.values.map(::safeFinite)) }
  }
  val allValues = activeSeries.flatMap { it.values }

  Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
    if (seriesList.size > 1) {
      @OptIn(ExperimentalLayoutApi::class)
      FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        seriesList.forEach { s ->
          val enabled = s.label !in hiddenSeries
          val c = Color(s.colorHex)
          Surface(
            shape = SarimShapes.Pill,
            color = Color.Transparent,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .clip(SarimShapes.Pill)
              .clickable {
                hiddenSeries = if (enabled) {
                  if (activeSeries.size > 1) hiddenSeries + s.label else hiddenSeries
                } else {
                  hiddenSeries - s.label
                }
              }.sarimDialogLook(if (enabled) lerp(scheme.surfaceContainerHigh, c, 0.22f) else scheme.surfaceContainerHigh, SarimShapes.Pill),
            contentColor = androidx.compose.material3.contentColorFor(if (enabled) lerp(scheme.surfaceContainerHigh, c, 0.22f) else scheme.surfaceContainerHigh),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              Box(Modifier.size(8.dp).clip(CircleShape).background(if (enabled) c else palette.textMuted))
              Text(
                s.label,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (enabled) palette.textPrimary else palette.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
        }
      }
    }

    if (allValues.isEmpty() || labels.isEmpty() || allValues.all { abs(it) < 0.0001 }) {
      SarimEmptyState(emptyTitle, emptySubtitle, icon = SolarIcons.ShowChart, accent = palette.cyan)
      return
    }

    val rawMin = allValues.minOrNull() ?: 0.0
    val rawMax = allValues.maxOrNull() ?: 1.0
    val hasNeg = rawMin < 0.0
    val minVal = rawMin.coerceAtMost(0.0)
    val maxVal = max(rawMax, if (minVal < 0.0) 0.0 else minVal + 1.0)
    val span = (maxVal - minVal).takeIf { it.isFinite() && it > 0.0 } ?: 1.0

    val primarySingle = activeSeries.singleOrNull()
    val singleAvg = primarySingle?.values?.takeIf { it.size > 1 }?.average()

    Canvas(
      modifier = Modifier
        .fillMaxWidth()
        .height(168.dp)
        .pointerInput(labels.size) {
          detectTapGestures { offset ->
            if (labels.isNotEmpty() && size.width > 0) {
              val idx = ((offset.x / size.width) * labels.size).toInt().coerceIn(0, labels.lastIndex)
              selectedIndex = if (selectedIndex == idx) null else idx
            }
          }
        },
    ) {
      if (size.width <= 0f || size.height <= 0f) return@Canvas
      val topPad = size.height * 0.08f
      val usableH = size.height * 0.84f

      fun yFor(v: Double): Float {
        val norm = ((v - minVal) / span).toFloat().coerceIn(0f, 1f)
        return topPad + usableH * (1f - norm)
      }

      // Horizontal reference gridlines
      val gridColor = palette.border.copy(alpha = 0.7f)
      for (i in 0..3) {
        val y = topPad + usableH * (i / 3f)
        drawLine(gridColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
      }

      // Zero baseline when values go negative
      if (hasNeg) {
        val zeroY = yFor(0.0)
        drawLine(
          color = palette.textMuted.copy(alpha = 0.55f),
          start = Offset(0f, zeroY),
          end = Offset(size.width, zeroY),
          strokeWidth = 1.2.dp.toPx(),
        )
      }

      val count = labels.size
      val stepX = if (count > 1) size.width / (count - 1) else size.width

      // Vertical tap crosshair
      selectedIndex?.let { sel ->
        if (sel in 0 until count) {
          val x = if (count > 1) sel * stepX else size.width / 2f
          drawLine(
            color = palette.textMuted.copy(alpha = 0.45f),
            start = Offset(x, 0f),
            end = Offset(x, size.height),
            strokeWidth = 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())),
          )
        }
      }

      // Optional average dashed line for single-series focus
      if (singleAvg != null && singleAvg.isFinite()) {
        val avgY = yFor(singleAvg)
        drawLine(
          color = Color(primarySingle.colorHex).copy(alpha = 0.6f),
          start = Offset(0f, avgY),
          end = Offset(size.width, avgY),
          strokeWidth = 1.dp.toPx(),
          pathEffect = PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(), 5.dp.toPx())),
        )
      }

      activeSeries.forEach { s ->
        if (s.values.isEmpty()) return@forEach
        val c = Color(s.colorHex)
        val linePath = Path()
        val points = s.values.mapIndexed { idx, v ->
          val x = if (count > 1) idx * stepX else size.width / 2f
          val y = yFor(v)
          Offset(x, y)
        }
        points.forEachIndexed { idx, pt ->
          if (idx == 0) linePath.moveTo(pt.x, pt.y) else linePath.lineTo(pt.x, pt.y)
        }

        // Soft gradient area fill when inspecting a single focused series
        if (activeSeries.size == 1 && points.size >= 2) {
          val baseY = yFor(if (hasNeg) 0.0 else minVal)
          val fillPath = Path().apply {
            addPath(linePath)
            lineTo(points.last().x, baseY)
            lineTo(points.first().x, baseY)
            close()
          }
          drawPath(
            path = fillPath,
            brush = Brush.verticalGradient(
              colors = listOf(c.copy(alpha = 0.24f), c.copy(alpha = 0.02f)),
              startY = topPad,
              endY = topPad + usableH,
            ),
          )
        }

        drawPath(
          path = linePath,
          color = c,
          style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        points.forEachIndexed { idx, pt ->
          val isSel = selectedIndex == idx
          if (isSel) {
            drawCircle(scheme.surface, radius = 6.dp.toPx(), center = pt)
          }
          drawCircle(c, radius = if (isSel) 4.5.dp.toPx() else 2.8.dp.toPx(), center = pt)
        }
      }
    }

    // Evenly thinned X-axis labels so 12M never crowds
    val axisIndices = remember(labels.size) {
      if (labels.size <= 6) labels.indices.toList()
      else {
        val step = (labels.size - 1) / 4.0
        (0..4).map { (it * step).roundToInt().coerceIn(0, labels.lastIndex) }.distinct()
      }
    }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
      axisIndices.forEach { i ->
        Text(labels[i].take(7), fontSize = 10.sp, color = palette.textMuted, maxLines = 1)
      }
    }

    if (singleAvg != null && singleAvg.isFinite()) {
      Text(
        "Average: ${valueFormatter(singleAvg)}",
        color = if (singleAvg < 0.0) palette.red else palette.textMuted,
        style = TabularNumberStyle.copy(fontSize = 11.sp),
      )
    }

    selectedIndex?.let { idx ->
      if (idx in labels.indices) {
        Surface(
          shape = SarimShapes.Tile,
          color = Color.Transparent,
          modifier = Modifier.sarimDialogLook(scheme.surfaceContainerHigh, SarimShapes.Tile),
          contentColor = androidx.compose.material3.MaterialTheme.colorScheme.onSurface,
        ) {
          Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(labels[idx], color = palette.green, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            activeSeries.forEach { s ->
              val v = s.values.getOrNull(idx) ?: 0.0
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                  Box(Modifier.size(7.dp).clip(CircleShape).background(Color(s.colorHex)))
                  Text(s.label, color = palette.textMuted, fontSize = 11.5.sp)
                }
                Text(
                  valueFormatter(v),
                  color = if (v < 0.0) palette.red else palette.textPrimary,
                  style = TabularNumberStyle.copy(fontSize = 11.5.sp, fontWeight = FontWeight.Bold),
                )
              }
            }
          }
        }
      }
    }
  }
}

/**
 * Single item displayed inside [SarimFlowBreakdown].
 */
data class BreakdownSegment(
  val label: String,
  val value: Double,
  val displayValue: String,
  val color: Color,
  val badge: String = "",
  val id: String = "",
)

/**
 * One unified proportional breakdown chart combining a single top spectrum ribbon with
 * clean interactive ranked rows below—replacing separate Donuts, SplitRatioBars, ColumnBarCharts,
 * ConcentricRings, and repeated per-row progress bars.
 */
@Composable
fun SarimFlowBreakdown(
  items: List<BreakdownSegment>,
  modifier: Modifier = Modifier,
  totalLabel: String = "Total",
  totalValueText: String? = null,
  showSharePct: Boolean = true,
  emptyTitle: String = "No breakdown data",
  emptyMessage: String = "Nothing recorded in this range.",
  emptyIcon: ImageVector = SolarIcons.BarChart,
  maxVisible: Int = 6,
  onItemClick: ((BreakdownSegment) -> Unit)? = null,
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val safeItems = remember(items) {
    items.map { it.copy(value = safeFinite(it.value)) }
  }
  val hasNonZero = safeItems.any { abs(it.value) > 0.0001 }
  if (safeItems.isEmpty() || !hasNonZero) {
    SarimEmptyState(emptyTitle, emptyMessage, icon = emptyIcon, accent = palette.cyan)
    return
  }

  var expanded by remember(safeItems) { mutableStateOf(false) }
  var selectedIndex by remember(safeItems) { mutableStateOf<Int?>(null) }

  val hasNegative = safeItems.any { it.value < -0.0001 }
  val positiveSum = safeItems.sumOf { it.value.coerceAtLeast(0.0) }
  val magnitudeSum = safeItems.sumOf { abs(it.value) }.coerceAtLeast(0.0001)
  val shown = if (expanded || safeItems.size <= maxVisible) safeItems else safeItems.take(maxVisible)

  Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
    if (!totalValueText.isNullOrBlank()) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(totalLabel, color = palette.textMuted, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
        Text(
          totalValueText,
          color = palette.textPrimary,
          style = TabularNumberStyle.copy(fontSize = 13.5.sp, fontWeight = FontWeight.Bold),
        )
      }
    }

    // One unified proportional spectrum ribbon (no per-row progress bars or duplicate donuts)
    val ribbonItems = remember(safeItems) { safeItems.filter { abs(it.value) > 0.0001 } }
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .height(14.dp)
        .clip(SarimShapes.Pill)
        .background(scheme.surfaceContainerHighest),
      horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      ribbonItems.forEachIndexed { idx, seg ->
        val weight = (abs(seg.value) / magnitudeSum).toFloat().coerceAtLeast(0.02f)
        val isHighlighted = selectedIndex == null || safeItems.getOrNull(selectedIndex!!)?.label == seg.label
        Box(
          modifier = Modifier
            .weight(weight)
            .fillMaxHeight()
            .background(if (isHighlighted) seg.color else seg.color.copy(alpha = 0.28f))
            .clickable {
              val matchIdx = safeItems.indexOfFirst { it.label == seg.label && it.value == seg.value }
              selectedIndex = if (selectedIndex == matchIdx) null else matchIdx.takeIf { it >= 0 }
            },
        )
      }
    }

    // Interactive segmented rows
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      shown.forEachIndexed { idx, item ->
        val isSelected = selectedIndex == idx
        val dimmed = selectedIndex != null && !isSelected
        val pct = if (showSharePct && !hasNegative && positiveSum > 0.0001) {
          ((item.value.coerceAtLeast(0.0) / positiveSum) * 100.0).roundToInt().coerceIn(0, 100)
        } else null
        Surface(
          shape = SarimShapes.Small,
          color = Color.Transparent,
          modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .clip(SarimShapes.Small)
            .clickable {
              selectedIndex = if (selectedIndex == idx) null else idx
              onItemClick?.invoke(item)
            }.sarimDialogLook(if (isSelected) lerp(scheme.surfaceContainerHigh, item.color, 0.14f) else Color.Transparent, SarimShapes.Small),
          contentColor = androidx.compose.material3.contentColorFor(if (isSelected) lerp(scheme.surfaceContainerHigh, item.color, 0.14f) else Color.Transparent),
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 6.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Box(
              Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(if (dimmed) item.color.copy(alpha = 0.35f) else item.color),
            )
            Row(
              modifier = Modifier.weight(1f),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              Text(
                item.label,
                color = if (dimmed) palette.textMuted else palette.textPrimary,
                fontSize = 12.5.sp,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
              if (item.badge.isNotBlank()) {
                SarimChip(item.badge, item.color)
              }
            }
            if (pct != null) {
              Text(
                "$pct%",
                color = palette.textMuted,
                style = TabularNumberStyle.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
              )
            }
            Text(
              item.displayValue,
              color = when {
                item.value < -0.0001 -> palette.red
                dimmed -> palette.textMuted
                else -> palette.textPrimary
              },
              style = TabularNumberStyle.copy(fontSize = 12.sp, fontWeight = FontWeight.Bold),
              maxLines = 1,
            )
          }
        }
      }
    }

    if (safeItems.size > maxVisible) {
      Surface(
        shape = SarimShapes.Pill,
        color = Color.Transparent,
        modifier = Modifier
          .align(Alignment.Start)
          .minimumInteractiveComponentSize()
          .clip(SarimShapes.Pill)
          .clickable { expanded = !expanded }.sarimDialogLook(scheme.surfaceContainerHigh, SarimShapes.Pill),
        contentColor = androidx.compose.material3.contentColorFor(scheme.surfaceContainerHigh),
      ) {
        Text(
          text = if (expanded) "Show fewer" else "Show all ${safeItems.size}",
          color = palette.cyan,
          fontSize = 11.5.sp,
          fontWeight = FontWeight.SemiBold,
          modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        )
      }
    }
  }
}
