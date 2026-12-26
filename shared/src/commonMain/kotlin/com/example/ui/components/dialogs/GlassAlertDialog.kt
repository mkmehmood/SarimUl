package com.example.ui.components.dialogs

import com.example.util.feedback.SarimFeedbackSpecs
import com.example.util.feedback.FeedbackTone
import com.example.util.feedback.FeedbackKind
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
import com.example.ui.theme.SarimShapes
import com.example.ui.theme.TabularNumberStyle
import com.example.ui.theme.contrastInkOn
import com.example.ui.theme.sarimHairline
import com.example.ui.theme.sarimShadowColor
import com.example.ui.theme.sarimTonalOverlay
import com.example.util.feedback.AppDialogRequest
import com.example.util.feedback.CalloutKind
import com.example.util.feedback.DialogBlock
import com.example.util.feedback.DialogFact
import com.example.util.feedback.DialogMessageParser
import com.example.util.feedback.DialogTone
import com.example.util.feedback.inferDialogTone
import com.example.ui.components.LocalSarimAppLocked
import com.example.ui.components.SarimTextField
import com.example.ui.components.SolarIcons
import com.example.ui.components.platform.LocalSarimFeedback
import com.example.ui.components.platform.SarimWindowEffects
import com.example.ui.components.platform.windowHeightDp
import com.example.ui.components.rememberExpressivePress
/** Overlay gradient pair (--g1 → --g2) for each tone, per theme. */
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

/**
 * Card outline: a 26dp rounded rectangle with a rounded notch cut out of the
 * top-right corner, where the tone chip sits.
 */
private class NotchedCardShape(
  private val cornerRadius: Dp,
  private val notchWidth: Dp,
  private val notchHeight: Dp,
  private val notchRadius: Dp,
) : Shape {
  override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
    val r = with(density) { cornerRadius.toPx() }
    val w = size.width
    val h = size.height
    val nw = with(density) { notchWidth.toPx() }.coerceAtMost(w - 2 * r)
    val nh = with(density) { notchHeight.toPx() }.coerceAtMost(h / 2f)
    // Soft corners around the tab: the left block's top-right corner (cr), the inner dip below the tab (nr)
    // and the card's own top-right corner (r2), each kept small enough to fit the notch.
    val nr = with(density) { notchRadius.toPx() }.coerceAtMost(minOf(nw / 2f, nh / 2f))
    val cr = nr
    val r2 = r.coerceAtMost(h / 2f - nh / 2f).coerceAtLeast(0f)
    val x0 = w - nw
    val path = Path().apply {
      moveTo(r, 0f)
      lineTo(x0 - cr, 0f)
      arcTo(Rect(x0 - 2 * cr, 0f, x0, 2 * cr), 270f, 90f, false)
      lineTo(x0, nh - nr)
      arcTo(Rect(x0, nh - 2 * nr, x0 + 2 * nr, nh), 180f, -90f, false)
      lineTo(w - r2, nh)
      arcTo(Rect(w - 2 * r2, nh, w, nh + 2 * r2), 270f, 90f, false)
      lineTo(w, h - r)
      arcTo(Rect(w - 2 * r, h - 2 * r, w, h), 0f, 90f, false)
      lineTo(r, h)
      arcTo(Rect(0f, h - 2 * r, 2 * r, h), 90f, 90f, false)
      lineTo(0f, r)
      arcTo(Rect(0f, 0f, 2 * r, 2 * r), 180f, 90f, false)
      close()
    }
    return Outline.Generic(path)
  }
}

private val headlineVerbs = listOf(
  "save", "delete", "update", "add", "remove", "edit", "confirm", "cancel", "discard", "clear", "reset", "restore",
  "approve", "reject", "send", "share", "export", "import", "merge", "close", "apply", "submit", "create", "record",
  "transfer", "pay", "distribute", "sell", "sync", "retry", "lock", "unlock", "undo", "check", "fix", "print", "download",
  "upload", "forget", "unlink", "link", "empty", "repair", "deduplicate", "reverse", "erase", "decrypt", "mark", "select",
)

