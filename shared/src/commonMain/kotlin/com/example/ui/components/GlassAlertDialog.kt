package com.example.ui.components

import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import androidx.compose.ui.semantics.onClick as semanticsClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.LinearEasing
import com.example.util.SarimFeedbackSpecs
import com.example.util.FeedbackTone
import com.example.util.FeedbackKind
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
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
import com.example.util.inferDialogTone

/** Overlay gradient pair (--g1 → --g2) for each tone, per theme. */
private const val HOLD_MS = 1_400L

private data class DlgTone(val g1: Color, val g2: Color)

private fun toneStyle(tone: DialogTone, palette: SarimPalette): DlgTone {
  val leafGold = lerp(palette.green, palette.amber, 0.30f)
  return when (tone) {
    DialogTone.CONFIRM -> DlgTone(palette.cyan, palette.emerald)
    DialogTone.SUCCESS -> DlgTone(palette.green, leafGold)
    DialogTone.WARNING -> DlgTone(palette.amber, lerp(palette.amber, palette.red, 0.25f))
    DialogTone.PERMANENT -> DlgTone(palette.red, palette.amber)
    DialogTone.ERROR -> DlgTone(palette.red, palette.red)
  }
}

/** Folder-tab outline: a raised tab on the left that curves down into the rest of the card. */
private class FolderTabShape(
  private val cornerRadius: Dp,
  private val tabFraction: Float,
  private val drop: Dp,
  private val shoulderRadius: Dp,
) : Shape {
  override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
    val r = with(density) { cornerRadius.toPx() }
    val d = with(density) { drop.toPx() }
    val sr = with(density) { shoulderRadius.toPx() }
    val w = size.width
    val h = size.height
    val x0 = w * tabFraction
    val path = Path().apply {
      moveTo(0f, r)
      arcTo(Rect(0f, 0f, 2 * r, 2 * r), 180f, 90f, false)
      lineTo(x0 - d * 0.4f, 0f)
      cubicTo(x0 + d * 0.1f, 0f, x0 - d * 0.1f, d, x0 + d * 0.4f, d)
      lineTo(w - sr, d)
      arcTo(Rect(w - 2 * sr, d, w, d + 2 * sr), 270f, 90f, false)
      lineTo(w, h - r)
      arcTo(Rect(w - 2 * r, h - 2 * r, w, h), 0f, 90f, false)
      lineTo(r, h)
      arcTo(Rect(0f, h - 2 * r, 2 * r, h), 90f, 90f, false)
      close()
    }
    return Outline.Generic(path)
  }
}

private fun toneIcon(tone: DialogTone, title: String, confirmLabel: String): ImageVector = when (tone) {
  DialogTone.PERMANENT ->
    if (DialogMessageParser.deleteRe.containsMatchIn("$title $confirmLabel")) SolarIcons.Delete else SolarIcons.Warning
  DialogTone.WARNING -> SolarIcons.Warning
  DialogTone.ERROR -> SolarIcons.ErrorOutline
  DialogTone.SUCCESS -> SolarIcons.CheckCircle
  DialogTone.CONFIRM -> SolarIcons.HelpOutline
}

