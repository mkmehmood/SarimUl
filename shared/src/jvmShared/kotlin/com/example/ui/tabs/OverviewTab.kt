package com.example.ui.tabs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.JsonCodecs
import com.example.data.model.*
import com.example.ui.components.*
import com.example.ui.theme.FrauncesFontFamily
import com.example.ui.theme.IbmPlexMonoFontFamily
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.TabularNumberStyle
import com.example.ui.theme.storeColorForKey
import com.example.util.AppDialogRequest
import com.example.util.DialogFact
import com.example.util.DialogTone
import com.example.util.SarimFormat
import com.example.viewmodel.CalcIndMetric
import com.example.viewmodel.SarimMetricsEngine
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs

private enum class OverviewAnalyticsTopic(val label: String) {
  SALES("Sales"),
  REPS("Reps"),
  PRODUCTION("Production"),
  STOCK("Stock"),
}

private enum class SalesTimelineLens(val label: String) {
  MONEY("Money"),
  CUSTOMERS("Customers"),
  STORES("Stores"),
}

private enum class SalesBreakdownLens(val label: String) {
  CUSTOMERS("Customers"),
  STORES("Stores"),
  CASH_CREDIT("Cash vs Credit"),
  OWED("Owed"),
}

private enum class RepBreakdownLens(val label: String) {
  BY_REP("By Rep"),
  CASH_DEBT("Cash & Debt"),
}

private enum class ProdTimelineLens(val label: String) {
  TOTAL_KG("Total (kg)"),
  FACTORY_UNITS("Factory (u)"),
  BY_FORMULA("By Formula"),
  BY_STORE("By Store"),
}

private enum class ProdBreakdownLens(val label: String) {
  STORES("Stores"),
  FORMULAS("Formulas"),
  FACTORY_UNITS("Factory (u)"),
  FORMULA_COST("Cost / kg"),
}

private enum class StockBreakdownLens(val label: String) {
  RAW_STOCK("Raw Stock"),
  EXPENSES("Expenses"),
}

private enum class LossBreakdownLens(val label: String) {
  CUSTOMERS("By Customer"),
  STORES("By Store"),
}

private enum class OverviewProdCompareMetric(val label: String) {
  WEIGHT("Weight (kg)"),
  VALUE("Total Value"),
  COST("Total Cost"),
  PROFIT("Net Profit"),
}

private enum class OverviewRepCompMetric(val label: String) {
  NET_PROFIT("Net Profit (Value)"),
  GROSS_REV("Gross Revenue (Value)"),
  QTY_SOLD("Quantity Sold"),
}

