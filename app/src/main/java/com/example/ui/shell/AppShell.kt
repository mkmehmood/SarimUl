package com.example.ui.shell

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.data.model.StandaloneScreen
import com.example.ui.components.SarimChip
import com.example.ui.components.ShimmerHeading
import com.example.ui.navigation.SarimNavAction
import com.example.ui.navigation.SarimNavHost
import com.example.ui.navigation.SarimRoute
import com.example.ui.theme.CinzelFontFamily
import com.example.ui.theme.LocalSarimPalette
import com.example.viewmodel.BaseLedgerViewModel
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel
import kotlinx.coroutines.launch

@Composable
fun AppShell(
  state: SarimUiState,
  viewModel: SarimViewModel,
  onLogout: () -> Unit,
) {
  val palette = LocalSarimPalette.current
  val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
  val scope = rememberCoroutineScope()
  val snackbarHostState = remember { SnackbarHostState() }
  val navController = rememberNavController()

  val ledgerViewModel: BaseLedgerViewModel = viewModel(
    factory = remember(viewModel.repository) { com.example.viewmodel.BaseLedgerViewModelFactory(viewModel.repository) },
  )

  val initialRoute = remember { SarimRoute.routeForTab(state.activeTab) }
  val navBackStackEntry by navController.currentBackStackEntryAsState()
  val currentRoute = navBackStackEntry?.destination?.route ?: state.activeRoute

  LaunchedEffect(currentRoute) {
    viewModel.onNavRouteChanged(currentRoute)
  }

  LaunchedEffect(viewModel) {
    viewModel.navActions.collect { action ->
      when (action) {
        is SarimNavAction.Navigate -> {
          runCatching {
            val currentResolved = navController.currentBackStackEntry?.destination?.route
            if (currentResolved != action.route) {
              navController.navigate(action.route) {
                if (action.popUpToStart) {
                  popUpTo(navController.graph.findStartDestination().id) {
                    saveState = true
                  }
                  restoreState = true
                }
                launchSingleTop = true
              }
            }
          }.onFailure { err ->
            viewModel.postStatus(err.localizedMessage ?: "Unable to open screen")
          }
        }
        SarimNavAction.PopBack -> {
          if (!navController.popBackStack()) {
            val fallbackRoute = SarimRoute.fromRoute(SarimRoute.routeForTab(state.visibleTabs().first()))
              ?: SarimRoute.Dashboard
            viewModel.openRoute(fallbackRoute)
          }
        }
      }
    }
  }

  LaunchedEffect(state.statusMessage) {
    val msg = state.statusMessage
    if (!msg.isNullOrBlank()) {
      snackbarHostState.showSnackbar(msg)
      viewModel.clearStatusMessage()
    }
  }

  val isPrimaryHeader = SarimRoute.isTopBarPrimaryRoute(currentRoute)
  val subScreenTitle = SarimRoute.titleForRoute(
    route = currentRoute,
    isCloseFinYear = state.activeStandalone is StandaloneScreen.CloseFinancialYear,
  )

  ModalNavigationDrawer(
    drawerState = drawerState,
    gesturesEnabled = isPrimaryHeader,
    drawerContent = {
      SarimNavigationDrawerContent(
        state = state,
        onSelectTab = { tab ->
          scope.launch { drawerState.close() }
          viewModel.selectTab(tab)
        },
        onOpenRoute = { route ->
          scope.launch { drawerState.close() }
          viewModel.openRoute(route)
        },
        onOpenStandalone = { screen ->
          scope.launch { drawerState.close() }
          viewModel.openStandalone(screen)
        },
        onLogout = {
          scope.launch { drawerState.close() }
          onLogout()
        },
      )
    },
  ) {
    Scaffold(
      containerColor = palette.background,
      contentWindowInsets = WindowInsets.safeDrawing,
      snackbarHost = { SarimSnackbarHost(snackbarHostState) },
      topBar = {
        Column(modifier = Modifier.fillMaxWidth().background(palette.background)) {
          if (isPrimaryHeader && currentRoute != SarimRoute.Ledger.route) {
            // sys-header: hamburger left + shimmering signed-in name center
            Box(
              modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .height(56.dp)
                .padding(horizontal = 8.dp),
            ) {
              IconButton(
                onClick = { scope.launch { drawerState.open() } },
                modifier = Modifier
                  .align(Alignment.CenterStart)
                  .size(48.dp)
                  .testTag("hamburger_btn"),
              ) {
                Icon(Icons.Rounded.Menu, contentDescription = "Open navigation menu", tint = palette.textPrimary)
              }

              ShimmerHeading(
                text = state.signedInDisplayName,
                fontSizeSp = 17,
                modifier = Modifier
                  .align(Alignment.Center)
                  .padding(horizontal = 52.dp),
              )

              if (state.pendingSyncCount > 0 && !state.isOfflineSession) {
                IconButton(
                  onClick = { viewModel.syncDataNow() },
                  modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .size(48.dp)
                    .testTag("header_sync_btn"),
                ) {
                  Icon(Icons.Rounded.Sync, contentDescription = "Sync pending data", tint = palette.green)
                }
              }
            }
          } else if (SarimRoute.hidesHeaderTitle(currentRoute)) {
            // No title text on Customer / Entity / Rep Customer screens: keep only the status-bar gap.
            Spacer(Modifier.fillMaxWidth().statusBarsPadding().height(8.dp))
          } else if (currentRoute != SarimRoute.CloseFinancialYear.route) {
            // Standalone / Ledger screen header (left-aligned Cinzel title, no back arrow to match web)
            Box(
              modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .height(52.dp)
                .padding(horizontal = 16.dp),
            ) {
              Text(
                text = subScreenTitle ?: "DAILY LEDGER",
                color = palette.textPrimary,
                fontFamily = CinzelFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
                letterSpacing = 1.4.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.CenterStart),
              )
            }
          }

          // Offline / Pending Sync slim banner
          if (!state.isOnline || state.isOfflineSession || state.pendingSyncCount > 0 || state.failedOps.isNotEmpty()) {
            val scheme = MaterialTheme.colorScheme
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .background(scheme.surfaceContainer)
                .clickable { if (!state.isOfflineSession) viewModel.syncDataNow() }
                .padding(horizontal = 16.dp, vertical = 8.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                  Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (!state.isOnline || state.isOfflineSession) palette.amber else palette.green),
                )
                Text(
                  text = when {
                    !state.isOnline || state.isOfflineSession -> "Offline — changes saved locally"
                    state.pendingSyncCount == 0 && state.failedOps.isNotEmpty() -> "All caught up — some uploads need attention"
                    else -> "Cloud connected — tap to sync"
                  },
                  color = palette.textMuted,
                  fontSize = 11.5.sp,
                )
              }
              Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (state.failedOps.isNotEmpty()) {
                  SarimChip(
                    text = "${state.failedOps.size} failed op${if (state.failedOps.size != 1) "s" else ""}",
                    color = palette.red,
                    modifier = Modifier.clickable { viewModel.openFailedOps() }.testTag("failed_ops_badge"),
                  )
                }
                SarimChip(
                  text = "${state.pendingSyncCount} pending",
                  color = if (state.pendingSyncCount > 0) palette.amber else palette.green,
                )
              }
            }
            HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.4f))
          }
        }
      },
    ) { innerPadding ->
      Box(
        modifier = Modifier
          .fillMaxSize()
          .padding(innerPadding)
          .consumeWindowInsets(innerPadding),
        contentAlignment = Alignment.TopCenter,
      ) {
        Box(
          modifier = Modifier
            .fillMaxSize()
            .widthIn(max = 760.dp),
        ) {
          SarimNavHost(
            navController = navController,
            startDestination = initialRoute,
            state = state,
            viewModel = viewModel,
            ledgerViewModel = ledgerViewModel,
          )
        }
      }
    }
  }
}

