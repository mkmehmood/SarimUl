package com.example.ui.screens

import com.example.ui.components.sarimDialogLook
import com.example.platform.randomUuid

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.data.repository.*
import com.example.ui.components.*
import com.example.ui.theme.FrauncesFontFamily
import com.example.ui.theme.IbmPlexMonoFontFamily
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.TabularNumberStyle
import com.example.util.DialogTone
import com.example.util.FeedbackKind
import com.example.util.FeedbackTone
import com.example.util.SarimFormat
import kotlin.math.abs
import kotlin.math.roundToInt

@Suppress("UNUSED_PARAMETER")
private fun formatRsSigned(amount: Double, hideMoney: Boolean, alwaysPlus: Boolean = false): String =
  SarimFormat.formatRs(abs(amount), false, hideMoney)

/**
 * Custom Canvas-backed hero verdict card with radial astrolabe glow, animated Nisab arc gauge,
 * Fraunces display payable figure, and inline 3-cell balance equation.
 */
@Composable
internal fun ZakatAtelierHeroCard(
  summary: ZakatSummary,
  hideMoney: Boolean,
  onShare: () -> Unit,
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val cfg = summary.config

  val statusBadge = when (summary.status) {
    ZakatEligibilityStatus.ZAKAT_DUE -> "ZAKAT OBLIGATORY"
    ZakatEligibilityStatus.BELOW_NISAB -> "BELOW NISAB"
    ZakatEligibilityStatus.RATE_REQUIRED -> "SET NISAB RATE"
  }
  val statusColor = when (summary.status) {
    ZakatEligibilityStatus.ZAKAT_DUE -> palette.green
    ZakatEligibilityStatus.BELOW_NISAB -> palette.cyan
    ZakatEligibilityStatus.RATE_REQUIRED -> palette.amber
  }

  val rawRatio = when {
    !summary.nisabConfigured || summary.nisabThreshold <= 0.0 -> 0f
    else -> (summary.netZakatableWealth / summary.nisabThreshold).toFloat()
  }
  val clampedProgress = rawRatio.coerceIn(0f, 1f)
  val animatedProgress by animateFloatAsState(
    targetValue = clampedProgress,
    animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessLow),
    label = "zakatArcProgress",
  )

  val surfaceTint = when (summary.status) {
    ZakatEligibilityStatus.ZAKAT_DUE -> palette.green.copy(alpha = 0.07f)
    ZakatEligibilityStatus.BELOW_NISAB -> scheme.surfaceContainerLow
    ZakatEligibilityStatus.RATE_REQUIRED -> palette.amber.copy(alpha = 0.06f)
  }

  Surface(
    shape = RoundedCornerShape(26.dp),
    color = Color.Transparent,
    border = BorderStroke(
      width = 1.dp,
      color = if (summary.status == ZakatEligibilityStatus.ZAKAT_DUE) {
        palette.green.copy(alpha = 0.45f)
      } else {
        palette.border.copy(alpha = 0.65f)
      },
    ),
    modifier = Modifier.fillMaxWidth().sarimDialogLook(scheme.surfaceContainer, RoundedCornerShape(26.dp)),
    contentColor = androidx.compose.material3.contentColorFor(scheme.surfaceContainer),
  ) {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .background(surfaceTint)
        .drawBehind {
          val glowCenter = Offset(size.width * 0.85f, size.height * 0.16f)
          drawCircle(
            brush = Brush.radialGradient(
              colors = listOf(statusColor.copy(alpha = 0.18f), Color.Transparent),
              center = glowCenter,
              radius = size.maxDimension * 0.75f,
            ),
            center = glowCenter,
            radius = size.maxDimension * 0.75f,
          )
          // Delicate geometric astrolabe halo lines
          drawCircle(
            color = statusColor.copy(alpha = 0.07f),
            radius = size.maxDimension * 0.42f,
            center = glowCenter,
            style = Stroke(width = 1.dp.toPx()),
          )
          drawCircle(
            color = statusColor.copy(alpha = 0.05f),
            radius = size.maxDimension * 0.58f,
            center = glowCenter,
            style = Stroke(width = 1.dp.toPx()),
          )
        }
        .padding(16.dp),
    ) {
      Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // Top status pill + circular Copy/Share icon actions
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Surface(
            shape = CircleShape,
            color = Color.Transparent,
            border = BorderStroke(1.dp, statusColor.copy(alpha = 0.40f)),
            modifier = Modifier.sarimDialogLook(statusColor.copy(alpha = 0.14f), CircleShape),
            contentColor = androidx.compose.material3.contentColorFor(statusColor.copy(alpha = 0.14f)),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              Box(
                modifier = Modifier
                  .size(7.dp)
                  .clip(CircleShape)
                  .background(statusColor),
              )
              Text(
                text = statusBadge,
                color = statusColor,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 0.7.sp,
              )
            }
          }

          SarimSecondaryButton(
            text = "Urdu PDF",
            onClick = onShare,
            icon = SolarIcons.Share,
            testTag = "zakat_share_btn",
          )
        }

        // Main Hero Stage: Custom Arc Gauge + Display Payable Figure
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
          ZakatNisabArcGauge(
            progress = animatedProgress,
            rawRatio = rawRatio,
            nisabConfigured = summary.nisabConfigured,
            accent = statusColor,
            trackColor = scheme.surfaceContainerHighest,
            secondaryAccent = palette.cyan,
          )

          Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
          ) {
            Text(
              text = if (summary.status == ZakatEligibilityStatus.RATE_REQUIRED) {
                "ESTIMATED @ ${com.example.platform.SarimNumberFormat.fixed(summary.ratePercent, 3).trimEnd('0').trimEnd('.')}%"
              } else {
                "ZAKAT PAYABLE · ${com.example.platform.SarimNumberFormat.fixed(summary.ratePercent, 3).trimEnd('0').trimEnd('.')}%"
              },
              color = palette.textMuted,
              fontSize = 10.5.sp,
              fontWeight = FontWeight.SemiBold,
              letterSpacing = 0.8.sp,
            )

            val displayZakat = if (summary.status == ZakatEligibilityStatus.RATE_REQUIRED) {
              summary.estimatedZakatAtRate
            } else {
              summary.remainingZakatPayable
            }
            val displayZakatText = "${SarimFormat.formatRs(displayZakat, false, hideMoney)}"
            val heroSize = when {
              displayZakatText.length > 14 -> 22.sp
              displayZakatText.length > 11 -> 26.sp
              else -> 31.sp
            }
            Text(
              text = displayZakatText,
              color = if (summary.status == ZakatEligibilityStatus.ZAKAT_DUE) palette.green else palette.textPrimary,
              fontFamily = FrauncesFontFamily,
              fontSize = heroSize,
              fontWeight = FontWeight.Bold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.testTag("zakat_payable_amount"),
            )

            val contextCaption = when (summary.status) {
              ZakatEligibilityStatus.ZAKAT_DUE -> {
                val surplus = (summary.netZakatableWealth - summary.nisabThreshold).coerceAtLeast(0.0)
                if (summary.advanceZakatPaid > 0.0) {
                  "Gross ${SarimFormat.formatRs(summary.grossZakatDue, false, hideMoney)} · Paid ${SarimFormat.formatRs(summary.advanceZakatPaid, false, hideMoney)}"
                } else {
                  "Nisab ${SarimFormat.formatRs(summary.nisabThreshold, false, hideMoney)} (${SarimFormat.formatRs(surplus, false, hideMoney)} above)"
                }
              }
              ZakatEligibilityStatus.BELOW_NISAB -> {
                val shortfall = (summary.nisabThreshold - summary.netZakatableWealth).coerceAtLeast(0.0)
                "Short of Nisab (${SarimFormat.formatRs(summary.nisabThreshold, false, hideMoney)}) by ${SarimFormat.formatRs(shortfall, false, hideMoney)}"
              }
              ZakatEligibilityStatus.RATE_REQUIRED -> {
                val targetName = when (cfg.nisabStandard) {
                  ZakatNisabStandard.SILVER -> "Silver (${cfg.nisabStandard.tolas}T)"
                  ZakatNisabStandard.GOLD -> "Gold (${cfg.nisabStandard.tolas}T)"
                  ZakatNisabStandard.CUSTOM -> "Custom Nisab"
                }
                "Enter current $targetName rate above to confirm Nisab"
              }
            }
            Text(
              text = contextCaption,
              color = if (summary.status == ZakatEligibilityStatus.RATE_REQUIRED) palette.amber else palette.textMuted,
              fontSize = 11.5.sp,
              lineHeight = 15.sp,
            )
          }
        }

        // Bottom 3-column Equation Pill Strip
        Surface(
          modifier = Modifier.fillMaxWidth().sarimDialogLook(scheme.surfaceContainerLow.copy(alpha = 0.85f), SarimShapes.Panel),
          shape = SarimShapes.Panel,
          color = Color.Transparent,
          border = BorderStroke(1.dp, palette.border.copy(alpha = 0.45f)),
          contentColor = androidx.compose.material3.MaterialTheme.colorScheme.onSurface,
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            ZakatEquationCell(
              label = "Gross Assets",
              value = "${SarimFormat.formatRs(summary.grossAssetsAfterShare, false, hideMoney)}",
              color = palette.green,
              modifier = Modifier.weight(1f),
            )
            Box(
              modifier = Modifier
                .width(1.dp)
                .height(28.dp)
                .background(palette.border.copy(alpha = 0.5f)),
            )
            ZakatEquationCell(
              label = "Deductions",
              value = "${SarimFormat.formatRs(summary.totalDeductionsAfterShare, false, hideMoney)}",
              color = palette.red,
              modifier = Modifier
                .weight(1f)
                .padding(start = 10.dp),
            )
            Box(
              modifier = Modifier
                .width(1.dp)
                .height(28.dp)
                .background(palette.border.copy(alpha = 0.5f)),
            )
            ZakatEquationCell(
              label = "Net Wealth",
              value = "${SarimFormat.formatRs(summary.netZakatableWealth, false, hideMoney)}",
              color = palette.textPrimary,
              modifier = Modifier
                .weight(1f)
                .padding(start = 10.dp),
            )
          }
        }

        if (summary.rawNetZakatableWealth < 0.0) {
          Text(
            text = "Liabilities exceed assets by ${SarimFormat.formatRs(-summary.rawNetZakatableWealth, false, hideMoney)}.",
            color = palette.red,
            fontSize = 11.sp,
          )
        }
      }
    }
  }
}

