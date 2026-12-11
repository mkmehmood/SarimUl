package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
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
 * Architectural Entry Card Kit — built from scratch for every form composer and live telemetry card
 * in the app: asymmetric top rim + mode badge strip, recessed context wells, perforated live
 * calculation receipts, and a docked bottom action footer.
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
  val cardShape = RoundedCornerShape(22.dp)
  val cardBg = lerp(scheme.surfaceContainer, effectiveAccent, if (palette.isDark) 0.055f else 0.025f)
  val cardBorder = lerp(palette.border, effectiveAccent, if (palette.isDark) 0.34f else 0.28f)
  val headerBg = lerp(scheme.surfaceContainerHigh, effectiveAccent, if (palette.isDark) 0.12f else 0.07f)

  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = cardShape,
    color = cardBg,
    border = BorderStroke(1.2.dp, cardBorder),
    tonalElevation = 0.dp,
  ) {
    Column(modifier = Modifier.fillMaxWidth()) {
      // Top glowing architectural accent rim
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .height(3.dp)
          .background(
            Brush.horizontalGradient(
              listOf(
                effectiveAccent,
                lerp(effectiveAccent, palette.gradientStart, 0.45f),
                effectiveAccent.copy(alpha = 0.25f),
              ),
            ),
          ),
      )

      // Signature header strip
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .background(headerBg)
          .drawBehind {
            drawLine(
              color = cardBorder.copy(alpha = 0.6f),
              start = Offset(0f, size.height),
              end = Offset(size.width, size.height),
              strokeWidth = 1.dp.toPx(),
            )
          }
          .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        if (icon != null) {
          val iconBg = lerp(scheme.surfaceContainerHighest, effectiveAccent, 0.22f)
          Box(
            modifier = Modifier
              .size(34.dp)
              .clip(RoundedCornerShape(10.dp))
              .background(iconBg)
              .border(1.dp, effectiveAccent.copy(alpha = 0.35f), RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
          ) {
            Icon(
              imageVector = icon,
              contentDescription = null,
              tint = effectiveAccent.readableOn(iconBg),
              modifier = Modifier.size(18.dp),
            )
          }
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
          ) {
            Surface(
              shape = RoundedCornerShape(6.dp),
              color = effectiveAccent.copy(alpha = if (palette.isDark) 0.22f else 0.14f),
              border = BorderStroke(1.dp, effectiveAccent.copy(alpha = 0.40f)),
            ) {
              Text(
                text = badge.uppercase(),
                color = effectiveAccent.readableOn(headerBg),
                fontSize = 9.5.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 0.7.sp,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
              )
            }
            if (isEditing) {
              Surface(
                shape = RoundedCornerShape(6.dp),
                color = palette.amber,
              ) {
                Text(
                  text = "EDITING",
                  color = contrastInkOn(palette.amber),
                  fontSize = 9.sp,
                  fontWeight = FontWeight.ExtraBold,
                  letterSpacing = 0.6.sp,
                  modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
              }
            }
          }
          Text(
            text = title,
            color = palette.textPrimary,
            fontSize = 15.5.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          if (!subtitle.isNullOrBlank()) {
            Text(
              text = subtitle,
              color = palette.textMuted,
              fontSize = 11.5.sp,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
        if (headerTrailing != null) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            content = headerTrailing,
          )
        }
      }

      // Main recessed body deck
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp),
        content = content,
      )

      // Optional pinned footer dock
      if (footer != null) {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .background(lerp(scheme.surfaceContainerHigh, effectiveAccent, 0.06f))
            .drawBehind {
              drawLine(
                color = cardBorder.copy(alpha = 0.6f),
                start = Offset(0f, 0f),
                end = Offset(size.width, 0f),
                strokeWidth = 1.dp.toPx(),
              )
            }
            .padding(horizontal = 14.dp, vertical = 12.dp),
          verticalArrangement = Arrangement.spacedBy(9.dp),
          content = footer,
        )
      }
    }
  }
}

