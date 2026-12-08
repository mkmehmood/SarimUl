package com.example.ui.shell

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import com.example.ui.icons.SarimIcon
import com.example.ui.icons.SarimIconId
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FactCheck
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.outlined.FactCheck
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.MainTab
import com.example.data.model.StandaloneScreen
import com.example.ui.components.SarimChip
import com.example.ui.components.SarimTonalIconBadge
import com.example.ui.navigation.SarimRoute
import com.example.ui.theme.CinzelFontFamily
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.readableOn
import com.example.viewmodel.SarimUiState

@Composable
fun SarimNavigationDrawerContent(
  state: SarimUiState,
  onSelectTab: (MainTab) -> Unit,
  onOpenRoute: (SarimRoute) -> Unit,
  onOpenStandalone: (StandaloneScreen) -> Unit,
  onLogout: () -> Unit,
) {
  val palette = LocalSarimPalette.current
  val visibleTabs = state.visibleTabs()
  val pendingApprovals = state.approvals.count { it.status == "PENDING" }

  val scheme = MaterialTheme.colorScheme
  ModalDrawerSheet(
    drawerContainerColor = scheme.surfaceContainerLow,
    drawerContentColor = palette.textPrimary,
    drawerShape = RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp),
    modifier = Modifier.widthIn(max = 310.dp),
  ) {
    Column(
      modifier = Modifier
        .fillMaxHeight()
        .systemBarsPadding()
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 14.dp, vertical = 16.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      // Header
      Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
          "GULL AND ZUBAIR",
          color = palette.green,
          fontFamily = CinzelFontFamily,
          fontWeight = FontWeight.Bold,
          fontSize = 18.sp,
          letterSpacing = 1.6.sp,
        )
        Text(
          state.signedInEmail.ifBlank { if (state.isOfflineSession) "Offline Local Workspace" else "Signed In" },
          color = palette.textMuted,
          fontSize = 11.5.sp,
        )
      }
      HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.45f))
      Spacer(Modifier.height(4.dp))

      DrawerGroupHeader("NAVIGATION")
      visibleTabs.forEach { tab ->
        val tabRoute = SarimRoute.routeForTab(tab)
        val isSelected = state.activeRoute == tabRoute
        val icon = when (tab) {
          MainTab.OVERVIEW -> SarimIconId.Overview
          MainTab.PRODUCTION -> SarimIconId.Production
          MainTab.SALES -> SarimIconId.Sales
          MainTab.CALCULATOR -> SarimIconId.Calculator
          MainTab.FACTORY -> SarimIconId.Factory
          MainTab.PAYMENTS -> SarimIconId.Payments
          MainTab.REP_SALES -> SarimIconId.RepSales
        }
        val label = if (tab == MainTab.PRODUCTION) "Production" else tab.title
        DrawerItemRow(
          label = label,
          icon = icon,
          selected = isSelected,
          testTag = "drawer_tab_${tab.name.lowercase()}",
          onClick = { onSelectTab(tab) },
        )
      }

      if (state.isAdmin) {
        Spacer(Modifier.height(6.dp))
        DrawerGroupHeader("DAILY WORK")
        val approvalsSelected = state.activeStandalone is StandaloneScreen.Approvals
        DrawerItemRow(
          label = "Approvals",
          icon = SarimIconId.Approvals,
          selected = approvalsSelected,
          badgeCount = pendingApprovals,
          testTag = "drawer_approvals",
          onClick = { onOpenStandalone(StandaloneScreen.Approvals) },
        )
        val ledgerSelected = state.activeStandalone is StandaloneScreen.DailyLedger
        DrawerItemRow(
          label = "Daily Ledger",
          icon = SarimIconId.DailyLedger,
          selected = ledgerSelected,
          testTag = "drawer_daily_ledger",
          onClick = { onOpenStandalone(StandaloneScreen.DailyLedger) },
        )
        val stockTransferSelected = state.activeStandalone is StandaloneScreen.StockTransfer
        DrawerItemRow(
          label = "Stock Transfer",
          icon = SarimIconId.StockTransfer,
          selected = stockTransferSelected,
          testTag = "drawer_stock_transfer",
          onClick = { onOpenStandalone(StandaloneScreen.StockTransfer) },
        )
        val payTransferSelected = state.activeStandalone is StandaloneScreen.PaymentTransfer
        DrawerItemRow(
          label = "Payment Transfer",
          icon = SarimIconId.PaymentTransfer,
          selected = payTransferSelected,
          testTag = "drawer_payment_transfer",
          onClick = { onOpenStandalone(StandaloneScreen.PaymentTransfer) },
        )

        Spacer(Modifier.height(6.dp))
        DrawerGroupHeader("RECORDS")
        val addEntitySelected = state.activeStandalone is StandaloneScreen.AddEntity
        DrawerItemRow(
          label = "Add Entity",
          icon = SarimIconId.AddEntity,
          selected = addEntitySelected,
          testTag = "drawer_add_entity",
          onClick = { onOpenStandalone(StandaloneScreen.AddEntity()) },
        )
        val addRawSelected = state.activeStandalone is StandaloneScreen.AddRawMaterial
        DrawerItemRow(
          label = "Add Raw Materials",
          icon = SarimIconId.RawMaterials,
          selected = addRawSelected,
          testTag = "drawer_add_raw_materials",
          onClick = { onOpenStandalone(StandaloneScreen.AddRawMaterial()) },
        )
        val formulaSelected = state.activeStandalone is StandaloneScreen.FormulaStore
        DrawerItemRow(
          label = "Formula Store",
          icon = SarimIconId.FormulaStore,
          selected = formulaSelected,
          testTag = "drawer_formula_store",
          onClick = { onOpenStandalone(StandaloneScreen.FormulaStore) },
        )
      }

      Spacer(Modifier.weight(1f))
      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
      Spacer(Modifier.height(4.dp))

      val settingsSelected = state.activeStandalone is StandaloneScreen.Settings
      DrawerItemRow(
        label = "Settings",
        icon = SarimIconId.Settings,
        selected = settingsSelected,
        testTag = "drawer_settings",
        onClick = { onOpenStandalone(StandaloneScreen.Settings) },
      )
      DrawerItemRow(
        label = "Logout",
        icon = SarimIconId.Logout,
        selected = false,
        tint = palette.red,
        testTag = "drawer_logout",
        onClick = onLogout,
      )
    }
  }
}