@Composable
private fun ZakatNisabArcGauge(
  progress: Float,
  rawRatio: Float,
  nisabConfigured: Boolean,
  accent: Color,
  trackColor: Color,
  secondaryAccent: Color,
) {
  val palette = LocalSarimPalette.current
  Box(
    modifier = Modifier.size(92.dp),
    contentAlignment = Alignment.Center,
  ) {
    Canvas(modifier = Modifier.fillMaxSize()) {
      val strokeWidth = 9.dp.toPx()
      val inset = strokeWidth / 2f + 2.dp.toPx()
      val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)
      val topLeft = Offset(inset, inset)
      val startAngle = 145f
      val maxSweep = 250f

      drawArc(
        color = trackColor,
        startAngle = startAngle,
        sweepAngle = maxSweep,
        useCenter = false,
        topLeft = topLeft,
        size = arcSize,
        style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
      )

      if (nisabConfigured && progress > 0f) {
        drawArc(
          brush = Brush.sweepGradient(
            colors = listOf(secondaryAccent, accent, accent),
          ),
          startAngle = startAngle,
          sweepAngle = maxSweep * progress,
          useCenter = false,
          topLeft = topLeft,
          size = arcSize,
          style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
        )
      }
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
      val pctText = when {
        !nisabConfigured -> "—"
        rawRatio >= 9.99f -> "999%+"
        else -> "${(rawRatio * 100f).roundToInt()}%"
      }
      Text(
        text = pctText,
        color = if (nisabConfigured) accent else palette.amber,
        fontFamily = IbmPlexMonoFontFamily,
        fontSize = 15.sp,
        fontWeight = FontWeight.Bold,
      )
      Text(
        text = "NISAB",
        color = palette.textMuted,
        fontSize = 8.5.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.8.sp,
      )
    }
  }
}

