package com.example.ui.components

import com.example.util.FeedbackKind
import com.example.util.FeedbackTone
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.*
import com.example.util.SarimFormat

/**
 * True while the fingerprint lock covers the app. Sheets, dialogs, pickers and the camera are separate windows that
 * sit above the lock screen, so each of them stops drawing while this is set (their state is kept and they come
 * back after unlocking).
 */
val LocalSarimAppLocked = staticCompositionLocalOf { false }

@Composable
fun ShimmerHeading(
  text: String,
  modifier: Modifier = Modifier,
  fontSizeSp: Int = 26,
  tint: Color? = null,
) {
  val palette = LocalSarimPalette.current
  val baseColor = tint ?: palette.green
  val infiniteTransition = rememberInfiniteTransition(label = "shimmer")
  val shift by infiniteTransition.animateFloat(
    initialValue = -200f,
    targetValue = 600f,
    animationSpec = infiniteRepeatable(
      animation = tween(durationMillis = 2800, easing = LinearEasing),
      repeatMode = RepeatMode.Restart,
    ),
    label = "shimmer_shift",
  )
  val brush = Brush.linearGradient(
    colors = listOf(baseColor, palette.textPrimary, palette.cyan, baseColor),
    start = Offset(shift, 0f),
    end = Offset(shift + 220f, 40f),
  )
  Text(
    text = text,
    modifier = modifier,
    style = TextStyle(
      fontFamily = FrauncesFontFamily,
      fontWeight = FontWeight.Bold,
      fontSize = fontSizeSp.sp,
      brush = brush,
    ),
    maxLines = 1,
    overflow = TextOverflow.Ellipsis,
  )
}

@Composable
fun sarimTonalSurface(base: Color, accent: Color?, tintAmount: Float = 0.08f): Color =
  if (accent != null) lerp(base, accent, tintAmount) else base

/**
 * Atelier squircle icon badge: tinted rounded square with a crisp hairline border matching
 * the Zakat Calculator bento tiles and section headings.
 */
@Composable
fun SarimTonalIconBadge(
  icon: ImageVector,
  accent: Color,
  modifier: Modifier = Modifier,
  size: Dp = 32.dp,
  iconSize: Dp = 17.dp,
  cornerRadius: Dp = 10.dp,
  tint: Color? = null,
  contentDescription: String? = null,
) {
  val scheme = MaterialTheme.colorScheme
  val bg = accent.copy(alpha = 0.14f)
  val resolvedTint = tint ?: accent.readableOn(bg.compositeOver(scheme.surface))
  Surface(
    modifier = modifier.size(size),
    shape = RoundedCornerShape(cornerRadius),
    color = bg,
    border = BorderStroke(1.dp, accent.copy(alpha = 0.28f)),
  ) {
    Box(contentAlignment = Alignment.Center) {
      Icon(
        imageVector = icon,
        contentDescription = contentDescription,
        tint = resolvedTint,
        modifier = Modifier.size(iconSize),
      )
    }
  }
}

/**
 * Atelier 48.dp-minimum tonal action icon button matching Material 3 touch targets.
 */
@Composable
fun SarimTonalIconButton(
  icon: ImageVector,
  contentDescription: String,
  accent: Color,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  testTag: String? = null,
) {
  val scheme = MaterialTheme.colorScheme
  val bg = accent.copy(alpha = 0.10f)
  val fg = accent.readableOn(bg.compositeOver(scheme.surface))
  Surface(
    modifier = modifier
      .size(48.dp)
      .clip(RoundedCornerShape(14.dp))
      .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
      .clickable(onClick = onClick),
    shape = RoundedCornerShape(14.dp),
    color = bg,
    border = BorderStroke(1.dp, accent.copy(alpha = 0.24f)),
  ) {
    Box(contentAlignment = Alignment.Center) {
      Icon(
        imageVector = icon,
        contentDescription = contentDescription,
        tint = fg,
        modifier = Modifier.size(20.dp),
      )
    }
  }
}

/**
 * Atelier card/section header pairing an optional squircle icon badge, Fraunces editorial title,
 * optional subtitle or monospace badge pill, and optional trailing controls.
 */
@Composable
fun SarimSectionHeader(
  title: String,
  icon: ImageVector? = null,
  accent: Color? = null,
  subtitle: String? = null,
  badge: String? = null,
  uppercase: Boolean = false,
  shimmer: Boolean = false,
  modifier: Modifier = Modifier,
  trailing: (@Composable RowScope.() -> Unit)? = null,
) {
  val palette = LocalSarimPalette.current
  val resolvedAccent = accent ?: palette.green
  Row(
    modifier = modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    if (icon != null) {
      SarimTonalIconBadge(
        icon = icon,
        accent = resolvedAccent,
        size = 32.dp,
        iconSize = 17.dp,
        cornerRadius = 10.dp,
      )
    }
    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        if (shimmer) {
          ShimmerHeading(title, fontSizeSp = 21)
        } else {
          Text(
            text = if (uppercase) title.uppercase() else title,
            color = if (uppercase) palette.textMuted else palette.textPrimary,
            fontFamily = if (uppercase) IbmPlexMonoFontFamily else FrauncesFontFamily,
            fontSize = if (uppercase) 11.sp else 17.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = if (uppercase) 0.8.sp else 0.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
          )
        }
        if (!badge.isNullOrBlank()) {
          SarimChip(badge, resolvedAccent)
        }
      }
      if (!subtitle.isNullOrBlank()) {
        Text(
          text = subtitle,
          color = palette.textMuted,
          fontSize = 11.5.sp,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
    if (trailing != null) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        content = trailing,
      )
    }
  }
}

