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
import com.example.data.ai.AuditAutoFix
import com.example.data.ai.InsightSeverity
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.SarimShapes
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel
import com.example.ui.components.SarimSecondaryButton
import com.example.ui.components.SarimSectionHeader
import com.example.ui.components.SolarIcons

private const val MAX_BUSINESS_SHOWN = 5
private const val MAX_AUDIT_SHOWN = 8

/**
 * Admin-only addition to the Overview "Checks" panel. It sits under the existing Profit check and Data check
 * and adds what the on-device engines learn from the same records: business trends, and the audit problems the
 * ledger checks above do not already list (stale customer totals, over-allocated collections, factory and
 * stock inconsistencies, a stuck sync queue...). Findings with a safe automatic repair get a one-tap button.
 * Status is a plain dot, no pills. A row about one customer opens that customer.
 */
@Composable
fun AiChecksSection(state: SarimUiState, viewModel: SarimViewModel) {
  val palette = LocalSarimPalette.current
  val business = state.businessInsights
  val report = state.auditReport
  val extra = report?.additional.orEmpty()
  if (business.isEmpty() && extra.isEmpty() && report == null) return

  Column(modifier = Modifier.fillMaxWidth().testTag("ai_checks_section"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
        modifier = Modifier.padding(top = 6.dp).testTag("business_insights_empty"),
      )
    } else {
      business.take(MAX_BUSINESS_SHOWN).forEach { a ->
        AlertRow(a.severity, a.title, a.detail, a.customerId, "business_insight_row", viewModel)
      }
      if (business.size > MAX_BUSINESS_SHOWN) MoreText(business.size - MAX_BUSINESS_SHOWN)
    }

    if (report != null) {
      Box(Modifier.padding(top = 12.dp)) {
        SarimSectionHeader(
          title = "More data checks",
          icon = SolarIcons.FactCheck,
          accent = palette.cyan,
          subtitle = report.summary,
        )
      }
      if (extra.isEmpty()) {
        Text(
          text = "Balances, collections, factory, production, stock and sync all add up.",
          color = palette.textMuted,
          fontSize = 12.5.sp,
          modifier = Modifier.padding(top = 6.dp).testTag("audit_clean"),
        )
      } else {
        extra.take(MAX_AUDIT_SHOWN).forEach { f ->
          AlertRow(f.severity, f.title, f.detail + "\nFix: " + f.fix, f.customerId, "audit_finding_row", viewModel)
        }
        if (extra.size > MAX_AUDIT_SHOWN) MoreText(extra.size - MAX_AUDIT_SHOWN)
        val fixes = extra.map { it.autoFix }.filter { it != AuditAutoFix.NONE }.distinct()
        fixes.forEach { fix ->
          val (label, tag) = when (fix) {
            AuditAutoFix.REBUILD_BALANCES -> "Recalculate customer balances" to "ai_fix_balances"
            AuditAutoFix.REPAIR_LINKS -> "Repair collection links" to "ai_fix_links"
            AuditAutoFix.FILL_PAYMENT_DATES -> "Fill payment dates from settlements" to "ai_fix_dates"
            AuditAutoFix.NONE -> "" to ""
          }
          Box(Modifier.padding(top = 8.dp)) {
            SarimSecondaryButton(
              text = label,
              onClick = { viewModel.runAuditAutoFix(fix) },
              modifier = Modifier.fillMaxWidth(),
              testTag = tag,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun MoreText(n: Int) {
  val palette = LocalSarimPalette.current
  Text(text = "$n more", color = palette.textMuted, fontSize = 12.sp, modifier = Modifier.padding(start = 18.dp, top = 4.dp))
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
  val base = Modifier.fillMaxWidth().clip(SarimShapes.Small)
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
      Text(text = detail, color = palette.textMuted, fontSize = 12.sp, maxLines = 5, overflow = TextOverflow.Ellipsis)
    }
  }
}