private data class SnackbarStyle(
  val accent: Color,
  val icon: ImageVector,
  val label: String,
)

@Composable
private fun SarimSnackbarHost(hostState: SnackbarHostState) {
  val palette = LocalSarimPalette.current
  SnackbarHost(
    hostState = hostState,
    modifier = Modifier
      .navigationBarsPadding()
      .imePadding()
      .padding(horizontal = 16.dp, vertical = 12.dp),
  ) { data ->
    val msg = data.visuals.message
    val lower = msg.lowercase()
    val style = remember(msg, palette) {
      when {
        listOf("failed", "error", "invalid", "wrong", "denied", "unable", "could not", "couldn't").any { it in lower } ->
          SnackbarStyle(palette.red, Icons.Rounded.ErrorOutline, "Error")
        listOf("deleted", "removed", "suspended", "discarded", "offline", "warning", "blocked", "locked", "cannot", "can't", "already", "recycle bin").any { it in lower } ->
          SnackbarStyle(palette.amber, Icons.Rounded.WarningAmber, "Notice")
        listOf("repaired", "synced", "updated", "restored", "transferred", "reinstated", "refreshed", "reset", "exported", "shared", "copied").any { it in lower } ->
          SnackbarStyle(palette.cyan, Icons.Rounded.Sync, "Updated")
        else ->
          SnackbarStyle(palette.green, Icons.Rounded.CheckCircle, "Done")
      }
    }
    val topBg = lerp(palette.surfaceElevated, style.accent, if (palette.isDark) 0.18f else 0.10f)
    val botBg = lerp(palette.surface, style.accent, if (palette.isDark) 0.10f else 0.05f)
    val borderTint = lerp(palette.textPrimary.copy(alpha = 0.14f), style.accent, 0.35f)
    val cardShape = RoundedCornerShape(22.dp)
    Surface(
      modifier = Modifier
        .fillMaxWidth()
        .widthIn(max = 560.dp)
        .testTag("sarim_snackbar"),
      shape = cardShape,
      color = Color.Transparent,
      border = BorderStroke(1.dp, borderTint),
      shadowElevation = 12.dp,
    ) {
      Row(
        modifier = Modifier
          .background(Brush.verticalGradient(listOf(topBg, botBg)))
          .drawBehind {
            drawRect(
              brush = Brush.radialGradient(
                colors = listOf(style.accent.copy(alpha = if (palette.isDark) 0.16f else 0.10f), Color.Transparent),
                center = Offset.Zero,
                radius = size.width * 0.65f,
              ),
            )
          }
          .padding(start = 14.dp, top = 12.dp, bottom = 12.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Box(
          modifier = Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(style.accent.copy(alpha = if (palette.isDark) 0.20f else 0.14f)),
          contentAlignment = Alignment.Center,
        ) {
          Icon(style.icon, contentDescription = style.label, tint = style.accent, modifier = Modifier.size(20.dp))
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text(
            text = style.label.uppercase(),
            color = style.accent,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.8.sp,
          )
          Text(
            text = msg,
            color = palette.textPrimary,
            fontSize = 13.5.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Medium,
          )
        }
        data.visuals.actionLabel?.let { actionLabel ->
          TextButton(
            onClick = { data.performAction() },
            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
          ) {
            Text(actionLabel, color = style.accent, fontWeight = FontWeight.Bold)
          }
        }
        IconButton(
          onClick = { data.dismiss() },
          modifier = Modifier.size(48.dp).testTag("sarim_snackbar_dismiss"),
        ) {
          Icon(Icons.Rounded.Close, contentDescription = "Dismiss notification", tint = palette.textMuted, modifier = Modifier.size(18.dp))
        }
      }
    }
  }
}