object SarimLayout {
  val ScreenHorizontal = 10.dp
  val ScreenVertical = 10.dp
  val ScreenPadding = PaddingValues(horizontal = ScreenHorizontal, vertical = ScreenVertical)
  /** The one gap between consecutive cards, sections and history groups, on every screen. */
  val CardGap = 12.dp
  val SectionGap = CardGap
  val CardCorner = 22.dp
  val CardHorizontalPadding = 14.dp
}

/** Height of the translucent top bar that content scrolls underneath; 0.dp when the bar is not an overlay. */
val LocalTopBarInset = androidx.compose.runtime.compositionLocalOf { 0.dp }

/** Tab list padding: same as [SarimLayout.ScreenPadding] plus room for the overlay top bar, so rows start below it and scroll beneath it. */
@androidx.compose.runtime.Composable
fun sarimTabContentPadding(): PaddingValues = PaddingValues(
  start = SarimLayout.ScreenHorizontal,
  end = SarimLayout.ScreenHorizontal,
  top = SarimLayout.ScreenVertical + LocalTopBarInset.current,
  bottom = SarimLayout.ScreenVertical,
)

@Composable
fun SarimCard(
  modifier: Modifier = Modifier,
  borderColor: Color? = null,
  containerColor: Color? = null,
  tonalAccent: Color? = null,
  contentPadding: Dp = 14.dp,
  /** Optional profile photo (data URL, URI or photo key) drawn behind the content under a readability scrim. */
  backdropPhotoUri: String = "",
  /** Tap on the backdrop photo (e.g. open the full-screen viewer). Only active while a photo is shown. */
  onBackdropClick: (() -> Unit)? = null,
  content: @Composable ColumnScope.() -> Unit,
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val resolvedColor = containerColor ?: sarimTonalSurface(scheme.surfaceContainer, tonalAccent, 0.08f)
  val resolvedBorder = when {
    borderColor != null -> BorderStroke(1.2.dp, borderColor)
    tonalAccent != null -> BorderStroke(1.dp, tonalAccent.copy(alpha = 0.36f))
    else -> BorderStroke(1.dp, palette.border.copy(alpha = 0.45f))
  }
  val renderer = LocalSarimPhotoRenderer.current
  val photoModel = if (backdropPhotoUri.isNotBlank() && renderer != null) renderer.rememberModel(backdropPhotoUri, 1024) else null
  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = RoundedCornerShape(SarimLayout.CardCorner),
    color = resolvedColor,
    border = resolvedBorder,
    tonalElevation = 0.dp,
  ) {
    if (photoModel == null) {
      Column(
        modifier = Modifier.padding(horizontal = contentPadding, vertical = contentPadding),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
      )
    } else {
      Box {
        // The photo and its scrim size themselves to the content column, so the card keeps its normal height.
        Box(
          modifier = Modifier
            .matchParentSize()
            .then(if (onBackdropClick != null) Modifier.clickable(onClickLabel = "View photo") { onBackdropClick() } else Modifier),
        ) {
          renderer?.Image(
            model = photoModel,
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
          )
          Box(
            modifier = Modifier
              .fillMaxSize()
              .background(
                Brush.verticalGradient(
                  listOf(
                    resolvedColor.copy(alpha = 0.30f),
                    resolvedColor.copy(alpha = 0.62f),
                  ),
                ),
              ),
          )
        }
        Column(
          modifier = Modifier.padding(horizontal = contentPadding, vertical = contentPadding),
          verticalArrangement = Arrangement.spacedBy(10.dp),
          content = content,
        )
      }
    }
  }
}

/** Spring-driven press feedback: the control squishes slightly and its corners tighten. */
@Composable
fun rememberExpressivePress(
  source: MutableInteractionSource,
  restCorner: Dp,
  pressedCorner: Dp,
  pressedScale: Float = 0.965f,
): Pair<Float, Dp> {
  val pressed by source.collectIsPressedAsState()
  val scale by animateFloatAsState(
    targetValue = if (pressed) pressedScale else 1f,
    animationSpec = spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow),
    label = "pressScale",
  )
  val corner by animateDpAsState(
    targetValue = if (pressed) pressedCorner else restCorner,
    animationSpec = spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMediumLow),
    label = "pressCorner",
  )
  return scale to corner
}

/**
 * The app's segmented toggle: one soft pill per option, the selected one tinted with its accent.
 * Text only. [subLabelOf] adds a small second line, [enabledOf] greys out options that cannot be picked.
 */