@Composable
private fun ZakatEquationCell(
  label: String,
  value: String,
  color: Color,
  modifier: Modifier = Modifier,
) {
  val palette = LocalSarimPalette.current
  Column(
    modifier = modifier,
    verticalArrangement = Arrangement.spacedBy(2.dp),
  ) {
    Text(
      text = label.uppercase(),
      color = palette.textMuted,
      fontSize = 9.sp,
      fontWeight = FontWeight.SemiBold,
      letterSpacing = 0.5.sp,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
    Text(
      text = value,
      color = color,
      fontFamily = IbmPlexMonoFontFamily,
      fontSize = 11.5.sp,
      fontWeight = FontWeight.Bold,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

/**
 * Interactive Bento tile for one of the 4 Business Wealth buckets. Tapping anywhere toggles inclusion.
 */
@Composable
internal fun ZakatWealthBentoTile(
  title: String,
  detail: String,
  amount: Double,
  icon: ImageVector,
  accent: Color,
  isLiability: Boolean,
  checked: Boolean,
  hideMoney: Boolean,
  testTag: String,
  onToggle: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme

  val containerColor by animateColorAsState(
    targetValue = if (checked) accent.copy(alpha = 0.09f) else scheme.surfaceContainerLow,
    label = "bentoBg",
  )
  val borderColor by animateColorAsState(
    targetValue = if (checked) accent.copy(alpha = 0.45f) else palette.border.copy(alpha = 0.45f),
    label = "bentoBorder",
  )

  val amountText = SarimFormat.formatRs(amount, false, hideMoney)

  Surface(
    modifier = modifier
      .defaultMinSize(minHeight = 112.dp)
      .clip(SarimShapes.Panel)
      .testTag(testTag)
      .clickable(onClick = onToggle).sarimDialogLook(containerColor, SarimShapes.Panel),
    shape = SarimShapes.Panel,
    color = Color.Transparent,
    border = BorderStroke(1.dp, borderColor),
    contentColor = androidx.compose.material3.MaterialTheme.colorScheme.onSurface,
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(12.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Box(
          modifier = Modifier
            .size(30.dp)
            .clip(SarimShapes.Small)
            .background(if (checked) accent.copy(alpha = 0.16f) else scheme.surfaceContainerHigh),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = icon,
            contentDescription = title,
            tint = if (checked) accent else palette.textMuted,
            modifier = Modifier.size(16.dp),
          )
        }

        Surface(
          shape = CircleShape,
          color = Color.Transparent,
          modifier = Modifier.sarimDialogLook(if (checked) accent.copy(alpha = 0.18f) else scheme.surfaceContainerHigh, CircleShape),
          contentColor = androidx.compose.material3.contentColorFor(if (checked) accent.copy(alpha = 0.18f) else scheme.surfaceContainerHigh),
        ) {
          Text(
            text = if (checked) "INCLUDED" else "OFF",
            color = if (checked) accent else palette.textMuted,
            fontSize = 9.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = 0.6.sp,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
          )
        }
      }

      val tileFontSize = if (amountText.length > 12) 13.5.sp else 16.sp
      Text(
        text = amountText,
        color = when {
          !checked -> palette.textMuted
          isLiability -> palette.red
          else -> palette.textPrimary
        },
        fontFamily = IbmPlexMonoFontFamily,
        fontSize = tileFontSize,
        fontWeight = FontWeight.Bold,
        textDecoration = if (!checked) TextDecoration.LineThrough else TextDecoration.None,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )

      Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
          text = title,
          color = if (checked) palette.textPrimary else palette.textMuted,
          fontSize = 13.sp,
          fontWeight = FontWeight.Bold,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = detail,
          color = palette.textMuted,
          fontSize = 10.5.sp,
          lineHeight = 14.sp,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
  }
}

/**
 * Expandable waterfall showing how Production Tab output minus Sales Tab sales (+ returns)
 * becomes Unsold Production Assumed Sold at Factory Level directly inside Cash in Hand.
 */
@Composable
internal fun ZakatFactoryCashBridgeSection(
  app: ZakatAppBreakdown,
  hideMoney: Boolean,
  bridge: ZakatBridgeDetail? = null,
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  var expanded by remember { mutableStateOf(false) }

  Surface(
    modifier = Modifier.fillMaxWidth().sarimDialogLook(scheme.surfaceContainerLow, SarimShapes.Panel),
    shape = SarimShapes.Panel,
    color = Color.Transparent,
    border = BorderStroke(1.dp, palette.cyan.copy(alpha = 0.30f)),
    contentColor = androidx.compose.material3.MaterialTheme.colorScheme.onSurface,
  ) {
    Column(modifier = Modifier.fillMaxWidth()) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .defaultMinSize(minHeight = 48.dp)
          .clip(SarimShapes.Panel)
          .testTag("zakat_cash_bridge_toggle")
          .clickable { expanded = !expanded }
          .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text(
            text = "Production → Cash Bridge",
            color = palette.cyan,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Bold,
          )
          Text(
            text = "Unsold factory output assumed sold: ${formatRsSigned(app.factoryProductionNet, hideMoney)}",
            color = palette.textMuted,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        Icon(
          imageVector = if (expanded) SolarIcons.ExpandLess else SolarIcons.ExpandMore,
          contentDescription = if (expanded) "Collapse bridge" else "Expand bridge",
          tint = palette.cyan,
          modifier = Modifier.size(20.dp),
        )
      }

      AnimatedVisibility(visible = expanded) {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          HorizontalDivider(color = palette.border.copy(alpha = 0.4f))
          Spacer(Modifier.height(2.dp))
          ZakatBridgeGroup(
            label = "Production Tab Output",
            value = formatRsSigned(app.productionTotalValue, hideMoney, alwaysPlus = true),
            color = palette.cyan,
            hideMoney = hideMoney,
            sections = listOf("By formula" to bridge?.production),
          )
          ZakatBridgeGroup(
            label = "Sold via Sales Tab (Direct & Rep-Linked)",
            value = formatRsSigned(-app.soldViaSalesTabValue, hideMoney),
            color = palette.red,
            hideMoney = hideMoney,
            sections = listOf("By customer" to bridge?.soldStock),
          )
          if (app.productionReturnedValue > 0.01) {
            ZakatBridgeGroup(
              label = "Production Returns",
              value = formatRsSigned(app.productionReturnedValue, hideMoney, alwaysPlus = true),
              color = palette.green,
              hideMoney = hideMoney,
              sections = listOf("By formula" to bridge?.returns),
            )
          }
          ZakatBridgeLine("Unsold Production (Assumed Sold at Factory)", formatRsSigned(app.factoryProductionNet, hideMoney), palette.textPrimary, bold = true)
          HorizontalDivider(color = palette.border.copy(alpha = 0.4f))
          ZakatBridgeGroup(
            label = "Direct & Rep Cash Collected",
            value = formatRsSigned(app.salesAndRepCashNet, hideMoney, alwaysPlus = true),
            color = palette.green,
            hideMoney = hideMoney,
            sections = listOf("By customer" to bridge?.customerCash, "By rep settlement" to bridge?.repCash),
          )
          ZakatBridgeGroup(
            label = "External Payments & Expenses Net",
            value = formatRsSigned(app.paymentsAndExpensesNet, hideMoney),
            color = if (app.paymentsAndExpensesNet < 0.0) palette.red else palette.textPrimary,
            hideMoney = hideMoney,
            sections = listOf(
              "Payments received" to bridge?.paymentsIn,
              "Payments made" to bridge?.paymentsOut,
              "Expenses by category" to bridge?.expenses,
              "Factory additional cost by formula" to bridge?.factoryCost,
            ),
          )
          ZakatBridgeLine("Net Business Cash in Hand", formatRsSigned(app.rawCashAndBankNet, hideMoney), palette.green, bold = true)
        }
      }
    }
  }
}

/**
 * A bridge line whose category breakdown stays hidden until the line is tapped (chevron shows it can open).
 * Lines with nothing to break down are plain, non-clickable rows.
 */
@Composable
private fun ZakatBridgeGroup(
  label: String,
  value: String,
  color: Color,
  hideMoney: Boolean,
  sections: List<Pair<String, List<ZakatDetailLine>?>>,
) {
  val palette = LocalSarimPalette.current
  val hasItems = sections.any { !it.second.isNullOrEmpty() }
  var open by remember { mutableStateOf(false) }
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .clip(SarimShapes.Small)
        .then(if (hasItems) Modifier.clickable { open = !open } else Modifier),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Box(modifier = Modifier.weight(1f)) { ZakatBridgeLine(label, value, color) }
      if (hasItems) {
        Icon(
          imageVector = if (open) SolarIcons.ExpandLess else SolarIcons.ExpandMore,
          contentDescription = if (open) "Hide breakdown" else "Show breakdown",
          tint = palette.textMuted,
          modifier = Modifier.padding(start = 6.dp).size(16.dp),
        )
      }
    }
    AnimatedVisibility(visible = open && hasItems) {
      Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        sections.forEach { (title, lines) ->
          if (!lines.isNullOrEmpty()) {
            if (sections.size > 1) ZakatBridgeSubheader(title)
            ZakatBridgeItems(lines, hideMoney)
          }
        }
      }
    }
  }
}

