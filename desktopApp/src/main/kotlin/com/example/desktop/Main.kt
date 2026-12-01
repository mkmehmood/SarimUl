package com.example.desktop

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.Badge
import androidx.compose.material.icons.rounded.Calculate
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Factory
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PointOfSale
import androidx.compose.material.icons.rounded.PrecisionManufacturing
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.example.data.local.DesktopDatabase
import com.example.data.model.MainTab
import com.example.data.model.StandaloneScreen
import com.example.ui.components.FailedOpsDialog
import com.example.ui.components.ForgotPasswordDialog
import com.example.ui.components.FullScreenPhotoViewer
import com.example.ui.components.GlassAlertDialog
import com.example.ui.components.InvoiceShareHost
import com.example.ui.components.PasswordResetDialog
import com.example.ui.components.SarimCallout
import com.example.ui.components.SarimPrimaryButton
import com.example.ui.components.SarimSecondaryButton
import com.example.ui.components.SarimTextField
import com.example.ui.components.ShimmerHeading
import com.example.ui.navigation.SarimNavAction
import com.example.ui.navigation.SarimRoute
import com.example.ui.shell.SarimNavigationDrawerContent
import com.example.ui.shell.SarimRouteContent
import com.example.ui.shell.SarimSnackbarHost
import com.example.ui.shell.SarimSyncStatusStrip
import java.awt.event.WindowEvent
import java.awt.event.WindowFocusListener
import com.example.ui.theme.CinzelFontFamily
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.SarimTheme
import com.example.viewmodel.BaseLedgerViewModelFactory
import com.example.viewmodel.SarimDependencies
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Desktop entry point: hosts the full Compose Multiplatform workspace powered by
 * the shared [SarimViewModel], shared screens, Skiko photo rendering, and native AWT file dialogs.
 */
fun main() {
  installDesktopPlatformUiHooks()
  application {
    val platform = remember { DesktopPlatform() }
    val cloud = remember(platform) {
      DesktopFirebaseCloudBackend(
        config = DesktopFirebaseConfig.load(),
        onNetworkObserved = platform::reportNetworkState,
      )
    }
    val viewModel = remember {
      SarimViewModel(
        SarimDependencies(
          dao = DesktopDatabase.getInstance().dao(),
          prefs = DesktopPrefs(),
          cloud = cloud,
          platform = platform,
        ),
      )
    }
    val ledgerViewModel = remember(viewModel.repository) {
      BaseLedgerViewModelFactory(viewModel.repository).createLedgerViewModel()
    }
    DisposableEffect(viewModel) {
      onDispose {
        viewModel.platform.release()
      }
    }

    val state by viewModel.uiState.collectAsState()
    val authUser by cloud.authStateFlow.collectAsState()
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(cloud) {
      viewModel.registerSignOutHandler { cloud.signOut() }
    }
    LaunchedEffect(authUser?.uid) {
      viewModel.onFirebaseAuthChanged(authUser)
    }
    LaunchedEffect(viewModel) { viewModel.dismissSplash() }
    LaunchedEffect(Unit) {
      while (true) {
        delay(60_000L)
        viewModel.checkDateRollover()
      }
    }
    LaunchedEffect(state.statusMessage) {
      val msg = state.statusMessage
      if (!msg.isNullOrBlank()) {
        snackbar.showSnackbar(msg)
        viewModel.clearStatusMessage()
      }
    }

    Window(
      onCloseRequest = ::exitApplication,
      title = "Sarim — Gull & Zubair",
      state = rememberWindowState(width = 1280.dp, height = 840.dp),
    ) {
      DisposableEffect(window, viewModel) {
        val listener = object : WindowFocusListener {
          override fun windowGainedFocus(e: WindowEvent?) {
            viewModel.onAppResumed()
          }
          override fun windowLostFocus(e: WindowEvent?) = Unit
        }
        window.addWindowFocusListener(listener)
        onDispose { window.removeWindowFocusListener(listener) }
      }

      SarimTheme(
        themeMode = state.prefs.themeMode,
        photoRenderer = SkikoPhotoRenderer,
      ) {
        Box(modifier = Modifier.fillMaxSize()) {
          when {
            state.showSplash -> {
              Box(modifier = Modifier.fillMaxSize().background(LocalSarimPalette.current.background))
            }
            !state.isAuthenticated -> {
              DesktopWorkspaceEntryScreen(
                savedEmail = state.prefs.savedEmail,
                authErrorMessage = state.authErrorMessage,
                cloud = cloud,
                onClearAuthError = { viewModel.clearAuthError() },
                onAuthSuccess = { user -> viewModel.onFirebaseAuthChanged(user) },
                onExit = ::exitApplication,
              )
            }
            else -> {
              DesktopShell(
                state = state,
                viewModel = viewModel,
                cloud = cloud,
                ledgerViewModel = ledgerViewModel,
                snackbarHostState = snackbar,
              )
            }
          }

          InvoiceShareHost(state = state, viewModel = viewModel)

          state.passwordReset?.let { reset ->
            PasswordResetDialog(
              state = reset,
              onSubmit = { pw, confirm -> viewModel.submitPasswordReset(pw, confirm) },
              onDismiss = { viewModel.dismissPasswordReset() },
            )
          }
          if (state.showFailedOps && state.failedOps.isNotEmpty()) {
            FailedOpsDialog(ops = state.failedOps, viewModel = viewModel)
          }
          state.activeDialog?.let { req ->
            GlassAlertDialog(
              request = req,
              onDismiss = { viewModel.dismissDialog(req) },
            )
          }
          if (state.photoViewerUris.isNotEmpty()) {
            FullScreenPhotoViewer(
              uris = state.photoViewerUris,
              initialIndex = state.photoViewerIndex,
              onClose = { viewModel.closePhotoViewer() },
            )
          }
        }
      }
    }
  }
}