@Composable
fun <T> SarimToggleGroup(
  options: List<T>,
  selected: T,
  labelOf: (T) -> String,
  onSelect: (T) -> Unit,
  modifier: Modifier = Modifier,
  colorOf: ((T) -> Color)? = null,
  subLabelOf: ((T) -> String?)? = null,
  enabledOf: ((T) -> Boolean)? = null,
  testTagOf: ((T) -> String)? = null,
  testTagPrefix: String = "toggle",
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val hasSubLabels = subLabelOf != null
  val feedback = LocalSarimFeedback.current
  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = RoundedCornerShape(24.dp),
    color = scheme.surfaceContainerLow,
    border = BorderStroke(1.dp, palette.border.copy(alpha = 0.45f)),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(4.dp),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      options.forEach { opt ->
        val isSelected = opt == selected
        val enabled = enabledOf?.invoke(opt) ?: true
        val accent = colorOf?.invoke(opt) ?: palette.green
        val sub = subLabelOf?.invoke(opt)
        val source = remember { MutableInteractionSource() }
        val (scale, corner) = rememberExpressivePress(source, restCorner = 20.dp, pressedCorner = 12.dp)
        val pillShape = RoundedCornerShape(corner)
        val pillColor = if (isSelected) lerp(scheme.surfaceContainerHigh, accent, 0.18f) else Color.Transparent
        val contentColor = if (isSelected) accent.readableOn(pillColor) else palette.textMuted
        Surface(
          modifier = Modifier
            .weight(1f)
            .defaultMinSize(minHeight = if (hasSubLabels) 60.dp else 48.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale; alpha = if (enabled) 1f else 0.4f }
            .clip(pillShape)
            .testTag(testTagOf?.invoke(opt) ?: "${testTagPrefix}_${labelOf(opt).lowercase().replace(" ", "_")}")
            .clickable(interactionSource = source, indication = LocalIndication.current, enabled = enabled) {
              if (!isSelected) feedback(FeedbackKind.SELECT, FeedbackTone.PRIMARY)
              onSelect(opt)
            },
          shape = pillShape,
          color = pillColor,
          border = if (isSelected) BorderStroke(1.dp, accent.copy(alpha = 0.42f)) else null,
        ) {
          Box(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
          ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
              Text(
                text = labelOf(opt),
                color = contentColor,
                fontSize = 12.sp,
                lineHeight = 15.sp,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                maxLines = if (hasSubLabels) 2 else 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
              )
              if (!sub.isNullOrBlank()) {
                Text(
                  text = sub,
                  color = if (isSelected) contentColor.copy(alpha = 0.85f) else palette.textMuted,
                  fontSize = 10.5.sp,
                  maxLines = 1,
                  textAlign = TextAlign.Center,
                )
              }
            }
          }
        }
      }
    }
  }
}

@Composable
fun SarimFieldLabel(text: String, modifier: Modifier = Modifier) {
  val palette = LocalSarimPalette.current
  Text(
    text = text.uppercase(),
    color = palette.textMuted,
    fontSize = 10.5.sp,
    fontWeight = FontWeight.SemiBold,
    letterSpacing = 0.9.sp,
    modifier = modifier,
  )
}

/**
 * One size for every input control (text, number, date, dropdown, search).
 * The calendar/date field is the reference; all other fields use these same values.
 */
/** Displays 150399 as 1,50,399 (and 150399.5 as 1,50,399.5); the underlying text is untouched. */
object SouthAsianDigitsTransformation : VisualTransformation {
  override fun filter(text: AnnotatedString): TransformedText {
    val raw = text.text
    val dot = raw.indexOf('.').let { if (it < 0) raw.length else it }
    val intPart = raw.substring(0, dot)
    if (intPart.length <= 3 || !intPart.all { it.isDigit() }) {
      return TransformedText(text, OffsetMapping.Identity)
    }
    val last3 = intPart.takeLast(3)
    val rest = intPart.dropLast(3)
    val groupedRest = rest.reversed().chunked(2).joinToString(",").reversed()
    val groupedInt = "$groupedRest,$last3"
    val out = groupedInt + raw.substring(dot)
    // commas inserted before original index i (for i in 0..intPart.length)
    fun commasBefore(i: Int): Int {
      if (i >= intPart.length) return groupedInt.count { it == ',' }
      var n = 0
      var pos = intPart.length - 3
      // separators sit after (len-3), (len-5), (len-7), ... digits from the left
      while (pos > 0) { if (i >= pos) n++; pos -= 2 }
      return n
    }
    val mapping = object : OffsetMapping {
      override fun originalToTransformed(offset: Int): Int =
        if (offset <= intPart.length) offset + commasBefore(offset) else offset + groupedInt.length - intPart.length
      override fun transformedToOriginal(offset: Int): Int {
        if (offset > groupedInt.length) return (offset - (groupedInt.length - intPart.length)).coerceAtMost(raw.length)
        var seen = 0
        for (k in 0 until offset) if (groupedInt[k] != ',') seen++
        return seen
      }
    }
    return TransformedText(AnnotatedString(out), mapping)
  }
}

object SarimFieldDefaults {
  val MinHeight = 48.dp
  val HorizontalPadding = 14.dp
  val TrailingPadding = 8.dp
  val CornerRadius = 16.dp
  val Shape = RoundedCornerShape(CornerRadius)
  val BorderWidth = 1.dp
  val TextSize = 14.sp
}