@Composable
private fun DrawerGroupHeader(title: String) {
  val palette = LocalSarimPalette.current
  Text(
    text = title,
    color = palette.textMuted,
    fontSize = 10.5.sp,
    fontWeight = FontWeight.Bold,
    letterSpacing = 1.1.sp,
    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
  )
}

@Composable
private fun DrawerItemRow(
  label: String,
  icon: SarimIconId,
  selected: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  tint: Color? = null,
  badgeCount: Int = 0,
  testTag: String = "drawer_item",
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val rowBg = if (selected) lerp(scheme.surfaceContainerHigh, palette.green, 0.20f) else Color.Transparent
  val fg = tint ?: if (selected) palette.green.readableOn(rowBg) else palette.textPrimary
  val badgeAccent = tint ?: if (selected) palette.green else palette.textMuted
  Surface(
    modifier = modifier
      .fillMaxWidth()
      .defaultMinSize(minHeight = 48.dp)
      .clip(RoundedCornerShape(50))
      .testTag(testTag)
      .clickable(onClick = onClick),
    shape = RoundedCornerShape(50),
    color = rowBg,
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      // Web icon on a soft tile: the tile and the icon fills get stronger when selected.
      val tileAccent = tint ?: palette.green
      Box(
        modifier = Modifier
          .size(34.dp)
          .clip(RoundedCornerShape(11.dp))
          .background(tileAccent.copy(alpha = if (selected) 0.24f else 0.12f)),
        contentAlignment = Alignment.Center,
      ) {
        SarimIcon(id = icon, size = 24.dp, selected = selected, accent = tint)
      }
      Text(
        text = label,
        color = fg,
        fontSize = 13.5.sp,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        modifier = Modifier.weight(1f),
      )
      if (badgeCount > 0) {
        SarimChip(badgeCount.toString(), palette.amber)
      }
    }
  }
}
