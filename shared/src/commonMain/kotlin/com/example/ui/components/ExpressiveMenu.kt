package com.example.ui.components

import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.LocalSarimPalette

/**
 * Material 3 Expressive menu look shared by every dropdown in the app: one large-radius container,
 * items grouped with small inner / large outer corners, a tonal pill for the selected item, and
 * spring press feedback that morphs each item's corners.
 */
object SarimMenuDefaults {
  val ContainerShape = SarimShapes.Card
  val OuterCorner = 20.dp
  val InnerCorner = 6.dp
  val ItemSpacing = 2.dp
  val GroupPadding = 4.dp
  val MinItemHeight = 48.dp
}

/** Wraps the items of one menu group: 4 dp inset and 2 dp gaps, as in the expressive menu spec. */
@Composable
fun ColumnScope.SarimMenuGroup(content: @Composable ColumnScope.() -> Unit) {
  Column(
    modifier = Modifier.fillMaxWidth().padding(SarimMenuDefaults.GroupPadding),
    verticalArrangement = Arrangement.spacedBy(SarimMenuDefaults.ItemSpacing),
    content = content,
  )
}

/**
 * One expressive menu item. [index] / [count] pick the corner shape (large on the ends of the group,
 * small between items); a [selected] item becomes a fully rounded tonal pill with a check mark.
 */
@Composable
fun SarimMenuItem(
  title: String,
  index: Int,
  count: Int,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  supporting: String? = null,
  selected: Boolean = false,
  leadingIcon: ImageVector? = null,
  iconTint: Color? = null,
  contentColor: Color? = null,
  accent: Color? = null,
  testTag: String = "",
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val accentColor = accent ?: palette.green
  val source = remember { MutableInteractionSource() }
  val pressed by source.collectIsPressedAsState()
  val outer = SarimMenuDefaults.OuterCorner
  val inner = SarimMenuDefaults.InnerCorner
  val restTop = if (selected || index == 0) outer else inner
  val restBottom = if (selected || index == count - 1) outer else inner
  val top by animateDpAsState(
    targetValue = if (pressed) outer else restTop,
    animationSpec = spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMediumLow),
    label = "menuItemTop",
  )
  val bottom by animateDpAsState(
    targetValue = if (pressed) outer else restBottom,
    animationSpec = spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMediumLow),
    label = "menuItemBottom",
  )
  val scale by animateFloatAsState(
    targetValue = if (pressed) 0.975f else 1f,
    animationSpec = spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow),
    label = "menuItemScale",
  )
  val shape = RoundedCornerShape(topStart = top, topEnd = top, bottomEnd = bottom, bottomStart = bottom)
  val textColor = when {
    selected -> accentColor
    contentColor != null -> contentColor
    else -> palette.textPrimary
  }
  val base = if (selected) accentColor.copy(alpha = 0.16f) else scheme.surfaceContainerHigh.copy(alpha = 0.55f)
  Surface(
    onClick = onClick,
    shape = shape,
    color = Color.Transparent,
    interactionSource = source,
    modifier = modifier
      .fillMaxWidth()
      .graphicsLayer { scaleX = scale; scaleY = scale }
      .clip(shape)
      .let { if (testTag.isNotBlank()) it.testTag(testTag) else it }.minimumInteractiveComponentSize().sarimDialogLook(base, shape),
    contentColor = androidx.compose.material3.contentColorFor(base),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .defaultMinSize(minHeight = if (supporting != null) 56.dp else SarimMenuDefaults.MinItemHeight)
        .padding(horizontal = 14.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      if (leadingIcon != null) {
        Icon(
          imageVector = leadingIcon,
          contentDescription = null,
          tint = if (selected) accentColor else (iconTint ?: palette.textMuted),
          modifier = Modifier.size(20.dp),
        )
      }
      Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Text(
          title,
          color = textColor,
          fontSize = 14.sp,
          fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        if (!supporting.isNullOrBlank()) {
          Text(supporting, color = palette.textMuted, fontSize = 11.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
      }
      if (selected) {
        Icon(SolarIcons.Check, contentDescription = null, tint = accentColor, modifier = Modifier.size(18.dp))
      }
    }
  }
}