/** Small heading that groups the category rows under a bridge line. */
@Composable
private fun ZakatBridgeSubheader(text: String) {
  val palette = LocalSarimPalette.current
  Text(
    text = text,
    color = palette.cyan.copy(alpha = 0.85f),
    fontSize = 10.5.sp,
    fontWeight = FontWeight.SemiBold,
    modifier = Modifier.padding(start = 10.dp, top = 2.dp),
  )
}

/** One indented row per category (formula, customer, rep, supplier...) under a bridge line. */
@Composable
private fun ZakatBridgeItems(lines: List<ZakatDetailLine>?, hideMoney: Boolean) {
  val palette = LocalSarimPalette.current
  if (lines.isNullOrEmpty()) return
  Column(
    modifier = Modifier.fillMaxWidth().padding(start = 10.dp),
    verticalArrangement = Arrangement.spacedBy(3.dp),
  ) {
    lines.forEach { l ->
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
      ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
          Text(l.title, color = palette.textPrimary, fontSize = 10.5.sp)
          if (l.note.isNotBlank()) Text(l.note, color = palette.textMuted, fontSize = 9.5.sp)
        }
        Text(
          text = formatRsSigned(l.amount, hideMoney, alwaysPlus = true),
          color = if (l.amount < 0.0) palette.red else palette.textMuted,
          fontFamily = IbmPlexMonoFontFamily,
          fontSize = 10.5.sp,
        )
      }
    }
  }
}