/**
 * Shared glass-notched dialog container matching `GlassAlertDialog`, used across confirmation
 * modals, Overview check/fix dialogs, Failed Uploads, Audit deletion, and Account password flows.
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
  maxWidth: Dp = 410.dp,
  containerTestTag: String? = null,
  onDismiss: () -> Unit,
  footerContent: @Composable ColumnScope.() -> Unit,
  bodyContent: @Composable ColumnScope.() -> Unit,
) {
  val palette = LocalSarimPalette.current
  val style = toneStyle(tone, palette)

  val enter = remember { Animatable(0f) }
  LaunchedEffect(Unit) { enter.animateTo(1f, spring(dampingRatio = 0.7f, stiffness = 420f)) }
  val glow by rememberInfiniteTransition().animateFloat(
    initialValue = 0.35f,
    targetValue = 0.9f,
    animationSpec = infiniteRepeatable(tween(1200), RepeatMode.Reverse),
  )

  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = dismissOnClickOutside),
  ) {
    SarimWindowEffects.Apply(dim = if (palette.isDark) 0.66f else 0.42f, blur = true)

    val maxHeight = windowHeightDp() * 0.9f
    val line = palette.textPrimary.copy(alpha = 0.14f)
    val card = palette.surface
    val halo = lerp(palette.surface, style.g1, 0.22f)
    val tabHeight = 56.dp

    Box(
      modifier = Modifier
        .widthIn(max = maxWidth)
        .fillMaxWidth(0.95f)
        .heightIn(max = maxHeight)
        .then(if (!containerTestTag.isNullOrBlank()) Modifier.testTag(containerTestTag) else Modifier)
        .graphicsLayer {
          alpha = enter.value.coerceIn(0f, 1f)
          val s = 0.9f + 0.1f * enter.value
          scaleX = s
          scaleY = s
          translationY = (1f - enter.value) * 40.dp.toPx()
        }
        .shadow(24.dp, RoundedCornerShape(42.dp))
        .clip(RoundedCornerShape(42.dp))
        .background(halo)
        .padding(7.dp),
    ) {
      // Accent pill behind the folder tab: tone label and close.
      Row(
        modifier = Modifier
          .align(Alignment.TopEnd)
          .fillMaxWidth(0.5f)
          .padding(top = 8.dp)
          .height(tabHeight)
          .clip(RoundedCornerShape(topEnd = 30.dp))
          .background(style.g1)
          .padding(start = 34.dp, end = 4.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = chipLabel.uppercase(),
          color = contrastInkOn(style.g1),
          fontSize = 11.sp,
          fontWeight = FontWeight.Bold,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f),
        )
        if (dismissOnClickOutside) {
          Box(
            modifier = Modifier.size(44.dp).clip(CircleShape).clickable(onClickLabel = "Close", onClick = onDismiss),
            contentAlignment = Alignment.Center,
          ) {
            Icon(SolarIcons.Close, contentDescription = "Close", tint = contrastInkOn(style.g1), modifier = Modifier.size(16.dp))
          }
        }
      }

      val shape = FolderTabShape(34.dp, 0.56f, tabHeight + 8.dp, 30.dp)
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .clip(shape)
          .background(card),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(0.52f).height(tabHeight + 8.dp).padding(start = 22.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
          Box(
            Modifier
              .size(28.dp)
              .shadow(10.dp, CircleShape, ambientColor = style.g1, spotColor = style.g1)
              .clip(CircleShape)
              .background(Brush.radialGradient(listOf(Color.White.copy(alpha = glow), style.g1, lerp(style.g1, Color.Black, 0.6f)))),
          )
          if (headerAccessory != null) {
            headerAccessory()
          } else {
            Text(
              text = headerCaption?.takeIf { it.isNotBlank() } ?: "Sarimul",
              color = palette.textPrimary,
              fontSize = 16.sp,
              fontWeight = FontWeight.Bold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }

        // Raised glass panel holding the icon, title and subtitle.
        val panel = RoundedCornerShape(24.dp)
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .clip(panel)
            .background(Brush.linearGradient(listOf(palette.surfaceElevated, lerp(palette.surfaceElevated, card, 0.6f))))
            .border(1.dp, line, panel)
            .padding(horizontal = 16.dp, vertical = 14.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
          Box(
            modifier = Modifier
              .size(48.dp)
              .clip(RoundedCornerShape(14.dp))
              .background(Brush.linearGradient(listOf(style.g1, style.g2))),
            contentAlignment = Alignment.Center,
          ) {
            Icon(icon, contentDescription = null, tint = contrastInkOn(lerp(style.g1, style.g2, 0.5f)), modifier = Modifier.size(26.dp))
          }
          Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
              text = title.trim(),
              color = palette.textPrimary,
              fontSize = 20.sp,
              lineHeight = 25.sp,
              fontWeight = FontWeight.Bold,
            )
            if (!subtitle.isNullOrBlank()) {
              Text(text = subtitle, color = palette.textMuted, fontSize = 13.sp, lineHeight = 18.sp)
            }
          }
        }

        Canvas(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 12.dp).height(1.dp)) {
          drawLine(
            line,
            Offset.Zero,
            Offset(size.width, 0f),
            strokeWidth = 1.5.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx())),
          )
        }

        Column(
          modifier = Modifier
            .weight(1f, fill = false)
            .verticalScroll(rememberScrollState())
            .padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 16.dp),
          verticalArrangement = Arrangement.spacedBy(14.dp),
          content = bodyContent,
        )

        Column(
          modifier = Modifier
            .fillMaxWidth()
            .background(palette.surfaceElevated)
            .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 16.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
          content = footerContent,
        )
      }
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
    hold = solid && tone == DialogTone.PERMANENT,
  )
}

/** Glass-styled alert dialog. */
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
  // Open feedback cue when a dialog appears.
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

  SarimGlassDialogShell(
    tone = tone,
    icon = glyph,
    title = request.title.trim(),
    headerCaption = if (request.requirePassword) "Account password required" else null,
    dismissOnClickOutside = !safeFirst,
    onDismiss = cancel,
    footerContent = {
      if (figure != null) {
        Column {
          Text(figure.key, color = faint, fontSize = 12.sp)
          Text(
            figure.value,
            color = palette.textPrimary,
            style = TabularNumberStyle.copy(fontSize = 24.sp, fontWeight = FontWeight.Bold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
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
            modifier = Modifier.weight(if (request.cancelLabel != null) 3f else 1f),
            testTag = "dialog_confirm_btn",
            hold = tone == DialogTone.PERMANENT,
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
      if (tone == DialogTone.PERMANENT && request.choices.isEmpty()) {
        Text(
          "Press and hold to confirm",
          color = palette.textMuted,
          fontSize = 12.sp,
          textAlign = TextAlign.Center,
          modifier = Modifier.fillMaxWidth(),
        )
      }
    },
  ) {
    if (hasBody) {
      parsed.blocks.forEach { block -> DialogBlockView(block, style, palette, faint, line) }

      if (request.choices.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          val scheme = androidx.compose.material3.MaterialTheme.colorScheme
          request.choices.forEach { choice ->
            Surface(
              modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 52.dp)
                .clip(RoundedCornerShape(20.dp))
                .clickable {
                  feedback(FeedbackKind.SELECT, FeedbackTone.PRIMARY)
                  request.onChoiceSelected(choice.id)
                  onDismiss()
                },
              shape = RoundedCornerShape(20.dp),
              color = scheme.surfaceContainerHigh,
            ) {
              Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
              ) {
                Column(modifier = Modifier.weight(1f)) {
                  Text(choice.label, color = palette.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                  if (!choice.subtitle.isNullOrBlank()) {
                    Text(choice.subtitle!!, color = faint, fontSize = 12.sp)
                  }
                }
                Icon(SolarIcons.ChevronRight, contentDescription = null, tint = faint, modifier = Modifier.size(18.dp))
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
          androidx.compose.material3.Checkbox(
            checked = boxChecked,
            onCheckedChange = { boxChecked = it },
            colors = androidx.compose.material3.CheckboxDefaults.colors(checkedColor = style.g1),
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
      lineHeight = 22.sp,
    )
    is DialogBlock.Subhead -> Text(block.text, color = palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    is DialogBlock.Points -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
      block.items.forEach { item ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          Text("•", color = style.g1, fontSize = 14.sp, fontWeight = FontWeight.Bold)
          Text(item, color = palette.textMuted, fontSize = 14.sp, lineHeight = 22.sp, modifier = Modifier.weight(1f))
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
          .clip(RoundedCornerShape(18.dp))
          .background(tint.copy(alpha = 0.12f))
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
    // Meta: horizontal columns separated by hairlines.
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
    // Facts: label left, tabular value right, hairline rows.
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

/** Dialog button: 48dp pill; ghost = secondary tonal pill, solid = tone gradient with ink text. */
@Composable
private fun DlgButton(
  text: String,
  solid: Boolean,
  style: DlgTone,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  testTag: String = "",
  hold: Boolean = false,
) {
  val scheme = androidx.compose.material3.MaterialTheme.colorScheme
  val scope = rememberCoroutineScope()
  val progress = remember { Animatable(0f) }
  val click by rememberUpdatedState(onClick)
  val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
  val (scale, corner) = rememberExpressivePress(source, restCorner = 24.dp, pressedCorner = 14.dp)
  val shape = RoundedCornerShape(corner)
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
            .shadow(6.dp, shape, ambientColor = style.g1.copy(alpha = 0.5f), spotColor = style.g1.copy(alpha = 0.5f))
            .clip(shape)
            .background(Brush.horizontalGradient(listOf(style.g1, style.g2)))
        } else {
          Modifier
            .clip(shape)
            .background(scheme.secondaryContainer)
        },
      )
      .then(
        if (hold) {
          Modifier
            .drawBehind { drawRect(Color.White.copy(alpha = 0.4f), size = Size(size.width * progress.value, size.height)) }
            .pointerInput(enabled) {
              if (enabled) {
                detectTapGestures(
                  onPress = {
                    // The timer, not the animation, confirms: animations can be switched off.
                    val timer = scope.launch {
                      delay(HOLD_MS)
                      click()
                    }
                    val fill = scope.launch { progress.animateTo(1f, tween(HOLD_MS.toInt(), easing = LinearEasing)) }
                    tryAwaitRelease()
                    timer.cancel()
                    fill.cancel()
                    scope.launch { progress.snapTo(0f) }
                  },
                )
              }
            }
            // Screen readers activate it directly.
            .semantics {
              role = Role.Button
              semanticsClick {
                if (enabled) click()
                enabled
              }
            }
        } else {
          Modifier.clickable(
            enabled = enabled,
            interactionSource = source,
            indication = androidx.compose.foundation.LocalIndication.current,
            onClick = onClick,
          )
        },
      ),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      if (hold) "Hold to ${text.replaceFirstChar { it.lowercase() }}" else text,
      color = if (solid) contrastInkOn(lerp(style.g1, style.g2, 0.5f)) else scheme.onSecondaryContainer,
      fontSize = 15.sp,
      fontWeight = FontWeight.Bold,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.padding(horizontal = 14.dp),
    )
  }
}
