package com.example.ui.tabs

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.ArrowDropUp
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.*
import com.example.ui.components.*
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.TabularNumberStyle
import com.example.util.AppDialogRequest
import com.example.util.DialogFact
import com.example.util.DialogTone
import com.example.util.SarimFormat
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel
import java.util.Locale
import kotlin.math.abs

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
    val liveIds = state.snapshot?.auditFindings?.map { it.id }?.toSet().orEmpty()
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
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    // 1. Header row + 3M / 6M / 12M
    item {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Column {
          ShimmerHeading("Overview", fontSizeSp = 26)
          Text(
            "Updated ${SarimFormat.formatTime(state.lastUpdatedMillis)}",
            color = palette.textMuted,
            fontSize = 11.5.sp,
          )
        }
        Box(modifier = Modifier.width(168.dp)) {
          SarimToggleGroup(
            options = OverviewRange.entries,
            selected = state.overviewRange,
            labelOf = { it.label },
            onSelect = { viewModel.setOverviewRange(it) },
            testTagPrefix = "overview_range",
          )
        }
      }
    }

    // 2. KPI Grid (8 tiles in 2 columns, aligned with web overview-data.js; overview tiles do not navigate away)
    item {
      val monthly = snap.monthlyRows
      val profitWave = monthly.map { it.netProfit }
      val salesWave = monthly.map { it.salesValue }
      val prodWave = monthly.map { it.producedKg }
      val netCash = snap.cashIn - snap.cashOut
      val netCashWave = monthly.map { it.cashIn - it.cashOut }

      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          KpiWaveTile(
            title = "Net profit",
            value = SarimFormat.formatRs(snap.netProfit, privacyHidden = hideMoney),
            subLine = if (snap.prodValueTotal > 0.01) {
              "${String.format(Locale.US, "%.1f%%", snap.netProfit / snap.prodValueTotal * 100.0)} margin on ${SarimFormat.formatRs(snap.prodValueTotal, false, hideMoney)}"
            } else {
              ""
            },
            wave = profitWave,
            accent = if (snap.netProfit < 0.0) palette.red else palette.green,
            highlighted = true,
            modifier = Modifier.weight(1f),
          )
          KpiWaveTile(
            title = "Sales",
            value = SarimFormat.formatRs(snap.salesTotal, privacyHidden = hideMoney),
            subLine = "${snap.salesCount} sale${if (snap.salesCount == 1) "" else "s"}",
            wave = salesWave,
            accent = palette.cyan,
            modifier = Modifier.weight(1f),
            testTag = "kpi_sales_tile",
          )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          KpiWaveTile(
            title = "Produced (kg)",
            value = SarimFormat.formatKg(snap.producedKg),
            subLine = if (snap.returnsKg > 0.01) {
              "+${SarimFormat.formatKg(snap.returnsKg)} returns"
            } else {
              "Cost ${SarimFormat.formatRs(snap.prodCostTotal, false, hideMoney)}"
            },
            wave = prodWave,
            accent = palette.purple,
            modifier = Modifier.weight(1f),
            testTag = "kpi_production_tile",
          )
          KpiWaveTile(
            title = "Remaining (kg)",
            value = SarimFormat.formatKg(snap.remainingKg),
            subLine = "${SarimFormat.formatQty(snap.rangeInKg, 1)} in · ${SarimFormat.formatQty(snap.rangeSoldKg, 1)} sold",
            wave = emptyList(),
            accent = if (snap.remainingKg < 0.0) palette.red else palette.amber,
            modifier = Modifier.weight(1f),
            testTag = "kpi_remaining_tile",
          )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          KpiWaveTile(
            title = "Net cash",
            value = SarimFormat.formatRs(netCash, privacyHidden = hideMoney),
            subLine = "In ${SarimFormat.formatRs(snap.cashIn, false, hideMoney)} · Out ${SarimFormat.formatRs(snap.cashOut, false, hideMoney)}",
            wave = netCashWave,
            accent = if (netCash < 0.0) palette.red else palette.green,
            modifier = Modifier.weight(1f),
            testTag = "kpi_ledger_tile",
          )
          KpiWaveTile(
            title = "Expenses",
            value = SarimFormat.formatRs(snap.expensesTotal, privacyHidden = hideMoney),
            subLine = "",
            wave = monthly.map { it.expenses },
            accent = palette.amber,
            modifier = Modifier.weight(1f),
            testTag = "kpi_expenses_tile",
          )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          KpiWaveTile(
            title = "Owed to you",
            value = SarimFormat.formatRs(snap.owedToYou, privacyHidden = hideMoney),
            subLine = "${snap.unpaidSalesCount} unreceived",
            wave = emptyList(),
            accent = palette.amber,
            modifier = Modifier.weight(1f),
            testTag = "kpi_owed_tile",
          )
          KpiWaveTile(
            title = "Stock",
            value = SarimFormat.formatRs(snap.totalStockValue, privacyHidden = hideMoney),
            subLine = "${snap.stockItemsCount} material${if (snap.stockItemsCount == 1) "" else "s"}${if (snap.outOfStockCount > 0) " · ${snap.outOfStockCount} out" else ""}",
            wave = emptyList(),
            accent = palette.purple,
            modifier = Modifier.weight(1f),
            testTag = "kpi_inventory_tile",
          )
        }
      }
    }

    // 3. "Right now" strip
    item {
      SarimCard(contentPadding = 12.dp) {
        Text("RIGHT NOW", color = palette.textMuted, fontSize = 10.5.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          RightNowPill("Production", SarimFormat.formatKg(snap.todayProducedKg), palette.purple, Modifier.weight(1f))
          RightNowPill("Sales", SarimFormat.formatRs(snap.todaySalesValue, false, hideMoney), palette.cyan, Modifier.weight(1f))
          RightNowPill("In", SarimFormat.formatRs(snap.todayCashIn, false, hideMoney), palette.green, Modifier.weight(1f))
          RightNowPill("Out", SarimFormat.formatRs(snap.todayCashOut, false, hideMoney), palette.red, Modifier.weight(1f))
        }
      }
    }

    // 4. Panel tabs
    item {
      val scheme = MaterialTheme.colorScheme
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        OverviewPanel.entries.forEach { panel ->
          val active = state.prefs.activeOverviewPanel == panel
          Surface(
            shape = RoundedCornerShape(50),
            color = if (active) lerp(scheme.surfaceContainerHigh, palette.green, 0.22f) else scheme.surfaceContainer,
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .clip(RoundedCornerShape(50))
              .clickable { viewModel.setOverviewPanel(panel) },
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              Text(
                panel.label,
                color = if (active) palette.green else palette.textPrimary,
                fontSize = 13.sp,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
              )
              if (panel == OverviewPanel.CHECKS && snap.auditFindings.isNotEmpty()) {
                val hasError = snap.auditFindings.any { it.severity == "ERROR" }
                SarimChip(
                  snap.auditFindings.size.toString(),
                  if (hasError) palette.red else palette.amber,
                )
              }
            }
          }
        }
      }
    }

    // 5. Panel Content
    when (state.prefs.activeOverviewPanel) {
      OverviewPanel.SALES -> {
        item {
          val labels = snap.monthlyRows.map { it.monthLabel.take(3) }
          SarimCard {
            Text("Money trends", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            MultiLineTrendChart(
              labels = labels,
              seriesList = listOf(
                ChartSeries("Sales", snap.monthlyRows.map { it.salesValue }, 0xFF38BDF8L),
                ChartSeries("Net profit", snap.monthlyRows.map { it.netProfit }, 0xFF34D399L),
                ChartSeries("Sales profit", snap.monthlyRows.map { it.salesProfit }, 0xFFA78BFAL),
                ChartSeries("Cash in", snap.monthlyRows.map { it.cashIn }, 0xFF2DD4BFL),
                ChartSeries("Cash out", snap.monthlyRows.map { it.cashOut }, 0xFFF59E0BL),
                ChartSeries("Expenses", snap.monthlyRows.map { it.expenses }, 0xFFF87171L),
              ),
              privacyHidden = hideMoney,
            )
          }
        }
        if (snap.monthlyRows.any { abs(it.netProfit) > 0.01 }) {
          item {
            SarimCard {
              Text("Net profit by month", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
              ColumnBarChart(
                labels = snap.monthlyRows.map { it.monthLabel.take(3) },
                values = snap.monthlyRows.map { it.netProfit },
                colors = snap.monthlyRows.map { if (it.netProfit >= 0.0) palette.green else palette.red },
              )
            }
          }
        }
        item {
          SarimCard {
            Text("Sales by customer over time", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            val (cLabels, cSeries) = snap.salesByCustomerTrend
            if (cSeries.none { s -> s.values.any { abs(it) > 0.001 } }) {
              Text("No customer sales trends in this range.", color = palette.textMuted, fontSize = 12.5.sp)
            } else {
              MultiLineTrendChart(labels = cLabels, seriesList = cSeries, privacyHidden = hideMoney)
            }
          }
        }
        item {
          SarimCard {
            Text("Sales by store over time", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            val (sLabels, sSeries) = snap.salesByStoreTrend
            if (sSeries.none { s -> s.values.any { abs(it) > 0.001 } }) {
              Text("No store sales trends in this range.", color = palette.textMuted, fontSize = 12.5.sp)
            } else {
              MultiLineTrendChart(labels = sLabels, seriesList = sSeries, privacyHidden = hideMoney)
            }
          }
        }
        item {
          SarimCard {
            Text("Stock movement (kg)", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            val movementBars = listOf(
              RankedBarItem("Sold", snap.rangeSoldKg, SarimFormat.formatKg(snap.rangeSoldKg)),
              RankedBarItem("Remaining", snap.remainingKg.coerceAtLeast(0.0), SarimFormat.formatKg(snap.remainingKg.coerceAtLeast(0.0))),
              RankedBarItem("Production + returns in", snap.rangeInKg, SarimFormat.formatKg(snap.rangeInKg)),
            ).filter { it.value > 0.001 }.sortedByDescending { it.value }
            RankedHorizontalBars(
              items = movementBars,
              barColor = palette.amber,
              emptyMessage = "No stock movement recorded in this range.",
            )
          }
        }
        item {
          SarimCard {
            Text("Sold by customer (kg)", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            val custKgBars = remember(snap.soldByCustomerKg, hideMoney) {
              if (!hideMoney) snap.soldByCustomerKg
              else snap.soldByCustomerKg.map { it.copy(secondaryText = "${SarimFormat.formatKg(it.value)} · ${SarimFormat.formatRs(0.0, false, true)}") }
            }
            RankedHorizontalBars(
              items = custKgBars,
              barColor = palette.amber,
              emptyMessage = "No customer quantities recorded in this range.",
            )
          }
        }
        item {
          SarimCard {
            Text("Who owes you", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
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
            if (snap.owedCustomers.isNotEmpty()) {
              Text("By customer, with age of the oldest sale", color = palette.textMuted, fontSize = 11.5.sp)
            }
            val debtorBars = remember(snap.owedCustomers, hideMoney) {
              if (!hideMoney) snap.owedCustomers
              else snap.owedCustomers.map { it.copy(secondaryText = SarimFormat.formatRs(it.value, true, true)) }
            }
            RankedHorizontalBars(
              items = debtorBars,
              barColor = palette.amber,
              emptyMessage = "No outstanding customer balances.",
            )
          }
        }
        item {
          SarimCard {
            Text("Top customers", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            val topCustBars = remember(snap.topCustomers, hideMoney) {
              if (!hideMoney) snap.topCustomers
              else snap.topCustomers.map { it.copy(secondaryText = SarimFormat.formatRs(it.value, false, true)) }
            }
            RankedHorizontalBars(
              items = topCustBars,
              barColor = palette.green,
              emptyMessage = "No customer sales recorded in this range.",
            )
          }
        }
        item {
          SarimCard {
            Text("Sales by store", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            RankedHorizontalBars(snap.salesByStore, palette.green, emptyMessage = "No store sales recorded in this range.")
          }
        }
        item {
          SarimCard {
            Text("Cash and credit sales", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            DonutShareChart(
              slices = listOf(
                Triple("Cash", snap.rangeCashSalesTotal, palette.green),
                Triple("Credit", snap.rangeCreditSalesTotal, palette.amber),
              ),
              centerLabel = "Split",
            )
          }
        }
      }

      OverviewPanel.PRODUCTION -> {
        item {
          SarimCard {
            Text("Production (kg)", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            ColumnBarChart(
              labels = snap.monthlyRows.map { it.monthLabel.take(3) },
              values = snap.monthlyRows.map { it.producedKg },
              colors = snap.monthlyRows.map { palette.purple },
            )
          }
        }
        item {
          SarimCard {
            Text("Production by formula over time", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            val (pfLabels, pfSeries) = snap.prodByFormulaTrend
            if (pfSeries.none { s -> s.values.any { abs(it) > 0.001 } }) {
              Text("No formula production trends in this range.", color = palette.textMuted, fontSize = 12.5.sp)
            } else {
              MultiLineTrendChart(labels = pfLabels, seriesList = pfSeries, privacyHidden = false)
            }
          }
        }
        item {
          SarimCard {
            Text("Production by store over time", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            val (psLabels, psSeries) = snap.prodByStoreTrend
            if (psSeries.none { s -> s.values.any { abs(it) > 0.001 } }) {
              Text("No store production trends in this range.", color = palette.textMuted, fontSize = 12.5.sp)
            } else {
              MultiLineTrendChart(labels = psLabels, seriesList = psSeries, privacyHidden = false)
            }
          }
        }
        item {
          SarimCard {
            Text("Factory output (units)", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            if (snap.factoryOutputByMonth.any { it > 0.0 }) {
              ColumnBarChart(
                labels = snap.monthlyRows.map { it.monthLabel.take(3) },
                values = snap.factoryOutputByMonth,
                colors = snap.monthlyRows.map { palette.purple },
              )
            } else {
              Text("No factory batches recorded in this range.", color = palette.textMuted, fontSize = 12.5.sp)
            }
          }
        }
        item {
          SarimCard {
            Text("Production by formula", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            RankedHorizontalBars(snap.prodByFormula + snap.prodFormulaMoves, palette.cyan, emptyMessage = "No formula production recorded.")
          }
        }
        item {
          SarimCard {
            Text("Production by store", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            RankedHorizontalBars(snap.prodByStore + snap.prodStoreMoves, palette.cyan, emptyMessage = "No store production recorded in this range.")
          }
        }
        item {
          SarimCard {
            Text("Factory output by formula", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            RankedHorizontalBars(snap.factoryOutputByFormula, palette.purple, emptyMessage = "No factory output recorded.")
          }
        }
        item {
          SarimCard {
            Text("Formula cost per kg", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            val fBars = state.formulas
              .filter { !it.isDeleted }
              .mapNotNull { f ->
                val cost = snap.formulaSummaries[f.id]?.costPerKgAdjusted ?: 0.0
                if (cost <= 0.0) null
                else {
                  val linkedSuffix = if (snap.formulaLinkedMap[f.id] == true) " (linked)" else ""
                  RankedBarItem("${f.name}$linkedSuffix", cost, "${SarimFormat.formatRs(cost, true, hideMoney)}/kg", "${SarimFormat.formatQty(f.unitsAvailable, 1)} u")
                }
              }
              .sortedByDescending { it.value }
            RankedHorizontalBars(fBars, palette.purple, emptyMessage = "No formula costs calculated yet.")
          }
        }
      }

      OverviewPanel.MONEY -> {
        item {
          SarimCard {
            Text("Cash in and out", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            MultiLineTrendChart(
              labels = snap.monthlyRows.map { it.monthLabel.take(3) },
              seriesList = listOf(
                ChartSeries("Cash In", snap.monthlyRows.map { it.cashIn }, 0xFF4ADE80),
                ChartSeries("Cash Out", snap.monthlyRows.map { it.cashOut }, 0xFFF87171),
                ChartSeries("Expenses", snap.monthlyRows.map { it.expenses }, 0xFFFBBF24),
              ),
              privacyHidden = hideMoney,
            )
          }
        }
        item {
          SarimCard {
            Text("Expenses by category", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            val expBars = remember(snap.expensesByCategory, hideMoney) {
              if (!hideMoney) snap.expensesByCategory
              else snap.expensesByCategory.map { it.copy(secondaryText = SarimFormat.formatRs(it.value, true, true)) }
            }
            RankedHorizontalBars(expBars, palette.amber, emptyMessage = "No expenses recorded in this range.")
          }
        }
      }

      OverviewPanel.STOCK -> {
        item {
          SarimCard {
            Text("Stock by value", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            val stockBars = remember(snap.stockByValue, hideMoney) {
              if (!hideMoney) snap.stockByValue
              else snap.stockByValue.map { it.copy(secondaryText = SarimFormat.formatRs(it.value, false, true)) }
            }
            RankedHorizontalBars(stockBars, palette.purple, emptyMessage = "No raw material stock on hand.")
          }
        }
        item {
          val oos = state.rawMaterials.filter { !it.isDeleted && !it.name.equals("CHORA", ignoreCase = true) && it.stockKg <= 0.001 }
          SarimCard {
            Text("Out of stock", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            if (oos.isEmpty()) {
              Text("All active raw materials have stock.", color = palette.green, fontSize = 13.sp)
            } else {
              Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                oos.forEach { SarimChip(it.name, palette.red) }
              }
            }
          }
        }
      }

      OverviewPanel.CHECKS -> {
        val pa = snap.profitAudit
        if (pa != null) {
          item {
            SarimCard {
              val isLoss = pa.netProfit < 0.0
              Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Profit check", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                SarimChip(
                  if (pa.losingCount > 0) "${pa.losingCount} at a loss" else "All profitable",
                  if (pa.losingCount > 0) palette.red else palette.green,
                )
              }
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
              Text(
                if (pa.totalSalesCount > 0) {
                  "${pa.losingCount} of ${pa.totalSalesCount} sales made a loss (-${SarimFormat.formatRs(pa.losingSum, false, hideMoney)}) · ${pa.gainingCount} earned +${SarimFormat.formatRs(pa.gainingSum, false, hideMoney)}"
                } else {
                  "No sales recorded in this range."
                },
                color = palette.textMuted,
                fontSize = 12.sp,
              )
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
            }
          }

          item {
            SarimCard {
              Text("Profit by month", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
              ColumnBarChart(
                labels = pa.monthlyLabels,
                values = pa.monthlyProfits,
                colors = pa.monthlyProfits.map { if (it >= 0.0) palette.green else palette.red },
              )
            }
          }

          if (pa.lossByCustomer.isNotEmpty() || pa.lossByStore.isNotEmpty()) {
            item {
              SarimCard {
                Text("Loss by customer", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                RankedHorizontalBars(
                  items = pa.lossByCustomer,
                  barColor = palette.red,
                  emptyMessage = "No customer losses in this period.",
                )
              }
            }
            item {
              SarimCard {
                Text("Loss by store", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                RankedHorizontalBars(
                  items = pa.lossByStore,
                  barColor = palette.amber,
                  emptyMessage = "No store losses in this period.",
                )
              }
            }
          }

          if (pa.worstSales.isNotEmpty()) {
            item {
              SarimCard {
                Text("Biggest losses", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Text("Tap a losing sale to adjust its unit price.", color = palette.textMuted, fontSize = 11.5.sp)
                val scheme = MaterialTheme.colorScheme
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                  pa.worstSales.forEachIndexed { idx, w ->
                    Surface(
                      shape = RoundedCornerShape(18.dp),
                      color = lerp(scheme.surfaceContainerHigh, palette.red, 0.10f),
                      modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 52.dp)
                        .clip(RoundedCornerShape(18.dp))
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
                        },
                    ) {
                      Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                      ) {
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
                            "-${SarimFormat.formatRs(w.lossAmount, false, hideMoney)}",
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
              }
            }
          }
        }

        item {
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
          SarimCard {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
              Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Data check", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Text(
                  if (snap.auditFindings.isNotEmpty()) {
                    "${snap.auditFindings.size} of ${snap.auditScannedCount} records need attention: $errs error(s) and $warns warning(s)."
                  } else {
                    "No problems found in ${snap.auditScannedCount} records."
                  },
                  color = palette.textMuted,
                  fontSize = 11.5.sp,
                )
              }
              Spacer(Modifier.width(8.dp))
              SarimChip(chipText, chipColor)
            }

            if (snap.auditByCheck.isNotEmpty()) {
              Text("What was found", color = palette.textMuted, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
              @OptIn(ExperimentalLayoutApi::class)
              FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                val scheme = MaterialTheme.colorScheme
                snap.auditByCheck.forEach { group ->
                  val gColor = if (group.severity == "ERROR") palette.red else palette.amber
                  val isLinkGroup = group.code == "col_unapplied" || group.code == "link_orphan"
                  Surface(
                    shape = RoundedCornerShape(50),
                    color = lerp(scheme.surfaceContainerHigh, gColor, 0.16f),
                    modifier = Modifier
                      .defaultMinSize(minHeight = 48.dp)
                      .clip(RoundedCornerShape(50))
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
                onClick = { startQueueFix(nonLinkFindings) },
                modifier = Modifier.fillMaxWidth(),
                testTag = "overview_fix_all_btn",
              )
            }

            if (snap.auditFindings.isEmpty()) {
              SarimCallout("No negative-margin sales, zero-weight batches, or stock anomalies detected.", palette.green)
            } else {
              Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val scheme = MaterialTheme.colorScheme
                snap.auditFindings.forEach { finding ->
                  key(finding.id) {
                    val sevColor = if (finding.severity == "ERROR") palette.red else palette.amber
                    Surface(
                      shape = RoundedCornerShape(22.dp),
                      color = lerp(scheme.surfaceContainerHigh, sevColor, 0.12f),
                      modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 56.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .testTag("overview_finding_${finding.id}")
                        .clickable { startSingleFix(finding) },
                    ) {
                      Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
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
          }
        }
      }

      OverviewPanel.ACTIVITY -> {
        item {
          SarimCard {
            Text("Recent activity", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            if (snap.recentActivity.isEmpty()) {
              Text("No activity recorded in this period.", color = palette.textMuted, fontSize = 12.5.sp)
            } else {
              Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val scheme = MaterialTheme.colorScheme
                snap.recentActivity.forEach { act ->
                  val tone = Color(act.toneHex)
                  val displayAmount = if (hideMoney && act.amountText.contains("Rs")) "Rs •••" else act.amountText
                  Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = lerp(scheme.surfaceContainerHigh, tone, 0.09f),
                  ) {
                    Row(
                      modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 56.dp).padding(12.dp),
                      verticalAlignment = Alignment.CenterVertically,
                      horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                      Box(Modifier.width(3.5.dp).height(26.dp).clip(RoundedCornerShape(50)).background(tone.copy(alpha = 0.85f)))
                      Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(tone))
                      Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(act.title, color = palette.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${act.subtitle} · ${SarimFormat.formatDate(act.dateEpoch)}", color = palette.textMuted, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
            }
          }
        }
        item {
          SarimCard {
            Text("Monthly summary", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
              val scheme = MaterialTheme.colorScheme
              snap.monthlyRows.reversed().forEach { row ->
                val netTone = if (row.netProfit >= 0) palette.green else palette.red
                Surface(
                  shape = RoundedCornerShape(20.dp),
                  color = lerp(scheme.surfaceContainerHigh, netTone, 0.07f),
                ) {
                  Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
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
      DialogTone.PERMANENT -> Icons.Rounded.Delete
      DialogTone.ERROR -> Icons.Rounded.ErrorOutline
      DialogTone.CONFIRM -> Icons.Rounded.Build
      else -> Icons.Rounded.Warning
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
private fun KpiWaveTile(
  title: String,
  value: String,
  subLine: String,
  wave: List<Double>,
  accent: Color,
  modifier: Modifier = Modifier,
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
  val (pressScale, pressCorner) = rememberExpressivePress(source, restCorner = 28.dp, pressedCorner = 18.dp, pressedScale = 0.97f)
  val tileShape = RoundedCornerShape(pressCorner)
  val tileColor = lerp(scheme.surfaceContainer, accent, if (highlighted) 0.16f else 0.07f)

  Surface(
    modifier = modifier
      .then(if (onClick != null) Modifier.graphicsLayer { scaleX = pressScale; scaleY = pressScale } else Modifier)
      .clip(tileShape)
      .let { m -> if (testTag != null) m.testTag(testTag) else m }
      .let { m -> if (onClick != null) m.clickable(interactionSource = source, indication = LocalIndication.current, onClick = onClick) else m },
    shape = tileShape,
    color = tileColor,
  ) {
    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(title, color = palette.textMuted, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (deltaPct != 0.0) {
          val up = deltaPct >= 0
          val deltaColor = if (up) palette.green else palette.red
          Surface(
            shape = RoundedCornerShape(50),
            color = deltaColor.copy(alpha = 0.16f),
          ) {
            Row(
              modifier = Modifier.padding(start = 3.dp, end = 6.dp, top = 1.dp, bottom = 1.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(
                imageVector = if (up) Icons.Rounded.ArrowDropUp else Icons.Rounded.ArrowDropDown,
                contentDescription = if (up) "Up" else "Down",
                tint = deltaColor,
                modifier = Modifier.size(14.dp),
              )
              Text(
                "${abs(deltaPct).toInt()}%",
                color = deltaColor,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Bold,
              )
            }
          }
        }
      }
      Text(
        value,
        color = palette.textPrimary,
        style = TabularNumberStyle.copy(fontSize = 17.5.sp, fontWeight = FontWeight.ExtraBold),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      if (wave.size >= 2) {
        SparklineWave(wave, accent)
      }
      if (subLine.isNotBlank()) {
        Text(subLine, color = palette.textMuted, fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
    }
  }
}

@Composable
private fun RightNowPill(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  Surface(
    modifier = modifier,
    shape = RoundedCornerShape(20.dp),
    color = lerp(scheme.surfaceContainerHigh, color, 0.12f),
  ) {
    Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(label, color = palette.textMuted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(value, color = color, style = TabularNumberStyle.copy(fontSize = 12.sp, fontWeight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
  }
}
