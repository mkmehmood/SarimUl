package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.TabularNumberStyle
import com.example.ui.theme.contrastInkOn
import com.example.ui.theme.readableOn

/**
 * Compact Architectural Entry Card Kit — sleek high-density ledger cards with a thin 2dp accent
 * rim, single-line compact header strip, lightweight hairline context zones, compact inline
 * telemetry strips, perforated calculation slips, and a tight docked action footer.
 */
@Composable
fun SarimEntryComposerCard(
  badge: String,
  title: String,
  accent: Color,
  modifier: Modifier = Modifier,
  subtitle: String? = null,
  icon: ImageVector? = null,
  isEditing: Boolean = false,
  headerTrailing: (@Composable RowScope.() -> Unit)? = null,
  footer: (@Composable ColumnScope.() -> Unit)? = null,
  content: @Composable ColumnScope.() -> Unit,
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val effectiveAccent = if (isEditing) palette.amber else accent
  val cardShape = RoundedCornerShape(16.dp)
  val cardBg = lerp(scheme.surfaceContainer, effectiveAccent, if (palette.isDark) 0.045f else 0.02f)
  val cardBorder = lerp(palette.border, effectiveAccent, if (palette.isDark) 0.30f else 0.25f)
  val headerBg = lerp(scheme.surfaceContainerHigh, effectiveAccent, if (palette.isDark) 0.10f else 0.06f)

  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = cardShape,
    color = cardBg,
    border = BorderStroke(1.dp, cardBorder),
    tonalElevation = 0.dp,
  ) {
    Column(modifier = Modifier.fillMaxWidth()) {
      // Slim 2dp top accent rim
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .height(2.dp)
          .background(
            Brush.horizontalGradient(
              listOf(
                effectiveAccent,
                lerp(effectiveAccent, palette.gradientStart, 0.45f),
                effectiveAccent.copy(alpha = 0.20f),
              ),
            ),
          ),
      )

      // Compact single-line header band
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .background(headerBg)
          .drawBehind {
            drawLine(
              color = cardBorder.copy(alpha = 0.55f),
              start = Offset(0f, size.height),
              end = Offset(size.width, size.height),
              strokeWidth = 0.8.dp.toPx(),
            )
          }
          .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        if (icon != null) {
          val iconBg = lerp(scheme.surfaceContainerHighest, effectiveAccent, 0.22f)
          Box(
            modifier = Modifier
              .size(24.dp)
              .clip(RoundedCornerShape(7.dp))
              .background(iconBg)
              .border(0.8.dp, effectiveAccent.copy(alpha = 0.35f), RoundedCornerShape(7.dp)),
            contentAlignment = Alignment.Center,
          ) {
            Icon(
              imageVector = icon,
              contentDescription = null,
              tint = effectiveAccent.readableOn(iconBg),
              modifier = Modifier.size(14.dp),
            )
          }
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Text(
              text = title,
              color = palette.textPrimary,
              fontSize = 13.5.sp,
              fontWeight = FontWeight.Bold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f, fill = false),
            )
            Surface(
              shape = RoundedCornerShape(5.dp),
              color = effectiveAccent.copy(alpha = if (palette.isDark) 0.20f else 0.13f),
              border = BorderStroke(0.8.dp, effectiveAccent.copy(alpha = 0.38f)),
            ) {
              Text(
                text = badge.uppercase(),
                color = effectiveAccent.readableOn(headerBg),
                fontSize = 8.5.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 0.5.sp,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
              )
            }
            if (isEditing) {
              Surface(
                shape = RoundedCornerShape(5.dp),
                color = palette.amber,
              ) {
                Text(
                  text = "EDITING",
                  color = contrastInkOn(palette.amber),
                  fontSize = 8.5.sp,
                  fontWeight = FontWeight.ExtraBold,
                  letterSpacing = 0.5.sp,
                  modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                )
              }
            }
          }
          if (!subtitle.isNullOrBlank()) {
            Text(
              text = subtitle,
              color = palette.textMuted,
              fontSize = 10.5.sp,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
        if (headerTrailing != null) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            content = headerTrailing,
          )
        }
      }

      // Compact body deck
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
        content = content,
      )

      // Tight docked footer
      if (footer != null) {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .background(lerp(scheme.surfaceContainerHigh, effectiveAccent, 0.05f))
            .drawBehind {
              drawLine(
                color = cardBorder.copy(alpha = 0.55f),
                start = Offset(0f, 0f),
                end = Offset(size.width, 0f),
                strokeWidth = 0.8.dp.toPx(),
              )
            }
            .padding(horizontal = 10.dp, vertical = 8.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
          content = footer,
        )
      }
    }
  }
}

/**
 * Compact hairline section grouping related fields inside an entry card without heavy nested
 * box-in-box padding.
 */
@Composable
fun SarimContextWell(
  modifier: Modifier = Modifier,
  accent: Color? = null,
  label: String? = null,
  content: @Composable ColumnScope.() -> Unit,
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val resolvedBg = if (accent != null) {
    lerp(scheme.surfaceContainerLow, accent, if (palette.isDark) 0.04f else 0.025f)
  } else {
    scheme.surfaceContainerLow
  }
  val resolvedBorder = if (accent != null) {
    lerp(palette.border, accent, 0.22f).copy(alpha = 0.55f)
  } else {
    palette.border.copy(alpha = 0.50f)
  }
  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = RoundedCornerShape(10.dp),
    color = resolvedBg,
    border = BorderStroke(0.65.dp, resolvedBorder),
  ) {
    Column(
      modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      if (!label.isNullOrBlank()) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
          Box(
            modifier = Modifier
              .size(4.5.dp)
              .clip(CircleShape)
              .background(accent ?: palette.textMuted),
          )
          Text(
            text = label.uppercase(),
            color = accent?.readableOn(resolvedBg) ?: palette.textMuted,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.65.sp,
          )
        }
      }
      content()
    }
  }
}

