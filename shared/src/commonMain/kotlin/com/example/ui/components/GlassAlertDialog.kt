package com.example.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.SarimPalette
import com.example.ui.theme.TabularNumberStyle
import com.example.ui.theme.contrastInkOn
import com.example.util.AppDialogRequest
import com.example.util.CalloutKind
import com.example.util.DialogBlock
import com.example.util.DialogFact
import com.example.util.DialogMessageParser
import com.example.util.DialogTone
import com.example.util.FeedbackKind
import com.example.util.FeedbackTone
import com.example.util.SarimFeedbackSpecs
import com.example.util.inferDialogTone

/** Accent gradient pair (--g1 → --g2) for each dialog tone, per theme. */
private data class DlgTone(val g1: Color, val g2: Color)

private fun toneStyle(tone: DialogTone, palette: SarimPalette): DlgTone {
  val leafGold = lerp(palette.green, palette.amber, 0.25f)
  return when (tone) {
    DialogTone.CONFIRM -> DlgTone(palette.green, palette.emerald)
    DialogTone.SUCCESS -> DlgTone(palette.green, leafGold)
    DialogTone.WARNING -> DlgTone(palette.amber, lerp(palette.amber, palette.red, 0.25f))
    DialogTone.PERMANENT -> DlgTone(palette.red, palette.amber)
    DialogTone.ERROR -> DlgTone(palette.red, lerp(palette.red, palette.purple, 0.22f))
  }
}

private fun toneIcon(tone: DialogTone, title: String, confirmLabel: String): ImageVector = when (tone) {
  DialogTone.PERMANENT ->
    if (DialogMessageParser.deleteRe.containsMatchIn("$title $confirmLabel")) SolarIcons.Delete else SolarIcons.Warning
  DialogTone.WARNING -> SolarIcons.Warning
  DialogTone.ERROR -> SolarIcons.ErrorOutline
  DialogTone.SUCCESS -> SolarIcons.CheckCircle
  DialogTone.CONFIRM -> SolarIcons.AutoFixHigh
}

/**
 * Shared floating dialog container matching the obsidian popover concept:
 * - smoothly rounded un-notched surface with a subtle top-edge glowing accent beam,
 * - minimal header row with accent tone icon + label on the left and a crisp close button on the right,
 * - downward speech-bubble tail pointing to a luminous 3D gradient orb anchored below the card.
 */