@Composable
private fun ZakatBridgeLine(
  label: String,
  value: String,
  color: Color,
  bold: Boolean = false,
) {
  val palette = LocalSarimPalette.current
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      text = label,
      color = if (bold) palette.textPrimary else palette.textMuted,
      fontSize = 11.5.sp,
      fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal,
      modifier = Modifier.weight(1f).padding(end = 8.dp),
    )
    Text(
      text = value,
      color = color,
      fontFamily = IbmPlexMonoFontFamily,
      fontSize = 11.5.sp,
      fontWeight = if (bold) FontWeight.Bold else FontWeight.Medium,
    )
  }
}

@Composable
internal fun ZakatCustomItemRow(
  item: ZakatCustomItem,
  hideMoney: Boolean,
  onToggle: (Boolean) -> Unit,
  onEdit: () -> Unit,
  onDelete: () -> Unit,
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val isDebt = item.category.isLiability
  val accent = if (isDebt) palette.red else palette.green
  val amountText = SarimFormat.formatRs(item.amount, false, hideMoney)

  Surface(
    modifier = Modifier.fillMaxWidth().sarimDialogLook(if (item.enabled) scheme.surfaceContainer else scheme.surfaceContainerLow.copy(alpha = 0.6f), SarimShapes.Panel),
    shape = SarimShapes.Panel,
    color = Color.Transparent,
    border = BorderStroke(1.dp, palette.border.copy(alpha = if (item.enabled) 0.55f else 0.30f)),
    contentColor = androidx.compose.material3.MaterialTheme.colorScheme.onSurface,
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .height(IntrinsicSize.Min),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Box(
        modifier = Modifier
          .width(4.dp)
          .fillMaxHeight()
          .background(if (item.enabled) accent else palette.textMuted.copy(alpha = 0.3f)),
      )

      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Column(
          modifier = Modifier
            .weight(1f)
            .clip(SarimShapes.Small)
            .clickable(onClick = onEdit)
            .padding(vertical = 2.dp),
          verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Text(
              text = if (isDebt) "DEBT" else "ASSET",
              color = accent,
              fontSize = 9.5.sp,
              fontWeight = FontWeight.ExtraBold,
              letterSpacing = 0.6.sp,
            )
            Text(
              text = item.title,
              color = if (item.enabled) palette.textPrimary else palette.textMuted,
              fontSize = 13.5.sp,
              fontWeight = FontWeight.Bold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
          Text(
            text = if (item.note.isNotBlank()) "${item.category.label} · ${item.note}" else item.category.label,
            color = palette.textMuted,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          Text(
            text = amountText,
            color = if (item.enabled) accent else palette.textMuted,
            fontFamily = IbmPlexMonoFontFamily,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Bold,
          )
        }

        val feedback = LocalSarimFeedback.current
        Switch(
          checked = item.enabled,
          onCheckedChange = {
            feedback(if (it) FeedbackKind.TOGGLE_ON else FeedbackKind.TOGGLE_OFF, FeedbackTone.PRIMARY)
            onToggle(it)
          },
          modifier = Modifier.testTag("zakat_custom_toggle_${item.id}"),
          colors = SwitchDefaults.colors(
            checkedThumbColor = scheme.onPrimary,
            checkedTrackColor = accent,
          ),
        )

        SarimTonalIconButton(
          icon = SolarIcons.Edit,
          contentDescription = "Edit ${item.title}",
          accent = palette.textPrimary,
          onClick = onEdit,
          testTag = "zakat_custom_edit_${item.id}",
        )

        SarimTonalIconButton(
          icon = SolarIcons.DeleteOutline,
          contentDescription = "Delete ${item.title}",
          accent = palette.red,
          onClick = onDelete,
          testTag = "zakat_custom_delete_${item.id}",
        )
      }
    }
  }
}

