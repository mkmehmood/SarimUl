package com.example.ui.shell

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Badge
import androidx.compose.material.icons.outlined.Calculate
import androidx.compose.material.icons.outlined.Factory
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.PointOfSale
import androidx.compose.material.icons.outlined.PrecisionManufacturing
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.MainTab
import com.example.ui.navigation.SarimRoute
import com.example.ui.theme.LocalSarimPalette

/** Line-style (outlined) icon for each main tab; shared by the bottom bar, the drawer and the desktop rail. */
internal fun MainTab.navIcon(): ImageVector = when (this) {
  MainTab.OVERVIEW -> Icons.Outlined.Home
  MainTab.PRODUCTION -> Icons.Outlined.PrecisionManufacturing
  MainTab.SALES -> Icons.Outlined.PointOfSale
  MainTab.CALCULATOR -> Icons.Outlined.Calculate
  MainTab.FACTORY -> Icons.Outlined.Factory
  MainTab.PAYMENTS -> Icons.Outlined.AccountBalanceWallet
  MainTab.REP_SALES -> Icons.Outlined.Badge
}

/** Which tabs claim the four bar slots first; the rest live behind the centre "+" button. */
private val BottomBarPriority = listOf(
  MainTab.OVERVIEW,
  MainTab.SALES,
  MainTab.PAYMENTS,
  MainTab.PRODUCTION,
  MainTab.REP_SALES,
  MainTab.CALCULATOR,
  MainTab.FACTORY,
)

/**
 * Floating "soft UI" bottom navigation: up to four tabs in a rounded glass bar, plus a black centre
 * "+" button that opens the remaining tabs (only shown when there are more than four). The side
 * navigation drawer still lists every tab, so nothing is reachable only from here.
 */
@Composable
fun SarimBottomBar(
  visibleTabs: List<MainTab>,
  currentRoute: String,
  onSelectTab: (MainTab) -> Unit,
  modifier: Modifier = Modifier,
) {
  val palette = LocalSarimPalette.current
  val ordered = remember(visibleTabs) {
    visibleTabs.sortedBy { tab -> BottomBarPriority.indexOf(tab).let { if (it < 0) Int.MAX_VALUE else it } }
  }
  val barTabs = ordered.take(4)
  val overflow = ordered.drop(4)
  val hasFab = overflow.isNotEmpty()
  val left = if (hasFab) barTabs.take(2) else barTabs
  val right = if (hasFab) barTabs.drop(2) else emptyList()
  val overflowSelected = overflow.any { SarimRoute.routeForTab(it) == currentRoute }
  var menuOpen by remember { mutableStateOf(false) }

  val glassEdge = if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.95f)

  Box(
    modifier = modifier
      .fillMaxWidth()
      .navigationBarsPadding()
      .padding(start = 14.dp, end = 14.dp, bottom = 8.dp)
      .height(92.dp),
  ) {
    Surface(
      modifier = Modifier
        .fillMaxWidth()
        .height(72.dp)
        .align(Alignment.BottomCenter),
      shape = RoundedCornerShape(36.dp),
      color = palette.surfaceElevated,
      border = BorderStroke(1.dp, glassEdge),
      shadowElevation = if (palette.isDark) 6.dp else 10.dp,
      tonalElevation = 0.dp,
    ) {
      Row(
        modifier = Modifier
          .fillMaxSize()
          .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        left.forEach { tab ->
          BottomBarItem(
            tab = tab,
            selected = SarimRoute.routeForTab(tab) == currentRoute,
            onClick = { onSelectTab(tab) },
            modifier = Modifier.weight(1f),
          )
        }
        if (hasFab) Spacer(Modifier.weight(1f))
        right.forEach { tab ->
          BottomBarItem(
            tab = tab,
            selected = SarimRoute.routeForTab(tab) == currentRoute,
            onClick = { onSelectTab(tab) },
            modifier = Modifier.weight(1f),
          )
        }
      }
    }

    if (hasFab) {
      Box(
        modifier = Modifier
          .align(Alignment.TopCenter)
          .padding(top = 8.dp),
      ) {
        Box(
          modifier = Modifier
            .size(68.dp)
            .shadow(12.dp, CircleShape)
            .clip(CircleShape)
            .background(palette.ink, CircleShape)
            .testTag("bottom_fab")
            .clickable(role = Role.Button) { menuOpen = true },
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = Icons.Outlined.Add,
            contentDescription = "More tabs",
            tint = if (overflowSelected) palette.accent else palette.onInk,
            modifier = Modifier.size(32.dp),
          )
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
          overflow.forEach { tab ->
            val selected = SarimRoute.routeForTab(tab) == currentRoute
            DropdownMenuItem(
              text = {
                Text(
                  text = tab.title,
                  color = if (selected) palette.accentText else palette.textPrimary,
                  fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                )
              },
              leadingIcon = {
                Icon(
                  imageVector = tab.navIcon(),
                  contentDescription = null,
                  tint = if (selected) palette.accentText else palette.textPrimary,
                )
              },
              onClick = {
                menuOpen = false
                onSelectTab(tab)
              },
              modifier = Modifier.testTag("bottom_menu_${tab.name.lowercase()}"),
            )
          }
        }
      }
    }
  }
}

@Composable
private fun BottomBarItem(
  tab: MainTab,
  selected: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val palette = LocalSarimPalette.current
  Column(
    modifier = modifier
      .clip(RoundedCornerShape(22.dp))
      .testTag("bottom_tab_${tab.name.lowercase()}")
      .clickable(role = Role.Tab, onClick = onClick)
      .padding(vertical = 6.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(3.dp),
  ) {
    Box(
      modifier = Modifier
        .size(36.dp)
        .clip(RoundedCornerShape(12.dp))
        .background(if (selected) palette.accent else Color.Transparent),
      contentAlignment = Alignment.Center,
    ) {
      Icon(
        imageVector = tab.navIcon(),
        contentDescription = null,
        tint = if (selected) palette.onAccent else palette.textPrimary,
        modifier = Modifier.size(22.dp),
      )
    }
    Text(
      text = if (tab == MainTab.REP_SALES) "Rep" else tab.title,
      color = if (selected) palette.accentText else palette.textMuted,
      fontSize = 11.sp,
      fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
      textAlign = TextAlign.Center,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}