@Composable
fun SarimGlassDialogShell(
  tone: DialogTone,
  icon: ImageVector,
  title: String,
  chipLabel: String = tone.label,
  subtitle: String? = null,
  headerCaption: String? = null,
  headerAccessory: (@Composable () -> Unit)? = null,
  dismissOnClickOutside: Boolean = true,
  maxWidth: Dp = 400.dp,
  containerTestTag: String? = null,
  onDismiss: () -> Unit,
  footerContent: @Composable ColumnScope.() -> Unit,
  bodyContent: @Composable ColumnScope.() -> Unit,
) {
  val palette = LocalSarimPalette.current
  val style = toneStyle(tone, palette)

  val enter = remember { Animatable(0f) }
  val orbPop = remember { Animatable(0f) }
  LaunchedEffect(Unit) {
    enter.animateTo(1f, tween(210, easing = FastOutSlowInEasing))
    orbPop.animateTo(1f, spring(dampingRatio = 0.62f, stiffness = Spring.StiffnessMediumLow))
  }

  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = dismissOnClickOutside),
  ) {
    SarimWindowEffects.Apply(dim = if (palette.isDark) 0.62f else 0.36f, blur = true)

    val maxHeight = windowHeightDp() * 0.88f
    val cardShape = RoundedCornerShape(24.dp)
    val cardTopBg = if (palette.isDark) Color(0xFF1A1C1B) else Color(0xFFFFFEFB)
    val cardBottomBg = if (palette.isDark) Color(0xFF161817) else palette.surface
    val borderStrokeColor = palette.textPrimary.copy(alpha = if (palette.isDark) 0.10f else 0.09f)

    Column(
      modifier = Modifier
        .widthIn(max = maxWidth)
        .fillMaxWidth(0.92f)
        .heightIn(max = maxHeight)
        .then(if (!containerTestTag.isNullOrBlank()) Modifier.testTag(containerTestTag) else Modifier)
        .graphicsLayer {
          alpha = enter.value
          val s = 0.94f + 0.06f * enter.value
          scaleX = s
          scaleY = s
          translationY = (1f - enter.value) * 14f * density
        },
      horizontalAlignment = Alignment.End,
    ) {
      // Main popover card
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .shadow(
            elevation = 26.dp,
            shape = cardShape,
            clip = false,
            ambientColor = Color.Black.copy(alpha = if (palette.isDark) 0.62f else 0.18f),
            spotColor = style.g1.copy(alpha = if (palette.isDark) 0.22f else 0.14f),
          )
          .clip(cardShape)
          .background(Brush.verticalGradient(listOf(cardTopBg, cardBottomBg)))
          .drawBehind {
            // Subtle radial bloom radiating downward beneath the top-edge accent beam.
            drawRect(
              brush = Brush.radialGradient(
                colors = listOf(
                  style.g1.copy(alpha = if (palette.isDark) 0.18f else 0.11f),
                  Color.Transparent,
                ),
                center = Offset(size.width * 0.24f, 0f),
                radius = size.width * 0.62f,
              ),
            )
            // Razor-thin luminous top-edge progress beam matching the reference popover.
            val beamW = size.width * (0.48f * enter.value.coerceIn(0.15f, 1f))
            val beamH = 3.5.dp.toPx()
            drawRect(
              brush = Brush.horizontalGradient(
                colors = listOf(
                  style.g1.copy(alpha = 0.85f),
                  style.g1,
                  style.g2,
                  Color.Transparent,
                ),
                startX = 0f,
                endX = beamW * 1.15f,
              ),
              topLeft = Offset(0f, 0f),
              size = Size(beamW * 1.15f, beamH),
            )
          }
          .border(1.dp, borderStrokeColor, cardShape),
      ) {
        // Minimal header: accent tone icon + label on the left, close button on the right.
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, top = 12.dp, end = 6.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Icon(
            imageVector = icon,
            contentDescription = null,
            tint = style.g1,
            modifier = Modifier.size(18.dp),
          )
          Text(
            text = chipLabel,
            color = style.g1,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          if (!headerCaption.isNullOrBlank()) {
            Text(
              text = "· $headerCaption",
              color = palette.textMuted.copy(alpha = 0.78f),
              fontSize = 12.sp,
              fontWeight = FontWeight.Medium,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f),
            )
          } else {
            Spacer(modifier = Modifier.weight(1f))
          }
          if (headerAccessory != null) {
            headerAccessory()
          }
          IconButton(
            onClick = onDismiss,
            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
          ) {
            Icon(
              imageVector = SolarIcons.Close,
              contentDescription = "Close dialog",
              tint = palette.textMuted.copy(alpha = 0.8f),
              modifier = Modifier.size(18.dp),
            )
          }
        }

        // Title & subtitle
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 2.dp),
          verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          Text(
            text = title.trim(),
            color = palette.textPrimary,
            fontSize = 20.sp,
            lineHeight = 26.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.25).sp,
          )
          if (!subtitle.isNullOrBlank()) {
            Text(
              text = subtitle,
              color = palette.textMuted.copy(alpha = 0.85f),
              fontSize = 13.sp,
              lineHeight = 19.sp,
            )
          }
        }

        // Scrollable body
        Column(
          modifier = Modifier
            .weight(1f, fill = false)
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 16.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
          content = bodyContent,
        )

        // Footer actions (clean tonal strip)
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 20.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
          content = footerContent,
        )
      }

      // Speech-bubble pointer triangle anchored cleanly beneath the bottom-right edge of the card.
      Canvas(
        modifier = Modifier
          .padding(end = 42.dp)
          .size(width = 18.dp, height = 9.dp),
      ) {
        val tailPath = Path().apply {
          moveTo(0f, 0f)
          lineTo(size.width, 0f)
          lineTo(size.width / 2f, size.height)
          close()
        }
        drawPath(path = tailPath, color = cardBottomBg)
        drawLine(
          color = borderStrokeColor,
          start = Offset(0f, 0f),
          end = Offset(size.width / 2f, size.height),
          strokeWidth = 1.dp.toPx(),
          cap = StrokeCap.Round,
        )
        drawLine(
          color = borderStrokeColor,
          start = Offset(size.width / 2f, size.height),
          end = Offset(size.width, 0f),
          strokeWidth = 1.dp.toPx(),
          cap = StrokeCap.Round,
        )
      }

      Spacer(modifier = Modifier.height(6.dp))

      // Luminous 3D floating orb anchored beneath the pointer tail (mirrors the green orb in the reference).
      GlowingToneOrb(
        g1 = style.g1,
        g2 = style.g2,
        scaleProvider = { orbPop.value },
        modifier = Modifier
          .padding(end = 26.dp)
          .then(
            if (dismissOnClickOutside) {
              Modifier.clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClickLabel = "Close dialog",
                onClick = onDismiss,
              )
            } else {
              Modifier
            },
          ),
      )
    }
  }
}