@Composable
internal fun ZakatCustomItemDialog(
  initial: ZakatCustomItem?,
  onDismiss: () -> Unit,
  onSave: (ZakatCustomItem) -> Unit,
) {
  val palette = LocalSarimPalette.current
  var isLiability by remember(initial) { mutableStateOf(initial?.category?.isLiability ?: false) }
  var selectedCategory by remember(initial) {
    mutableStateOf(initial?.category ?: ZakatCustomCategory.CASH_SAVINGS)
  }
  var title by remember(initial) { mutableStateOf(initial?.title.orEmpty()) }
  var amountText by remember(initial) {
    mutableStateOf(initial?.amount?.takeIf { it > 0.0 }?.let { SarimFormat.formatQty(it, 2).replace(",", "") }.orEmpty())
  }
  var note by remember(initial) { mutableStateOf(initial?.note.orEmpty()) }
  var errorText by remember(initial) { mutableStateOf<String?>(null) }

  val categoriesForSide = remember(isLiability) {
    ZakatCustomCategory.entries.filter { it.isLiability == isLiability }
  }

  LaunchedEffect(isLiability) {
    if (selectedCategory.isLiability != isLiability) {
      selectedCategory = categoriesForSide.first()
    }
  }

  val dlgTone = if (isLiability) DialogTone.WARNING else DialogTone.SUCCESS
  SarimGlassDialogShell(
    tone = dlgTone,
    icon = if (initial == null) SolarIcons.Add else SolarIcons.Edit,
    title = if (initial == null) "Add Custom Zakat Item" else "Edit Custom Zakat Item",
    chipLabel = if (isLiability) "Deductible debt" else "Zakatable asset",
    maxWidth = 460.dp,
    onDismiss = onDismiss,
    footerContent = {
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SarimGlassDialogButton(
          text = "Cancel",
          solid = false,
          tone = dlgTone,
          onClick = onDismiss,
          modifier = Modifier.weight(1f),
          testTag = "zakat_dialog_cancel",
        )
        SarimGlassDialogButton(
          text = if (initial == null) "Add Item" else "Save",
          solid = true,
          tone = dlgTone,
          onClick = {
            val cleanTitle = title.trim()
            val parsedAmount = SarimFormat.parseSafeDouble(amountText)
            when {
              cleanTitle.isBlank() -> errorText = "Enter a title for this item."
              parsedAmount == null || parsedAmount <= 0.0 -> errorText = "Enter a valid amount greater than zero."
              else -> onSave(
                ZakatCustomItem(
                  id = initial?.id ?: "zk_${randomUuid().take(12)}",
                  title = cleanTitle,
                  category = selectedCategory,
                  amount = parsedAmount,
                  note = note.trim(),
                  enabled = initial?.enabled ?: true,
                )
              )
            }
          },
          modifier = Modifier.weight(1f),
          testTag = "zakat_dialog_save",
        )
      }
    },
    bodyContent = {
      Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SarimToggleGroup(
          options = listOf(false, true),
          selected = isLiability,
          labelOf = { debt -> if (debt) "Deductible Debt (-)" else "Zakatable Asset (+)" },
          onSelect = { isLiability = it },
          colorOf = { debt -> if (debt) palette.red else palette.green },
          testTagOf = { debt -> "zakat_dialog_kind_${if (debt) 1 else 0}" },
        )

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          SarimPopoverSelector(
            label = "Category",
            selectedText = selectedCategory.label,
            options = categoriesForSide.map { it.label },
            onSelect = { idx, _ -> selectedCategory = categoriesForSide.getOrElse(idx) { categoriesForSide.first() } },
            modifier = Modifier.weight(1f),
            testTag = "zakat_dialog_category",
          )
          SarimTextField(
            value = amountText,
            onValueChange = { raw ->
              if (raw.isEmpty() || raw.matches(Regex("^\\d*(\\.\\d{0,2})?$"))) {
                amountText = raw
                errorText = null
              }
            },
            label = "Amount",
            placeholder = "0",
            keyboardType = KeyboardType.Decimal,
            groupDigits = true,
            modifier = Modifier.weight(1f),
            testTag = "zakat_dialog_amount",
          )
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          SarimTextField(
            value = title,
            onValueChange = {
              title = it
              errorText = null
            },
            label = "Item Title",
            placeholder = if (isLiability) "e.g. Utility bill" else "e.g. Family gold",
            maxLength = 60,
            modifier = Modifier.weight(1f),
            testTag = "zakat_dialog_title",
          )
          SarimTextField(
            value = note,
            onValueChange = { note = it },
            label = "Note (Optional)",
            placeholder = "Weight or reference",
            maxLength = 120,
            modifier = Modifier.weight(1f),
            testTag = "zakat_dialog_note",
          )
        }

        Text(
          text = selectedCategory.description,
          color = palette.textMuted,
          fontSize = 11.5.sp,
          lineHeight = 16.sp,
        )

        if (!errorText.isNullOrBlank()) {
          SarimCallout(text = errorText!!, toneColor = palette.red)
        }
      }
    },
  )
}

