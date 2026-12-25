package com.example.desktop

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.example.data.backup.BackupNames
import com.example.data.backup.IncomingBackup
import com.example.data.local.DesktopDatabase
import com.example.data.remote.notifications.NotificationTarget
import com.example.ui.components.dialogs.FailedOpsDialog
import com.example.ui.components.dialogs.FullScreenPhotoViewer
import com.example.ui.components.dialogs.GlassAlertDialog
import com.example.ui.components.platform.InvoiceShareHost
import com.example.ui.components.dialogs.PasswordResetDialog
import com.example.ui.components.platform.SarimPlatformUiHooks
import com.example.ui.shell.AppShell
import com.example.ui.shell.AuthScreen
import com.example.ui.shell.SplashScreen
import com.example.ui.theme.SarimTheme
import com.example.viewmodel.SarimDependencies
import com.example.viewmodel.SarimViewModel
import java.awt.event.WindowEvent
import java.awt.event.WindowFocusListener
import java.io.File
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlinx.coroutines.delay

/**
 * Desktop entry point: hosts the shared Compose Multiplatform [SplashScreen], [AuthScreen],
 * and [AppShell], powered by [SarimViewModel], bundled TTF typography, Skiko photo rendering,
 * Esc/back navigation, app lock, backup CLI opening, tray deep-linking, and native AWT dialogs.
 */