@Composable
private fun GlowingToneOrb(
  g1: Color,
  g2: Color,
  scaleProvider: () -> Float,
  modifier: Modifier = Modifier,
) {
  Box(
    modifier = modifier
      .size(50.dp)
      .graphicsLayer {
        val s = 0.72f + 0.28f * scaleProvider()
        scaleX = s
        scaleY = s
        alpha = scaleProvider().coerceIn(0f, 1f)
      },
    contentAlignment = Alignment.Center,
  ) {
    Canvas(modifier = Modifier.size(50.dp)) {
      val r = size.minDimension * 0.42f
      val c = Offset(size.width / 2f, size.height / 2f)

      // Ambient colored halo beneath the orb.
      drawCircle(
        brush = Brush.radialGradient(
          colors = listOf(g1.copy(alpha = 0.45f), Color.Transparent),
          center = Offset(c.x, c.y + 3.dp.toPx()),
          radius = r * 1.45f,
        ),
        radius = r * 1.45f,
        center = Offset(c.x, c.y + 3.dp.toPx()),
      )

      // Main 3D sphere gradient body.
      drawCircle(
        brush = Brush.radialGradient(
          colors = listOf(
            lerp(g1, Color.White, 0.72f),
            lerp(g1, g2, 0.35f),
            lerp(g2, Color(0xFF062812), 0.42f),
          ),
          center = Offset(c.x - r * 0.28f, c.y - r * 0.28f),
          radius = r * 1.35f,
        ),
        radius = r,
        center = c,
      )

      // Internal soft caustic bloom on the bottom-right side.
      drawCircle(
        brush = Brush.radialGradient(
          colors = listOf(lerp(g2, Color.White, 0.40f).copy(alpha = 0.55f), Color.Transparent),
          center = Offset(c.x + r * 0.30f, c.y + r * 0.32f),
          radius = r * 0.70f,
        ),
        radius = r * 0.96f,
        center = c,
      )

      // Subtle glass rim highlight.
      drawCircle(
        color = Color.White.copy(alpha = 0.45f),
        radius = r - 0.8.dp.toPx(),
        center = c,
        style = Stroke(width = 1.dp.toPx()),
      )

      // Crisp specular reflection dot near top-left.
      drawCircle(
        color = Color.White.copy(alpha = 0.75f),
        radius = r * 0.20f,
        center = Offset(c.x - r * 0.34f, c.y - r * 0.34f),
      )
    }
  }
}