@Composable
internal fun ZakatHanafiReferenceCard() {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  var expanded by remember { mutableStateOf(false) }

  Surface(
    modifier = Modifier.fillMaxWidth().sarimDialogLook(scheme.surfaceContainerLow, SarimShapes.Panel),
    shape = SarimShapes.Panel,
    color = Color.Transparent,
    border = BorderStroke(1.dp, palette.border.copy(alpha = 0.5f)),
    contentColor = androidx.compose.material3.MaterialTheme.colorScheme.onSurface,
  ) {
    Column(modifier = Modifier.fillMaxWidth()) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .defaultMinSize(minHeight = 48.dp)
          .clip(SarimShapes.Panel)
          .testTag("zakat_fiqh_toggle")
          .clickable { expanded = !expanded }
          .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Icon(
          imageVector = SolarIcons.MenuBook,
          contentDescription = null,
          tint = palette.green,
          modifier = Modifier.size(18.dp),
        )
        Text(
          text = "Hanafi Sharia Principles Applied",
          color = palette.textPrimary,
          fontSize = 13.5.sp,
          fontWeight = FontWeight.SemiBold,
          modifier = Modifier.weight(1f),
        )
        Icon(
          imageVector = if (expanded) SolarIcons.ExpandLess else SolarIcons.ExpandMore,
          contentDescription = if (expanded) "Collapse rules" else "Expand rules",
          tint = palette.textMuted,
          modifier = Modifier.size(20.dp),
        )
      }

      AnimatedVisibility(visible = expanded) {
        Column(
          modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          HorizontalDivider(color = palette.border.copy(alpha = 0.4f))
          val rules = listOf(
            "Nisab (Anfa' lil-Fuqara')" to "Silver Nisab (52.5 tolas / 612.36 g) applies whenever cash, receivables, or trade inventory exist alongside gold or alone. Gold Nisab (7.5 tolas / 87.48 g) applies when owning gold exclusively.",
            "Hawl Rate (2.5% vs 2.577%)" to "2.5% (1/40th) per lunar year (354 days), or 2.577% pro-rata when closing on a 365-day solar fiscal year.",
            "Factory Production & Cash" to "Production sold through Sales Tab (direct or rep-linked) flows into Cash/Receivables; remaining unsold production is assumed sold at factory level directly inside Cash in Hand.",
            "Trade Inventory & Fixed Assets" to "Raw materials and factory formula units are zakatable. Factory machinery, tools, vehicles, and buildings are exempt (0%).",
            "Receivables & Debts (Dayn)" to "Strong receivables are zakatable; supplier/entity/rep commission payables due and irrecoverable debts (Dayn Da'if) are deducted.",
          )
          rules.forEachIndexed { idx, (heading, body) ->
            Row(
              horizontalArrangement = Arrangement.spacedBy(10.dp),
              verticalAlignment = Alignment.Top,
            ) {
              Surface(
                shape = CircleShape,
                color = Color.Transparent,
                modifier = Modifier.padding(top = 2.dp).sarimDialogLook(palette.green.copy(alpha = 0.14f), CircleShape),
                contentColor = androidx.compose.material3.contentColorFor(palette.green.copy(alpha = 0.14f)),
              ) {
                Text(
                  text = "${idx + 1}",
                  color = palette.green,
                  fontFamily = IbmPlexMonoFontFamily,
                  fontSize = 10.sp,
                  fontWeight = FontWeight.Bold,
                  modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
              }
              Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(heading, color = palette.textPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                Text(body, color = palette.textMuted, fontSize = 11.5.sp, lineHeight = 16.sp)
              }
            }
          }
        }
      }
    }
  }
}
