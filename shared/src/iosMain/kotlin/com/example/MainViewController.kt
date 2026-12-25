package com.example

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.ComposeUIViewController
import com.example.data.local.IosDatabase
import com.example.data.local.IosPrefs
import com.example.data.remote.IosAuthSessionStore
import com.example.data.remote.firestore.SarimFirebaseRestConfig
import com.example.data.remote.firestore.SarimFirestoreRestClient
import com.example.ui.components.dialogs.FailedOpsDialog
import com.example.ui.components.dialogs.FullScreenPhotoViewer
import com.example.ui.components.dialogs.GlassAlertDialog
import com.example.ui.components.platform.InvoiceShareHost
import com.example.ui.components.IosPhotoRenderer
import com.example.ui.components.dialogs.PasswordResetDialog
import com.example.ui.components.platform.SarimPlatformUiHooks
import com.example.ui.components.installIosPlatformUiHooks
import com.example.ui.shell.AppShell
import com.example.ui.shell.AuthScreen
import com.example.ui.shell.SplashScreen
import com.example.ui.theme.SarimTheme
import com.example.viewmodel.SarimDependencies
import com.example.viewmodel.SarimViewModel
import kotlinx.coroutines.delay
import platform.UIKit.UIViewController

/**
 * Bridge allowing SwiftUI (`iOSApp.swift`) to forward App Links / custom URLs and
 * `scenePhase` foreground/background transitions into the active [SarimViewModel].
 */
object IosLifecycleBridge {
  private var viewModel: SarimViewModel? = null
  private var pendingUrl: String? = null

  internal fun attach(vm: SarimViewModel) {
    viewModel = vm
    pendingUrl?.let { url ->
      pendingUrl = null
      vm.onPasswordResetLink(url)
    }
  }

  fun openUrl(url: String) {
    val vm = viewModel
    if (vm != null) {
      vm.onPasswordResetLink(url)
    } else {
      pendingUrl = url
    }
  }

  fun onSceneActive() {
    viewModel?.onAppForegroundChanged(true)
    viewModel?.onAppResumed()
  }

  fun onSceneBackground() {
    viewModel?.onAppForegroundChanged(false)
    viewModel?.onAppBackgrounded(isChangingConfigurations = false)
  }
}

/**
 * UIKit entry point for `iosApp/ContentView.swift`.
 * Wires [IosDatabase], [IosPrefs], [SarimFirestoreRestClient] (shared Ktor Firestore client in commonMain),
 * [IosSarimPlatform], [installIosPlatformUiHooks], and [SarimViewModel] to launch the full app shell.
 */
/** One shared app graph per process, so a background wake-up and the UI use the same database, session and ViewModel. */
private class IosAppGraph(
  val platform: IosSarimPlatform,
  val cloud: SarimFirestoreRestClient,
  val viewModel: SarimViewModel,
)

private var iosAppGraph: IosAppGraph? = null

private fun obtainIosAppGraph(firebaseApiKey: String, firebaseProjectId: String): IosAppGraph {
  iosAppGraph?.let { return it }
  val platform = IosSarimPlatform()
  val db = IosDatabase.getInstance()
  val prefs = IosPrefs()
  installIosPlatformUiHooks(platform, prefs)
  com.example.security.IosIntegrityGuard.verify()
  val cloud = SarimFirestoreRestClient(
    config = SarimFirebaseRestConfig(
      apiKey = firebaseApiKey.trim(),
      projectId = firebaseProjectId.trim(),
    ),
    sessionStore = IosAuthSessionStore(),
    onNetworkObserved = { online -> platform.updateNetworkReachable(online) },
    onSelfPasswordUpdated = prefs::saveLockSecret,
    offlinePasswordVerifier = { uid, pw ->
      if (prefs.hasLockSecret(uid)) prefs.verifyLockSecret(uid, pw) else null
    },
  )
  val deps = SarimDependencies(
    dao = db.dao(),
    prefs = prefs,
    cloud = cloud,
    platform = platform,
  )
  val viewModel = SarimViewModel(deps)
  platform.setBackgroundSyncHandler { viewModel.runBackgroundRefresh {} }
  IosLifecycleBridge.attach(viewModel)
  SarimPlatformUiHooks.onPasteResetLink = { link -> viewModel.onPasswordResetLink(link) }
  return IosAppGraph(platform, cloud, viewModel).also { iosAppGraph = it }
}

/**
 * Called by the Swift `BGAppRefreshTask` handler when iOS wakes the app in the background: syncs pending changes, pulls
 * fresh data and re-learns buyer insights (local alerts). [completion] must be called so iOS can suspend the app again.
 */
fun runIosBackgroundRefresh(
  firebaseApiKey: String,
  firebaseProjectId: String,
  completion: () -> Unit,
) {
  val graph = obtainIosAppGraph(firebaseApiKey, firebaseProjectId)
  if (!graph.platform.isBuyerInsightsBackgroundEnabled()) {
    completion()
    return
  }
  graph.platform.ensureNotificationChannels()
  graph.viewModel.onFirebaseAuthChanged(graph.cloud.authStateFlow.value)
  graph.viewModel.runBackgroundRefresh(completion)
}

fun MainViewController(
  firebaseApiKey: String = "",
  firebaseProjectId: String = "",
): UIViewController {
  val graph = obtainIosAppGraph(firebaseApiKey, firebaseProjectId)
  val platform = graph.platform
  val cloud = graph.cloud
  val viewModel = graph.viewModel

  return ComposeUIViewController {
    val state by viewModel.uiState.collectAsState()
    val authUser by cloud.authStateFlow.collectAsState()

    LaunchedEffect(cloud) {
      platform.ensureNotificationChannels()
      viewModel.registerSignOutHandler { cloud.signOut() }
    }
    LaunchedEffect(authUser?.uid) {
      viewModel.onFirebaseAuthChanged(authUser)
    }
    LaunchedEffect(Unit) {
      while (true) {
        delay(60_000L)
        viewModel.checkDateRollover()
      }
    }

    SarimTheme(themeMode = state.prefs.themeMode, photoRenderer = IosPhotoRenderer) {
      Box(modifier = Modifier.fillMaxSize()) {
        when {
          state.showSplash || (state.isLockedByFingerprint && state.isAuthenticated) -> {
            SplashScreen(
              onFinished = { viewModel.dismissSplash() },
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
