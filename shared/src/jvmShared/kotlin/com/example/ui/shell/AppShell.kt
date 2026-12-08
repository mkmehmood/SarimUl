package com.example.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.Calculate
import androidx.compose.material.icons.filled.Factory
import androidx.compose.material.icons.filled.LocalShipping
import androidx.compose.material.icons.filled.PointOfSale
import androidx.compose.material.icons.filled.PrecisionManufacturing
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.outlined.Calculate
import androidx.compose.material.icons.outlined.Factory
import androidx.compose.material.icons.outlined.LocalShipping
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PointOfSale
import androidx.compose.material.icons.outlined.PrecisionManufacturing
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.MainTab
import com.example.data.model.StandaloneScreen
import com.example.ui.components.LocalTopBarInset
import com.example.ui.components.SarimPlatformUiHooks
import com.example.ui.components.SarimToastHost
import com.example.ui.components.SarimToastLogic
import com.example.ui.components.ShimmerHeading
import com.example.ui.navigation.SarimNavAction
import com.example.ui.navigation.SarimNavHost
import com.example.ui.navigation.SarimRoute
import com.example.ui.navigation.rememberSarimNavController
import com.example.ui.theme.CinzelFontFamily
import com.example.ui.theme.LocalSarimPalette
import com.example.viewmodel.BaseLedgerViewModelFactory
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Shared multiplatform application shell used by both Android and Compose Desktop.
 * Adapts to wide screens (>= 880.dp) with a persistent NavigationRail while keeping
 * mobile navigation drawer gestures and platform back handling via [SarimPlatformUiHooks].
 */