/**
 * Stepped recessed well grouping related fields inside an entry card (e.g., Date + Customer/Supplier,
 * or Weight + Store) so form controls read as intentional zones instead of an undifferentiated stack.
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
    lerp(scheme.surfaceContainerLow, accent, if (palette.isDark) 0.06f else 0.035f)
  } else {
    scheme.surfaceContainerLow
  }
  val resolvedBorder = if (accent != null) {
    lerp(palette.border, accent, 0.25f)
  } else {
    palette.border.copy(alpha = 0.75f)
  }
  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = RoundedCornerShape(16.dp),
    color = resolvedBg,
    border = BorderStroke(1.dp, resolvedBorder),
  ) {
    Column(
      modifier = Modifier.padding(horizontal = 11.dp, vertical = 10.dp),
      verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
      if (!label.isNullOrBlank()) {
        Text(
          text = label.uppercase(),
          color = accent?.readableOn(resolvedBg) ?: palette.textMuted,
          fontSize = 10.sp,
          fontWeight = FontWeight.Bold,
          letterSpacing = 0.8.sp,
        )
      }
      content()
    }
  }
}

/**
 * Dual-column live balance / stock telemetry strip embedded directly inside an entry composer card.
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
  val bg = lerp(scheme.surfaceContainerHighest, accent, if (palette.isDark) 0.14f else 0.08f)
  val border = lerp(palette.border, accent, 0.35f)
  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = RoundedCornerShape(14.dp),
    color = bg,
    border = BorderStroke(1.dp, border),
  ) {
    Column(
      modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(accent))
            Text(
              text = leftLabel.uppercase(),
              color = palette.textMuted,
              fontSize = 10.sp,
              fontWeight = FontWeight.Bold,
              letterSpacing = 0.6.sp,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
          Text(
            text = leftValue,
            color = leftColor.readableOn(bg),
            style = TabularNumberStyle.copy(fontSize = 15.5.sp, fontWeight = FontWeight.ExtraBold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        if (!rightLabel.isNullOrBlank() && !rightValue.isNullOrBlank()) {
          Spacer(Modifier.width(10.dp))
          Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
              text = rightLabel.uppercase(),
              color = palette.textMuted,
              fontSize = 10.sp,
              fontWeight = FontWeight.Bold,
              letterSpacing = 0.6.sp,
              maxLines = 1,
            )
            Text(
              text = rightValue,
              color = (rightColor ?: palette.textPrimary).readableOn(bg),
              style = TabularNumberStyle.copy(fontSize = 15.sp, fontWeight = FontWeight.ExtraBold),
              maxLines = 1,
            )
          }
        }
      }
      if (detailContent != null) {
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(border.copy(alpha = 0.55f)),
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
 * Perforated live calculation receipt block replacing flat 3dp-bar summary panels across Sales,
 * Production, Factory, and Calculator entry cards.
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
  val bg = lerp(scheme.surfaceContainerLowest, accent, if (palette.isDark) 0.08f else 0.045f)
  val border = lerp(palette.border, accent, 0.32f)

  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = RoundedCornerShape(15.dp),
    color = bg,
    border = BorderStroke(1.dp, border),
  ) {
    Column(modifier = Modifier.fillMaxWidth()) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Box(Modifier.size(6.dp).clip(CircleShape).background(accent))
          Text(
            text = title.uppercase(),
            color = accent.readableOn(bg),
            fontSize = 10.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = 0.8.sp,
          )
        }
        if (!trailingTag.isNullOrBlank()) {
          Text(
            text = trailingTag,
            color = palette.textMuted,
            style = TabularNumberStyle.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
          )
        }
      }

      // Dashed receipt perforation hairline
      Canvas(
        modifier = Modifier
          .fillMaxWidth()
          .height(1.dp)
          .padding(horizontal = 8.dp),
      ) {
        drawLine(
          color = border,
          start = Offset(0f, 0f),
          end = Offset(size.width, 0f),
          strokeWidth = 1.dp.toPx(),
          pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f),
        )
      }

      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        lines.forEachIndexed { idx, line ->
          if (line.emphasized && idx > 0) {
            Box(
              modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 2.dp)
                .height(1.dp)
                .background(border.copy(alpha = 0.55f)),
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
              fontSize = if (line.emphasized) 13.sp else 12.sp,
              fontWeight = if (line.emphasized) FontWeight.Bold else FontWeight.Medium,
              modifier = Modifier.weight(1f),
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(8.dp))
            Text(
              text = line.value,
              color = (line.valueColor ?: palette.textPrimary).readableOn(bg),
              style = TabularNumberStyle.copy(
                fontSize = if (line.emphasized) 14.5.sp else 12.8.sp,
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