/** Past-tense / outcome words that make a title a result ("Backup Saved" -> Save, "Sync Complete" -> Done). */
private val headlineResults = mapOf(
  "saved" to "Save", "deleted" to "Delete", "updated" to "Update", "added" to "Add", "removed" to "Remove",
  "sent" to "Send", "shared" to "Share", "exported" to "Export", "imported" to "Import", "restored" to "Restore",
  "created" to "Create", "merged" to "Merge", "reversed" to "Reverse", "cleared" to "Clear",
  "complete" to "Done", "completed" to "Done", "done" to "Done",
)

private fun markerRegex(markers: List<String>) =
  Regex(markers.joinToString("|", prefix = "\\b(?:", postfix = ")\\b") { Regex.escape(it) }, RegexOption.IGNORE_CASE)

private val headlineErrorRe = markerRegex(
  listOf(
    "invalid", "failed", "failure", "error", "cannot", "can't", "unable", "weak", "missing", "insufficient",
    "something went wrong", "exceeds", "too large", "not enough",
  ),
)
private val headlineWarningRe = markerRegex(
  listOf(
    "required", "already", "offline", "no internet", "not found", "not allowed", "not available", "blocked",
    "limit reached", "duplicate", "circular", "incomplete", "negative", "no formula", "nothing to", "reserved",
    "locked", "no outstanding",
  ),
)

private fun String.capitalised() = replaceFirstChar { it.uppercase() }

/**
 * One-word dialog headline, from the first rule that applies:
 * error dialogs -> "Error"; blocked / missing-input dialogs -> "Warning"; sign-out -> "Logout";
 * a result title ("Backup Saved") -> its action ("Save"); a title that starts with an action ("Save Transaction?") -> that action;
 * the confirm button's label ([hint]) when it is an action; then, for [alert] dialogs, the dialog's tone
 * ("Warning", "Done", "Confirm"), otherwise the title's first word.
 */