@Composable
fun SarimGlassMetaRow(items: List<DialogFact>) {
  val palette = LocalSarimPalette.current
  val line = palette.textPrimary.copy(alpha = 0.12f)
  val faint = palette.textMuted.copy(alpha = 0.85f)
  FactsBlockView(items = items, palette = palette, faint = faint, line = line)
}

@Composable
fun SarimGlassBulletList(items: List<String>, tone: DialogTone) {
  val palette = LocalSarimPalette.current
  val style = toneStyle(tone, palette)
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    items.forEach { item ->
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("•", color = style.g1, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Text(item, color = palette.textMuted, fontSize = 13.5.sp, lineHeight = 20.sp, modifier = Modifier.weight(1f))
      }
    }
  }
}

@Composable
fun SarimGlassDialogButton(
  text: String,
  solid: Boolean,
  tone: DialogTone,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  testTag: String = "",
) {
  val palette = LocalSarimPalette.current
  val style = toneStyle(tone, palette)
  DlgButton(
    text = text,
    solid = solid,
    style = style,
    onClick = onClick,
    modifier = modifier,
    enabled = enabled,
    testTag = testTag,
  )
}

/** Floating obsidian popover alert dialog with top accent beam, stacked pill choices, and glowing orb. */
@Composable
fun GlassAlertDialog(
  request: AppDialogRequest,
  onDismiss: () -> Unit,
) {
  if (LocalSarimAppLocked.current) return
  val palette = LocalSarimPalette.current
  val tone = request.tone ?: inferDialogTone(request.title, request.body)
  val style = toneStyle(tone, palette)
  val parsed = remember(request.body) { DialogMessageParser.parse(request.body) }
  val figure = request.highlight?.let { DialogFact(it.label, it.value) } ?: parsed.figure
  val glyph = if (request.requirePassword) SolarIcons.Lock else toneIcon(tone, request.title, request.confirmLabel)

  var passwordText by remember { mutableStateOf("") }
  var showPassword by remember { mutableStateOf(false) }
  var passwordError by remember { mutableStateOf<String?>(null) }
  var boxChecked by remember { mutableStateOf(request.checkbox?.checked ?: false) }

  val feedback = LocalSarimFeedback.current
  val cue = SarimFeedbackSpecs.tone(tone)
  LaunchedEffect(request) { feedback(FeedbackKind.OPEN, cue) }
  val cancel = {
    feedback(FeedbackKind.CANCEL, FeedbackTone.PRIMARY)
    request.onCancel()
    onDismiss()
  }
  val safeFirst = tone == DialogTone.PERMANENT || request.requirePassword
  val line = palette.textPrimary.copy(alpha = 0.12f)
  val faint = palette.textMuted.copy(alpha = 0.85f)
  val hasBody = parsed.blocks.isNotEmpty() || request.choices.isNotEmpty() || request.requirePassword || request.checkbox != null

  val pillBg = if (palette.isDark) Color(0xFF2D302E) else MaterialTheme.colorScheme.surfaceContainerHigh
  val pillBorder = palette.textPrimary.copy(alpha = if (palette.isDark) 0.08f else 0.07f)

  SarimGlassDialogShell(
    tone = tone,
    icon = glyph,
    title = request.title.trim(),
    chipLabel = if (request.requirePassword) "Security Check" else tone.label,
    headerCaption = if (request.requirePassword) "Password required" else null,
    dismissOnClickOutside = !safeFirst,
    onDismiss = cancel,
    footerContent = {
      if (figure != null) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text(figure.key, color = faint, fontSize = 12.sp)
          Text(
            figure.value,
            color = style.g1,
            style = TabularNumberStyle.copy(fontSize = 24.sp, fontWeight = FontWeight.Bold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
      if (request.cancelLabel != null || request.choices.isEmpty()) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          if (request.cancelLabel != null) {
            DlgButton(
              text = request.cancelLabel!!,
              solid = false,
              style = style,
              modifier = Modifier.weight(1f),
              testTag = "dialog_cancel_btn",
              onClick = cancel,
            )
          }
          if (request.choices.isEmpty()) {
            DlgButton(
              text = request.checkbox?.takeIf { boxChecked }?.confirmLabelWhenChecked ?: request.confirmLabel,
              solid = true,
              style = style,
              modifier = Modifier.weight(if (request.cancelLabel != null) 2f else 1f),
              testTag = "dialog_confirm_btn",
              onClick = {
                if (request.requirePassword && passwordText.isEmpty()) {
                  passwordError = "Please enter your password."
                  feedback(FeedbackKind.REJECT, FeedbackTone.PRIMARY)
                } else {
                  feedback(FeedbackKind.CONFIRM, cue)
                  request.checkbox?.onChanged?.invoke(boxChecked)
                  request.onConfirm(passwordText)
                  onDismiss()
                }
              },
            )
          }
        }
      }
    },
  ) {
    if (hasBody) {
      parsed.blocks.forEach { block -> DialogBlockView(block, style, palette, faint, line) }

      if (request.choices.isNotEmpty()) {
        // Left-aligned snug dark slate pills matching the reference popover prompt options.
        Column(
          modifier = Modifier.fillMaxWidth(),
          horizontalAlignment = Alignment.Start,
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          request.choices.forEach { choice ->
            Surface(
              modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .clip(RoundedCornerShape(14.dp))
                .border(1.dp, pillBorder, RoundedCornerShape(14.dp))
                .clickable {
                  feedback(FeedbackKind.SELECT, FeedbackTone.PRIMARY)
                  request.onChoiceSelected(choice.id)
                  onDismiss()
                },
              shape = RoundedCornerShape(14.dp),
              color = pillBg,
            ) {
              Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
              ) {
                Text(
                  text = choice.label,
                  color = palette.textPrimary,
                  fontSize = 14.sp,
                  fontWeight = FontWeight.Medium,
                )
                if (!choice.subtitle.isNullOrBlank()) {
                  Text(
                    text = choice.subtitle!!,
                    color = faint,
                    fontSize = 12.sp,
                  )
                }
              }
            }
          }
        }
      }

      request.checkbox?.let { cb ->
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable { boxChecked = !boxChecked },
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Checkbox(
            checked = boxChecked,
            onCheckedChange = { boxChecked = it },
            colors = CheckboxDefaults.colors(checkedColor = style.g1),
          )
          Text(cb.label, color = palette.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        }
      }

      if (request.requirePassword) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          SarimTextField(
            value = passwordText,
            onValueChange = {
              passwordText = it
              passwordError = null
            },
            label = "",
            placeholder = request.passwordHint,
            isPassword = true,
            passwordVisible = showPassword,
            trailingContent = {
              IconButton(
                onClick = { showPassword = !showPassword },
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
              ) {
                Icon(
                  if (showPassword) SolarIcons.VisibilityOff else SolarIcons.Visibility,
                  contentDescription = if (showPassword) "Hide password" else "Show password",
                  tint = if (showPassword) style.g1 else faint,
                )
              }
            },
            testTag = "dialog_password_input",
          )
          passwordError?.let { Text(it, color = palette.red, fontSize = 13.sp) }
        }
      }
    }
  }
}