fun main(args: Array<String>) {
  DesktopFonts.install()
  com.example.util.OwnerFilePermissions.restrictDir(File(System.getProperty("user.home"), ".sarim"))
  val integrityReport = DesktopIntegrityGuard.verify()
  if (!integrityReport.isTrusted) {
    application {
      Window(
        onCloseRequest = ::exitApplication,
        title = "Sarim — Security Notice",
        icon = remember { appIconPainter() },
        state = rememberWindowState(width = 440.dp, height = 320.dp),
      ) {
        SarimTheme {
          Surface(modifier = Modifier.fillMaxSize()) {
            Column(
              modifier = Modifier.fillMaxSize().padding(24.dp),
              verticalArrangement = Arrangement.Center,
              horizontalAlignment = Alignment.CenterHorizontally,
            ) {
              Text("Security Verification Required", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
              Spacer(modifier = Modifier.height(10.dp))
              Text(
                "This Desktop instance detected an active debugger or instrumentation agent and was stopped.",
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
              )
              Spacer(modifier = Modifier.height(20.dp))
              Button(onClick = ::exitApplication) { Text("Exit") }
            }
          }
        }
      }
    }
    return
  }
  com.example.util.AppUpdater.platform = DesktopUpdatePlatform()
  val initialBackupArg = args.firstOrNull { arg ->
    val f = File(arg)
    f.isFile && f.canRead() && BackupNames.hasBackupExtension(f.name)
  }?.let { path ->
    runCatching {
      val f = File(path)
      IncomingBackup(name = f.name, bytes = f.readBytes())
    }.getOrNull()
  }
  application {
    val locationProvider = remember { DesktopLocationProvider() }
    val platform = remember(locationProvider) { DesktopPlatform(locationProvider = locationProvider) }
    val prefs = remember { DesktopPrefs() }
    val cloud = remember(platform, prefs) {
      DesktopFirebaseCloudBackend(
        config = DesktopFirebaseConfig.load(),
        onNetworkObserved = platform::reportNetworkState,
        onSelfPasswordUpdated = prefs::saveLockSecret,
        offlinePasswordVerifier = { uid, pw ->
          if (prefs.hasLockSecret(uid)) prefs.verifyLockSecret(uid, pw) else null
        },
      )
    }
    val viewModel = remember {
      installDesktopPlatformUiHooks(prefs = prefs, cloud = cloud, locationProvider = locationProvider)
      SarimViewModel(
        SarimDependencies(
          dao = DesktopDatabase.getInstance().dao(),
          prefs = prefs,
          cloud = cloud,
          platform = platform,
        ),
      ).also { vm ->
        SarimPlatformUiHooks.onPasteResetLink = { link -> vm.onPasswordResetLink(link) }
        platform.setBackgroundSyncHandler { vm.syncDataNow() }
      }
    }
    var pendingBackupImport by remember { mutableStateOf(initialBackupArg) }
    var pendingTrayTarget by remember { mutableStateOf<NotificationTarget?>(null) }

    DisposableEffect(viewModel) {
      SarimPlatformUiHooks.onPasteResetLink = { link -> viewModel.onPasswordResetLink(link) }
      onDispose {
        SarimPlatformUiHooks.onPasteResetLink = null
        viewModel.platform.release()
      }
    }

    val state by viewModel.uiState.collectAsState()
    val authUser by cloud.authStateFlow.collectAsState()

    LaunchedEffect(cloud) {
      viewModel.registerSignOutHandler { cloud.signOut() }
    }
    LaunchedEffect(authUser?.uid) {
      viewModel.onFirebaseAuthChanged(authUser)
    }
    LaunchedEffect(pendingBackupImport, state.isAuthenticated, state.showSplash, state.isLockedByFingerprint) {
      val file = pendingBackupImport
      if (file != null && state.isAuthenticated && !state.showSplash && !state.isLockedByFingerprint) {
        viewModel.openBackupImport(file)
        pendingBackupImport = null
      }
    }
    LaunchedEffect(pendingTrayTarget, state.isAuthenticated, state.showSplash, state.isLockedByFingerprint) {
      val target = pendingTrayTarget
      if (target != null && state.isAuthenticated && !state.showSplash && !state.isLockedByFingerprint) {
        viewModel.openNotificationTarget(target)
        pendingTrayTarget = null
      }
    }
    LaunchedEffect(Unit) {
      while (true) {
        delay(60_000L)
        viewModel.checkDateRollover()
      }
    }

    // Closing the window hides it to the system tray (when there is one) so background sync, alerts and buyer
    // insights keep running; "Quit" in the tray menu really exits.
    var windowVisible by remember { mutableStateOf(true) }
    LaunchedEffect(platform) {
      platform.setTrayHandlers(onOpen = { windowVisible = true }, onExit = ::exitApplication)
    }

    Window(
      visible = windowVisible,
      onCloseRequest = { if (platform.isTrayAvailable()) windowVisible = false else exitApplication() },
      title = "Sarim — Gull & Zubair",
      icon = remember { appIconPainter() },
      // Phone-shaped window by default so the desktop app opens looking cleanly proportioned like mobile.
      state = rememberWindowState(width = 460.dp, height = 900.dp),
      onPreviewKeyEvent = { event ->
        if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
          when {
            state.photoViewerUris.isNotEmpty() -> {
              viewModel.closePhotoViewer()
              true
            }
            state.activeDialog != null -> {
              viewModel.dismissDialog(state.activeDialog)
              true
            }
            state.showFailedOps && state.failedOps.isNotEmpty() -> {
              viewModel.closeFailedOps()
              true
            }
            state.passwordReset != null -> {
              viewModel.dismissPasswordReset()
              true
            }
            else -> dispatchDesktopBack()
          }
        } else {
          false
        }
      },
    ) {
      DisposableEffect(window, viewModel) {
        platform.setNotificationClickHandler { target ->
          SwingUtilities.invokeLater {
            window.isMinimized = false
            window.toFront()
            window.requestFocus()
            pendingTrayTarget = target
          }
        }
        val listener = object : WindowFocusListener {
          override fun windowGainedFocus(e: WindowEvent?) {
            viewModel.onAppForegroundChanged(true)
            viewModel.onAppResumed()
          }

          override fun windowLostFocus(e: WindowEvent?) {
            // Only treat losing focus outside all application windows (ignores Compose DropdownMenu/Dialog popups).
            if (e?.oppositeWindow == null) {
              viewModel.onAppForegroundChanged(false)
              viewModel.onAppBackgrounded(false)
            }
          }
        }
        window.addWindowFocusListener(listener)
        onDispose { window.removeWindowFocusListener(listener) }
      }

      com.example.ui.components.platform.AppUpdateAutoCheck(state.isAuthenticated, viewModel)

      SarimTheme(
        themeMode = state.prefs.themeMode,
        photoRenderer = SkikoPhotoRenderer,
      ) {
        Box(modifier = Modifier.fillMaxSize()) {
          when {
            state.showSplash || (state.isLockedByFingerprint && state.isAuthenticated) -> {
              SplashScreen(
                onFinished = { viewModel.dismissSplash() },
                // One splash: with the lock on, the cold-start splash itself waits for the unlock.
                locked = if (state.showSplash) viewModel.coldStartLockActive() else state.isLockedByFingerprint,
                onUnlocked = {
                  if (state.showSplash) viewModel.dismissSplash(alreadyUnlocked = true) else viewModel.unlockFingerprint()
                },
              )
            }
            !state.isAuthenticated -> {
              AuthScreen(
                savedEmail = state.prefs.savedEmail,
                cloud = cloud,
                authErrorMessage = state.authErrorMessage,
                onClearAuthError = { viewModel.clearAuthError() },
                onAuthSuccess = { user -> viewModel.onFirebaseAuthChanged(user) },
                onExit = ::exitApplication,
              )
            }
            else -> {
              key(authUser?.uid ?: "offline") {
                AppShell(
                  state = state,
                  viewModel = viewModel,
                  onLogout = {
                    viewModel.logout(onPerformFirebaseSignOut = { cloud.signOut() })
                  },
                  showDesktopHeaderActions = false,
                )
              }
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

/** The same artwork as the Android launcher icon (bundled in resources); null-safe so a missing file never blocks startup. */
private fun appIconPainter(): BitmapPainter? = runCatching {
  Thread.currentThread().contextClassLoader.getResourceAsStream("icon.png")!!.use { BitmapPainter(ImageIO.read(it).toComposeImageBitmap()) }
}.getOrNull()