@Composable
fun SarimTextField(
  value: String,
  onValueChange: (String) -> Unit,
  label: String,
  modifier: Modifier = Modifier,
  placeholder: String = "",
  prefixText: String? = null,
  suffixText: String? = null,
  readOnly: Boolean = false,
  dashedReadOnly: Boolean = false,
  keyboardType: KeyboardType = KeyboardType.Text,
  isPassword: Boolean = false,
  passwordVisible: Boolean = false,
  leadingIcon: ImageVector? = null,
  trailingContent: (@Composable () -> Unit)? = null,
  maxLength: Int = 200,
  testTag: String = "field",
  textFieldModifier: Modifier = Modifier,
  onClickIfReadOnly: (() -> Unit)? = null,
  /** Shows digits in Pakistani grouping (1,50,399) while the stored text stays plain digits. */
  groupDigits: Boolean = false,
) {
  val palette = LocalSarimPalette.current
  val interaction = remember { MutableInteractionSource() }
  val focused by interaction.collectIsFocusedAsState()
  val clickable = readOnly && onClickIfReadOnly != null
  Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    if (label.isNotBlank()) SarimFieldLabel(label)
    val borderColor = when {
      focused -> palette.green
      dashedReadOnly -> palette.cyan.copy(alpha = 0.45f)
      else -> palette.border
    }
    val isNumeric = keyboardType == KeyboardType.Decimal || keyboardType == KeyboardType.Number || keyboardType == KeyboardType.Phone
    BasicTextField(
      value = value,
      onValueChange = { if (it.length <= maxLength) onValueChange(it) },
      modifier = textFieldModifier
        .fillMaxWidth()
        .testTag(testTag)
        .let { m -> if (clickable) m.clickable { onClickIfReadOnly?.invoke() } else m },
      enabled = !clickable,
      readOnly = readOnly,
      singleLine = true,
      interactionSource = interaction,
      cursorBrush = SolidColor(palette.green),
      visualTransformation = when {
        isPassword && !passwordVisible -> PasswordVisualTransformation()
        groupDigits -> SouthAsianDigitsTransformation
        else -> VisualTransformation.None
      },
      keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
      keyboardActions = KeyboardActions.Default,
      textStyle = TextStyle(
        fontFamily = if (isNumeric) IbmPlexMonoFontFamily else PlusJakartaFontFamily,
        fontFeatureSettings = "tnum",
        fontSize = SarimFieldDefaults.TextSize,
        fontWeight = FontWeight.SemiBold,
        color = palette.textPrimary,
      ),
      decorationBox = { inner ->
        val scheme = MaterialTheme.colorScheme
        val border = when {
          focused -> BorderStroke(1.5.dp, palette.green)
          dashedReadOnly -> BorderStroke(1.dp, palette.cyan.copy(alpha = 0.45f))
          else -> BorderStroke(1.dp, palette.border.copy(alpha = 0.45f))
        }
        Surface(
          shape = SarimFieldDefaults.Shape,
          color = if (focused) scheme.surfaceContainerHighest else scheme.surfaceContainerLow,
          border = border,
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .defaultMinSize(minHeight = SarimFieldDefaults.MinHeight)
              .padding(
                start = SarimFieldDefaults.HorizontalPadding,
                end = if (trailingContent != null) SarimFieldDefaults.TrailingPadding else SarimFieldDefaults.HorizontalPadding,
              ),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            if (leadingIcon != null) {
              Icon(leadingIcon, contentDescription = null, tint = palette.textMuted, modifier = Modifier.size(18.dp))
              Spacer(Modifier.width(8.dp))
            }
            if (prefixText != null) {
              Text("$prefixText ", color = palette.textMuted, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            }
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
              if (value.isEmpty() && placeholder.isNotBlank()) {
                Text(placeholder, color = palette.textMuted, fontSize = SarimFieldDefaults.TextSize, maxLines = 1, overflow = TextOverflow.Ellipsis)
              }
              inner()
            }
            if (suffixText != null) {
              Text(" $suffixText", color = palette.textMuted, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            }
            trailingContent?.invoke()
          }
        }
      },
    )
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SarimSearchFieldWithDropdown(
  value: String,
  onValueChange: (String) -> Unit,
  label: String,
  placeholder: String,
  suggestions: List<String>,
  onSuggestionSelected: (String) -> Unit,
  modifier: Modifier = Modifier,
  leadingIcon: ImageVector? = null,
  testTag: String = "search_dropdown",
) {
  val palette = LocalSarimPalette.current
  val focusManager = LocalFocusManager.current
  var showDropdown by remember { mutableStateOf(false) }
  var filterActive by remember { mutableStateOf(false) }

  val displayedSuggestions = remember(value, suggestions, filterActive) {
    val distinct = suggestions.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    if (!filterActive || value.isBlank()) {
      distinct.take(8)
    } else {
      val q = value.trim()
      val matches = distinct.filter { it.contains(q, ignoreCase = true) }
      (if (matches.isNotEmpty()) matches else distinct).take(8)
    }
  }
  val isMenuVisible = showDropdown && displayedSuggestions.isNotEmpty()

  Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    if (label.isNotBlank()) SarimFieldLabel(label)
    ExposedDropdownMenuBox(
      expanded = isMenuVisible,
      onExpandedChange = { open ->
        filterActive = false
        showDropdown = open
      },
      modifier = Modifier.fillMaxWidth(),
    ) {
      SarimTextField(
        value = value,
        onValueChange = {
          onValueChange(it)
          filterActive = true
          showDropdown = true
        },
        label = "",
        placeholder = placeholder,
        leadingIcon = leadingIcon,
        textFieldModifier = Modifier
          .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable, enabled = true)
          .onFocusChanged { focusState ->
            if (!focusState.isFocused && !showDropdown) {
              filterActive = false
            }
          },
        testTag = testTag,
      )

      ExposedDropdownMenu(
        expanded = isMenuVisible,
        onDismissRequest = {
          showDropdown = false
          filterActive = false
        },
        shape = SarimMenuDefaults.ContainerShape,
        containerColor = palette.surfaceElevated,
        shadowElevation = 12.dp,
        border = BorderStroke(1.dp, palette.textPrimary.copy(alpha = 0.12f)),
        modifier = Modifier
          .exposedDropdownSize(matchAnchorWidth = true)
          .heightIn(max = 280.dp),
      ) {
        SarimMenuGroup {
          displayedSuggestions.forEachIndexed { idx, item ->
            SarimMenuItem(
              title = item,
              index = idx,
              count = displayedSuggestions.size,
              selected = item.equals(value.trim(), ignoreCase = true),
              testTag = "${testTag}_option_$idx",
              onClick = {
                onSuggestionSelected(item)
                filterActive = false
                showDropdown = false
                focusManager.clearFocus()
              },
            )
          }
        }
      }
    }
  }
}