@Composable
fun OverviewTab(
  state: SarimUiState,
  viewModel: SarimViewModel,
) {
  val palette = LocalSarimPalette.current
  val snap = state.snapshot ?: return
  val hideMoney = state.hideMoneyFigures
  var fixingFindingId by remember { mutableStateOf<String?>(null) }
  var fixQueueIds by remember { mutableStateOf<List<String>>(emptyList()) }
  var fallbackFindings by remember { mutableStateOf<Map<String, AuditFinding>>(emptyMap()) }
  val liveFindingsById = remember(snap.auditFindings) { snap.auditFindings.associateBy { it.id } }
  val fixingFinding = fixingFindingId?.let { id -> liveFindingsById[id] ?: fallbackFindings[id] }
  val fixQueuePos = fixingFindingId?.let { id -> fixQueueIds.indexOf(id) } ?: -1

  var analyticsTopic by remember { mutableStateOf(OverviewAnalyticsTopic.SALES) }
  var salesTimelineLens by remember { mutableStateOf(SalesTimelineLens.MONEY) }
  var salesBreakdownLens by remember { mutableStateOf(SalesBreakdownLens.CUSTOMERS) }
  var customerSortByWeight by remember { mutableStateOf(false) }

  var repBreakdownLens by remember { mutableStateOf(RepBreakdownLens.BY_REP) }
  var repCompMetric by remember { mutableStateOf(OverviewRepCompMetric.NET_PROFIT) }
  var repIndMetric by remember { mutableStateOf(CalcIndMetric.NET_PROFIT) }
  var selectedOverviewRep by remember { mutableStateOf("All Reps") }

  var prodTimelineLens by remember { mutableStateOf(ProdTimelineLens.TOTAL_KG) }
  var prodBreakdownLens by remember { mutableStateOf(ProdBreakdownLens.STORES) }
  var prodCompareMetric by remember { mutableStateOf(OverviewProdCompareMetric.WEIGHT) }

  var stockBreakdownLens by remember { mutableStateOf(StockBreakdownLens.RAW_STOCK) }
  var lossBreakdownLens by remember { mutableStateOf(LossBreakdownLens.CUSTOMERS) }

  val (overviewRangeStart, overviewRangeEnd) = remember(state.overviewRange, state.lastUpdatedMillis) {
    val startCal = Calendar.getInstance().apply {
      timeInMillis = state.lastUpdatedMillis
      add(Calendar.MONTH, -(state.overviewRange.months - 1))
      set(Calendar.DAY_OF_MONTH, 1)
    }
    val endCal = Calendar.getInstance().apply {
      timeInMillis = state.lastUpdatedMillis
      set(Calendar.DAY_OF_MONTH, 1)
      add(Calendar.MONTH, 1)
    }
    SarimFormat.startOfDay(startCal.timeInMillis) to SarimFormat.startOfDay(endCal.timeInMillis)
  }

  fun startSingleFix(f: AuditFinding) {
    fixQueueIds = emptyList()
    fallbackFindings = mapOf(f.id to f)
    fixingFindingId = f.id
  }

  fun startQueueFix(queue: List<AuditFinding>) {
    if (queue.isEmpty()) return
    fixQueueIds = queue.map { it.id }
    fallbackFindings = queue.associateBy { it.id }
    fixingFindingId = queue.first().id
  }

  fun advanceOrCloseFix() {
    val liveIds = state.snapshot.auditFindings.map { it.id }.toSet()
    val curIdx = fixingFindingId?.let { id -> fixQueueIds.indexOf(id) } ?: -1
    var nextIdx = curIdx + 1
    while (fixQueueIds.isNotEmpty() && nextIdx in fixQueueIds.indices && fixQueueIds[nextIdx] !in liveIds) {
      nextIdx += 1
    }
    if (fixQueueIds.isNotEmpty() && nextIdx in fixQueueIds.indices) {
      fixingFindingId = fixQueueIds[nextIdx]
    } else {
      fixQueueIds = emptyList()
      fallbackFindings = emptyMap()
      fixingFindingId = null
    }
  }

  LazyColumn(
    modifier = Modifier.fillMaxSize(),
    contentPadding = sarimTabContentPadding(),
    verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
  ) {
    // 1. 3M / 6M / 12M range selector
    item {
      SarimToggleGroup(
        options = OverviewRange.entries,
        selected = state.overviewRange,
        labelOf = { it.label },
        onSelect = { viewModel.setOverviewRange(it) },
        testTagPrefix = "overview_range",
      )
    }

    // 2. Unified KPI summary card
    item {
      val scheme = MaterialTheme.colorScheme
      val dividerColor = scheme.outlineVariant.copy(alpha = 0.35f)
      val monthly = snap.monthlyRows
      val profitWave = monthly.map { it.netProfit }
      val salesWave = monthly.map { it.salesValue }
      val prodWave = monthly.map { it.producedKg }
      val netCash = snap.cashIn - snap.cashOut
      val netCashWave = monthly.map { it.cashIn - it.cashOut }

      SarimAtelierHeroSurface(accent = palette.green, contentPadding = 14.dp) {
        SarimSectionHeader(
          shimmer = true,
          title = "Overview",
          icon = SolarIcons.Analytics,
          accent = palette.green,
          trailing = { SarimChip("Updated ${SarimFormat.formatTime(state.lastUpdatedMillis)}", palette.textMuted) },
        )
        Row(
          modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          KpiWaveTile(
            title = "Net profit",
            value = SarimFormat.formatRs(snap.netProfit, privacyHidden = hideMoney),
            subLine = if (snap.prodValueTotal > 0.01) {
              "${String.format(Locale.US, "%.1f%%", snap.netProfit / snap.prodValueTotal * 100.0)} margin on ${SarimFormat.formatRs(snap.prodValueTotal, false, hideMoney)}"
            } else "",
            wave = profitWave,
            accent = if (snap.netProfit < 0.0) palette.red else palette.green,
            icon = SolarIcons.TrendingUp,
            highlighted = true,
            modifier = Modifier.weight(1f).fillMaxHeight(),
          )
          KpiWaveTile(
            title = "Sales",
            value = SarimFormat.formatRs(snap.salesTotal, privacyHidden = hideMoney),
            subLine = "${snap.salesCount} sale${if (snap.salesCount == 1) "" else "s"}",
            wave = salesWave,
            accent = palette.cyan,
            icon = SolarIcons.PointOfSale,
            modifier = Modifier.weight(1f).fillMaxHeight(),
            testTag = "kpi_sales_tile",
          )
        }
        Row(
          modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          KpiMiniTile(
            title = "Produced (kg)",
            value = SarimFormat.formatKg(snap.producedKg),
            subLine = if (snap.returnsKg > 0.01) {
              "${SarimFormat.formatKg(snap.returnsKg)} returned"
            } else {
              "Cost ${SarimFormat.formatRs(snap.prodCostTotal, false, hideMoney)}"
            },
            wave = prodWave,
            accent = palette.purple,
            modifier = Modifier.weight(1f).fillMaxHeight(),
            testTag = "kpi_production_tile",
          )
          KpiMiniTile(
            title = "Remaining (kg)",
            value = SarimFormat.formatKg(snap.remainingKg),
            subLine = "${SarimFormat.formatQty(snap.rangeInKg, 1)} in · ${SarimFormat.formatQty(snap.rangeSoldKg, 1)} sold",
            wave = emptyList(),
            accent = if (snap.remainingKg < 0.0) palette.red else palette.amber,
            valueColor = if (snap.remainingKg < 0.0) palette.red else null,
            modifier = Modifier.weight(1f).fillMaxHeight(),
            testTag = "kpi_remaining_tile",
          )
          KpiMiniTile(
            title = "Net cash",
            value = SarimFormat.formatRs(netCash, privacyHidden = hideMoney),
            subLine = "In ${SarimFormat.formatRs(snap.cashIn, false, hideMoney)} · Out ${SarimFormat.formatRs(snap.cashOut, false, hideMoney)}",
            wave = netCashWave,
            accent = if (netCash < 0.0) palette.red else palette.green,
            valueColor = if (netCash < 0.0) palette.red else palette.emerald,
            modifier = Modifier.weight(1f).fillMaxHeight(),
            testTag = "kpi_ledger_tile",
          )
        }
        Row(
          modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          KpiMiniTile(
            title = "Expenses",
            value = SarimFormat.formatRs(snap.expensesTotal, privacyHidden = hideMoney),
            subLine = "",
            wave = monthly.map { it.expenses },
            accent = palette.amber,
            modifier = Modifier.weight(1f).fillMaxHeight(),
            testTag = "kpi_expenses_tile",
          )
          KpiMiniTile(
            title = "Owed to you",
            value = SarimFormat.formatRs(snap.owedToYou, privacyHidden = hideMoney),
            subLine = "${snap.unpaidSalesCount} unreceived",
            wave = emptyList(),
            accent = palette.amber,
            modifier = Modifier.weight(1f).fillMaxHeight(),
            testTag = "kpi_owed_tile",
          )
          KpiMiniTile(
            title = "Stock",
            value = SarimFormat.formatRs(snap.totalStockValue, privacyHidden = hideMoney),
            subLine = "${snap.stockItemsCount} material${if (snap.stockItemsCount == 1) "" else "s"}${if (snap.outOfStockCount > 0) " · ${snap.outOfStockCount} out" else ""}",
            wave = emptyList(),
            accent = palette.purple,
            modifier = Modifier.weight(1f).fillMaxHeight(),
            testTag = "kpi_inventory_tile",
          )
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(
            "RIGHT NOW",
            color = palette.textMuted,
            fontFamily = IbmPlexMonoFontFamily,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.8.sp,
          )
          SarimAtelierEquationStrip(
            items = listOf(
              Triple("Production", SarimFormat.formatKg(snap.todayProducedKg), palette.purple),
              Triple("Sales", SarimFormat.formatRs(snap.todaySalesValue, false, hideMoney), palette.cyan),
              Triple("In", SarimFormat.formatRs(snap.todayCashIn, false, hideMoney), palette.green),
              Triple("Out", SarimFormat.formatRs(snap.todayCashOut, false, hideMoney), palette.red),
            ),
          )
        }
      }
    }

    // 3. Streamlined Panel Switcher: Analytics | Checks | Activity
    item {
      val scheme = MaterialTheme.colorScheme
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        OverviewPanel.entries.forEach { panel ->
          val active = state.prefs.activeOverviewPanel == panel
          val panelIcon = when (panel) {
            OverviewPanel.ANALYTICS -> SolarIcons.Analytics
            OverviewPanel.CHECKS -> SolarIcons.VerifiedUser
            OverviewPanel.ACTIVITY -> SolarIcons.History
          }
          Surface(
            shape = CircleShape,
            color = if (active) palette.green.copy(alpha = 0.14f) else scheme.surfaceContainerLow,
            border = BorderStroke(
              1.dp,
              if (active) palette.green.copy(alpha = 0.45f) else palette.border.copy(alpha = 0.45f),
            ),
            modifier = Modifier
              .weight(1f)
              .minimumInteractiveComponentSize()
              .clip(CircleShape)
              .testTag("overview_panel_${panel.name.lowercase()}")
              .clickable { viewModel.setOverviewPanel(panel) },
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
            ) {
              Icon(
                imageVector = panelIcon,
                contentDescription = null,
                tint = if (active) palette.green else palette.textMuted,
                modifier = Modifier.size(16.dp),
              )
              Text(
                panel.label,
                color = if (active) palette.green else palette.textPrimary,
                fontSize = 12.5.sp,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
              val aiExtra = if (state.isAdmin) state.auditReport?.additional.orEmpty() else emptyList()
              if (panel == OverviewPanel.CHECKS && (snap.auditFindings.isNotEmpty() || aiExtra.isNotEmpty())) {
                val hasError = snap.auditFindings.any { it.severity == "ERROR" } || aiExtra.any { it.severity == com.example.data.ai.InsightSeverity.HIGH }
                SarimChip(
                  (snap.auditFindings.size + aiExtra.size).toString(),
                  if (hasError) palette.red else palette.amber,
                )
              }
            }
          }
        }
      }
    }

    // 4. On-device buyer-behaviour model (admin only)
    if (state.isAdmin) {
      item { BuyerInsightsCard(state, viewModel) }
    }

    // 5. Panel Content: one unified Analytics card, Checks, or Activity
    item {
      val scheme = MaterialTheme.colorScheme
      val divColor = scheme.outlineVariant.copy(alpha = 0.35f)
      SarimCard {
        when (state.prefs.activeOverviewPanel) {
          OverviewPanel.ANALYTICS -> {
            SarimSectionHeader(
              title = "Business analytics",
              icon = SolarIcons.Analytics,
              accent = palette.cyan,
              subtitle = "One timeline and proportional breakdown per view.",
            )
            SarimToggleGroup(
              options = OverviewAnalyticsTopic.entries,
              selected = analyticsTopic,
              labelOf = { it.label },
              onSelect = { analyticsTopic = it },
              testTagPrefix = "overview_analytics_topic",
            )
            HorizontalDivider(color = divColor)

            when (analyticsTopic) {
              OverviewAnalyticsTopic.SALES -> {
                SarimSectionHeader("Trend over time", icon = SolarIcons.ShowChart, accent = palette.cyan)
                OverviewLensStrip(
                  options = SalesTimelineLens.entries,
                  selected = salesTimelineLens,
                  labelOf = { it.label },
                  onSelect = { salesTimelineLens = it },
                  accent = palette.cyan,
                  testTagPrefix = "overview_sales_timeline",
                )
                val (tLabels, tSeries) = when (salesTimelineLens) {
                  SalesTimelineLens.MONEY -> {
                    val labels = snap.monthlyRows.map { it.monthLabel.take(3) }
                    labels to listOf(
                      ChartSeries("Sales", snap.monthlyRows.map { it.salesValue }, 0xFF70C2B8L),
                      ChartSeries("Net profit", snap.monthlyRows.map { it.netProfit }, 0xFF67C49CL),
                      ChartSeries("Cash in", snap.monthlyRows.map { it.cashIn }, 0xFF75C982L),
                      ChartSeries("Cash out", snap.monthlyRows.map { it.cashOut }, 0xFFE5B454L),
                      ChartSeries("Expenses", snap.monthlyRows.map { it.expenses }, 0xFFEB8575L),
                    )
                  }
                  SalesTimelineLens.CUSTOMERS -> snap.salesByCustomerTrend
                  SalesTimelineLens.STORES -> snap.salesByStoreTrend
                }
                SarimTimelineChart(
                  labels = tLabels,
                  seriesList = tSeries,
                  valueFormatter = { v -> SarimFormat.formatRs(v, showSymbol = true, privacyHidden = hideMoney) },
                  emptySubtitle = "No sales trends recorded in this range.",
                )

                HorizontalDivider(color = divColor)
                SarimSectionHeader("Sales breakdown", icon = SolarIcons.PieChart, accent = palette.green)
                OverviewLensStrip(
                  options = SalesBreakdownLens.entries,
                  selected = salesBreakdownLens,
                  labelOf = { it.label },
                  onSelect = { salesBreakdownLens = it },
                  accent = palette.green,
                  testTagPrefix = "overview_sales_breakdown",
                )
                when (salesBreakdownLens) {
                  SalesBreakdownLens.CUSTOMERS -> {
                    val sortOptions = listOf("By Value", "By Weight (kg)")
                    val activeSort = if (customerSortByWeight) "By Weight (kg)" else "By Value"
                    SarimToggleGroup(
                      options = sortOptions,
                      selected = activeSort,
                      labelOf = { it },
                      onSelect = { customerSortByWeight = (it == "By Weight (kg)") },
                      testTagPrefix = "overview_customer_sort",
                    )
                    val source = if (customerSortByWeight) snap.soldByCustomerKg else snap.topCustomers
                    val segments = remember(source, hideMoney, customerSortByWeight) {
                      source.mapIndexed { idx, item ->
                        val text = if (!hideMoney) {
                          item.secondaryText.ifBlank { SarimFormat.formatSouthAsian(item.value) }
                        } else if (customerSortByWeight) {
                          "${SarimFormat.formatKg(item.value)} · ${SarimFormat.formatRs(0.0, false, true)}"
                        } else {
                          SarimFormat.formatRs(item.value, false, true)
                        }
                        BreakdownSegment(
                          label = item.label,
                          value = item.value,
                          displayValue = text,
                          color = sarimChartColor(idx),
                          badge = item.badge,
                          id = item.id,
                        )
                      }
                    }
                    val totalText = if (customerSortByWeight) {
                      SarimFormat.formatKg(segments.sumOf { it.value })
                    } else {
                      SarimFormat.formatRs(segments.sumOf { it.value }, false, hideMoney)
                    }
                    SarimFlowBreakdown(
                      items = segments,
                      totalLabel = if (customerSortByWeight) "Sold weight" else "Top customers",
                      totalValueText = totalText,
                      emptyMessage = "No customer sales recorded in this range.",
                      emptyIcon = SolarIcons.Groups,
                    )
                  }
                  SalesBreakdownLens.STORES -> {
                    val segments = remember(snap.salesByStore, hideMoney) {
                      snap.salesByStore.mapIndexed { idx, item ->
                        val display = if (hideMoney) item.secondaryText else {
                          val rs = SarimFormat.formatRs(item.value, false, false)
                          if (item.secondaryText.isNotBlank()) "$rs · ${item.secondaryText}" else rs
                        }
                        BreakdownSegment(
                          label = item.label,
                          value = item.value,
                          displayValue = display,
                          color = sarimChartColor(idx),
                          badge = item.badge,
                          id = item.id,
                        )
                      }
                    }
                    SarimFlowBreakdown(
                      items = segments,
                      totalLabel = "Store sales",
                      totalValueText = SarimFormat.formatRs(segments.sumOf { it.value }, false, hideMoney),
                      emptyMessage = "No store sales recorded in this range.",
                      emptyIcon = SolarIcons.Storefront,
                    )
                  }
                  SalesBreakdownLens.CASH_CREDIT -> {
                    val cashTotal = snap.rangeCashSalesTotal.coerceAtLeast(0.0)
                    val creditTotal = snap.rangeCreditSalesTotal.coerceAtLeast(0.0)
                    val splitSegments = listOf(
                      BreakdownSegment("Cash sales", cashTotal, SarimFormat.formatRs(cashTotal, false, hideMoney), palette.green),
                      BreakdownSegment("Credit sales", creditTotal, SarimFormat.formatRs(creditTotal, false, hideMoney), palette.amber),
                    )
                    SarimFlowBreakdown(
                      items = splitSegments,
                      totalLabel = "Total sales split",
                      totalValueText = SarimFormat.formatRs(cashTotal + creditTotal, false, hideMoney),
                      emptyMessage = "No cash or credit sales recorded in this range.",
                      emptyIcon = SolarIcons.Payments,
                    )
                    val owedSub = if (snap.unpaidSalesCount > 0) {
                      "${snap.unpaidSalesCount} sale${if (snap.unpaidSalesCount == 1) "" else "s"}" +
                        if (snap.owedOldestDays > 0) " · oldest ${snap.owedOldestDays}d" else ""
                    } else null
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                      SarimStatTile("Total owed", SarimFormat.formatRs(snap.owedToYou, false, hideMoney), Modifier.weight(1f), palette.amber, subText = owedSub)
                      SarimStatTile("Up to 30d", SarimFormat.formatRs(snap.owedAgingUpTo30, false, hideMoney), Modifier.weight(1f), palette.green)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                      SarimStatTile("31–60d", SarimFormat.formatRs(snap.owedAging31To60, false, hideMoney), Modifier.weight(1f), palette.amber)
                      SarimStatTile("Over 60d", SarimFormat.formatRs(snap.owedAgingOver60, false, hideMoney), Modifier.weight(1f), palette.red)
                    }
                  }
                  SalesBreakdownLens.OWED -> {
                    val debtorSegments = remember(snap.owedCustomers, hideMoney) {
                      snap.owedCustomers.mapIndexed { idx, item ->
                        BreakdownSegment(
                          label = item.label,
                          value = item.value,
                          displayValue = if (hideMoney) SarimFormat.formatRs(item.value, true, true)
                          else item.secondaryText.ifBlank { SarimFormat.formatRs(item.value) },
                          color = if (idx == 0) palette.red else sarimChartColor(idx + 3),
                          badge = item.badge,
                          id = item.id,
                        )
                      }
                    }
                    SarimFlowBreakdown(
                      items = debtorSegments,
                      totalLabel = "Outstanding by customer",
                      totalValueText = SarimFormat.formatRs(snap.owedToYou, false, hideMoney),
                      emptyMessage = "No outstanding customer balances.",
                      emptyIcon = SolarIcons.Payments,
                    )
                  }
                }
              }

              OverviewAnalyticsTopic.REPS -> {
                val periodSettlements = remember(state.settlements, overviewRangeStart, overviewRangeEnd) {
                  state.settlements.filter {
                    !it.isDeleted && it.dateEpoch >= overviewRangeStart && it.dateEpoch < overviewRangeEnd
                  }
                }
                val compReps = remember(snap.repsList, periodSettlements) {
                  (snap.repsList + periodSettlements.map { it.repName })
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .distinctBy { it.uppercase() }
                }
                val repOptions = remember(compReps) { listOf("All Reps") + compReps }
                val activeRep = if (selectedOverviewRep in repOptions) selectedOverviewRep else "All Reps"
                val repSettlements = remember(periodSettlements, activeRep) {
                  if (activeRep == "All Reps") periodSettlements
                  else periodSettlements.filter { it.repName.equals(activeRep, ignoreCase = true) }
                }
                val effectiveIndMetric = if (hideMoney) CalcIndMetric.QTY_SOLD else repIndMetric
                val indMetricOptions = if (hideMoney) listOf(CalcIndMetric.QTY_SOLD) else CalcIndMetric.entries

                SarimSectionHeader("Rep performance", icon = SolarIcons.Analytics, accent = palette.cyan)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  SarimPopoverSelector(
                    label = "Representative",
                    selectedText = activeRep,
                    options = repOptions,
                    onSelect = { _, opt -> selectedOverviewRep = opt },
                    modifier = Modifier.weight(1f),
                    testTag = "overview_rep_select_btn",
                  )
                  SarimPopoverSelector(
                    label = "Metric",
                    selectedText = effectiveIndMetric.label,
                    options = indMetricOptions.map { it.label },
                    onSelect = { idx, _ -> repIndMetric = indMetricOptions[idx] },
                    modifier = Modifier.weight(1f),
                    testTag = "overview_rep_metric_btn",
                  )
                }

                val (indLabels, indValues) = remember(repSettlements, effectiveIndMetric, overviewRangeStart, overviewRangeEnd) {
                  SarimMetricsEngine.computeCalcIndChartData(
                    repSettlements = repSettlements,
                    period = TimePeriod.ALL_TIME,
                    metric = effectiveIndMetric,
                    referenceDateEpoch = overviewRangeEnd - 1L,
                    fromDateEpoch = overviewRangeStart,
                  )
                }
                val seriesHex = when (effectiveIndMetric) {
                  CalcIndMetric.NET_PROFIT -> 0xFF67C49CL
                  CalcIndMetric.GROSS_REV -> 0xFF70C2B8L
                  CalcIndMetric.QTY_SOLD -> 0xFFC4A1E3L
                }
                SarimTimelineChart(
                  labels = indLabels,
                  seriesList = listOf(ChartSeries(effectiveIndMetric.label, indValues, seriesHex)),
                  valueFormatter = { v ->
                    if (effectiveIndMetric == CalcIndMetric.QTY_SOLD) SarimFormat.formatKg(v)
                    else SarimFormat.formatRs(v, showSymbol = true, privacyHidden = hideMoney)
                  },
                  emptySubtitle = "No recorded settlements match this range yet.",
                )

                HorizontalDivider(color = divColor)
                SarimSectionHeader(
                  title = if (activeRep == "All Reps") "Rep comparison & collection" else "Collection · $activeRep",
                  icon = SolarIcons.Groups,
                  accent = palette.green,
                )
                val repLensOptions = if (hideMoney) listOf(RepBreakdownLens.BY_REP) else RepBreakdownLens.entries
                val activeRepLens = if (hideMoney) RepBreakdownLens.BY_REP else repBreakdownLens
                if (repLensOptions.size > 1) {
                  OverviewLensStrip(
                    options = repLensOptions,
                    selected = activeRepLens,
                    labelOf = { it.label },
                    onSelect = { repBreakdownLens = it },
                    accent = palette.green,
                    testTagPrefix = "overview_rep_breakdown",
                  )
                }

                when (activeRepLens) {
                  RepBreakdownLens.BY_REP -> {
                    val compMetricOptions = if (hideMoney) listOf(OverviewRepCompMetric.QTY_SOLD) else OverviewRepCompMetric.entries
                    val effectiveCompMetric = if (hideMoney) OverviewRepCompMetric.QTY_SOLD else repCompMetric
                    SarimPopoverSelector(
                      label = "Compare Reps By",
                      selectedText = effectiveCompMetric.label,
                      options = compMetricOptions.map { it.label },
                      onSelect = { idx, _ -> repCompMetric = compMetricOptions[idx] },
                      testTag = "overview_rep_comp_metric_btn",
                    )
                    if (compReps.isEmpty()) {
                      SarimEmptyState(
                        title = "No representatives yet",
                        subtitle = "Add a Sales Representative account or save a settlement to compare.",
                        icon = SolarIcons.Groups,
                        accent = palette.cyan,
                      )
                    } else {
                      val repSegments = compReps.mapIndexed { idx, r ->
                        val list = periodSettlements.filter { it.repName.equals(r, ignoreCase = true) }
                        val v = when (effectiveCompMetric) {
                          OverviewRepCompMetric.NET_PROFIT -> list.sumOf { it.grossRevenue - it.totalCost - it.fieldExpenses - it.commissionPaid - it.commissionPayable }
                          OverviewRepCompMetric.GROSS_REV -> list.sumOf { it.grossRevenue }
                          OverviewRepCompMetric.QTY_SOLD -> list.sumOf { it.netSoldKg }
                        }
                        val formatted = if (effectiveCompMetric == OverviewRepCompMetric.QTY_SOLD) {
                          SarimFormat.formatKg(v)
                        } else {
                          SarimFormat.formatRs(v, false, hideMoney)
                        }
                        BreakdownSegment(
                          label = r,
                          value = v,
                          displayValue = formatted,
                          color = if (v < 0.0) palette.red else sarimChartColor(idx),
                        )
                      }.sortedByDescending { it.value }
                      val totalText = if (effectiveCompMetric == OverviewRepCompMetric.QTY_SOLD) {
                        SarimFormat.formatKg(repSegments.sumOf { it.value })
                      } else {
                        SarimFormat.formatRs(repSegments.sumOf { it.value }, false, hideMoney)
                      }
                      SarimFlowBreakdown(
                        items = repSegments,
                        totalLabel = effectiveCompMetric.label,
                        totalValueText = totalText,
                        emptyMessage = "No settlements recorded for reps in this range.",
                        emptyIcon = SolarIcons.Groups,
                      )
                    }
                  }
                  RepBreakdownLens.CASH_DEBT -> {
                    val totalIssued = repSettlements.sumOf { it.creditIssuedValue }
                    val totalRec = repSettlements.sumOf { it.recoveredCredit }
                    val debt = (totalIssued - totalRec).coerceAtLeast(0.0)
                    val repTxPeriod = remember(state.sales, overviewRangeStart, overviewRangeEnd, activeRep) {
                      state.sales.filter {
                        !it.isDeleted && it.isRepSale &&
                          it.dateEpoch >= overviewRangeStart && it.dateEpoch < overviewRangeEnd &&
                          (activeRep == "All Reps" || it.repName.equals(activeRep, ignoreCase = true))
                      }
                    }
                    val cashSales = repTxPeriod.filter { it.mode == "SALE" && it.paymentType == "CASH" }.sumOf { it.totalValue }
                    val paidCredits = repTxPeriod.filter {
                      it.mode == "SALE" && it.paymentType == "CREDIT" && it.creditReceived && JsonCodecs.decodeCollectionAllocs(it.collectionAllocsJson).isEmpty()
                    }.sumOf { it.totalValue }
                    val credSales = repTxPeriod.filter { it.mode == "SALE" && it.paymentType == "CREDIT" && !it.creditReceived }
                      .sumOf { (it.totalValue - it.partialPaymentReceived).coerceAtLeast(0.0) }
                    val colls = repTxPeriod.filter { it.mode == "COLLECTION" }
                      .sumOf { it.amountReceived.takeIf { a -> a > 0.0 } ?: it.totalValue }
                    val settledMoneyIn = paidCredits + colls
                    val moneyIn = cashSales + settledMoneyIn

                    val flowSegments = listOf(
                      BreakdownSegment("Cash sales", cashSales, SarimFormat.formatRs(cashSales, false, hideMoney), palette.green),
                      BreakdownSegment("Collections & settled credit", settledMoneyIn, SarimFormat.formatRs(settledMoneyIn, false, hideMoney), palette.cyan),
                      BreakdownSegment("Open customer credit", credSales, SarimFormat.formatRs(credSales, false, hideMoney), palette.amber),
                    )
                    SarimFlowBreakdown(
                      items = flowSegments,
                      totalLabel = "Rep sales & collections",
                      totalValueText = SarimFormat.formatRs(moneyIn + credSales, false, hideMoney),
                      emptyMessage = "No rep customer cash or credit activity in this range.",
                      emptyIcon = SolarIcons.AccountBalanceWallet,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                      SarimStatTile("Money in", SarimFormat.formatRs(moneyIn, false, hideMoney), Modifier.weight(1f), palette.green)
                      SarimStatTile("Debt recovered", SarimFormat.formatRs(totalRec, false, hideMoney), Modifier.weight(1f), palette.cyan)
                      SarimStatTile("Settlement debt", SarimFormat.formatRs(debt, false, hideMoney), Modifier.weight(1f), palette.red)
                    }
                  }
                }
              }

              OverviewAnalyticsTopic.PRODUCTION -> {
                SarimSectionHeader("Production over time", icon = SolarIcons.PrecisionManufacturing, accent = palette.purple)
                OverviewLensStrip(
                  options = ProdTimelineLens.entries,
                  selected = prodTimelineLens,
                  labelOf = { it.label },
                  onSelect = { prodTimelineLens = it },
                  accent = palette.purple,
                  testTagPrefix = "overview_prod_timeline",
                )
                val monthLabels = snap.monthlyRows.map { it.monthLabel.take(3) }
                val (pLabels, pSeries) = when (prodTimelineLens) {
                  ProdTimelineLens.TOTAL_KG -> monthLabels to listOf(ChartSeries("Produced (kg)", snap.monthlyRows.map { it.producedKg }, 0xFFC4A1E3L))
                  ProdTimelineLens.FACTORY_UNITS -> monthLabels to listOf(ChartSeries("Factory (units)", snap.factoryOutputByMonth, 0xFF70C2B8L))
                  ProdTimelineLens.BY_FORMULA -> snap.prodByFormulaTrend
                  ProdTimelineLens.BY_STORE -> snap.prodByStoreTrend
                }
                SarimTimelineChart(
                  labels = pLabels,
                  seriesList = pSeries,
                  valueFormatter = { v ->
                    if (prodTimelineLens == ProdTimelineLens.FACTORY_UNITS) "${SarimFormat.formatQty(v, 0)} u"
                    else SarimFormat.formatKg(v)
                  },
                  emptySubtitle = "No production activity recorded in this range.",
                )

                HorizontalDivider(color = divColor)
                SarimSectionHeader("Production breakdown", icon = SolarIcons.Science, accent = palette.cyan)
                OverviewLensStrip(
                  options = ProdBreakdownLens.entries,
                  selected = prodBreakdownLens,
                  labelOf = { it.label },
                  onSelect = { prodBreakdownLens = it },
                  accent = palette.cyan,
                  testTagPrefix = "overview_prod_breakdown",
                )
                when (prodBreakdownLens) {
                  ProdBreakdownLens.STORES -> {
                    val activeStores = remember(state.stores) { state.stores.filter { !it.isDeleted } }
                    val prodMetricOptions = if (hideMoney) listOf(OverviewProdCompareMetric.WEIGHT) else OverviewProdCompareMetric.entries
                    val effectiveProdMetric = if (hideMoney) OverviewProdCompareMetric.WEIGHT else prodCompareMetric
                    SarimToggleGroup(
                      options = prodMetricOptions,
                      selected = effectiveProdMetric,
                      labelOf = { it.label },
                      onSelect = { prodCompareMetric = it },
                      testTagPrefix = "overview_prod_store_metric",
                    )
                    val rangeProd = remember(state.productionEntries, overviewRangeStart, overviewRangeEnd) {
                      state.productionEntries.filter { !it.isDeleted && !it.isReturn && it.dateEpoch in overviewRangeStart until overviewRangeEnd }
                    }
                    val storeSegments = if (activeStores.isNotEmpty()) {
                      activeStores.map { store ->
                        val items = rangeProd.filter { it.storeKey == store.storeKey }
                        val valNum = when (effectiveProdMetric) {
                          OverviewProdCompareMetric.WEIGHT -> items.sumOf { it.netWeightKg }
                          OverviewProdCompareMetric.VALUE -> items.sumOf { it.totalValue }
                          OverviewProdCompareMetric.COST -> items.sumOf { it.totalFormulaCost }
                          OverviewProdCompareMetric.PROFIT -> items.sumOf { it.totalProfit }
                        }
                        val formatted = if (effectiveProdMetric == OverviewProdCompareMetric.WEIGHT) {
                          SarimFormat.formatKg(valNum)
                        } else {
                          SarimFormat.formatRs(valNum, false, hideMoney)
                        }
                        BreakdownSegment(
                          label = store.name,
                          value = valNum,
                          displayValue = formatted,
                          color = if (valNum < 0.0) palette.red else storeColorForKey(store.storeKey, palette.isDark),
                        )
                      }.let { base ->
                        if (effectiveProdMetric == OverviewProdCompareMetric.WEIGHT && snap.prodStoreMoves.isNotEmpty()) {
                          base + snap.prodStoreMoves.mapIndexed { i, m ->
                            BreakdownSegment(m.label, m.value, m.secondaryText.ifBlank { SarimFormat.formatKg(m.value) }, sarimChartColor(base.size + i), badge = m.badge)
                          }
                        } else base
                      }.sortedByDescending { it.value }
                    } else {
                      (snap.prodByStore + snap.prodStoreMoves).mapIndexed { i, item ->
                        BreakdownSegment(item.label, item.value, item.secondaryText.ifBlank { SarimFormat.formatKg(item.value) }, sarimChartColor(i), badge = item.badge)
                      }
                    }
                    val totalText = if (effectiveProdMetric == OverviewProdCompareMetric.WEIGHT) {
                      SarimFormat.formatKg(storeSegments.sumOf { it.value })
                    } else {
                      SarimFormat.formatRs(storeSegments.sumOf { it.value }, false, hideMoney)
                    }
                    SarimFlowBreakdown(
                      items = storeSegments,
                      totalLabel = "Stores · ${effectiveProdMetric.label}",
                      totalValueText = totalText,
                      emptyMessage = "No store production recorded in this range.",
                      emptyIcon = SolarIcons.Storefront,
                    )
                  }
                  ProdBreakdownLens.FORMULAS -> {
                    val items = snap.prodByFormula + snap.prodFormulaMoves
                    val segments = items.mapIndexed { i, item ->
                      val formatted = if (item.secondaryText.isNotBlank()) "${SarimFormat.formatKg(item.value)} · ${item.secondaryText}"
                      else SarimFormat.formatKg(item.value)
                      BreakdownSegment(item.label, item.value, formatted, sarimChartColor(i), badge = item.badge)
                    }
                    SarimFlowBreakdown(
                      items = segments,
                      totalLabel = "Formula production",
                      totalValueText = SarimFormat.formatKg(segments.sumOf { it.value }),
                      emptyMessage = "No formula production recorded.",
                      emptyIcon = SolarIcons.Science,
                    )
                  }
                  ProdBreakdownLens.FACTORY_UNITS -> {
                    val segments = snap.factoryOutputByFormula.mapIndexed { i, item ->
                      val uText = "${SarimFormat.formatQty(item.value, 0)} u"
                      val formatted = if (item.secondaryText.isNotBlank()) "$uText · ${item.secondaryText}" else uText
                      BreakdownSegment(item.label, item.value, formatted, sarimChartColor(i), badge = item.badge)
                    }
                    SarimFlowBreakdown(
                      items = segments,
                      totalLabel = "Factory output",
                      totalValueText = "${SarimFormat.formatQty(segments.sumOf { it.value }, 0)} u",
                      emptyMessage = "No factory output recorded.",
                      emptyIcon = SolarIcons.Factory,
                    )
                  }
                  ProdBreakdownLens.FORMULA_COST -> {
                    val costSegments = state.formulas
                      .filter { !it.isDeleted }
                      .mapNotNull { f ->
                        val cost = snap.formulaSummaries[f.id]?.costPerKgAdjusted ?: 0.0
                        if (cost <= 0.0) null
                        else {
                          val linkedSuffix = if (snap.formulaLinkedMap[f.id] == true) " (linked)" else ""
                          Triple("${f.name}$linkedSuffix", cost, "${SarimFormat.formatQty(f.unitsAvailable, 1)} u")
                        }
                      }
                      .sortedByDescending { it.second }
                      .mapIndexed { idx, (name, cost, badge) ->
                        BreakdownSegment(
                          label = name,
                          value = cost,
                          displayValue = "${SarimFormat.formatRs(cost, true, hideMoney)}/kg",
                          color = sarimChartColor(idx),
                          badge = badge,
                        )
                      }
                    SarimFlowBreakdown(
                      items = costSegments,
                      showSharePct = false,
                      emptyMessage = "No formula costs calculated yet.",
                      emptyIcon = SolarIcons.Science,
                    )
                  }
                }
              }

              OverviewAnalyticsTopic.STOCK -> {
                SarimSectionHeader("Inventory & expenses", icon = SolarIcons.Inventory2, accent = palette.purple)
                OverviewLensStrip(
                  options = StockBreakdownLens.entries,
                  selected = stockBreakdownLens,
                  labelOf = { it.label },
                  onSelect = { stockBreakdownLens = it },
                  accent = palette.purple,
                  testTagPrefix = "overview_stock_breakdown",
                )
                when (stockBreakdownLens) {
                  StockBreakdownLens.RAW_STOCK -> {
                    val stockSegments = remember(snap.stockByValue, hideMoney) {
                      snap.stockByValue.mapIndexed { idx, item ->
                        BreakdownSegment(
                          label = item.label,
                          value = item.value,
                          displayValue = if (hideMoney) SarimFormat.formatRs(item.value, false, true)
                          else item.secondaryText.ifBlank { SarimFormat.formatRs(item.value) },
                          color = sarimChartColor(idx),
                        )
                      }
                    }
                    SarimFlowBreakdown(
                      items = stockSegments,
                      totalLabel = "Raw stock value",
                      totalValueText = SarimFormat.formatRs(snap.rawInventoryValue, false, hideMoney),
                      emptyMessage = "No raw material stock on hand.",
                      emptyIcon = SolarIcons.Inventory2,
                    )
                    HorizontalDivider(color = divColor)
                    val oos = state.rawMaterials.filter { !it.isDeleted && !it.name.equals("CHORA", ignoreCase = true) && it.stockKg <= 0.001 }
                    SarimSectionHeader("Out of stock", icon = SolarIcons.WarningAmber, accent = if (oos.isEmpty()) palette.green else palette.red)
                    if (oos.isEmpty()) {
                      Text("All active raw materials have stock.", color = palette.green, fontSize = 13.sp)
                    } else {
                      Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        oos.forEach { SarimChip(it.name, palette.red) }
                      }
                    }
                  }
                  StockBreakdownLens.EXPENSES -> {
                    val expSegments = remember(snap.expensesByCategory, hideMoney) {
                      snap.expensesByCategory.mapIndexed { idx, item ->
                        BreakdownSegment(
                          label = item.label,
                          value = item.value,
                          displayValue = if (hideMoney) SarimFormat.formatRs(item.value, true, true)
                          else item.secondaryText.ifBlank { SarimFormat.formatRs(item.value) },
                          color = sarimChartColor(idx + 3),
                        )
                      }
                    }
                    SarimFlowBreakdown(
                      items = expSegments,
                      totalLabel = "Total expenses",
                      totalValueText = SarimFormat.formatRs(snap.expensesTotal, false, hideMoney),
                      emptyMessage = "No expenses recorded in this range.",
                      emptyIcon = SolarIcons.ReceiptLong,
                    )
                  }
                }
              }
            }
          }

          OverviewPanel.CHECKS -> {
            val pa = snap.profitAudit
            if (pa != null) {
              val isLoss = pa.netProfit < 0.0
              SarimSectionHeader(
                title = "Profit check",
                icon = SolarIcons.Verified,
                accent = if (pa.losingCount > 0) palette.red else palette.green,
                trailing = {
                  SarimChip(
                    if (pa.losingCount > 0) "${pa.losingCount} at a loss" else "All profitable",
                    if (pa.losingCount > 0) palette.red else palette.green,
                  )
                },
              )
              Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SarimStatTile(
                  "Net profit",
                  SarimFormat.formatRs(pa.netProfit, false, hideMoney),
                  Modifier.weight(1f),
                  if (isLoss) palette.red else palette.green,
                )
                SarimStatTile(
                  "Sales profit",
                  SarimFormat.formatRs(pa.salesProfit, false, hideMoney),
                  Modifier.weight(1f),
                  if (pa.salesProfit < 0.0) palette.red else palette.cyan,
                )
              }
              if (pa.totalSalesCount > 0) {
                Text(
                  buildAnnotatedString {
                    append("${pa.losingCount} of ${pa.totalSalesCount} sales made a loss (")
                    withStyle(SpanStyle(color = palette.red, fontWeight = FontWeight.SemiBold)) {
                      append(SarimFormat.formatRs(pa.losingSum, false, hideMoney))
                    }
                    append(") · ${pa.gainingCount} earned ")
                    withStyle(SpanStyle(color = palette.green, fontWeight = FontWeight.SemiBold)) {
                      append(SarimFormat.formatRs(pa.gainingSum, false, hideMoney))
                    }
                  },
                  color = palette.textMuted,
                  fontSize = 12.sp,
                )
              } else {
                Text(
                  "No sales recorded in this range.",
                  color = palette.textMuted,
                  fontSize = 12.sp,
                )
              }
              if (pa.totalQtyKg > 0.001) {
                Text(
                  "Avg sell ${SarimFormat.formatRs(pa.avgPricePerKg, true, hideMoney)}/kg vs avg cost ${SarimFormat.formatRs(pa.avgCostPerKg, true, hideMoney)}/kg${if (pa.avgPricePerKg < pa.avgCostPerKg) ", so on average you sold below cost." else "."}",
                  color = palette.textMuted,
                  fontSize = 11.5.sp,
                )
              }
              if (pa.prodValue > 0.01) {
                Text(
                  "Net profit follows production (value ${SarimFormat.formatRs(pa.prodValue, false, hideMoney)} minus cost ${SarimFormat.formatRs(pa.prodCost, false, hideMoney)}, ${String.format(Locale.US, "%.1f%%", pa.prodMarginPct)} margin) and covers sold and unsold stock; sales profit is measured separately on quantity sold.",
                  color = palette.textMuted,
                  fontSize = 11.5.sp,
                )
              }

              if (pa.lossByCustomer.isNotEmpty() || pa.lossByStore.isNotEmpty()) {
                HorizontalDivider(color = divColor)
                SarimSectionHeader("Loss breakdown", icon = SolarIcons.TrendingDown, accent = palette.red)
                OverviewLensStrip(
                  options = LossBreakdownLens.entries,
                  selected = lossBreakdownLens,
                  labelOf = { it.label },
                  onSelect = { lossBreakdownLens = it },
                  accent = palette.red,
                  testTagPrefix = "overview_loss_breakdown",
                )
                val lossSource = if (lossBreakdownLens == LossBreakdownLens.CUSTOMERS) pa.lossByCustomer else pa.lossByStore
                val lossSegments = lossSource.mapIndexed { idx, item ->
                  BreakdownSegment(
                    label = item.label,
                    value = item.value,
                    displayValue = if (hideMoney) SarimFormat.formatRs(item.value, false, true)
                    else item.secondaryText.ifBlank { SarimFormat.formatRs(item.value) },
                    color = if (idx == 0) palette.red else palette.amber,
                  )
                }
                SarimFlowBreakdown(
                  items = lossSegments,
                  totalLabel = if (lossBreakdownLens == LossBreakdownLens.CUSTOMERS) "Customer losses" else "Store losses",
                  totalValueText = SarimFormat.formatRs(lossSegments.sumOf { it.value }, false, hideMoney),
                  emptyMessage = if (lossBreakdownLens == LossBreakdownLens.CUSTOMERS) "No customer losses in this period." else "No store losses in this period.",
                  emptyIcon = SolarIcons.TrendingDown,
                )
              }

              if (pa.worstSales.isNotEmpty()) {
                HorizontalDivider(color = divColor)
                SarimSectionHeader("Biggest losses", icon = SolarIcons.TrendingDown, accent = palette.red, subtitle = "Tap a losing sale to adjust its unit price.")
                Column(modifier = Modifier.fillMaxWidth()) {
                  pa.worstSales.forEachIndexed { idx, w ->
                    if (idx > 0) HorizontalDivider(color = divColor)
                    Row(
                      modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .testTag("overview_worst_loss_$idx")
                        .clickable {
                          val existing = snap.auditFindings.firstOrNull {
                            it.recordType == "SALE" && it.recordId == w.saleId &&
                              (it.code == "sale_loss" || it.code == "sale_negative_value")
                          }
                          val targetFinding = existing ?: AuditFinding(
                            id = "loss_sale_${w.saleId}",
                            severity = "WARNING",
                            recordType = "SALE",
                            recordId = w.saleId,
                            dateEpoch = w.dateEpoch,
                            title = "Sale at negative profit · ${w.customerName}",
                            reasons = listOf("Avg cost ${SarimFormat.formatRs(w.costPerKg)}/kg vs sell ${SarimFormat.formatRs(w.pricePerKg)}/kg"),
                            note = "Update unit price or review production batch cost.",
                            suggestedFieldLabel = "Price per kg (Rs)",
                            currentFieldValue = w.pricePerKg.toString(),
                            fixKind = AuditFixKind.NUMBER,
                            fieldKey = "pricePerKg",
                            code = "sale_loss",
                          )
                          startSingleFix(targetFinding)
                        }
                        .padding(vertical = 8.dp, horizontal = 4.dp),
                      horizontalArrangement = Arrangement.spacedBy(8.dp),
                      verticalAlignment = Alignment.CenterVertically,
                    ) {
                      Box(Modifier.width(3.dp).height(28.dp).clip(RoundedCornerShape(50)).background(palette.red))
                      Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(w.customerName, color = palette.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                          "${w.storeName} · ${SarimFormat.formatKg(w.quantityKg)} · ${SarimFormat.formatDate(w.dateEpoch)}",
                          color = palette.textMuted,
                          fontSize = 11.sp,
                          maxLines = 1,
                          overflow = TextOverflow.Ellipsis,
                        )
                      }
                      Column(horizontalAlignment = Alignment.End) {
                        Text(
                          SarimFormat.formatRs(w.lossAmount, false, hideMoney),
                          color = palette.red,
                          style = TabularNumberStyle.copy(fontSize = 13.sp, fontWeight = FontWeight.Bold),
                        )
                        Text(
                          "${SarimFormat.formatRs(w.pricePerKg, false, hideMoney)} vs ${SarimFormat.formatRs(w.costPerKg, false, hideMoney)}",
                          color = palette.textMuted,
                          fontSize = 10.5.sp,
                        )
                      }
                    }
                  }
                }
              }
              HorizontalDivider(color = divColor)
            }

            val errs = snap.auditFindings.count { it.severity == "ERROR" }
            val warns = snap.auditFindings.count { it.severity == "WARNING" }
            val chipText = when {
              errs > 0 -> "$errs errors"
              warns > 0 -> "$warns warnings"
              else -> "Clean"
            }
            val chipColor = when {
              errs > 0 -> palette.red
              warns > 0 -> palette.amber
              else -> palette.green
            }
            SarimSectionHeader(
              title = "Data check",
              icon = SolarIcons.FactCheck,
              accent = chipColor,
              subtitle = if (snap.auditFindings.isNotEmpty()) {
                "${snap.auditFindings.size} of ${snap.auditScannedCount} records need attention: $errs error(s) and $warns warning(s)."
              } else {
                "No problems found in ${snap.auditScannedCount} records."
              },
              trailing = { SarimChip(chipText, chipColor) },
            )

            if (snap.auditByCheck.isNotEmpty()) {
              Text("What was found", color = palette.textMuted, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
              @OptIn(ExperimentalLayoutApi::class)
              FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                snap.auditByCheck.forEach { group ->
                  val gColor = if (group.severity == "ERROR") palette.red else palette.amber
                  val isLinkGroup = group.code == "col_unapplied" || group.code == "link_orphan"
                  Surface(
                    shape = CircleShape,
                    color = gColor.copy(alpha = 0.11f),
                    border = BorderStroke(1.dp, gColor.copy(alpha = 0.36f)),
                    modifier = Modifier
                      .defaultMinSize(minHeight = 48.dp)
                      .clip(CircleShape)
                      .testTag("overview_check_chip_${group.code}")
                      .clickable {
                        if (isLinkGroup) {
                          viewModel.showDialog(
                            AppDialogRequest(
                              title = "Repair Payment Links",
                              body = "${group.count} link issue(s) found (${group.label}). Repair all broken collection references now?",
                              tone = DialogTone.WARNING,
                              confirmLabel = "Repair All",
                              onConfirm = { viewModel.repairSaleLinks() },
                            )
                          )
                        } else {
                          val matching = snap.auditFindings.filter { it.code == group.code }
                          if (matching.isNotEmpty()) startQueueFix(matching)
                        }
                      },
                  ) {
                    Row(
                      modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                      verticalAlignment = Alignment.CenterVertically,
                      horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                      Text(
                        group.count.toString(),
                        color = gColor,
                        style = TabularNumberStyle.copy(fontSize = 12.sp, fontWeight = FontWeight.ExtraBold),
                      )
                      Text(
                        group.label,
                        color = palette.textPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                      )
                    }
                  }
                }
              }
            }

            val linkFindings = snap.auditFindings.filter { it.recordType == "LINK_REPAIR" }
            val nonLinkFindings = snap.auditFindings.filter { it.recordType != "LINK_REPAIR" }

            if (linkFindings.isNotEmpty()) {
              SarimSecondaryButton(
                text = "Repair All Sale / Collection Links (${linkFindings.size})",
                icon = SolarIcons.Link,
                onClick = {
                  viewModel.showDialog(
                    AppDialogRequest(
                      title = "Repair Payment Links",
                      body = "${linkFindings.size} record(s) will be repaired. Payments from deleted collections are taken off the sales. Collection cash is never applied to sales; only Calculator reconciliation marks a sale paid. Records that are already correct are not touched.",
                      tone = DialogTone.WARNING,
                      confirmLabel = "Repair All",
                      onConfirm = { viewModel.repairSaleLinks() },
                    )
                  )
                },
                modifier = Modifier.fillMaxWidth(),
                testTag = "ov_repair_links_btn",
              )
            }

            if (nonLinkFindings.isNotEmpty()) {
              SarimPrimaryButton(
                text = "Fix one by one (${nonLinkFindings.size})",
                icon = SolarIcons.AutoFixHigh,
                onClick = { startQueueFix(nonLinkFindings) },
                modifier = Modifier.fillMaxWidth(),
                testTag = "overview_fix_all_btn",
              )
            }

            if (snap.auditFindings.isEmpty()) {
              SarimCallout("No negative-margin sales, zero-weight batches, or stock anomalies detected.", palette.green)
            } else {
              Column(modifier = Modifier.fillMaxWidth()) {
                snap.auditFindings.forEachIndexed { idx, finding ->
                  if (idx > 0) HorizontalDivider(color = divColor)
                  key(finding.id) {
                    val sevColor = if (finding.severity == "ERROR") palette.red else palette.amber
                    Row(
                      modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 52.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .testTag("overview_finding_${finding.id}")
                        .clickable { startSingleFix(finding) }
                        .padding(vertical = 8.dp, horizontal = 4.dp),
                      horizontalArrangement = Arrangement.spacedBy(8.dp),
                      verticalAlignment = Alignment.Top,
                    ) {
                      Box(Modifier.padding(top = 3.dp).width(3.dp).height(30.dp).clip(RoundedCornerShape(50)).background(sevColor))
                      Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                          Text(finding.title, color = palette.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp, modifier = Modifier.weight(1f))
                          Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (abs(finding.impact) > 0.01 && !hideMoney) {
                              Text(
                                SarimFormat.formatRs(finding.impact, false, hideMoney),
                                color = sevColor,
                                style = TabularNumberStyle.copy(fontSize = 11.5.sp, fontWeight = FontWeight.Bold),
                              )
                            }
                            SarimChip("Fix", sevColor)
                          }
                        }
                        Text("${finding.recordType} · ${SarimFormat.formatDate(finding.dateEpoch)} · ${finding.recordId}", color = palette.textMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        finding.reasons.forEach { r ->
                          Text("• $r", color = palette.textMuted, fontSize = 12.sp)
                        }
                      }
                    }
                  }
                }
              }
            }

            if (state.isAdmin) {
              HorizontalDivider(color = divColor)
              AiChecksSection(state, viewModel)
            }
          }

          OverviewPanel.ACTIVITY -> {
            SarimSectionHeader("Recent activity", icon = SolarIcons.History, accent = palette.cyan)
            if (snap.recentActivity.isEmpty()) {
              Text("No activity recorded in this period.", color = palette.textMuted, fontSize = 12.5.sp)
            } else {
              Column(modifier = Modifier.fillMaxWidth()) {
                snap.recentActivity.forEachIndexed { idx, act ->
                  if (idx > 0) HorizontalDivider(color = divColor)
                  val tone = Color(act.toneHex)
                  val displayAmount = if (hideMoney && act.amountText.any { it.isDigit() }) "•••" else act.amountText
                  Row(
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).padding(vertical = 8.dp, horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                  ) {
                    Box(Modifier.width(3.dp).height(24.dp).clip(RoundedCornerShape(50)).background(tone.copy(alpha = 0.85f)))
                    Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(tone))
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                      Text(act.title, color = palette.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                      val metaText = listOfNotNull(
                        act.subtitle.takeIf { it.isNotBlank() },
                        SarimFormat.formatDate(act.dateEpoch),
                        act.createdTimeText.takeIf { it.isNotBlank() },
                      ).joinToString(" · ")
                      Text(metaText, color = palette.textMuted, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(
                      displayAmount,
                      color = tone,
                      style = TabularNumberStyle.copy(fontSize = 13.sp, fontWeight = FontWeight.Bold),
                    )
                  }
                }
              }
            }

            HorizontalDivider(color = divColor)
            SarimSectionHeader("Monthly summary", icon = SolarIcons.CalendarMonth, accent = palette.green)
            Column(modifier = Modifier.fillMaxWidth()) {
              snap.monthlyRows.reversed().forEachIndexed { idx, row ->
                if (idx > 0) HorizontalDivider(color = divColor)
                val netTone = if (row.netProfit >= 0) palette.green else palette.red
                Row(
                  modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp, horizontal = 2.dp),
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                  verticalAlignment = Alignment.Top,
                ) {
                  Box(Modifier.padding(top = 3.dp).width(3.dp).height(34.dp).clip(RoundedCornerShape(50)).background(netTone))
                  Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                      Text(row.monthLabel, color = palette.green, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                      SarimChip("Net ${SarimFormat.formatRs(row.netProfit, false, hideMoney)}", netTone)
                    }
                    Text(
                      "Prod ${SarimFormat.formatKg(row.producedKg)} · Sales ${SarimFormat.formatRs(row.salesValue, false, hideMoney)} · Sales Profit ${SarimFormat.formatRs(row.salesProfit, false, hideMoney)}",
                      color = palette.textMuted,
                      fontSize = 11.5.sp,
                    )
                    Text(
                      "Expenses ${SarimFormat.formatRs(row.expenses, false, hideMoney)} · Cash In ${SarimFormat.formatRs(row.cashIn, false, hideMoney)} · Cash Out ${SarimFormat.formatRs(row.cashOut, false, hideMoney)}",
                      color = palette.textMuted,
                      fontSize = 11.5.sp,
                    )
                  }
                }
              }
            }
          }
        }
      }
    }
  }

  // Fix Dialog in Checks panel unified with SarimGlassDialogShell
  fixingFinding?.let { finding ->
    var inputVal by remember(finding.id, finding.currentFieldValue) { mutableStateOf(finding.currentFieldValue) }
    var selectedDateEpoch by remember(finding.id, finding.currentFieldValue) {
      mutableLongStateOf(finding.currentFieldValue.toLongOrNull() ?: System.currentTimeMillis())
    }
    var checkedBool by remember(finding.id, finding.currentFieldValue) {
      mutableStateOf(finding.currentFieldValue.equals("true", ignoreCase = true))
    }
    var isApplyingFix by remember(finding.id) { mutableStateOf(false) }
    val activeFormulas = remember(state.formulas) { state.formulas.filter { !it.isDeleted } }
    val activeEntities = remember(state.paymentEntities) { state.paymentEntities.filter { !it.isDeleted } }
    val payTypes = remember { listOf("EXPENSE", "PAYMENT_IN", "PAYMENT_OUT") }

    val fixTone = when {
      finding.fixKind == AuditFixKind.DELETE_ONLY -> DialogTone.PERMANENT
      finding.severity.equals("ERROR", ignoreCase = true) -> DialogTone.ERROR
      finding.fixKind == AuditFixKind.NEW_ID || finding.fixKind == AuditFixKind.LINK_REPAIR -> DialogTone.CONFIRM
      else -> DialogTone.WARNING
    }
    val fixIcon = when (fixTone) {
      DialogTone.PERMANENT -> SolarIcons.DeleteOutline
      DialogTone.ERROR -> SolarIcons.ErrorOutline
      DialogTone.CONFIRM -> when (finding.fixKind) {
        AuditFixKind.LINK_REPAIR -> SolarIcons.Link
        AuditFixKind.NEW_ID -> SolarIcons.Tag
        else -> SolarIcons.AutoFixHigh
      }
      else -> SolarIcons.Warning
    }
    val fixChip = when {
      finding.fixKind == AuditFixKind.DELETE_ONLY -> "Duplicate"
      finding.fixKind == AuditFixKind.LINK_REPAIR -> "Repair"
      finding.fixKind == AuditFixKind.NEW_ID -> "New ID"
      finding.severity.equals("ERROR", ignoreCase = true) -> "Error"
      else -> "Check"
    }
    val primaryText = when (finding.fixKind) {
      AuditFixKind.LINK_REPAIR -> "Repair Link"
      AuditFixKind.DELETE_ONLY -> "Delete Duplicate"
      AuditFixKind.NEW_ID -> "Generate New ID"
      else -> "Save Fix"
    }

    SarimGlassDialogShell(
      tone = fixTone,
      icon = fixIcon,
      title = finding.title,
      chipLabel = fixChip,
      headerCaption = if (fixQueueIds.isNotEmpty() && fixQueuePos >= 0) "Queue ${fixQueuePos + 1} / ${fixQueueIds.size}" else finding.recordType,
      headerAccessory = if (fixQueueIds.isNotEmpty()) {
        {
          TextButton(
            onClick = { advanceOrCloseFix() },
            modifier = Modifier.minimumInteractiveComponentSize().testTag("audit_skip_btn"),
          ) {
            Text("Skip", color = palette.cyan, fontWeight = FontWeight.Bold)
          }
        }
      } else null,
      dismissOnClickOutside = finding.fixKind != AuditFixKind.DELETE_ONLY,
      maxWidth = 430.dp,
      onDismiss = { fixingFindingId = null; fixQueueIds = emptyList(); fallbackFindings = emptyMap() },
      footerContent = {
        if (finding.deletable && finding.fixKind != AuditFixKind.DELETE_ONLY) {
          SarimDangerButton(
            text = if (isApplyingFix) "Deleting..." else "Delete Record Instead",
            enabled = !isApplyingFix,
            icon = SolarIcons.DeleteOutline,
            onClick = {
              if (!isApplyingFix) {
                isApplyingFix = true
                viewModel.deleteAuditFindingRecord(finding) { ok ->
                  isApplyingFix = false
                  if (ok) advanceOrCloseFix()
                }
              }
            },
            modifier = Modifier.fillMaxWidth(),
            testTag = "audit_delete_record_btn",
          )
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          SarimGlassDialogButton(
            text = if (fixQueueIds.isNotEmpty()) "Stop" else "Cancel",
            solid = false,
            tone = fixTone,
            enabled = !isApplyingFix,
            onClick = { fixingFindingId = null; fixQueueIds = emptyList(); fallbackFindings = emptyMap() },
            modifier = Modifier.weight(1f),
            testTag = "audit_cancel_btn",
          )
          SarimGlassDialogButton(
            text = if (isApplyingFix) "Saving..." else primaryText,
            solid = true,
            tone = fixTone,
            enabled = !isApplyingFix,
            onClick = {
              if (!isApplyingFix) {
                isApplyingFix = true
                val submittedVal = when (finding.fixKind) {
                  AuditFixKind.DATE -> selectedDateEpoch.toString()
                  AuditFixKind.BOOLEAN -> checkedBool.toString()
                  else -> inputVal
                }
                viewModel.applyAuditFix(finding, submittedVal) { ok ->
                  isApplyingFix = false
                  if (ok) advanceOrCloseFix()
                }
              }
            },
            modifier = Modifier.weight(3f),
            testTag = "audit_save_fix_btn",
          )
        }
      },
    ) {
      SarimGlassMetaRow(
        listOf(
          DialogFact("Record", finding.recordType),
          DialogFact("Date", SarimFormat.formatDate(finding.dateEpoch)),
        )
      )
      if (finding.reasons.isNotEmpty()) {
        SarimGlassBulletList(items = finding.reasons, tone = fixTone)
      }
      if (finding.note.isNotBlank()) {
        Text(finding.note, color = palette.textMuted, fontSize = 13.sp, lineHeight = 19.sp)
      }

      when (finding.fixKind) {
        AuditFixKind.LINK_REPAIR -> Unit
        AuditFixKind.DELETE_ONLY -> Unit
        AuditFixKind.NEW_ID -> Unit
        AuditFixKind.DATE -> {
          SarimDatePickerField(
            label = "Update · ${finding.suggestedFieldLabel}",
            dateEpoch = selectedDateEpoch,
            onDateSelected = {
              selectedDateEpoch = it
              inputVal = it.toString()
            },
            testTag = "audit_fix_date",
          )
        }
        AuditFixKind.BOOLEAN -> {
          SarimCheckboxRow(
            checked = checkedBool,
            onCheckedChange = {
              checkedBool = it
              inputVal = it.toString()
            },
            label = "Mark ${finding.suggestedFieldLabel} as received / settled",
          )
        }
        AuditFixKind.SELECT_FORMULA -> {
          val selectedFormula = activeFormulas.firstOrNull { it.id == inputVal } ?: activeFormulas.firstOrNull()
          LaunchedEffect(selectedFormula?.id) {
            if (inputVal.isBlank() && selectedFormula != null) inputVal = selectedFormula.id
          }
          if (activeFormulas.isEmpty()) {
            SarimCallout("No formulas available. Add one in Formula Manager first.", palette.amber)
          } else {
            SarimPopoverSelector(
              label = "Update · ${finding.suggestedFieldLabel}",
              selectedText = selectedFormula?.name ?: "Select Formula",
              options = activeFormulas.map { it.name },
              onSelect = { idx, _ -> inputVal = activeFormulas[idx].id },
              testTag = "audit_fix_formula",
            )
          }
        }
        AuditFixKind.SELECT_ENTITY -> {
          val selectedEntity = activeEntities.firstOrNull { it.id == inputVal } ?: activeEntities.firstOrNull()
          LaunchedEffect(selectedEntity?.id) {
            if (inputVal.isBlank() && selectedEntity != null) inputVal = selectedEntity.id
          }
          if (activeEntities.isEmpty()) {
            SarimCallout("No entities available. Add one in Payments first.", palette.amber)
          } else {
            SarimPopoverSelector(
              label = "Update · ${finding.suggestedFieldLabel}",
              selectedText = selectedEntity?.name ?: "Select Entity",
              options = activeEntities.map { it.name },
              onSelect = { idx, _ -> inputVal = activeEntities[idx].id },
              testTag = "audit_fix_entity",
            )
          }
        }
        AuditFixKind.SELECT_PAY_TYPE -> {
          SarimPopoverSelector(
            label = "Update · ${finding.suggestedFieldLabel}",
            selectedText = inputVal.ifBlank { "EXPENSE" },
            options = payTypes,
            onSelect = { _, opt -> inputVal = opt },
            testTag = "audit_fix_pay_type",
          )
        }
        AuditFixKind.NUMBER -> {
          SarimTextField(
            value = inputVal,
            onValueChange = { inputVal = it },
            label = "Update · ${finding.suggestedFieldLabel}",
            keyboardType = KeyboardType.Decimal,
            testTag = "audit_fix_number",
          )
        }
      }
    }
  }
}