/**
 * Compact dual-column live balance / stock telemetry strip embedded inside an entry card.
 */
@Composable
fun SarimInlineBalanceDeck(
  leftLabel: String,
  leftValue: String,
  leftColor: Color,
  modifier: Modifier = Modifier,
  rightLabel: String? = null,
  rightValue: String? = null,
  rightColor: Color? = null,
  accent: Color = leftColor,
  detailContent: (@Composable ColumnScope.() -> Unit)? = null,
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val bg = lerp(scheme.surfaceContainerHighest, accent, if (palette.isDark) 0.12f else 0.07f)
  val border = lerp(palette.border, accent, 0.32f)
  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = RoundedCornerShape(10.dp),
    color = bg,
    border = BorderStroke(0.8.dp, border),
  ) {
    Column(
      modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
          ) {
            Box(Modifier.size(5.5.dp).clip(CircleShape).background(accent))
            Text(
              text = leftLabel.uppercase(),
              color = palette.textMuted,
              fontSize = 9.sp,
              fontWeight = FontWeight.Bold,
              letterSpacing = 0.5.sp,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
          Text(
            text = leftValue,
            color = leftColor.readableOn(bg),
            style = TabularNumberStyle.copy(fontSize = 13.5.sp, fontWeight = FontWeight.ExtraBold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        if (!rightLabel.isNullOrBlank() && !rightValue.isNullOrBlank()) {
          Spacer(Modifier.width(8.dp))
          Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
              text = rightLabel.uppercase(),
              color = palette.textMuted,
              fontSize = 9.sp,
              fontWeight = FontWeight.Bold,
              letterSpacing = 0.5.sp,
              maxLines = 1,
            )
            Text(
              text = rightValue,
              color = (rightColor ?: palette.textPrimary).readableOn(bg),
              style = TabularNumberStyle.copy(fontSize = 13.sp, fontWeight = FontWeight.ExtraBold),
              maxLines = 1,
            )
          }
        }
      }
      if (detailContent != null) {
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .height(0.8.dp)
            .background(border.copy(alpha = 0.50f)),
        )
        detailContent()
      }
    }
  }
}

data class ReceiptMetricLine(
  val label: String,
  val value: String,
  val valueColor: Color? = null,
  val emphasized: Boolean = false,
)

/**
 * Compact perforated live calculation receipt slip.
 */
@Composable
fun SarimPerforatedReceiptWell(
  title: String,
  accent: Color,
  lines: List<ReceiptMetricLine>,
  modifier: Modifier = Modifier,
  trailingTag: String? = null,
  extraContent: (@Composable ColumnScope.() -> Unit)? = null,
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val bg = lerp(scheme.surfaceContainerLowest, accent, if (palette.isDark) 0.07f else 0.04f)
  val border = lerp(palette.border, accent, 0.30f)

  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = RoundedCornerShape(11.dp),
    color = bg,
    border = BorderStroke(0.8.dp, border),
  ) {
    Column(modifier = Modifier.fillMaxWidth()) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 9.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
          Box(Modifier.size(5.dp).clip(CircleShape).background(accent))
          Text(
            text = title.uppercase(),
            color = accent.readableOn(bg),
            fontSize = 9.5.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = 0.65.sp,
          )
        }
        if (!trailingTag.isNullOrBlank()) {
          Text(
            text = trailingTag,
            color = palette.textMuted,
            style = TabularNumberStyle.copy(fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold),
          )
        }
      }

      // Dashed receipt perforation hairline
      Canvas(
        modifier = Modifier
          .fillMaxWidth()
          .height(1.dp)
          .padding(horizontal = 6.dp),
      ) {
        drawLine(
          color = border,
          start = Offset(0f, 0f),
          end = Offset(size.width, 0f),
          strokeWidth = 0.8.dp.toPx(),
          pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 5f), 0f),
        )
      }

      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 9.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(3.5.dp),
      ) {
        lines.forEachIndexed { idx, line ->
          if (line.emphasized && idx > 0) {
            Box(
              modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 1.dp)
                .height(0.8.dp)
                .background(border.copy(alpha = 0.50f)),
            )
          }
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = line.label,
              color = if (line.emphasized) palette.textPrimary else palette.textMuted,
              fontSize = if (line.emphasized) 12.sp else 11.2.sp,
              fontWeight = if (line.emphasized) FontWeight.Bold else FontWeight.Medium,
              modifier = Modifier.weight(1f),
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(6.dp))
            Text(
              text = line.value,
              color = (line.valueColor ?: palette.textPrimary).readableOn(bg),
              style = TabularNumberStyle.copy(
                fontSize = if (line.emphasized) 13.5.sp else 11.8.sp,
                fontWeight = if (line.emphasized) FontWeight.ExtraBold else FontWeight.Bold,
              ),
              maxLines = 1,
            )
          }
        }
        if (extraContent != null) {
          extraContent()
        }
      }
    }
  }
}