@Composable
fun AppShell(
  state: SarimUiState,
  viewModel: SarimViewModel,
  onLogout: () -> Unit,
  showDesktopHeaderActions: Boolean = false,
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
  val scope = rememberCoroutineScope()
  val snackbarHostState = remember { SnackbarHostState() }

  val initialRoute = remember { SarimRoute.routeForTab(state.activeTab) }
  val navController = rememberSarimNavController(initialRoute)

  val ledgerViewModel = remember(viewModel.repository) {
    BaseLedgerViewModelFactory(viewModel.repository).createLedgerViewModel()
  }

  val currentRoute = navController.currentRoute

  LaunchedEffect(currentRoute) {
    viewModel.onNavRouteChanged(currentRoute)
  }

  LaunchedEffect(viewModel) {
    viewModel.navActions.collect { action ->
      when (action) {
        is SarimNavAction.Navigate -> navController.navigate(action)
        SarimNavAction.PopBack -> {
          if (!navController.popBack()) {
            val fallbackRoute = SarimRoute.fromRoute(SarimRoute.routeForTab(state.visibleTabs().first()))
              ?: SarimRoute.Dashboard
            if (currentRoute != fallbackRoute.route) {
              viewModel.openRoute(fallbackRoute)
            }
          }
        }
      }
    }
  }

  // Put the person back on the tab/detail screen they had open (limited navigation memory), once the app is
  // unlocked. The short delay lets the navigation collector above subscribe before the action is sent.
  val pendingRestore by viewModel.pendingRestore.collectAsState()
  LaunchedEffect(pendingRestore, state.isLockedByFingerprint, state.isAuthenticated) {
    if (pendingRestore != null && !state.isLockedByFingerprint && state.isAuthenticated) {
      delay(150)
      viewModel.applyPendingNavRestore()
    }
  }

  LaunchedEffect(state.statusMessage) {
    val msg = state.statusMessage
    if (!msg.isNullOrBlank()) {
      // The toast runs out on its own clock (shown as the thin line under the text), like the web app.
      coroutineScope {
        val closer = launch {
          delay(SarimToastLogic.durationMs(msg, SarimToastLogic.classify(msg)))
          snackbarHostState.currentSnackbarData?.dismiss()
        }
        snackbarHostState.showSnackbar(msg, duration = SnackbarDuration.Indefinite)
        closer.cancel()
      }
      viewModel.clearStatusMessage()
    }
  }

  val isPrimaryHeader = SarimRoute.isTopBarPrimaryRoute(currentRoute)
  val subScreenTitle = SarimRoute.titleForRoute(
    route = currentRoute,
    isCloseFinYear = state.activeStandalone is StandaloneScreen.CloseFinancialYear,
  )
  val canNavigateBack = navController.canNavigateBack || !isPrimaryHeader

  SarimPlatformUiHooks.platformBackHandler(drawerState.isOpen) {
    scope.launch { drawerState.close() }
  }
  SarimPlatformUiHooks.platformBackHandler(!drawerState.isOpen && canNavigateBack) {
    viewModel.closeStandalone()
  }

  ModalNavigationDrawer(
    drawerState = drawerState,
    gesturesEnabled = isPrimaryHeader || showDesktopHeaderActions,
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
    Box(modifier = Modifier.fillMaxSize()) {
      Scaffold(
        containerColor = palette.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
          val topBarShape = RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp)
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .shadow(6.dp, topBarShape, clip = false, ambientColor = palette.green.copy(alpha = 0.12f), spotColor = palette.green.copy(alpha = 0.12f))
              .clip(topBarShape)
              .background(palette.background.copy(alpha = 0.55f)),
          ) {
            if (showDesktopHeaderActions) {
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .statusBarsPadding()
                  .height(58.dp)
                  .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                IconButton(
                  onClick = { scope.launch { drawerState.open() } },
                  modifier = Modifier.size(48.dp).testTag("hamburger_btn"),
                ) {
                  SarimHamburgerIcon(tint = palette.green)
                }

                if (canNavigateBack) {
                  IconButton(
                    onClick = { viewModel.closeStandalone() },
                    modifier = Modifier.size(48.dp).testTag("header_back_btn"),
                  ) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Navigate back", tint = palette.textPrimary)
                  }
                }

                Box(
                  modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                  contentAlignment = if (isPrimaryHeader && currentRoute != SarimRoute.Ledger.route) Alignment.Center else Alignment.CenterStart,
                ) {
                  if (isPrimaryHeader && currentRoute != SarimRoute.Ledger.route) {
                    ShimmerHeading(
                      text = state.signedInDisplayName,
                      fontSizeSp = 17,
                    )
                  } else if (!SarimRoute.hidesHeaderTitle(currentRoute) && currentRoute != SarimRoute.CloseFinancialYear.route) {
                    Text(
                      text = subScreenTitle ?: "DAILY LEDGER",
                      color = palette.textPrimary,
                      fontFamily = CinzelFontFamily,
                      fontWeight = FontWeight.Bold,
                      fontSize = 18.sp,
                      letterSpacing = 1.4.sp,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                    )
                  }
                }

                if (state.pendingSyncCount > 0 && !state.isOfflineSession) {
                  IconButton(
                    onClick = { viewModel.syncDataNow() },
                    modifier = Modifier.size(48.dp).testTag("header_sync_btn"),
                  ) {
                    Icon(Icons.Outlined.Sync, contentDescription = "Sync pending data", tint = palette.green)
                  }
                }

                IconButton(
                  onClick = { viewModel.cycleTheme() },
                  modifier = Modifier.size(48.dp).testTag("header_theme_toggle"),
                ) {
                  Icon(
                    Icons.Outlined.Palette,
                    contentDescription = "Cycle color theme (${state.prefs.themeMode.name.lowercase()})",
                    tint = palette.textMuted,
                  )
                }

                IconButton(
                  onClick = { viewModel.openStandalone(StandaloneScreen.Settings) },
                  modifier = Modifier.size(48.dp).testTag("header_settings_btn"),
                ) {
                  val onSettings = currentRoute == SarimRoute.Settings.route
                  Icon(
                    if (onSettings) Icons.Filled.Settings else Icons.Outlined.Settings,
                    contentDescription = "Open settings",
                    tint = if (onSettings) palette.green else palette.textMuted,
                  )
                }
              }
            } else if (isPrimaryHeader && currentRoute != SarimRoute.Ledger.route) {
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
                  SarimHamburgerIcon(tint = palette.green)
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
                    Icon(Icons.Outlined.Sync, contentDescription = "Sync pending data", tint = palette.green)
                  }
                }
              }
            } else if (SarimRoute.hidesHeaderTitle(currentRoute)) {
              Spacer(Modifier.fillMaxWidth().statusBarsPadding().height(8.dp))
            } else if (currentRoute != SarimRoute.CloseFinancialYear.route) {
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .statusBarsPadding()
                  .height(52.dp)
                  .padding(horizontal = if (SarimPlatformUiHooks.showHeaderBackButton && canNavigateBack) 6.dp else 16.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                if (SarimPlatformUiHooks.showHeaderBackButton && canNavigateBack) {
                  IconButton(
                    onClick = { viewModel.closeStandalone() },
                    modifier = Modifier.size(48.dp).testTag("header_back_btn"),
                  ) {
                    Icon(
                      imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                      contentDescription = "Navigate back",
                      tint = palette.textPrimary,
                    )
                  }
                }
                Text(
                  text = subScreenTitle ?: "DAILY LEDGER",
                  color = palette.textPrimary,
                  fontFamily = CinzelFontFamily,
                  fontWeight = FontWeight.Bold,
                  fontSize = 18.sp,
                  letterSpacing = 1.4.sp,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
            }

            if (!state.isOnline || state.isOfflineSession || state.pendingSyncCount > 0 || state.failedOps.isNotEmpty()) {
              SarimSyncStatusStrip(
                state = state,
                onSyncClick = { viewModel.syncDataNow() },
                onFailedOpsClick = { viewModel.openFailedOps() },
              )
            }
          }
        },
      ) { innerPadding ->
        // On the phone's primary tabs the translucent bar floats over the content (list rows scroll beneath it).
        val overlayTopBar = !showDesktopHeaderActions && isPrimaryHeader && currentRoute != SarimRoute.Ledger.route
        val bodyPadding = if (overlayTopBar) {
          PaddingValues(bottom = innerPadding.calculateBottomPadding())
        } else innerPadding
        CompositionLocalProvider(LocalTopBarInset provides if (overlayTopBar) innerPadding.calculateTopPadding() else 0.dp) {
        BoxWithConstraints(
          modifier = Modifier
            .fillMaxSize()
            .padding(bodyPadding)
            .consumeWindowInsets(innerPadding),
        ) {
          val showSideRail = maxWidth >= 880.dp
          Row(modifier = Modifier.fillMaxSize()) {
            if (showSideRail) {
              SarimNavigationRail(
                state = state,
                currentRoute = currentRoute,
                onSelectTab = { viewModel.selectTab(it) },
                onOpenLedger = { viewModel.openStandalone(StandaloneScreen.DailyLedger) },
              )
              VerticalDivider(color = scheme.outlineVariant.copy(alpha = 0.35f))
            }

            Box(
              modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
              contentAlignment = Alignment.TopCenter,
            ) {
              Box(
                modifier = Modifier
                  .fillMaxSize()
                  .widthIn(max = if (showSideRail) 900.dp else 760.dp),
              ) {
                SarimNavHost(
                  navController = navController,
                  state = state,
                  viewModel = viewModel,
                  ledgerViewModel = ledgerViewModel,
                )
              }
            }
          }
        }
        }
      }
      SarimToastHost(snackbarHostState, modifier = Modifier.align(Alignment.TopCenter))
    }
  }
}

