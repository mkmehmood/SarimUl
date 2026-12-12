package com.example.ui.components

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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import com.example.data.ai.InsightSeverity
import com.example.ui.theme.LocalSarimPalette
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel

private const val MAX_BUSINESS_SHOWN = 5
private const val MAX_AUDIT_SHOWN = 6

/**
 * Overview card for the whole-app engines, below the buyer card (admin only): business trends found in the
 * sales, collections, rep, factory, production and expense records, and the data audit that checks every
 * record type for numbers that do not add up. All of it is computed on this device from the local database.
 * Rows carry a plain status dot only. A row about one customer opens that customer.
 */
@Composable
fun BusinessAuditCard(state: SarimUiState, viewModel: SarimViewModel) {
  val palette = LocalSarimPalette.current
  val business = state.businessInsights
  val report = state.auditReport
  SarimCard(modifier = Modifier.testTag("business_audit_card")) {
    SarimSectionHeader(
      title = "Business insights",
      icon = SolarIcons.Analytics,
      accent = palette.amber,
      subtitle = "Trends learned from your own records",
    )
    if (business.isEmpty()) {
      Text(
        text = "No unusual change in sales, collections, reps, production or expenses this week.",
        color = palette.textMuted,
        fontSize = 12.5.sp,
        modifier = Modifier.padding(top = 8.dp).testTag("business_insights_empty"),
      )
    } else {
      Column(modifier = Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        business.take(MAX_BUSINESS_SHOWN).forEach { a ->
          AlertRow(a.severity, a.title, a.detail, a.customerId, "business_insight_row", viewModel)
        }
        if (business.size > MAX_BUSINESS_SHOWN) MoreText(business.size - MAX_BUSINESS_SHOWN)
      }
    }

    Box(Modifier.padding(top = 14.dp)) {
      SarimSectionHeader(
        title = "Data audit",
        icon = SolarIcons.FactCheck,
        accent = palette.cyan,
        subtitle = report?.summary ?: "Checking your records on this device",
      )
    }
    if (report != null && report.findings.isEmpty()) {
      Text(
        text = "Every sale, payment, expense and production record adds up.",
        color = palette.textMuted,
        fontSize = 12.5.sp,
        modifier = Modifier.padding(top = 8.dp).testTag("audit_clean"),
      )
    } else if (report != null) {
      Column(modifier = Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        report.findings.take(MAX_AUDIT_SHOWN).forEach { f ->
          AlertRow(f.severity, f.title, f.detail + "\nFix: " + f.fix, f.customerId, "audit_finding_row", viewModel)
        }
        if (report.findings.size > MAX_AUDIT_SHOWN) MoreText(report.findings.size - MAX_AUDIT_SHOWN)
      }
    }
  }
}

@Composable
private fun MoreText(n: Int) {
  val palette = LocalSarimPalette.current
  Text(text = "+$n more", color = palette.textMuted, fontSize = 12.sp, modifier = Modifier.padding(start = 18.dp, top = 4.dp))
}

@Composable
private fun AlertRow(
  severity: InsightSeverity,
  title: String,
  detail: String,
  customerId: String?,
  tag: String,
  viewModel: SarimViewModel,
) {
  val palette = LocalSarimPalette.current
  val dot: Color = when (severity) {
    InsightSeverity.HIGH -> palette.red
    InsightSeverity.MEDIUM -> palette.amber
    InsightSeverity.LOW -> palette.textMuted
  }
  val base = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
  Row(
    modifier = (if (customerId != null) base.clickable { viewModel.openBuyerInsightCustomer(customerId) } else base)
      .padding(horizontal = 4.dp, vertical = 6.dp)
      .testTag(tag),
    verticalAlignment = Alignment.Top,
    horizontalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Box(Modifier.padding(top = 5.dp).size(8.dp).clip(CircleShape).background(dot))
    Column(modifier = Modifier.weight(1f)) {
      Text(text = title, color = palette.textPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
      Text(text = detail, color = palette.textMuted, fontSize = 12.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
    }
  }
}
