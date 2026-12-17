package com.example.ui.shell

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import com.example.ui.components.SarimAtelierStatusPill
import com.example.ui.components.SarimChip
import com.example.ui.components.SarimTonalIconBadge
import com.example.ui.components.SolarIcons
import com.example.ui.navigation.SarimRoute
import com.example.ui.theme.FrauncesFontFamily
import com.example.ui.theme.IbmPlexMonoFontFamily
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
      // Atelier Brand Header Card
      Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = scheme.surfaceContainer,
        border = BorderStroke(1.dp, palette.green.copy(alpha = 0.36f)),
      ) {
        Column(
          modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          SarimAtelierStatusPill(
            text = if (state.isOfflineSession) "Offline Workspace" else state.activeRoles.joinToString(" · ") { it.name },
            color = palette.green,
          )
          Text(
            "Gull & Zubair",
            color = palette.textPrimary,
            fontFamily = FrauncesFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 20.sp,
          )
          Text(
            state.signedInEmail.ifBlank { if (state.isOfflineSession) "Local device storage" else "Signed In" },
            color = palette.textMuted,
            fontFamily = IbmPlexMonoFontFamily,
            fontSize = 11.sp,
          )
        }
      }
      Spacer(Modifier.height(4.dp))

      DrawerGroupHeader("NAVIGATION")
      visibleTabs.forEach { tab ->
        val tabRoute = SarimRoute.routeForTab(tab)
        val isSelected = state.activeRoute == tabRoute
        val icon = when (tab) {
          MainTab.OVERVIEW -> SolarIcons.Analytics
          MainTab.PRODUCTION -> SolarIcons.PrecisionManufacturing
          MainTab.SALES -> SolarIcons.PointOfSale
          MainTab.CALCULATOR -> SolarIcons.Calculate
          MainTab.FACTORY -> SolarIcons.Factory
          MainTab.PAYMENTS -> SolarIcons.AccountBalanceWallet
          MainTab.REP_SALES -> SolarIcons.LocalShipping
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
          icon = SolarIcons.FactCheck,
          selected = approvalsSelected,
          badgeCount = pendingApprovals,
          testTag = "drawer_approvals",
          onClick = { onOpenStandalone(StandaloneScreen.Approvals) },
        )
        val ledgerSelected = state.activeStandalone is StandaloneScreen.DailyLedger
        DrawerItemRow(
          label = "Daily Ledger",
          icon = SolarIcons.MenuBook,
          selected = ledgerSelected,
          testTag = "drawer_daily_ledger",
          onClick = { onOpenStandalone(StandaloneScreen.DailyLedger) },
        )
        val stockTransferSelected = state.activeStandalone is StandaloneScreen.StockTransfer
        DrawerItemRow(
          label = "Stock Transfer",
          icon = SolarIcons.SwapHoriz,
          selected = stockTransferSelected,
          testTag = "drawer_stock_transfer",
          onClick = { onOpenStandalone(StandaloneScreen.StockTransfer) },
        )
        val payTransferSelected = state.activeStandalone is StandaloneScreen.PaymentTransfer
        DrawerItemRow(
          label = "Payment Transfer",
          icon = SolarIcons.CurrencyExchange,
          selected = payTransferSelected,
          testTag = "drawer_payment_transfer",
          onClick = { onOpenStandalone(StandaloneScreen.PaymentTransfer) },
        )

        Spacer(Modifier.height(6.dp))
        DrawerGroupHeader("RECORDS")
        val addEntitySelected = state.activeStandalone is StandaloneScreen.AddEntity
        DrawerItemRow(
          label = "Add Entity",
          icon = SolarIcons.AccountBalance,
          selected = addEntitySelected,
          testTag = "drawer_add_entity",
          onClick = { onOpenStandalone(StandaloneScreen.AddEntity()) },
        )
        val addRawSelected = state.activeStandalone is StandaloneScreen.AddRawMaterial
        DrawerItemRow(
          label = "Add Raw Materials",
          icon = SolarIcons.Inventory2,
          selected = addRawSelected,
          testTag = "drawer_add_raw_materials",
          onClick = { onOpenStandalone(StandaloneScreen.AddRawMaterial()) },
        )
        val formulaSelected = state.activeStandalone is StandaloneScreen.FormulaStore
        DrawerItemRow(
          label = "Formula Store",
          icon = SolarIcons.Science,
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
        icon = SolarIcons.Settings,
        selected = settingsSelected,
        testTag = "drawer_settings",
        onClick = { onOpenStandalone(StandaloneScreen.Settings) },
      )
      if (state.isAdmin) {
        DrawerItemRow(
          label = "Logout",
          icon = SolarIcons.Logout,
          selected = false,
          tint = palette.red,
          testTag = "drawer_logout",
          onClick = onLogout,
        )
      }
    }
  }
}

@Composable
private fun DrawerGroupHeader(title: String) {
  val palette = LocalSarimPalette.current
  Text(
    text = title,
    color = palette.textMuted,
    fontFamily = IbmPlexMonoFontFamily,
    fontSize = 10.sp,
    fontWeight = FontWeight.Bold,
    letterSpacing = 1.1.sp,
    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
  )
}

@Composable
private fun DrawerItemRow(
  label: String,
  icon: ImageVector,
  selected: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  tint: Color? = null,
  badgeCount: Int = 0,
  testTag: String = "drawer_item",
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val accent = tint ?: palette.green
  val rowBg = if (selected) lerp(scheme.surfaceContainerHigh, accent, 0.16f) else Color.Transparent
  val fg = tint ?: if (selected) accent.readableOn(rowBg) else palette.textPrimary
  val badgeAccent = tint ?: if (selected) accent else palette.textMuted
  Surface(
    modifier = modifier
      .fillMaxWidth()
      .defaultMinSize(minHeight = 48.dp)
      .clip(RoundedCornerShape(16.dp))
      .testTag(testTag)
      .clickable(onClick = onClick),
    shape = RoundedCornerShape(16.dp),
    color = rowBg,
    border = if (selected) BorderStroke(1.dp, accent.copy(alpha = 0.42f)) else null,
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      if (selected || tint != null) {
        SarimTonalIconBadge(
          icon = icon,
          accent = badgeAccent,
          size = 32.dp,
          iconSize = 17.dp,
          cornerRadius = 10.dp,
          contentDescription = null,
        )
      } else {
        Box(modifier = Modifier.size(32.dp), contentAlignment = Alignment.Center) {
          Icon(icon, contentDescription = null, tint = palette.textMuted, modifier = Modifier.size(18.dp))
        }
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