data class SarimDropdownOption(
  val id: String,
  val label: String,
  val filterText: String = label,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SarimIdSearchFieldWithDropdown(
  value: String,
  selectedId: String?,
  onValueChange: (String) -> Unit,
  label: String,
  placeholder: String,
  options: List<SarimDropdownOption>,
  onOptionSelected: (SarimDropdownOption) -> Unit,
  modifier: Modifier = Modifier,
  leadingIcon: ImageVector? = null,
  /** Optional control inside the field's trailing edge (e.g. an "add new" shortcut). */
  trailingContent: (@Composable () -> Unit)? = null,
  testTag: String = "search_dropdown",
) {
  val palette = LocalSarimPalette.current
  val focusManager = LocalFocusManager.current
  var showDropdown by remember { mutableStateOf(false) }
  var filterActive by remember { mutableStateOf(false) }

  val displayedOptions = remember(value, options, filterActive) {
    val distinct = options
      .filter { it.id.isNotBlank() && it.label.isNotBlank() }
      .distinctBy { it.id }
    if (!filterActive || value.isBlank()) {
      distinct.take(8)
    } else {
      val q = value.trim()
      val matches = distinct.filter {
        it.label.contains(q, ignoreCase = true) || it.filterText.contains(q, ignoreCase = true)
      }
      (if (matches.isNotEmpty()) matches else distinct).take(8)
    }
  }
  val isMenuVisible = showDropdown && displayedOptions.isNotEmpty()

  Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    if (label.isNotBlank()) SarimFieldLabel(label)
    ExposedDropdownMenuBox(
      expanded = isMenuVisible,
      onExpandedChange = { open ->
        filterActive = false
        showDropdown = open
      },
      modifier = Modifier.fillMaxWidth(),
    ) {
      SarimTextField(
        value = value,
        onValueChange = {
          onValueChange(it)
          filterActive = true
          showDropdown = true
        },
        label = "",
        placeholder = placeholder,
        leadingIcon = leadingIcon,
        trailingContent = trailingContent,
        textFieldModifier = Modifier
          .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable, enabled = true)
          .onFocusChanged { focusState ->
            if (!focusState.isFocused && !showDropdown) {
              filterActive = false
            }
          },
        testTag = testTag,
      )

      ExposedDropdownMenu(
        expanded = isMenuVisible,
        onDismissRequest = {
          showDropdown = false
          filterActive = false
        },
        shape = SarimMenuDefaults.ContainerShape,
        containerColor = palette.surfaceElevated,
        shadowElevation = 12.dp,
        border = BorderStroke(1.dp, palette.textPrimary.copy(alpha = 0.12f)),
        modifier = Modifier
          .exposedDropdownSize(matchAnchorWidth = true)
          .heightIn(max = 280.dp),
      ) {
        SarimMenuGroup {
          displayedOptions.forEachIndexed { idx, opt ->
            val isSelected = if (!selectedId.isNullOrBlank()) {
              opt.id == selectedId
            } else {
              opt.label.equals(value.trim(), ignoreCase = true)
            }
            SarimMenuItem(
              title = opt.label,
              index = idx,
              count = displayedOptions.size,
              selected = isSelected,
              testTag = "${testTag}_option_$idx",
              onClick = {
                onOptionSelected(opt)
                filterActive = false
                showDropdown = false
                focusManager.clearFocus()
              },
            )
          }
        }
      }
    }
  }
}

@Composable
fun SarimPopoverSelector(
  label: String,
  selectedText: String,
  options: List<String>,
  onSelect: (Int, String) -> Unit,
  modifier: Modifier = Modifier,
  testTag: String = "popover_selector",
) {
  val palette = LocalSarimPalette.current
  val density = LocalDensity.current
  var expanded by remember { mutableStateOf(false) }
  var anchorWidthPx by remember { mutableIntStateOf(0) }
  Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    if (label.isNotBlank()) SarimFieldLabel(label)
    Box(modifier = Modifier.fillMaxWidth()) {
      // One tap handler only: the arrow and the whole field toggle the menu.
      val scheme = MaterialTheme.colorScheme
      Surface(
        modifier = Modifier
          .fillMaxWidth()
          .onSizeChanged { anchorWidthPx = it.width }
          .defaultMinSize(minHeight = SarimFieldDefaults.MinHeight)
          .clip(SarimFieldDefaults.Shape)
          .testTag(testTag)
          .clickable { expanded = !expanded },
        shape = SarimFieldDefaults.Shape,
        color = if (expanded) scheme.surfaceContainerHighest else scheme.surfaceContainerLow,
        border = if (expanded) BorderStroke(1.5.dp, palette.green) else BorderStroke(1.dp, palette.border.copy(alpha = 0.45f)),
      ) {
        Row(
          modifier = Modifier
            .defaultMinSize(minHeight = SarimFieldDefaults.MinHeight)
            .padding(horizontal = SarimFieldDefaults.HorizontalPadding),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Text(
            text = selectedText,
            color = palette.textPrimary,
            fontSize = SarimFieldDefaults.TextSize,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          Icon(
            imageVector = if (expanded) SolarIcons.ExpandLess else SolarIcons.ExpandMore,
            contentDescription = null,
            tint = if (expanded) palette.green else palette.textMuted,
            modifier = Modifier.size(18.dp),
          )
        }
      }
      DropdownMenu(
        expanded = expanded,
        onDismissRequest = { expanded = false },
        shape = SarimMenuDefaults.ContainerShape,
        containerColor = palette.surfaceElevated,
        shadowElevation = 12.dp,
        border = BorderStroke(1.dp, palette.textPrimary.copy(alpha = 0.12f)),
        modifier = Modifier
          .width(with(density) { anchorWidthPx.toDp() })
          .heightIn(max = 320.dp),
      ) {
        SarimMenuGroup {
          options.forEachIndexed { idx, opt ->
            SarimMenuItem(
              title = opt,
              index = idx,
              count = options.size,
              selected = opt == selectedText,
              testTag = "${testTag}_item_$idx",
              onClick = {
                onSelect(idx, opt)
                expanded = false
              },
            )
          }
        }
      }
    }
  }
}