@Composable
private fun DialogBlockView(block: DialogBlock, style: DlgTone, palette: SarimPalette, faint: Color, line: Color) {
  when (block) {
    is DialogBlock.Paragraph -> Text(
      block.text,
      color = if (block.lead) palette.textPrimary else palette.textMuted,
      fontSize = 14.sp,
      lineHeight = 21.sp,
    )
    is DialogBlock.Subhead -> Text(block.text, color = palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    is DialogBlock.Points -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
      block.items.forEach { item ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          Text("•", color = style.g1, fontSize = 14.sp, fontWeight = FontWeight.Bold)
          Text(item, color = palette.textMuted, fontSize = 13.5.sp, lineHeight = 20.sp, modifier = Modifier.weight(1f))
        }
      }
    }
    is DialogBlock.Facts -> FactsBlockView(block.items, palette, faint, line)
    is DialogBlock.Callout -> {
      val isDanger = block.kind == CalloutKind.DANGER
      val tint = if (isDanger) palette.red else palette.amber
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .clip(RoundedCornerShape(14.dp))
          .background(tint.copy(alpha = 0.12f))
          .border(1.dp, tint.copy(alpha = 0.25f), RoundedCornerShape(14.dp))
          .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
      ) {
        Icon(
          imageVector = if (isDanger) SolarIcons.DeleteForever else SolarIcons.Warning,
          contentDescription = block.label,
          tint = tint,
          modifier = Modifier.padding(top = 1.dp).size(18.dp),
        )
        Text(block.text, color = palette.textPrimary, fontSize = 13.sp, lineHeight = 19.sp, modifier = Modifier.weight(1f))
      }
    }
  }
}