@Composable
private fun SarimNavigationRail(
  state: SarimUiState,
  currentRoute: String,
  onSelectTab: (MainTab) -> Unit,
  onOpenLedger: () -> Unit,
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val visibleTabs = state.visibleTabs()
  NavigationRail(
    containerColor = scheme.surfaceContainerLow,
    contentColor = palette.textPrimary,
    modifier = Modifier
      .fillMaxHeight()
      .verticalScroll(rememberScrollState())
      .padding(vertical = 8.dp),
  ) {
    visibleTabs.forEach { tab ->
      val route = SarimRoute.routeForTab(tab)
      val selected = currentRoute == route
      val label = if (tab == MainTab.PRODUCTION) "Prod." else tab.title
      NavigationRailItem(
        selected = selected,
        onClick = { onSelectTab(tab) },
        icon = { Icon(tab.railIcon(selected), contentDescription = tab.title) },
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        modifier = Modifier.testTag("rail_tab_${tab.name.lowercase()}"),
      )
    }
    if (state.isAdmin) {
      Spacer(Modifier.height(6.dp))
      HorizontalDivider(
        color = scheme.outlineVariant.copy(alpha = 0.4f),
        modifier = Modifier.widthIn(max = 48.dp).padding(vertical = 4.dp),
      )
      val ledgerSelected = currentRoute == SarimRoute.Ledger.route
      NavigationRailItem(
        selected = ledgerSelected,
        onClick = onOpenLedger,
        icon = {
          Icon(
            if (ledgerSelected) Icons.AutoMirrored.Filled.MenuBook else Icons.AutoMirrored.Outlined.MenuBook,
            contentDescription = "Daily Ledger",
          )
        },
        label = { Text("Ledger", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        modifier = Modifier.testTag("rail_ledger"),
      )
    }
  }
}

private fun MainTab.railIcon(selected: Boolean): ImageVector = when (this) {
  MainTab.OVERVIEW -> if (selected) Icons.Filled.Analytics else Icons.Outlined.Analytics
  MainTab.PRODUCTION -> if (selected) Icons.Filled.PrecisionManufacturing else Icons.Outlined.PrecisionManufacturing
  MainTab.SALES -> if (selected) Icons.Filled.PointOfSale else Icons.Outlined.PointOfSale
  MainTab.CALCULATOR -> if (selected) Icons.Filled.Calculate else Icons.Outlined.Calculate
  MainTab.FACTORY -> if (selected) Icons.Filled.Factory else Icons.Outlined.Factory
  MainTab.PAYMENTS -> if (selected) Icons.Filled.AccountBalanceWallet else Icons.Outlined.AccountBalanceWallet
  MainTab.REP_SALES -> if (selected) Icons.Filled.LocalShipping else Icons.Outlined.LocalShipping
}


/**
 * Sidebar toggle: three solid rounded lines, large then small then medium (26 / 14 / 20dp), left-aligned.
 * Same 26dp-wide footprint and button slot as before.
 */
@Composable
fun SarimHamburgerIcon(tint: Color, modifier: Modifier = Modifier) {
  Column(
    modifier = modifier.semantics { contentDescription = "Open navigation menu" },
    verticalArrangement = Arrangement.spacedBy(5.dp),
  ) {
    listOf(26.dp, 14.dp, 20.dp).forEach { w ->
      Box(
        Modifier
          .width(w)
          .height(2.5.dp)
          .clip(RoundedCornerShape(50))
          .background(tint),
      )
    }
  }
}