fun dialogHeadline(title: String, tone: DialogTone, hint: String? = null, alert: Boolean = true): String {
  val words = title.lowercase().split(Regex("[^a-z']+")).filter { it.isNotEmpty() }
  fun verbOf(w: String): String? = headlineVerbs.firstOrNull { w == it || w == it + "d" || w == it + "ed" || w == it + "s" }
  if (tone == DialogTone.ERROR || headlineErrorRe.containsMatchIn(title)) return "Error"
  if (headlineWarningRe.containsMatchIn(title)) return "Warning"
  if (title.contains("sign out", true) || title.contains("log out", true) || title.contains("logout", true)) return "Logout"
  words.lastOrNull()?.let { headlineResults[it] }?.let { return it }
  words.firstOrNull()?.let { verbOf(it) }?.let { return it.capitalised() }
  hint?.lowercase()?.split(Regex("[^a-z]+"))?.firstOrNull { it.isNotEmpty() }?.let { w -> verbOf(w)?.let { return it.capitalised() } }
  if (!alert) return title.trim().split(Regex("[^A-Za-z0-9']+")).firstOrNull { it.isNotEmpty() } ?: title.trim()
  return when (tone) {
    DialogTone.WARNING -> "Warning"
    DialogTone.PERMANENT -> if (DialogMessageParser.deleteRe.containsMatchIn(title)) "Delete" else "Warning"
    DialogTone.SUCCESS -> "Done"
    DialogTone.ERROR -> "Error"
    DialogTone.CONFIRM -> "Confirm"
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
  /** Explicit one-word header; overrides the word derived from [title]. */
  headline: String? = null,
  /** Hint for deriving the header, normally the confirm button's label. */
  headlineHint: String? = null,
  /** Confirmation / alert dialogs fall back to their tone word; other dialogs to the title's first word. */
  alert: Boolean = false,
  /** Show [title] as written (e.g. a store name), without shortening it. */
  keepTitle: Boolean = false,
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
  val density = LocalDensity.current
  var chipSize by remember(density) {
    mutableStateOf(with(density) { Size(112.dp.toPx(), 40.dp.toPx()) })
  }

  val enter = remember { Animatable(0f) }
  LaunchedEffect(Unit) { enter.animateTo(1f, tween(180)) }

  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = dismissOnClickOutside),
  ) {
    SarimWindowEffects.Apply(dim = if (palette.isDark) 0.66f else 0.42f, blur = true)

    val maxHeight = windowHeightDp() * 0.88f
    val chipWidthDp = with(density) { chipSize.width.toDp() }
    val chipHeightDp = with(density) { chipSize.height.toDp() }
    val shape = NotchedCardShape(30.dp, chipWidthDp + 12.dp, chipHeightDp + 12.dp, 18.dp)
    val dark = palette.isDark
    val displayTitle = when {
      !headline.isNullOrBlank() -> headline
      keepTitle -> title.trim().trimEnd('?', '!', '.', ':', ' ')
      else -> dialogHeadline(title, tone, headlineHint, alert)
    }
    val line = sarimHairline(0.12f)

    Box(
      modifier = Modifier
        .widthIn(max = maxWidth)
        .fillMaxWidth(0.94f)
        .heightIn(max = maxHeight)
        .then(if (!containerTestTag.isNullOrBlank()) Modifier.testTag(containerTestTag) else Modifier)
        .graphicsLayer {
          alpha = enter.value
          val s = 0.96f + 0.04f * enter.value
          scaleX = s
          scaleY = s
        },
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .shadow(28.dp, shape, clip = false, ambientColor = sarimShadowColor(0.5f), spotColor = sarimShadowColor(0.5f))
          .clip(shape)
          .background(Brush.verticalGradient(listOf(palette.dialogGradientTop, palette.dialogGradientBottom)))
          .drawBehind {
            // Tone-coloured glow in the top-left corner, fading into the dark card.
            drawRect(
              brush = Brush.radialGradient(
                colors = listOf(style.g1.copy(alpha = if (dark) 0.30f else 0.14f), Color.Transparent),
                center = Offset(size.width * 0.08f, size.height * 0.10f),
                radius = size.width * 0.85f,
              ),
            )
          }
          .border(1.dp, line, shape),
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(start = 18.dp, top = 20.dp, end = chipWidthDp + 14.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Box(
            modifier = Modifier
              .size(50.dp)
              .clip(SarimShapes.IconTile)
              .background(Brush.linearGradient(listOf(style.g1, style.g2))),
            contentAlignment = Alignment.Center,
          ) {
            Icon(icon, contentDescription = null, tint = contrastInkOn(lerp(style.g1, style.g2, 0.5f)), modifier = Modifier.size(28.dp))
          }
          // One-word headline beside the tile: no sentence, no trailing sign, no badge.
          Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
              text = displayTitle,
              color = palette.textPrimary,
              fontSize = 21.sp,
              lineHeight = 26.sp,
              fontWeight = FontWeight.SemiBold,
              maxLines = 3,
              overflow = TextOverflow.Ellipsis,
            )
            if (!headerCaption.isNullOrBlank()) {
              Text(text = headerCaption, color = palette.textMuted, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
          }
          if (headerAccessory != null) {
            headerAccessory()
          }
        }

        if (!subtitle.isNullOrBlank()) {
          Text(
            text = subtitle,
            color = palette.textMuted.copy(alpha = 0.85f),
            fontSize = 12.5.sp,
            lineHeight = 18.sp,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp),
          )
        }

        Column(
          modifier = Modifier
            .weight(1f, fill = false)
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 22.dp),
          verticalArrangement = Arrangement.spacedBy(16.dp),
          content = bodyContent,
        )

        Column(
          modifier = Modifier
            .fillMaxWidth()
            .background(sarimTonalOverlay(darkAlpha = 0.085f, lightAlpha = 0.055f))
            .padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 20.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
          content = footerContent,
        )
      }

      // Tone chip, sitting in the notch of the card's top-right corner.
      Row(
        modifier = Modifier
          .align(Alignment.TopEnd)
          .onSizeChanged { chipSize = Size(it.width.toFloat(), it.height.toFloat()) }
          .height(38.dp)
          .clip(CircleShape)
          .background(palette.dialogChipBackground)
          .padding(start = 12.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Icon(icon, contentDescription = null, tint = style.g2, modifier = Modifier.size(16.dp))
        Text(
          text = chipLabel.uppercase(),
          color = palette.textPrimary,
          fontSize = 12.sp,
          fontWeight = FontWeight.Bold,
          letterSpacing = 0.96.sp,
          maxLines = 1,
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
    headlineHint = request.confirmLabel,
    alert = true,
    // The sentence is dropped from the header; keep it as a small line only when the dialog has no other text.
    subtitle = request.title.trim().takeIf { !hasBody && figure == null && !it.equals(dialogHeadline(it, tone, request.confirmLabel), true) },
    headerCaption = if (request.requirePassword) "Account password required" else null,
    dismissOnClickOutside = !safeFirst,
    onDismiss = cancel,
    footerContent = {
      val figureBlock: @Composable (Modifier) -> Unit = { m ->
        if (figure != null) {
          Column(modifier = m) {
            Text(figure.key, color = faint, fontSize = 12.sp)
            Text(
              figure.value,
              color = palette.textPrimary,
              style = TabularNumberStyle.copy(fontSize = 25.sp, fontWeight = FontWeight.SemiBold),
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
      }
      val confirmButton: @Composable (Modifier) -> Unit = { m ->
        if (request.choices.isEmpty()) {
          DlgButton(
            text = request.checkbox?.takeIf { boxChecked }?.confirmLabelWhenChecked ?: request.confirmLabel,
            solid = true,
            style = style,
            modifier = m,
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
      if (figure != null && request.cancelLabel == null && request.choices.isEmpty()) {
        // Figure on the left, one glowing pill on the right.
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
          figureBlock(Modifier.weight(1f))
          confirmButton(Modifier.widthIn(min = 150.dp))
        }
      } else {
        figureBlock(Modifier)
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
          confirmButton(Modifier.weight(if (request.cancelLabel != null) 3f else 1f))
        }
      }
    },
  ) {
    if (hasBody) {
      parsed.blocks.forEach { block -> DialogBlockView(block, style, palette, faint, line) }

      if (request.choices.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          request.choices.forEach { choice ->
            Surface(
              modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 52.dp)
                .clip(SarimShapes.Panel)
                .clickable {
                  feedback(FeedbackKind.SELECT, FeedbackTone.PRIMARY)
                  request.onChoiceSelected(choice.id)
                  onDismiss()
                },
              shape = SarimShapes.Panel,
              color = palette.dialogChipBackground,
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
            .clip(SarimShapes.Medium)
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
          .clip(SarimShapes.dynamic(18.dp))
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

/** Dialog button: 52dp pill; ghost = dark tonal pill, solid = bright tone gradient with a soft glow and ink text. */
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
  val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
  val (scale, corner) = rememberExpressivePress(source, restCorner = 26.dp, pressedCorner = 16.dp)
  val shape = SarimShapes.dynamic(corner)
  val bright1 = lerp(style.g1, palette.highlight, 0.22f)
  val bright2 = lerp(style.g2, palette.highlight, 0.12f)
  Box(
    modifier = modifier
      .height(52.dp)
      .graphicsLayer {
        scaleX = scale
        scaleY = scale
        alpha = if (enabled) 1f else 0.55f
      }
      .testTag(testTag)
      .then(
        if (solid) {
          Modifier
            .shadow(14.dp, shape, ambientColor = style.g1.copy(alpha = 0.65f), spotColor = style.g1.copy(alpha = 0.65f))
            .clip(shape)
            .background(Brush.horizontalGradient(listOf(bright1, bright2)))
        } else {
          Modifier
            .clip(shape)
            .background(palette.dialogGhostButtonBg)
        },
      )
      .clickable(
        enabled = enabled,
        interactionSource = source,
        indication = androidx.compose.foundation.LocalIndication.current,
        onClick = onClick,
      ),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text,
      color = if (solid) contrastInkOn(lerp(bright1, bright2, 0.5f)) else palette.dialogGhostButtonFg,
      fontSize = 15.sp,
      fontWeight = FontWeight.Bold,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.padding(horizontal = 18.dp),
    )
  }
}