@Composable
private fun DesktopShell(
  state: SarimUiState,
  viewModel: SarimViewModel,
  cloud: DesktopFirebaseCloudBackend,
  ledgerViewModel: com.example.viewmodel.BaseLedgerViewModel,
  snackbarHostState: SnackbarHostState,
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
  val scope = rememberCoroutineScope()

  val initialRoute = remember { SarimRoute.routeForTab(state.activeTab) }
  val backStack = remember { mutableStateListOf(initialRoute) }
  val currentRoute = backStack.lastOrNull() ?: initialRoute

  LaunchedEffect(currentRoute) {
    viewModel.onNavRouteChanged(currentRoute)
  }

  LaunchedEffect(viewModel) {
    viewModel.navActions.collect { action ->
      when (action) {
        is SarimNavAction.Navigate -> {
          val target = action.route
          if (action.popUpToStart) {
            backStack.clear()
            backStack.add(target)
          } else if (backStack.lastOrNull() != target) {
            backStack.add(target)
          }
        }
        SarimNavAction.PopBack -> {
          if (backStack.size > 1) {
            backStack.removeAt(backStack.lastIndex)
          } else {
            val fallback = SarimRoute.routeForTab(state.visibleTabs().first())
            if (currentRoute != fallback) {
              backStack.clear()
              backStack.add(fallback)
            }
          }
        }
      }
    }
  }

  val isPrimaryHeader = SarimRoute.isTopBarPrimaryRoute(currentRoute)
  val subScreenTitle = SarimRoute.titleForRoute(
    route = currentRoute,
    isCloseFinYear = state.activeStandalone is StandaloneScreen.CloseFinancialYear,
  )
  val canNavigateBack = backStack.size > 1 || !isPrimaryHeader

  ModalNavigationDrawer(
    drawerState = drawerState,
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
          viewModel.logout(onPerformFirebaseSignOut = { cloud.signOut() })
        },
      )
    },
  ) {
    Scaffold(
      containerColor = palette.background,
      snackbarHost = { SarimSnackbarHost(snackbarHostState) },
      topBar = {
        Column(modifier = Modifier.fillMaxWidth().background(palette.background)) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .height(58.dp)
              .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            IconButton(
              onClick = { scope.launch { drawerState.open() } },
              modifier = Modifier.size(48.dp).testTag("desktop_hamburger_btn"),
            ) {
              Icon(Icons.Rounded.Menu, contentDescription = "Open navigation menu", tint = palette.textPrimary)
            }

            if (canNavigateBack) {
              IconButton(
                onClick = { viewModel.closeStandalone() },
                modifier = Modifier.size(48.dp).testTag("desktop_back_btn"),
              ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Navigate back", tint = palette.textPrimary)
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

            IconButton(
              onClick = { viewModel.cycleTheme() },
              modifier = Modifier.size(48.dp).testTag("desktop_theme_toggle"),
            ) {
              Icon(
                Icons.Rounded.Palette,
                contentDescription = "Cycle color theme (${state.prefs.themeMode.name.lowercase()})",
                tint = palette.textMuted,
              )
            }

            IconButton(
              onClick = { viewModel.openStandalone(StandaloneScreen.Settings) },
              modifier = Modifier.size(48.dp).testTag("desktop_settings_btn"),
            ) {
              Icon(
                Icons.Rounded.Settings,
                contentDescription = "Open settings",
                tint = if (currentRoute == SarimRoute.Settings.route) palette.green else palette.textMuted,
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
      BoxWithConstraints(
        modifier = Modifier
          .fillMaxSize()
          .padding(innerPadding),
      ) {
        val showSideRail = maxWidth >= 880.dp
        Row(modifier = Modifier.fillMaxSize()) {
          if (showSideRail) {
            DesktopNavigationRail(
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
                .widthIn(max = 900.dp),
            ) {
              SarimRouteContent(
                route = currentRoute,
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
}

@Composable
private fun DesktopNavigationRail(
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
      val label = if (tab == MainTab.PRODUCTION) "Prod." else tab.title
      NavigationRailItem(
        selected = currentRoute == route,
        onClick = { onSelectTab(tab) },
        icon = { Icon(tab.desktopIcon(), contentDescription = tab.title) },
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
      NavigationRailItem(
        selected = currentRoute == SarimRoute.Ledger.route,
        onClick = onOpenLedger,
        icon = { Icon(Icons.AutoMirrored.Rounded.MenuBook, contentDescription = "Daily Ledger") },
        label = { Text("Ledger", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        modifier = Modifier.testTag("rail_ledger"),
      )
    }
  }
}

private val DESKTOP_EMAIL_REGEX = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")

@Composable
private fun DesktopWorkspaceEntryScreen(
  savedEmail: String,
  authErrorMessage: String?,
  cloud: DesktopFirebaseCloudBackend,
  onClearAuthError: () -> Unit,
  onAuthSuccess: (com.example.data.remote.SyncUser) -> Unit,
  onExit: () -> Unit,
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val scope = rememberCoroutineScope()
  var emailInput by remember(savedEmail) { mutableStateOf(savedEmail) }
  var passwordInput by remember { mutableStateOf("") }
  var passwordVisible by remember { mutableStateOf(false) }
  var isLoading by remember { mutableStateOf(false) }
  var errorMessage by remember { mutableStateOf(authErrorMessage.orEmpty()) }
  var infoMessage by remember { mutableStateOf("") }
  var showForgotPasswordDialog by remember { mutableStateOf(false) }

  LaunchedEffect(authErrorMessage) {
    if (!authErrorMessage.isNullOrBlank()) {
      errorMessage = authErrorMessage
    }
  }

  Box(
    modifier = Modifier
      .fillMaxSize()
      .background(palette.background)
      .padding(24.dp),
    contentAlignment = Alignment.Center,
  ) {
    Surface(
      modifier = Modifier.widthIn(max = 460.dp).fillMaxWidth(),
      shape = RoundedCornerShape(28.dp),
      color = scheme.surfaceContainerLow,
      border = BorderStroke(1.dp, palette.border),
      shadowElevation = 10.dp,
    ) {
      Column(
        modifier = Modifier.padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
      ) {
        Text(
          text = "GULL AND ZUBAIR",
          color = palette.green,
          fontFamily = CinzelFontFamily,
          fontWeight = FontWeight.Bold,
          fontSize = 20.sp,
          letterSpacing = 1.6.sp,
        )
        Text(
          text = "Sign in to your workspace",
          color = palette.textPrimary,
          fontSize = 18.sp,
          fontWeight = FontWeight.Bold,
        )
        Text(
          text = "Sign in with your approved account to sync records across Desktop and Android.",
          color = palette.textMuted,
          fontSize = 13.sp,
          lineHeight = 19.sp,
        )
        SarimTextField(
          value = emailInput,
          onValueChange = { emailInput = it; onClearAuthError() },
          label = "Email address",
          placeholder = "name@example.com",
          leadingIcon = Icons.Rounded.Email,
          keyboardType = KeyboardType.Email,
          testTag = "desktop_entry_email",
        )
        SarimTextField(
          value = passwordInput,
          onValueChange = { passwordInput = it; onClearAuthError() },
          label = "Password",
          placeholder = "Enter your password",
          leadingIcon = Icons.Rounded.Lock,
          keyboardType = KeyboardType.Password,
          isPassword = true,
          passwordVisible = passwordVisible,
          trailingContent = {
            IconButton(
              onClick = { passwordVisible = !passwordVisible },
              modifier = Modifier.minimumInteractiveComponentSize().testTag("desktop_toggle_password"),
            ) {
              Icon(
                imageVector = if (passwordVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                contentDescription = if (passwordVisible) "Hide password" else "Show password",
                tint = palette.textMuted,
              )
            }
          },
          testTag = "desktop_entry_password",
        )
        TextButton(
          onClick = {
            errorMessage = ""
            infoMessage = ""
            onClearAuthError()
            showForgotPasswordDialog = true
          },
          enabled = !isLoading,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("desktop_forgot_password"),
        ) {
          Text("Forgot password?", color = palette.cyan, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
        if (errorMessage.isNotBlank()) {
          SarimCallout(text = errorMessage, toneColor = palette.red)
        }
        if (infoMessage.isNotBlank()) {
          SarimCallout(text = infoMessage, toneColor = palette.green)
        }
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          SarimSecondaryButton(
            text = "Exit",
            onClick = onExit,
            modifier = Modifier.weight(1f),
            testTag = "desktop_entry_exit",
          )
          SarimPrimaryButton(
            text = if (isLoading) "Signing in..." else "Sign in",
            enabled = !isLoading,
            onClick = {
              errorMessage = ""
              infoMessage = ""
              onClearAuthError()
              val cleanEmail = emailInput.trim()
              if (cleanEmail.isEmpty() || !DESKTOP_EMAIL_REGEX.matches(cleanEmail)) {
                errorMessage = "Enter a valid email address."
                return@SarimPrimaryButton
              }
              if (passwordInput.length < 6) {
                errorMessage = "Password must be at least 6 characters."
                return@SarimPrimaryButton
              }
              isLoading = true
              scope.launch {
                cloud.signInWithEmailPassword(cleanEmail, passwordInput).fold(
                  onSuccess = { user ->
                    isLoading = false
                    onAuthSuccess(user)
                  },
                  onFailure = { err ->
                    isLoading = false
                    errorMessage = err.message ?: "Sign-in failed."
                  },
                )
              }
            },
            modifier = Modifier.weight(2f),
            testTag = "desktop_entry_open",
          )
        }
      }
    }
  }

  if (showForgotPasswordDialog) {
    ForgotPasswordDialog(
      initialEmail = emailInput,
      onSendReset = { targetEmail -> cloud.sendPasswordReset(targetEmail) },
      onDismiss = { showForgotPasswordDialog = false },
      onSent = { sentEmail ->
        showForgotPasswordDialog = false
        emailInput = sentEmail
        errorMessage = ""
        infoMessage = "Password reset email sent to $sentEmail."
      },
    )
  }
}

private fun MainTab.desktopIcon(): ImageVector = when (this) {
  MainTab.OVERVIEW -> Icons.Rounded.Dashboard
  MainTab.PRODUCTION -> Icons.Rounded.PrecisionManufacturing
  MainTab.SALES -> Icons.Rounded.PointOfSale
  MainTab.CALCULATOR -> Icons.Rounded.Calculate
  MainTab.FACTORY -> Icons.Rounded.Factory
  MainTab.PAYMENTS -> Icons.Rounded.AccountBalanceWallet
  MainTab.REP_SALES -> Icons.Rounded.Badge
}
