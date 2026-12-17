package com.example.ui.shell

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.MainTab
import com.example.data.model.StandaloneScreen
import com.example.ui.components.LocalTopBarInset
import com.example.ui.components.SarimPlatformUiHooks
import com.example.ui.components.SarimToastHost
import com.example.ui.components.ShimmerHeading
import com.example.ui.components.SolarIcons
import com.example.ui.navigation.SarimNavAction
import com.example.ui.navigation.SarimNavHost
import com.example.ui.navigation.SarimRoute
import com.example.ui.navigation.rememberSarimNavController
import com.example.ui.theme.CinzelFontFamily
import com.example.ui.theme.LocalSarimPalette
import com.example.viewmodel.BaseLedgerViewModelFactory
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Shared multiplatform application shell used by both Android and Compose Desktop.
 * Adapts smoothly between a bottom [NavigationBar] on compact viewports (< 880.dp) and
 * a persistent [NavigationRail] on wide viewports (>= 880.dp), while keeping drawer access
 * and platform back handling via [SarimPlatformUiHooks].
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

  val isPrimaryHeader = SarimRoute.isTopBarPrimaryRoute(currentRoute)
  val subScreenTitle = SarimRoute.titleForRoute(
    route = currentRoute,
    isCloseFinYear = state.activeStandalone is StandaloneScreen.CloseFinancialYear,
  )
  val canNavigateBack = navController.canNavigateBack || !isPrimaryHeader
  val visibleTabs = state.visibleTabs()
  val pendingApprovals = state.approvals.count { it.status == "PENDING" }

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
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
      val showSideRail = maxWidth >= 880.dp
      val showBottomBar = !showSideRail && isPrimaryHeader && visibleTabs.size > 1 && currentRoute != SarimRoute.Ledger.route

      Scaffold(
        containerColor = palette.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
          Surface(
            color = scheme.surface,
            tonalElevation = 1.dp,
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(modifier = Modifier.fillMaxWidth()) {
              if (showDesktopHeaderActions) {
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .height(60.dp)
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
                      Icon(SolarIcons.ArrowBack, contentDescription = "Navigate back", tint = palette.textPrimary)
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
                        letterSpacing = 1.2.sp,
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
                      Icon(SolarIcons.Sync, contentDescription = "Sync pending data", tint = palette.green)
                    }
                  }

                  IconButton(
                    onClick = { viewModel.cycleTheme() },
                    modifier = Modifier.size(48.dp).testTag("header_theme_toggle"),
                  ) {
                    Icon(
                      SolarIcons.Palette,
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
                      SolarIcons.Settings,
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
                    .height(58.dp)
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
                      .padding(horizontal = 56.dp),
                  )

                  Row(
                    modifier = Modifier.align(Alignment.CenterEnd),
                    verticalAlignment = Alignment.CenterVertically,
                  ) {
                    if (state.pendingSyncCount > 0 && !state.isOfflineSession) {
                      IconButton(
                        onClick = { viewModel.syncDataNow() },
                        modifier = Modifier
                          .size(48.dp)
                          .testTag("header_sync_btn"),
                      ) {
                        Icon(SolarIcons.Sync, contentDescription = "Sync pending data", tint = palette.green)
                      }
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
                    .height(56.dp)
                    .padding(horizontal = if (SarimPlatformUiHooks.showHeaderBackButton && canNavigateBack) 6.dp else 16.dp),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  if (SarimPlatformUiHooks.showHeaderBackButton && canNavigateBack) {
                    IconButton(
                      onClick = { viewModel.closeStandalone() },
                      modifier = Modifier.size(48.dp).testTag("header_back_btn"),
                    ) {
                      Icon(
                        imageVector = SolarIcons.ArrowBack,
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
                    letterSpacing = 1.2.sp,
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
              HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.45f))
            }
          }
        },
        bottomBar = {
          if (showBottomBar) {
            SarimBottomNavigationBar(
              visibleTabs = visibleTabs,
              currentRoute = currentRoute,
              pendingApprovals = pendingApprovals,
              onSelectTab = { viewModel.selectTab(it) },
              onOpenMore = { scope.launch { drawerState.open() } },
            )
          }
        },
      ) { innerPadding ->
        CompositionLocalProvider(LocalTopBarInset provides 0.dp) {
          Row(
            modifier = Modifier
              .fillMaxSize()
              .padding(innerPadding)
              .consumeWindowInsets(innerPadding),
          ) {
            if (showSideRail) {
              SarimNavigationRail(
                state = state,
                currentRoute = currentRoute,
                onSelectTab = { viewModel.selectTab(it) },
                onOpenLedger = { viewModel.openStandalone(StandaloneScreen.DailyLedger) },
              )
              VerticalDivider(color = scheme.outlineVariant.copy(alpha = 0.45f))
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
      SarimToastHost(viewModel.toasts, modifier = Modifier.align(Alignment.TopCenter))
    }
  }
}

@Composable
private fun SarimBottomNavigationBar(
  visibleTabs: List<MainTab>,
  currentRoute: String,
  pendingApprovals: Int,
  onSelectTab: (MainTab) -> Unit,
  onOpenMore: () -> Unit,
) {
  val scheme = MaterialTheme.colorScheme
  val palette = LocalSarimPalette.current
  val primaryCore = remember(visibleTabs) {
    if (visibleTabs.size <= 5) {
      visibleTabs
    } else {
      val preferred = listOf(MainTab.OVERVIEW, MainTab.PRODUCTION, MainTab.SALES, MainTab.PAYMENTS)
      preferred.filter { it in visibleTabs }.ifEmpty { visibleTabs.take(4) }
    }
  }
  val hasOverflow = visibleTabs.size > primaryCore.size
  val overflowSelected = hasOverflow && visibleTabs.any { tab ->
    tab !in primaryCore && SarimRoute.routeForTab(tab) == currentRoute
  }

  Column(modifier = Modifier.fillMaxWidth()) {
    HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.45f))
    NavigationBar(
      containerColor = scheme.surface,
      contentColor = scheme.onSurface,
      tonalElevation = 0.dp,
    ) {
      primaryCore.forEach { tab ->
        val route = SarimRoute.routeForTab(tab)
        val selected = currentRoute == route
        val label = when (tab) {
          MainTab.PRODUCTION -> "Prod."
          MainTab.CALCULATOR -> "Calc."
          MainTab.REP_SALES -> "Reps"
          else -> tab.title
        }
        NavigationBarItem(
          selected = selected,
          onClick = { onSelectTab(tab) },
          icon = {
            Icon(
              imageVector = tab.railIcon(selected),
              contentDescription = tab.title,
            )
          },
          label = {
            Text(
              text = label,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              fontSize = 11.sp,
              fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            )
          },
          colors = NavigationBarItemDefaults.colors(
            selectedIconColor = scheme.onPrimaryContainer,
            selectedTextColor = palette.green,
            indicatorColor = scheme.primaryContainer,
            unselectedIconColor = palette.textMuted,
            unselectedTextColor = palette.textMuted,
          ),
          modifier = Modifier.testTag("nav_tab_${tab.name.lowercase()}"),
        )
      }
      if (hasOverflow) {
        NavigationBarItem(
          selected = overflowSelected,
          onClick = onOpenMore,
          icon = {
            if (pendingApprovals > 0) {
              BadgedBox(
                badge = {
                  Badge(containerColor = palette.amber, contentColor = Color.White) {
                    Text(pendingApprovals.toString(), fontSize = 9.sp)
                  }
                },
              ) {
                Icon(SolarIcons.Menu, contentDescription = "More tools and tabs")
              }
            } else {
              Icon(SolarIcons.Menu, contentDescription = "More tools and tabs")
            }
          },
          label = {
            Text(
              text = "More",
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              fontSize = 11.sp,
              fontWeight = if (overflowSelected) FontWeight.Bold else FontWeight.Medium,
            )
          },
          colors = NavigationBarItemDefaults.colors(
            selectedIconColor = scheme.onPrimaryContainer,
            selectedTextColor = palette.green,
            indicatorColor = scheme.primaryContainer,
            unselectedIconColor = palette.textMuted,
            unselectedTextColor = palette.textMuted,
          ),
          modifier = Modifier.testTag("nav_tab_more"),
        )
      }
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
    containerColor = scheme.surface,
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
        colors = NavigationRailItemDefaults.colors(
          selectedIconColor = scheme.onPrimaryContainer,
          selectedTextColor = palette.green,
          indicatorColor = scheme.primaryContainer,
          unselectedIconColor = palette.textMuted,
          unselectedTextColor = palette.textMuted,
        ),
        modifier = Modifier.testTag("rail_tab_${tab.name.lowercase()}"),
      )
    }
    if (state.isAdmin) {
      Spacer(Modifier.height(6.dp))
      HorizontalDivider(
        color = scheme.outlineVariant.copy(alpha = 0.45f),
        modifier = Modifier.widthIn(max = 48.dp).padding(vertical = 4.dp),
      )
      val ledgerSelected = currentRoute == SarimRoute.Ledger.route
      NavigationRailItem(
        selected = ledgerSelected,
        onClick = onOpenLedger,
        icon = {
          Icon(
            SolarIcons.MenuBook,
            contentDescription = "Daily Ledger",
          )
        },
        label = { Text("Ledger", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        colors = NavigationRailItemDefaults.colors(
          selectedIconColor = scheme.onPrimaryContainer,
          selectedTextColor = palette.green,
          indicatorColor = scheme.primaryContainer,
          unselectedIconColor = palette.textMuted,
          unselectedTextColor = palette.textMuted,
        ),
        modifier = Modifier.testTag("rail_ledger"),
      )
    }
  }
}

private fun MainTab.railIcon(selected: Boolean): ImageVector = when (this) {
  MainTab.OVERVIEW -> SolarIcons.Analytics
  MainTab.PRODUCTION -> SolarIcons.PrecisionManufacturing
  MainTab.SALES -> SolarIcons.PointOfSale
  MainTab.CALCULATOR -> SolarIcons.Calculate
  MainTab.FACTORY -> SolarIcons.Factory
  MainTab.PAYMENTS -> SolarIcons.AccountBalanceWallet
  MainTab.REP_SALES -> SolarIcons.LocalShipping
}


/**
 * Sidebar toggle: three solid rounded lines, large then small then medium (26 / 14 / 20dp), left-aligned.
 * Same 26dp-wide footprint and button slot as before.
 */
@Composable
fun SarimHamburgerIcon(tint: Color, modifier: Modifier = Modifier) {
  // Three round-capped outline lines, large / small / medium, in the Solar linear style (30dp = 26dp wide lines).
  Icon(
    imageVector = SolarIcons.Menu,
    contentDescription = "Open navigation menu",
    tint = tint,
    modifier = modifier.size(30.dp),
  )
}
