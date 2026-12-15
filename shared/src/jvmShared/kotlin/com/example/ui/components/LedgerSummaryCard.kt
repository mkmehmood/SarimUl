package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.FrauncesFontFamily
import com.example.ui.theme.IbmPlexMonoFontFamily
import com.example.ui.theme.LocalSarimPalette

/** One ruled line of the ledger card: label ........ value. */
data class LedgerLine(val label: String, val value: String, val color: Color)

/**
 * Ledger-page summary card (design: "Summary card · ledger concept") shared by the customer, rep customer and entity
 * detail screens: ruled paper, a margin line with the ledger PAGE number, name + contact in the header, dotted-leader
 * figure lines, a double rule above the big balance with a tilted stamp, an optional received tally bar, and an
 * optional photo backdrop. Call / WhatsApp / SMS links sit under the figures; "Share statement" stays in the overflow menu supplied by the host screen.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun LedgerSummaryCard(
  name: String,
  page: String,
  contactLine: String,
  address: String,
  tone: Color,
  lines: List<LedgerLine>,
  headLabel: String,
  amountText: String,
  stamp: String,
  modifier: Modifier = Modifier,
  badge: String? = null,
  /** 0..100 share of the amount owed that has been received; null hides the tally bar. */
  tallyPercent: Int? = null,
  photoUri: String = "",
  onPhotoClick: (() -> Unit)? = null,
  menuTestTag: String? = null,
  menuDescription: String = "More",
  /** Tap on the phone number (dial) / long-press (WhatsApp); null leaves the contact line as plain text. */
  onContactClick: (() -> Unit)? = null,
  onContactLongClick: (() -> Unit)? = null,
  menuItems: (@Composable (close: () -> Unit) -> Unit)? = null,
  /** Plain underlined links under the figures. A null hook hides that link; all null hides the row. */
  onCall: (() -> Unit)? = null,
  onWhatsApp: (() -> Unit)? = null,
  onSms: (() -> Unit)? = null,
  extraContent: (@Composable ColumnScope.() -> Unit)? = null,
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val renderer = LocalSarimPhotoRenderer.current
  val photoModel = if (photoUri.isNotBlank() && renderer != null) renderer.rememberModel(photoUri, 1024) else null
  val hasPhoto = photoModel != null
  val paper = scheme.surfaceContainer
  val ink = palette.textPrimary
  val rule = ink.copy(alpha = 0.05f)
  val shape = RoundedCornerShape(topStart = 10.dp, topEnd = 26.dp, bottomEnd = 26.dp, bottomStart = 10.dp)
  var menuOpen by remember { mutableStateOf(false) }

  Box(
    modifier = modifier
      .fillMaxWidth()
      .clip(shape)
      .background(paper)
      .border(BorderStroke(1.dp, palette.border), shape)
      .drawBehind {
        val step = 36.dp.toPx()
        var y = step - 1f
        while (y < size.height) {
          drawLine(rule, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
          y += step
        }
      },
  ) {
    if (photoModel != null) {
      Box(
        modifier = Modifier
          .matchParentSize()
          .then(if (onPhotoClick != null) Modifier.clickable(onClickLabel = "View photo") { onPhotoClick() } else Modifier),
      ) {
        renderer?.Image(model = photoModel, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        // Photo shows at the top, fading to the paper colour so the figures stay readable.
        Box(
          modifier = Modifier.fillMaxSize().background(
            Brush.verticalGradient(
              0.00f to paper.copy(alpha = 0.05f),
              0.26f to paper.copy(alpha = 0.22f),
              0.44f to paper.copy(alpha = 0.90f),
              1.00f to paper.copy(alpha = 0.97f),
            ),
          ),
        )
      }
    }
    // Margin line
    Box(Modifier.matchParentSize().padding(start = 50.dp)) {
      Box(Modifier.width(2.dp).fillMaxHeight().background(tone.copy(alpha = 0.55f)))
    }

    Column(modifier = Modifier.fillMaxWidth()) {
      Box(modifier = Modifier.fillMaxWidth()) {
        // Ledger page badge
        Column(
          modifier = Modifier
            .padding(start = 4.dp, top = 14.dp)
            .width(44.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(paper.copy(alpha = 0.62f))
            .padding(vertical = 4.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          Text("PAGE", color = palette.textMuted, fontSize = 10.sp, letterSpacing = 1.2.sp)
          Text(
            page.ifBlank { "–" },
            color = tone,
            fontFamily = IbmPlexMonoFontFamily,
            fontWeight = FontWeight.SemiBold,
            fontSize = 22.sp,
            maxLines = 1,
            overflow = TextOverflow.Clip,
          )
        }
        Row(
          modifier = Modifier.fillMaxWidth().padding(start = 66.dp, end = 18.dp, top = if (hasPhoto) 150.dp else 18.dp, bottom = 6.dp),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(
              name,
              color = ink,
              fontFamily = FrauncesFontFamily,
              fontWeight = FontWeight.SemiBold,
              fontSize = 26.sp,
              lineHeight = 30.sp,
            )
            if (!badge.isNullOrBlank()) {
              Spacer(Modifier.height(4.dp))
              SarimChip(badge, palette.purple)
            }
            if (contactLine.isNotBlank()) {
              val contactMod = if (onContactClick != null || onContactLongClick != null) {
                Modifier.combinedClickable(onClick = { onContactClick?.invoke() }, onLongClick = onContactLongClick)
              } else Modifier
              Text(
                contactLine,
                color = if (onContactClick != null) palette.cyan else palette.textMuted,
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 4.dp).then(contactMod),
              )
            }
            if (address.isNotBlank()) Text(address, color = palette.textMuted, fontSize = 13.sp)
          }
          if (menuItems != null) {
            Box {
              SarimTonalIconButton(
                icon = SolarIcons.MoreVert,
                contentDescription = menuDescription,
                accent = ink,
                onClick = { menuOpen = !menuOpen },
                testTag = menuTestTag,
              )
              DropdownMenu(
                expanded = menuOpen,
                onDismissRequest = { menuOpen = false },
                shape = SarimMenuDefaults.ContainerShape,
                containerColor = palette.surfaceElevated,
                shadowElevation = 12.dp,
                border = BorderStroke(1.dp, ink.copy(alpha = 0.12f)),
              ) { menuItems { menuOpen = false } }
            }
          }
        }
      }

      Column(modifier = Modifier.fillMaxWidth().padding(start = 66.dp, end = 18.dp, top = 14.dp)) {
        lines.forEach { l -> LedgerFigureLine(l, palette.textMuted) }
        Spacer(Modifier.height(6.dp))
        HorizontalDivider(thickness = 2.dp, color = ink)
        Box(modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 8.dp)) {
          Column(modifier = Modifier.align(Alignment.CenterStart)) {
            Text(headLabel, color = palette.textMuted, fontSize = 11.sp, letterSpacing = 1.3.sp)
            Text(
              amountText,
              color = tone,
              fontFamily = FrauncesFontFamily,
              fontWeight = FontWeight.SemiBold,
              fontSize = 36.sp,
              lineHeight = 42.sp,
            )
          }
          Text(
            stamp,
            color = tone,
            fontFamily = IbmPlexMonoFontFamily,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp,
            letterSpacing = 1.8.sp,
            modifier = Modifier
              .align(Alignment.TopEnd)
              .padding(top = 2.dp)
              .rotate(-8f)
              .border(2.dp, tone, RoundedCornerShape(8.dp))
              .padding(horizontal = 10.dp, vertical = 4.dp),
          )
        }
      }

      if (tallyPercent != null) {
        Column(modifier = Modifier.fillMaxWidth().padding(start = 66.dp, end = 18.dp)) {
          val filled = kotlin.math.round(tallyPercent.coerceIn(0, 100) / 5.0).toInt()
          Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            repeat(20) { i ->
              Box(
                Modifier.weight(1f).height(16.dp).clip(RoundedCornerShape(2.dp))
                  .background(if (i < filled) palette.green else ink.copy(alpha = 0.14f)),
              )
            }
          }
          Text("$tallyPercent% of the amount owed has been received", color = palette.textMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        }
      }

      if (extraContent != null) {
        Column(modifier = Modifier.fillMaxWidth().padding(start = 66.dp, end = 18.dp, top = 12.dp), content = extraContent)
      }
      val actions = listOfNotNull(
        onCall?.let { Triple("Call", it, "ledger_call") },
        onWhatsApp?.let { Triple("WhatsApp", it, "ledger_whatsapp") },
        onSms?.let { Triple("SMS", it, "ledger_sms") },
      )
      if (actions.isNotEmpty()) {
        Column(modifier = Modifier.fillMaxWidth().padding(start = 56.dp, end = 8.dp, top = 12.dp)) {
          HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.7f))
          Row(modifier = Modifier.fillMaxWidth()) {
            actions.forEach { (label, action, tag) ->
              TextButton(onClick = action, modifier = Modifier.weight(1f).heightIn(min = 52.dp).testTag(tag)) {
                Text(label, color = ink, fontSize = 13.sp, fontWeight = FontWeight.Medium, textDecoration = TextDecoration.Underline)
              }
            }
          }
        }
      } else {
        Spacer(Modifier.height(16.dp))
      }
    }
  }
}

@Composable
private fun LedgerFigureLine(line: LedgerLine, leaderColor: Color) {
  Row(modifier = Modifier.fillMaxWidth().heightIn(min = 36.dp), verticalAlignment = Alignment.Bottom) {
    Text(line.label, color = line.color, fontSize = 14.sp, modifier = Modifier.padding(bottom = 7.dp))
    Spacer(
      Modifier
        .weight(1f)
        .padding(horizontal = 8.dp)
        .height(10.dp)
        .drawBehind {
          drawLine(
            leaderColor.copy(alpha = 0.6f),
            Offset(0f, size.height - 2f),
            Offset(size.width, size.height - 2f),
            strokeWidth = 2.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 4.dp.toPx())),
          )
        },
    )
    Text(
      line.value,
      color = line.color,
      fontFamily = IbmPlexMonoFontFamily,
      fontWeight = FontWeight.Medium,
      fontSize = 15.sp,
      modifier = Modifier.padding(bottom = 7.dp),
    )
  }
}
