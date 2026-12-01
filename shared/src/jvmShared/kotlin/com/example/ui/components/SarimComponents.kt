package com.example.ui.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.*
import com.example.util.SarimFormat

@Composable
fun ShimmerHeading(
  text: String,
  modifier: Modifier = Modifier,
  fontSizeSp: Int = 26,
  tint: Color? = null,
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val baseColor = tint ?: scheme.primary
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
    colors = listOf(baseColor, palette.textPrimary, scheme.tertiary, baseColor),
    start = Offset(shift, 0f),
    end = Offset(shift + 220f, 40f),
  )
  Text(
    text = text,
    modifier = modifier,
    style = TextStyle(
      fontFamily = PlayfairDisplayFontFamily,
      fontWeight = FontWeight.Bold,
      fontSize = fontSizeSp.sp,
      brush = brush,
    ),
    maxLines = 1,
    overflow = TextOverflow.Ellipsis,
  )
}

@Composable
fun sarimTonalSurface(base: Color, accent: Color?, tintAmount: Float = 0.10f): Color =
  if (accent != null) lerp(base, accent, tintAmount) else base

@Composable
fun SarimCard(
  modifier: Modifier = Modifier,
  borderColor: Color? = null,
  containerColor: Color? = null,
  tonalAccent: Color? = null,
  contentPadding: Dp = 16.dp,
  content: @Composable ColumnScope.() -> Unit,
) {
  val scheme = MaterialTheme.colorScheme
  val resolvedColor = containerColor ?: sarimTonalSurface(scheme.surfaceContainer, tonalAccent, 0.10f)
  // Expressive cards are tonal, large-radius surfaces; an outline appears only when a caller
  // explicitly asks for one (e.g. to flag an alert state).
  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = MaterialTheme.shapes.largeIncreased,
    color = resolvedColor,
    border = borderColor?.let { BorderStroke(1.5.dp, it) },
    tonalElevation = 0.dp,
  ) {
    Column(
      modifier = Modifier.padding(contentPadding),
      verticalArrangement = Arrangement.spacedBy(12.dp),
      content = content,
    )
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

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun <T> SarimToggleGroup(
  options: List<T>,
  selected: T,
  labelOf: (T) -> String,
  onSelect: (T) -> Unit,
  modifier: Modifier = Modifier,
  colorOf: ((T) -> Color)? = null,
  testTagPrefix: String = "toggle",
) {
  val scheme = MaterialTheme.colorScheme
  val compactPadding = if (options.size >= 4) {
    PaddingValues(horizontal = 6.dp, vertical = 8.dp)
  } else {
    PaddingValues(horizontal = 10.dp, vertical = 8.dp)
  }
  ButtonGroup(
    overflowIndicator = { menuState ->
      ButtonGroupDefaults.OverflowIndicator(menuState = menuState)
    },
    modifier = modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
  ) {
    options.forEachIndexed { index, opt ->
      val isSelected = opt == selected
      val accent = colorOf?.invoke(opt)
      val checkedContainer = if (accent != null) lerp(scheme.surfaceContainerHigh, accent, 0.26f) else scheme.primaryContainer
      val checkedContent = accent ?: scheme.onPrimaryContainer
      customItem(
        buttonGroupContent = {
          val shapes = when {
            options.size == 1 -> ToggleButtonDefaults.shapes()
            index == 0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
            index == options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
          }
          val colors = ToggleButtonDefaults.toggleButtonColors(
            containerColor = scheme.surfaceContainerHigh,
            contentColor = scheme.onSurfaceVariant,
            checkedContainerColor = checkedContainer,
            checkedContentColor = checkedContent,
          )
          ToggleButton(
            checked = isSelected,
            onCheckedChange = { onSelect(opt) },
            shapes = shapes,
            colors = colors,
            contentPadding = compactPadding,
            modifier = Modifier
              .weight(1f)
              .defaultMinSize(minHeight = 48.dp)
              .testTag("${testTagPrefix}_${labelOf(opt).lowercase().replace(" ", "_")}"),
          ) {
            Text(
              text = labelOf(opt),
              fontSize = if (options.size >= 5) 11.5.sp else 12.sp,
              fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              textAlign = TextAlign.Center,
            )
          }
        },
        menuContent = { state ->
          DropdownMenuItem(
            text = { Text(labelOf(opt)) },
            onClick = {
              onSelect(opt)
              state.dismiss()
            },
          )
        },
      )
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
      visualTransformation = if (isPassword && !passwordVisible) PasswordVisualTransformation() else VisualTransformation.None,
      keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
      keyboardActions = KeyboardActions.Default,
      textStyle = TextStyle(
        fontFamily = if (isNumeric) ManropeFontFamily else PlusJakartaFontFamily,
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
          else -> null
        }
        Surface(
          shape = SarimFieldDefaults.Shape,
          color = if (focused) scheme.surfaceContainerHighest else scheme.surfaceContainerHigh,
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
                Text(placeholder, color = palette.textMuted.copy(alpha = 0.65f), fontSize = SarimFieldDefaults.TextSize, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
        color = if (expanded) scheme.surfaceContainerHighest else scheme.surfaceContainerHigh,
        border = if (expanded) BorderStroke(1.5.dp, palette.green) else null,
      ) {
        Row(
          modifier = Modifier
            .defaultMinSize(minHeight = SarimFieldDefaults.MinHeight)
            .padding(horizontal = SarimFieldDefaults.HorizontalPadding),
          verticalAlignment = Alignment.CenterVertically,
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

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SarimPrimaryButton(
  text: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  testTag: String = "primary_button",
) {
  val scheme = MaterialTheme.colorScheme
  Button(
    onClick = onClick,
    shapes = ButtonDefaults.shapes(
      shape = RoundedCornerShape(SarimButtonDefaults.CornerRadius),
      pressedShape = RoundedCornerShape(12.dp),
    ),
    enabled = enabled,
    colors = ButtonDefaults.buttonColors(
      containerColor = scheme.primary,
      contentColor = scheme.onPrimary,
      disabledContainerColor = scheme.onSurface.copy(alpha = 0.12f),
      disabledContentColor = scheme.onSurface.copy(alpha = 0.38f),
    ),
    contentPadding = PaddingValues(horizontal = SarimButtonDefaults.HorizontalPadding, vertical = 8.dp),
    modifier = modifier
      .fillMaxWidth()
      .defaultMinSize(minHeight = SarimButtonDefaults.Height)
      .testTag(testTag),
  ) {
    Text(
      text = text,
      fontWeight = FontWeight.Bold,
      fontSize = SarimButtonDefaults.TextSize,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SarimSecondaryButton(
  text: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  icon: ImageVector? = null,
  testTag: String = "secondary_button",
) {
  val scheme = MaterialTheme.colorScheme
  FilledTonalButton(
    onClick = onClick,
    shapes = ButtonDefaults.shapes(
      shape = RoundedCornerShape(SarimButtonDefaults.CornerRadius),
      pressedShape = RoundedCornerShape(12.dp),
    ),
    colors = ButtonDefaults.filledTonalButtonColors(
      containerColor = scheme.secondaryContainer,
      contentColor = scheme.onSecondaryContainer,
    ),
    contentPadding = PaddingValues(horizontal = SarimButtonDefaults.HorizontalPadding, vertical = 8.dp),
    modifier = modifier
      .defaultMinSize(minHeight = SarimButtonDefaults.Height)
      .testTag(testTag),
  ) {
    if (icon != null) {
      Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
      Spacer(Modifier.width(8.dp))
    }
    Text(
      text = text,
      fontSize = SarimButtonDefaults.TextSize,
      fontWeight = FontWeight.Bold,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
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
  FilledTonalButton(
    onClick = onClick,
    shapes = ButtonDefaults.shapes(
      shape = RoundedCornerShape(SarimButtonDefaults.CornerRadius),
      pressedShape = RoundedCornerShape(12.dp),
    ),
    enabled = enabled,
    colors = ButtonDefaults.filledTonalButtonColors(
      containerColor = palette.red.copy(alpha = 0.18f),
      contentColor = palette.red,
      disabledContainerColor = scheme.onSurface.copy(alpha = 0.08f),
      disabledContentColor = palette.textMuted,
    ),
    contentPadding = PaddingValues(horizontal = SarimButtonDefaults.HorizontalPadding, vertical = 8.dp),
    modifier = modifier
      .defaultMinSize(minHeight = SarimButtonDefaults.Height)
      .testTag(testTag),
  ) {
    if (icon != null) {
      Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
      Spacer(Modifier.width(8.dp))
    }
    Text(
      text = text,
      fontSize = SarimButtonDefaults.TextSize,
      fontWeight = FontWeight.Bold,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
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
  val container = sarimTonalSurface(scheme.surfaceContainerHigh, accentColor, 0.14f)
  Surface(
    modifier = modifier,
    shape = MaterialTheme.shapes.large,
    color = container,
  ) {
    Column(
      modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      Text(
        text = label.uppercase(),
        color = palette.textMuted,
        fontSize = 10.5.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.8.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      Text(
        text = value,
        color = accentColor ?: palette.textPrimary,
        style = TabularNumberStyle.copy(fontSize = 18.sp, fontWeight = FontWeight.ExtraBold),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      if (!subText.isNullOrBlank()) {
        Text(
          text = subText,
          color = palette.textMuted,
          fontSize = 11.sp,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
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
  Surface(
    modifier = modifier,
    shape = RoundedCornerShape(50),
    color = lerp(scheme.surfaceContainerHighest, color, 0.20f),
  ) {
    Text(
      text = text,
      color = color,
      fontSize = 11.sp,
      fontWeight = FontWeight.Bold,
      modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
      maxLines = 1,
    )
  }
}

@Composable
fun SarimCallout(
  text: String,
  toneColor: Color,
  modifier: Modifier = Modifier,
  icon: ImageVector? = Icons.Rounded.Warning,
) {
  val scheme = MaterialTheme.colorScheme
  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = MaterialTheme.shapes.large,
    color = lerp(scheme.surfaceContainerHigh, toneColor, 0.14f),
  ) {
    Row(
      modifier = Modifier.padding(16.dp),
      horizontalArrangement = Arrangement.spacedBy(12.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      if (icon != null) {
        Icon(icon, contentDescription = null, tint = toneColor, modifier = Modifier.size(20.dp))
      }
      Text(text, color = toneColor, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
    }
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
  val scheme = MaterialTheme.colorScheme
  Row(
    modifier = modifier
      .fillMaxWidth()
      .defaultMinSize(minHeight = 48.dp)
      .clip(MaterialTheme.shapes.medium)
      .testTag(testTag)
      .clickable(enabled = enabled) { onCheckedChange(!checked) }
      .padding(vertical = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Checkbox(
      checked = checked,
      onCheckedChange = if (enabled) onCheckedChange else null,
      enabled = enabled,
      colors = CheckboxDefaults.colors(
        checkedColor = scheme.primary,
        uncheckedColor = scheme.onSurfaceVariant,
        checkmarkColor = scheme.onPrimary,
      ),
    )
    Text(label, color = palette.textPrimary, fontSize = 13.5.sp)
  }
}

/**
 * Material 3 Expressive switch row with unified Rounded check/close thumb iconography and
 * a full >=48dp accessible touch target.
 */
@Composable
fun SarimSwitchRow(
  checked: Boolean,
  onCheckedChange: (Boolean) -> Unit,
  label: String,
  modifier: Modifier = Modifier,
  supporting: String? = null,
  leadingIcon: ImageVector? = null,
  iconColor: Color? = null,
  accentColor: Color? = null,
  enabled: Boolean = true,
  testTag: String = "switch_row",
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val activeColor = accentColor ?: scheme.primary
  Row(
    modifier = modifier
      .fillMaxWidth()
      .defaultMinSize(minHeight = 52.dp)
      .clip(MaterialTheme.shapes.medium)
      .testTag(testTag)
      .clickable(enabled = enabled) { onCheckedChange(!checked) }
      .padding(horizontal = if (leadingIcon != null) 14.dp else 4.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    if (leadingIcon != null) {
      val tint = iconColor ?: activeColor
      Surface(
        shape = MaterialTheme.shapes.small,
        color = lerp(scheme.surfaceContainerHigh, tint, 0.16f),
        modifier = Modifier.size(36.dp),
      ) {
        Box(contentAlignment = Alignment.Center) {
          Icon(leadingIcon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        }
      }
    }
    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(
        text = label,
        color = palette.textPrimary,
        fontSize = 13.5.sp,
        fontWeight = if (leadingIcon != null) FontWeight.SemiBold else FontWeight.Medium,
      )
      if (!supporting.isNullOrBlank()) {
        Text(
          text = supporting,
          color = palette.textMuted,
          fontSize = 11.5.sp,
          lineHeight = 15.sp,
        )
      }
    }
    Switch(
      checked = checked,
      onCheckedChange = if (enabled) onCheckedChange else null,
      enabled = enabled,
      thumbContent = {
        Icon(
          imageVector = if (checked) Icons.Rounded.Check else Icons.Rounded.Close,
          contentDescription = null,
          modifier = Modifier.size(SwitchDefaults.IconSize),
        )
      },
      colors = SwitchDefaults.colors(
        checkedThumbColor = scheme.onPrimary,
        checkedTrackColor = activeColor,
        checkedIconColor = activeColor,
        uncheckedThumbColor = scheme.outline,
        uncheckedTrackColor = scheme.surfaceContainerHighest,
        uncheckedBorderColor = scheme.outlineVariant,
        uncheckedIconColor = scheme.surfaceContainerHighest,
      ),
    )
  }
}

/** Material 3 Expressive morphing loading indicator helper shared across dialogs and screens. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SarimLoadingIndicator(
  modifier: Modifier = Modifier,
  color: Color = MaterialTheme.colorScheme.primary,
  contained: Boolean = false,
) {
  val scheme = MaterialTheme.colorScheme
  if (contained) {
    ContainedLoadingIndicator(
      modifier = modifier,
      containerColor = lerp(scheme.surfaceContainerHigh, color, 0.22f),
      indicatorColor = color,
    )
  } else {
    LoadingIndicator(
      modifier = modifier,
      color = color,
    )
  }
}

/** Material 3 Expressive wavy progress indicator for quotas, collection ratios, and batch compaction. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SarimLinearProgress(
  progress: () -> Float,
  modifier: Modifier = Modifier,
  color: Color = MaterialTheme.colorScheme.primary,
  trackColor: Color = MaterialTheme.colorScheme.surfaceContainerHighest,
) {
  LinearWavyProgressIndicator(
    progress = progress,
    modifier = modifier.fillMaxWidth(),
    color = color,
    trackColor = trackColor,
  )
}

@Composable
fun SarimEmptyState(
  title: String,
  subtitle: String,
  modifier: Modifier = Modifier,
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = MaterialTheme.shapes.largeIncreased,
    color = scheme.surfaceContainerLow,
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(vertical = 26.dp, horizontal = 20.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Surface(
        shape = CircleShape,
        color = scheme.surfaceContainerHigh,
        modifier = Modifier.size(44.dp),
      ) {
        Box(contentAlignment = Alignment.Center) {
          Icon(
            imageVector = Icons.Rounded.Inbox,
            contentDescription = null,
            tint = palette.textMuted,
            modifier = Modifier.size(20.dp),
          )
        }
      }
      Text(title, color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp, textAlign = TextAlign.Center)
      Text(subtitle, color = palette.textMuted, fontSize = 12.5.sp, textAlign = TextAlign.Center)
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
