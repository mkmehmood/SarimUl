package com.example.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.example.data.local.DesktopDatabase
import com.example.ui.components.FailedOpsDialog
import com.example.ui.components.FullScreenPhotoViewer
import com.example.ui.components.GlassAlertDialog
import com.example.ui.components.InvoiceShareHost
import com.example.ui.components.PasswordResetDialog
import com.example.ui.shell.AppShell
import com.example.ui.shell.AuthScreen
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.SarimTheme
import com.example.viewmodel.SarimDependencies
import com.example.viewmodel.SarimViewModel
import java.awt.event.WindowEvent
import javax.imageio.ImageIO
import java.awt.event.WindowFocusListener
import kotlinx.coroutines.delay

/**
 * Desktop entry point: hosts the shared Compose Multiplatform [AuthScreen] and [AppShell],
 * powered by [SarimViewModel], Skiko photo rendering, and native AWT file dialogs.
 */
fun main() {
  installDesktopFonts()
  installDesktopBrandLogo()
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
    DisposableEffect(viewModel) {
      onDispose {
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
    LaunchedEffect(viewModel) { viewModel.dismissSplash() }
    LaunchedEffect(Unit) {
      while (true) {
        delay(60_000L)
        viewModel.checkDateRollover()
      }
    }

    Window(
      onCloseRequest = ::exitApplication,
      title = "Sarim — Gull & Zubair",
      icon = remember { appIconPainter() },
      // Phone-shaped window by default so the desktop app opens looking exactly like the Android app.
      state = rememberWindowState(width = 460.dp, height = 900.dp),
    ) {
      DisposableEffect(window, viewModel) {
        val listener = object : WindowFocusListener {
          override fun windowGainedFocus(e: WindowEvent?) {
            viewModel.onAppForegroundChanged(true)
            viewModel.onAppResumed()
          }
          override fun windowLostFocus(e: WindowEvent?) {
            viewModel.onAppForegroundChanged(false)
          }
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