/** Every button (primary, secondary, danger, dialog actions) shares one size so pairs line up in a row. */
object SarimButtonDefaults {
  val Height = 48.dp
  val CornerRadius = 24.dp
  val HorizontalPadding = 14.dp
  val TextSize = 14.sp
  val RowSpacing = 10.dp
}

@Composable
fun SarimPrimaryButton(
  text: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  icon: ImageVector? = null,
  testTag: String = "primary_button",
) {
  val scheme = MaterialTheme.colorScheme
  val feedback = LocalSarimFeedback.current
  val click = { feedback(FeedbackKind.TAP, FeedbackTone.PRIMARY); onClick() }
  val source = remember { MutableInteractionSource() }
  val (scale, corner) = rememberExpressivePress(source, restCorner = SarimButtonDefaults.CornerRadius, pressedCorner = 12.dp)
  val shape = RoundedCornerShape(corner)
  val contentColor = if (enabled) scheme.onPrimary else scheme.onSurface.copy(alpha = 0.38f)
  Box(
    modifier = modifier
      .fillMaxWidth()
      .height(SarimButtonDefaults.Height)
      .graphicsLayer { scaleX = scale; scaleY = scale }
      .clip(shape)
      .background(if (enabled) scheme.primary else scheme.onSurface.copy(alpha = 0.12f), shape)
      .testTag(testTag)
      .clickable(
        interactionSource = source,
        indication = LocalIndication.current,
        enabled = enabled,
        onClick = click,
      ),
    contentAlignment = Alignment.Center,
  ) {
    Row(
      modifier = Modifier.padding(horizontal = SarimButtonDefaults.HorizontalPadding),
      horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      if (icon != null) {
        Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(18.dp))
      }
      Text(
        text = text,
        color = contentColor,
        fontWeight = FontWeight.Bold,
        fontSize = SarimButtonDefaults.TextSize,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

@Composable
fun SarimSecondaryButton(
  text: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  icon: ImageVector? = null,
  testTag: String = "secondary_button",
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val feedback = LocalSarimFeedback.current
  val click = { feedback(FeedbackKind.TAP, FeedbackTone.PRIMARY); onClick() }
  val source = remember { MutableInteractionSource() }
  val (scale, corner) = rememberExpressivePress(source, restCorner = SarimButtonDefaults.CornerRadius, pressedCorner = 12.dp)
  val shape = RoundedCornerShape(corner)
  Box(
    modifier = modifier
      .height(SarimButtonDefaults.Height)
      .graphicsLayer { scaleX = scale; scaleY = scale }
      .clip(shape)
      .background(scheme.surfaceContainerHigh, shape)
      .border(1.dp, palette.border.copy(alpha = 0.55f), shape)
      .testTag(testTag)
      .clickable(interactionSource = source, indication = LocalIndication.current, onClick = click),
    contentAlignment = Alignment.Center,
  ) {
    Row(
      modifier = Modifier.padding(horizontal = SarimButtonDefaults.HorizontalPadding),
      horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      if (icon != null) {
        Icon(icon, contentDescription = null, tint = palette.textPrimary, modifier = Modifier.size(18.dp))
      }
      Text(text, color = palette.textPrimary, fontSize = SarimButtonDefaults.TextSize, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
  }
}

@Composable
fun SarimDangerButton(
  text: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  icon: ImageVector? = null,
  testTag: String = "danger_button",
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val feedback = LocalSarimFeedback.current
  val click = { feedback(FeedbackKind.TAP, FeedbackTone.DANGER); onClick() }
  val source = remember { MutableInteractionSource() }
  val (scale, corner) = rememberExpressivePress(source, restCorner = SarimButtonDefaults.CornerRadius, pressedCorner = 12.dp)
  val shape = RoundedCornerShape(corner)
  val content = if (enabled) palette.red else palette.textMuted
  Box(
    modifier = modifier
      .height(SarimButtonDefaults.Height)
      .graphicsLayer { scaleX = scale; scaleY = scale }
      .clip(shape)
      .background(if (enabled) palette.red.copy(alpha = 0.14f) else scheme.onSurface.copy(alpha = 0.08f), shape)
      .border(1.dp, if (enabled) palette.red.copy(alpha = 0.36f) else palette.border.copy(alpha = 0.25f), shape)
      .testTag(testTag)
      .clickable(interactionSource = source, indication = LocalIndication.current, enabled = enabled, onClick = click),
    contentAlignment = Alignment.Center,
  ) {
    Row(
      modifier = Modifier.padding(horizontal = SarimButtonDefaults.HorizontalPadding),
      horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      if (icon != null) {
        Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(18.dp))
      }
      Text(text, color = content, fontSize = SarimButtonDefaults.TextSize, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
  }
}

@Composable
fun SarimStatTile(
  label: String,
  value: String,
  modifier: Modifier = Modifier,
  accentColor: Color? = null,
  subText: String? = null,
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val barColor = accentColor ?: palette.border
  val borderTint = if (accentColor != null) accentColor.copy(alpha = 0.34f) else palette.border.copy(alpha = 0.45f)
  Surface(
    modifier = modifier,
    shape = RoundedCornerShape(16.dp),
    color = if (accentColor != null) accentColor.copy(alpha = 0.06f) else scheme.surfaceContainerLow,
    border = BorderStroke(1.dp, borderTint),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 10.dp, vertical = 9.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Box(
        modifier = Modifier
          .width(3.dp)
          .height(if (subText.isNullOrBlank()) 32.dp else 44.dp)
          .clip(RoundedCornerShape(50))
          .background(barColor.copy(alpha = 0.85f)),
      )
      Column(
        modifier = Modifier.weight(1f),
        verticalArrangement = Arrangement.spacedBy(2.dp),
      ) {
        Text(
          text = label.uppercase(),
          color = palette.textMuted,
          fontSize = 9.5.sp,
          fontWeight = FontWeight.SemiBold,
          letterSpacing = 0.7.sp,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = value,
          color = accentColor ?: palette.textPrimary,
          style = TabularNumberStyle.copy(fontSize = 15.5.sp, fontWeight = FontWeight.Bold),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        if (!subText.isNullOrBlank()) {
          Text(
            text = subText,
            color = palette.textMuted,
            fontSize = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
    }
  }
}

@Composable
fun SarimChip(
  text: String,
  color: Color,
  modifier: Modifier = Modifier,
) {
  val scheme = MaterialTheme.colorScheme
  val bg = color.copy(alpha = 0.14f)
  val fg = color.readableOn(bg.compositeOver(scheme.surface))
  Surface(
    modifier = modifier,
    shape = CircleShape,
    color = bg,
    border = BorderStroke(1.dp, color.copy(alpha = 0.36f)),
  ) {
    Text(
      text = text,
      color = fg,
      fontFamily = IbmPlexMonoFontFamily,
      fontSize = 10.5.sp,
      fontWeight = FontWeight.Bold,
      modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

/** Atelier dot-prefixed uppercase status pill matching Zakat's top verdict badge. */
@Composable
fun SarimAtelierStatusPill(
  text: String,
  color: Color,
  modifier: Modifier = Modifier,
  showDot: Boolean = true,
) {
  val scheme = MaterialTheme.colorScheme
  val bg = color.copy(alpha = 0.14f)
  val fg = color.readableOn(bg.compositeOver(scheme.surface))
  Surface(
    modifier = modifier,
    shape = CircleShape,
    color = bg,
    border = BorderStroke(1.dp, color.copy(alpha = 0.40f)),
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      if (showDot) {
        Box(
          modifier = Modifier
            .size(7.dp)
            .clip(CircleShape)
            .background(fg),
        )
      }
      Text(
        text = text.uppercase(),
        color = fg,
        fontSize = 10.sp,
        fontWeight = FontWeight.ExtraBold,
        letterSpacing = 0.7.sp,
        maxLines = 1,
      )
    }
  }
}

/** Shared Atelier hero container with subtle top-right radial glow, geometric halo rings, and 1.dp hairline framing. */
@Composable
fun SarimAtelierHeroSurface(
  accent: Color,
  modifier: Modifier = Modifier,
  highlighted: Boolean = true,
  contentPadding: Dp = 16.dp,
  content: @Composable ColumnScope.() -> Unit,
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val surfaceTint = if (highlighted) accent.copy(alpha = 0.06f) else scheme.surfaceContainerLow
  val borderTint = if (highlighted) accent.copy(alpha = 0.42f) else palette.border.copy(alpha = 0.55f)
  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = RoundedCornerShape(26.dp),
    color = scheme.surfaceContainer,
    border = BorderStroke(1.dp, borderTint),
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .background(surfaceTint)
        .drawBehind {
          val glowCenter = Offset(size.width * 0.85f, size.height * 0.16f)
          drawCircle(
            brush = Brush.radialGradient(
              colors = listOf(accent.copy(alpha = 0.16f), Color.Transparent),
              center = glowCenter,
              radius = size.maxDimension * 0.75f,
            ),
            center = glowCenter,
            radius = size.maxDimension * 0.75f,
          )
          drawCircle(
            color = accent.copy(alpha = 0.07f),
            radius = size.maxDimension * 0.42f,
            center = glowCenter,
            style = Stroke(width = 1.dp.toPx()),
          )
          drawCircle(
            color = accent.copy(alpha = 0.05f),
            radius = size.maxDimension * 0.58f,
            center = glowCenter,
            style = Stroke(width = 1.dp.toPx()),
          )
        }
        .padding(contentPadding),
      verticalArrangement = Arrangement.spacedBy(12.dp),
      content = content,
    )
  }
}

/** Shared Atelier 3-column (or N-column) inline equation strip matching Zakat's Gross / Deductions / Net pill bar. */
@Composable
fun SarimAtelierEquationStrip(
  items: List<Triple<String, String, Color>>,
  modifier: Modifier = Modifier,
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  if (items.isEmpty()) return
  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = RoundedCornerShape(16.dp),
    color = scheme.surfaceContainerLow.copy(alpha = 0.88f),
    border = BorderStroke(1.dp, palette.border.copy(alpha = 0.45f)),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 12.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      items.forEachIndexed { idx, (label, value, color) ->
        if (idx > 0) {
          Box(
            modifier = Modifier
              .width(1.dp)
              .height(28.dp)
              .background(palette.border.copy(alpha = 0.5f)),
          )
        }
        Column(
          modifier = Modifier
            .weight(1f)
            .padding(start = if (idx > 0) 10.dp else 0.dp),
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
    }
  }
}

@Composable
fun SarimCallout(
  text: String,
  toneColor: Color,
  modifier: Modifier = Modifier,
  icon: ImageVector? = SolarIcons.Warning,
) {
  val palette = LocalSarimPalette.current
  val tint = toneColor.copy(alpha = 0.10f)
  val textColor = toneColor.readableOn(tint.compositeOver(palette.surface))
  Row(
    modifier = modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(16.dp))
      .background(tint)
      .border(1.dp, toneColor.copy(alpha = 0.30f), RoundedCornerShape(16.dp))
      .padding(horizontal = 12.dp, vertical = 10.dp),
    horizontalArrangement = Arrangement.spacedBy(10.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(
      modifier = Modifier
        .width(3.dp)
        .height(22.dp)
        .clip(RoundedCornerShape(50))
        .background(toneColor),
    )
    if (icon != null) {
      Icon(icon, contentDescription = null, tint = textColor, modifier = Modifier.size(18.dp))
    }
    Text(text, color = textColor, fontSize = 12.5.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium)
  }
}

@Composable
fun SarimCheckboxRow(
  checked: Boolean,
  onCheckedChange: (Boolean) -> Unit,
  label: String,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  testTag: String = "checkbox_row",
) {
  val palette = LocalSarimPalette.current
  val feedback = LocalSarimFeedback.current
  Row(
    modifier = modifier
      .fillMaxWidth()
      .defaultMinSize(minHeight = 48.dp)
      .clip(RoundedCornerShape(14.dp))
      .testTag(testTag)
      .clickable(enabled = enabled) {
        feedback(if (checked) FeedbackKind.TOGGLE_OFF else FeedbackKind.TOGGLE_ON, FeedbackTone.PRIMARY)
        onCheckedChange(!checked)
      }
      .padding(vertical = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Checkbox(
      checked = checked,
      onCheckedChange = if (enabled) { v -> feedback(if (v) FeedbackKind.TOGGLE_ON else FeedbackKind.TOGGLE_OFF, FeedbackTone.PRIMARY); onCheckedChange(v) } else null,
      enabled = enabled,
      colors = CheckboxDefaults.colors(
        checkedColor = palette.green,
        uncheckedColor = palette.textMuted,
        checkmarkColor = contrastInkOn(palette.green),
      ),
    )
    Text(label, color = palette.textPrimary, fontSize = 13.5.sp)
  }
}

@Composable
fun SarimEmptyState(
  title: String,
  subtitle: String,
  modifier: Modifier = Modifier,
  icon: ImageVector = SolarIcons.Inbox,
  accent: Color? = null,
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val resolvedAccent = accent ?: palette.textMuted
  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = RoundedCornerShape(18.dp),
    color = scheme.surfaceContainerLow,
    border = BorderStroke(1.dp, palette.border.copy(alpha = 0.40f)),
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(vertical = 18.dp, horizontal = 14.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      SarimTonalIconBadge(
        icon = icon,
        accent = resolvedAccent,
        size = 38.dp,
        iconSize = 20.dp,
        cornerRadius = 12.dp,
      )
      Text(title, color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp, textAlign = TextAlign.Center)
      Text(subtitle, color = palette.textMuted, fontSize = 12.sp, lineHeight = 16.sp, textAlign = TextAlign.Center)
    }
  }
}

@Composable
fun InitialsAvatar(
  name: String,
  color: Color,
  sizeDp: Dp = 40.dp,
  badgeText: String = "",
  /** Profile photo saved on the Add/Edit screen (data URL, URI or photo key). Falls back to initials. */
  photoUri: String = "",
  /** Tap on the photo (web: avatar opens the image popup). Only active while a photo is shown. */
  onPhotoClick: (() -> Unit)? = null,
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val renderer = LocalSarimPhotoRenderer.current
  val photoModel = if (photoUri.isNotBlank() && renderer != null) renderer.rememberModel(photoUri, 384) else null
  Box(contentAlignment = Alignment.BottomEnd) {
    Box(
      modifier = Modifier
        .size(sizeDp)
        .clip(CircleShape)
        .background(lerp(scheme.surfaceContainerHighest, color, 0.22f))
        .border(1.5.dp, color.copy(alpha = 0.45f), CircleShape)
        .then(
          if (photoModel != null && onPhotoClick != null) {
            Modifier.clickable(onClickLabel = "View photo") { onPhotoClick() }
          } else Modifier
        ),
      contentAlignment = Alignment.Center,
    ) {
      if (photoModel != null) {
        renderer?.Image(
          model = photoModel,
          contentDescription = "$name photo",
          modifier = Modifier.fillMaxSize().clip(CircleShape),
        )
      } else {
        Text(
          text = SarimFormat.initials(name),
          color = color,
          fontWeight = FontWeight.Bold,
          fontSize = (sizeDp.value * 0.36f).sp,
        )
      }
    }
    if (badgeText.isNotBlank()) {
      // Manual ledger book number: digits in a small circle (solid surface fill + ring) so they stay readable on any avatar.
      Box(
        modifier = Modifier
          .offset(x = 4.dp, y = 4.dp)
          .defaultMinSize(minWidth = 18.dp, minHeight = 18.dp)
          .clip(CircleShape)
          .background(scheme.surface)
          .border(1.2.dp, color, CircleShape)
          .padding(horizontal = 3.dp),
        contentAlignment = Alignment.Center,
      ) {
        Text(
          text = badgeText,
          color = palette.textPrimary,
          fontSize = 9.5.sp,
          fontWeight = FontWeight.Bold,
          maxLines = 1,
        )
      }
    }
  }
}

/**
 * Platform photo loading for avatars. Android supplies a Coil-backed implementation; where none is
 * provided (desktop for now) avatars simply show initials.
 */
interface SarimPhotoRenderer {
  /** Resolves a stored photo reference (data URL, URI or photo key) to a loadable model, or null while loading/unavailable. */
  @Composable fun rememberModel(raw: String, maxDim: Int): Any?

  /** Draws [model] (as returned by [rememberModel]) using [contentScale] inside [modifier]. */
  @Composable fun Image(
    model: Any,
    contentDescription: String?,
    modifier: Modifier,
    contentScale: ContentScale = ContentScale.Crop,
  )
}

val LocalSarimPhotoRenderer = staticCompositionLocalOf<SarimPhotoRenderer?> { null }
