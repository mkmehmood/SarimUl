package com.example.ui.components.ledger

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.ai.BuyerForecast
import com.example.data.ai.BuyerInsight
import com.example.data.ai.InsightSeverity
import com.example.ui.theme.LocalSarimPalette
import com.example.util.format.SarimFormat
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel
import com.example.ui.components.SarimCard
import com.example.ui.components.SarimSectionHeader
import com.example.ui.components.SolarIcons

private const val MAX_INSIGHTS_SHOWN = 6
private const val MAX_FORECASTS_SHOWN = 3

/**
 * Overview card for the on-device buyer-behaviour model: what needs attention (overdue buyers, late payers,
 * order-size and rate shifts) and who is expected to order next. Everything is learned from this device's own
 * ledger. Tapping a row opens the customer; "Alerts" switches the high-importance device notifications.
 */
@Composable
fun BuyerInsightsCard(state: SarimUiState, viewModel: SarimViewModel) {
  val palette = LocalSarimPalette.current
  val insights = state.buyerInsights
  val forecasts = state.buyerForecasts
  SarimCard(modifier = Modifier.testTag("buyer_insights_card")) {
    SarimSectionHeader(
      title = "Buyer insights",
      icon = SolarIcons.Groups,
      accent = palette.cyan,
      subtitle = state.buyerModelSummary.ifBlank { "Learning from your sales on this device" },
      trailing = {
        Text(
          text = if (state.buyerAlertsOn) "Alerts on" else "Alerts off",
          color = if (state.buyerAlertsOn) palette.green else palette.textMuted,
          fontSize = 12.sp,
          fontWeight = FontWeight.SemiBold,
          modifier = Modifier
            .clip(com.example.ui.theme.SarimShapes.XSmall)
            .clickable { viewModel.setBuyerAlertsEnabled(!state.buyerAlertsOn) }
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .testTag("buyer_alerts_toggle"),
        )
      },
    )

    if (insights.isEmpty()) {
      Text(
        text = "Nothing unusual right now. Buyers are ordering and paying in line with their usual pattern.",
        color = palette.textMuted,
        fontSize = 12.5.sp,
        modifier = Modifier.padding(top = 8.dp).testTag("buyer_insights_empty"),
      )
    } else {
      Column(modifier = Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        insights.take(MAX_INSIGHTS_SHOWN).forEach { ins ->
          InsightRow(ins, onOpen = { viewModel.openBuyerInsightCustomer(ins.customerId) })
        }
        if (insights.size > MAX_INSIGHTS_SHOWN) {
          Text(
            text = "${insights.size - MAX_INSIGHTS_SHOWN} more",
            color = palette.textMuted,
            fontSize = 12.sp,
            modifier = Modifier.padding(start = 18.dp, top = 4.dp),
          )
        }
      }
    }

    if (forecasts.isNotEmpty()) {
      Text(
        text = "Next orders expected",
        color = palette.textMuted,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 12.dp, bottom = 2.dp),
      )
      forecasts.take(MAX_FORECASTS_SHOWN).forEach { f ->
        ForecastRow(f, onOpen = { viewModel.openBuyerInsightCustomer(f.customerId) })
      }
    }
  }
}

@Composable
private fun InsightRow(ins: BuyerInsight, onOpen: () -> Unit) {
  val palette = LocalSarimPalette.current
  val dot: Color = when (ins.severity) {
    InsightSeverity.HIGH -> palette.red
    InsightSeverity.MEDIUM -> palette.amber
    InsightSeverity.LOW -> palette.textMuted
  }
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .clip(com.example.ui.theme.SarimShapes.Compact)
      .clickable(onClick = onOpen)
      .padding(horizontal = 4.dp, vertical = 6.dp)
      .testTag("buyer_insight_row"),
    verticalAlignment = Alignment.Top,
    horizontalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Box(Modifier.padding(top = 5.dp).size(8.dp).clip(CircleShape).background(dot))
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = ins.title,
        color = palette.textPrimary,
        fontSize = 13.5.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      Text(text = ins.detail, color = palette.textMuted, fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
  }
}

@Composable
private fun ForecastRow(f: BuyerForecast, onOpen: () -> Unit) {
  val palette = LocalSarimPalette.current
  val whenText = when (f.daysToGo) {
    0 -> "today"
    1 -> "tomorrow"
    else -> "in ${f.daysToGo} days"
  }
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .clip(com.example.ui.theme.SarimShapes.Compact)
      .clickable(onClick = onOpen)
      .padding(horizontal = 4.dp, vertical = 5.dp),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      text = f.customerName,
      color = palette.textPrimary,
      fontSize = 13.sp,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.weight(1f),
    )
    Text(
      text = "$whenText · about ${SarimFormat.formatKg(f.expectedQtyKg)}",
      color = palette.textMuted,
      fontSize = 12.sp,
    )
  }
}