@Composable
private fun <T> OverviewLensStrip(
  options: List<T>,
  selected: T,
  labelOf: (T) -> String,
  onSelect: (T) -> Unit,
  accent: Color,
  testTagPrefix: String,
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .horizontalScroll(rememberScrollState()),
    horizontalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    options.forEachIndexed { idx, opt ->
      val active = opt == selected
      Surface(
        shape = CircleShape,
        color = if (active) accent.copy(alpha = 0.14f) else scheme.surfaceContainerLow,
        border = BorderStroke(
          1.dp,
          if (active) accent.copy(alpha = 0.42f) else palette.border.copy(alpha = 0.42f),
        ),
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .clip(CircleShape)
          .testTag("${testTagPrefix}_$idx")
          .clickable { onSelect(opt) },
      ) {
        Text(
          text = labelOf(opt),
          color = if (active) accent else palette.textMuted,
          fontSize = 11.5.sp,
          fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
          modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
          maxLines = 1,
        )
      }
    }
  }
}

@Composable
private fun KpiWaveTile(
  title: String,
  value: String,
  subLine: String,
  wave: List<Double>,
  accent: Color,
  modifier: Modifier = Modifier,
  icon: ImageVector? = null,
  highlighted: Boolean = false,
  testTag: String? = null,
  onClick: (() -> Unit)? = null,
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val deltaPct = if (wave.size >= 2 && abs(wave[wave.size - 2]) > 0.01) {
    val prev = wave[wave.size - 2]
    val curr = wave.last()
    ((curr - prev) / abs(prev)) * 100.0
  } else 0.0

  val source = remember { MutableInteractionSource() }
  Surface(
    shape = RoundedCornerShape(18.dp),
    color = if (highlighted) accent.copy(alpha = 0.07f) else scheme.surfaceContainerLow.copy(alpha = 0.90f),
    border = BorderStroke(
      1.dp,
      if (highlighted) accent.copy(alpha = 0.36f) else palette.border.copy(alpha = 0.45f),
    ),
    modifier = modifier
      .let { m -> if (testTag != null) m.testTag(testTag) else m }
      .let { m -> if (onClick != null) m.clickable(interactionSource = source, indication = LocalIndication.current, onClick = onClick) else m },
  ) {
    Column(
      modifier = Modifier.padding(11.dp),
      verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
          if (icon != null) {
            Icon(
              imageVector = icon,
              contentDescription = null,
              tint = accent,
              modifier = Modifier.size(14.dp),
            )
          } else {
            Box(Modifier.width(3.dp).height(11.dp).clip(RoundedCornerShape(50)).background(accent))
          }
          Text(
            title.uppercase(),
            color = palette.textMuted,
            fontFamily = IbmPlexMonoFontFamily,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        if (deltaPct != 0.0) {
          val up = deltaPct >= 0
          val deltaColor = if (up) palette.green else palette.red
          Surface(
            shape = CircleShape,
            color = deltaColor.copy(alpha = 0.14f),
            border = BorderStroke(1.dp, deltaColor.copy(alpha = 0.32f)),
          ) {
            Row(
              modifier = Modifier.padding(start = 2.dp, end = 6.dp, top = 1.dp, bottom = 1.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(
                imageVector = if (up) SolarIcons.ArrowDropUp else SolarIcons.ArrowDropDown,
                contentDescription = if (up) "Up" else "Down",
                tint = deltaColor,
                modifier = Modifier.size(13.dp),
              )
              Text(
                "${abs(deltaPct).toInt()}%",
                color = deltaColor,
                fontFamily = IbmPlexMonoFontFamily,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
              )
            }
          }
        }
      }
      Text(
        value,
        color = if (highlighted) accent else palette.textPrimary,
        fontFamily = FrauncesFontFamily,
        fontSize = 18.5.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      if (wave.size >= 2) {
        SparklineWave(wave, accent)
      }
      if (subLine.isNotBlank()) {
        Text(subLine, color = palette.textMuted, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
    }
  }
}

/**
 * Compact KPI cell for the three-across rows of the Overview card.
 */
@Composable
private fun KpiMiniTile(
  title: String,
  value: String,
  subLine: String,
  wave: List<Double>,
  accent: Color,
  modifier: Modifier = Modifier,
  valueColor: Color? = null,
  testTag: String? = null,
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val deltaPct = if (wave.size >= 2 && abs(wave[wave.size - 2]) > 0.01) {
    val prev = wave[wave.size - 2]
    ((wave.last() - prev) / abs(prev)) * 100.0
  } else 0.0
  Surface(
    shape = RoundedCornerShape(16.dp),
    color = scheme.surfaceContainerLow.copy(alpha = 0.88f),
    border = BorderStroke(1.dp, palette.border.copy(alpha = 0.42f)),
    modifier = modifier.let { m -> if (testTag != null) m.testTag(testTag) else m },
  ) {
    Column(
      modifier = Modifier.padding(horizontal = 9.dp, vertical = 9.dp),
      verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.width(3.dp).height(10.dp).clip(RoundedCornerShape(50)).background(accent))
        Text(
          title.uppercase(),
          color = palette.textMuted,
          fontFamily = IbmPlexMonoFontFamily,
          fontSize = 8.5.sp,
          fontWeight = FontWeight.SemiBold,
          letterSpacing = 0.4.sp,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f, fill = false),
        )
        if (deltaPct != 0.0) {
          val up = deltaPct >= 0
          Text(
            (if (up) "▲" else "▼") + abs(deltaPct).toInt() + "%",
            color = if (up) palette.green else palette.red,
            fontFamily = IbmPlexMonoFontFamily,
            fontSize = 8.5.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
          )
        }
      }
      Text(
        value,
        color = valueColor ?: palette.textPrimary,
        style = TabularNumberStyle.copy(fontSize = 13.5.sp, fontWeight = FontWeight.Bold),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      if (subLine.isNotBlank()) {
        Text(subLine, color = palette.textMuted, fontSize = 9.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 12.sp)
      }
    }
  }
}