@Composable
private fun FactsBlockView(items: List<DialogFact>, palette: SarimPalette, faint: Color, line: Color) {
  if (items.size <= 3) {
    Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
      items.forEachIndexed { i, f ->
        if (i > 0) Box(Modifier.fillMaxHeight().width(1.dp).background(line))
        Column(
          modifier = Modifier
            .weight(1f)
            .padding(start = if (i == 0) 0.dp else 14.dp, end = if (i == items.lastIndex) 0.dp else 14.dp),
        ) {
          Text(f.key, color = faint, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
          Text(f.value, color = palette.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
      }
    }
  } else {
    Column(modifier = Modifier.fillMaxWidth()) {
      Box(Modifier.fillMaxWidth().height(1.dp).background(line))
      items.forEach { f ->
        Row(
          modifier = Modifier.fillMaxWidth().padding(vertical = 9.dp),
          horizontalArrangement = Arrangement.spacedBy(16.dp),
          verticalAlignment = Alignment.Bottom,
        ) {
          Text(f.key, color = faint, fontSize = 13.sp, modifier = Modifier.weight(1f))
          Text(
            f.value,
            color = palette.textPrimary,
            style = TabularNumberStyle.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
            textAlign = TextAlign.End,
          )
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(line))
      }
    }
  }
}

/** Dialog button: sleek 48dp rounded pill; ghost = dark slate surface, solid = accent gradient with contrast ink. */
@Composable
private fun DlgButton(
  text: String,
  solid: Boolean,
  style: DlgTone,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  testTag: String = "",
) {
  val palette = LocalSarimPalette.current
  val source = remember { MutableInteractionSource() }
  val (scale, corner) = rememberExpressivePress(source, restCorner = 14.dp, pressedCorner = 10.dp)
  val shape = RoundedCornerShape(corner)
  val secondaryBg = if (palette.isDark) Color(0xFF2D302E) else MaterialTheme.colorScheme.secondaryContainer
  val secondaryFg = if (palette.isDark) palette.textPrimary else MaterialTheme.colorScheme.onSecondaryContainer

  Box(
    modifier = modifier
      .height(48.dp)
      .graphicsLayer {
        scaleX = scale
        scaleY = scale
        alpha = if (enabled) 1f else 0.55f
      }
      .testTag(testTag)
      .then(
        if (solid) {
          Modifier
            .shadow(8.dp, shape, ambientColor = style.g1.copy(alpha = 0.45f), spotColor = style.g1.copy(alpha = 0.45f))
            .clip(shape)
            .background(Brush.horizontalGradient(listOf(style.g1, style.g2)))
        } else {
          Modifier
            .clip(shape)
            .background(secondaryBg)
            .border(1.dp, palette.textPrimary.copy(alpha = 0.08f), shape)
        },
      )
      .clickable(
        enabled = enabled,
        interactionSource = source,
        indication = LocalIndication.current,
        onClick = onClick,
      ),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text,
      color = if (solid) contrastInkOn(lerp(style.g1, style.g2, 0.5f)) else secondaryFg,
      fontSize = 14.5.sp,
      fontWeight = FontWeight.SemiBold,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.padding(horizontal = 14.dp),
    )
  }
}
