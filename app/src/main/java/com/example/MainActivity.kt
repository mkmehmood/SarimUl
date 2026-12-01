package com.example

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.credentials.CredentialManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.remote.SarimPush
import com.example.data.remote.authStateFlow
import com.example.ui.components.FullScreenPhotoViewer
import com.example.ui.components.GlassAlertDialog
import com.example.ui.components.FailedOpsDialog
import com.example.ui.components.InvoiceShareHost
import com.example.ui.components.PasswordResetDialog
import com.example.ui.shell.*
import com.example.ui.theme.SarimTheme
import com.example.viewmodel.SarimViewModel
import com.example.viewmodel.syncManager

class MainActivity : ComponentActivity() {
  /** Set when the user taps an approval or activity alert; consumed once the session is ready. */
  private var pendingPushTarget by mutableStateOf<com.example.data.remote.NotificationTarget?>(null)

  private fun readPushTap(intent: Intent?) {
    if (intent == null) return
    val parsedTarget = SarimPush.parseTarget(
      raw = intent.getStringExtra(SarimPush.EXTRA_TARGET),
      explicitKey = intent.getStringExtra(SarimPush.EXTRA_TARGET_KEY),
      explicitId = intent.getStringExtra(SarimPush.EXTRA_TARGET_ID),
    )
    val type = intent.getStringExtra(SarimPush.EXTRA_TYPE)
    when {
      parsedTarget != null -> {
        pendingPushTarget = parsedTarget
        intent.removeExtra(SarimPush.EXTRA_TARGET)
        intent.removeExtra(SarimPush.EXTRA_TARGET_KEY)
        intent.removeExtra(SarimPush.EXTRA_TARGET_ID)
        intent.removeExtra(SarimPush.EXTRA_TYPE)
      }
      type == SarimPush.TYPE_APPROVAL -> {
        pendingPushTarget = com.example.data.remote.NotificationTarget("view", "approvals")
        intent.removeExtra(SarimPush.EXTRA_TYPE)
      }
    }
  }

  /** An encrypted `.gznd` backup opened via "Open with" or the share sheet; restored once signed in. */
  private var pendingBackupImport by mutableStateOf<com.example.data.backup.IncomingBackup?>(null)

  /** A Firebase password-reset email link tapped on this phone (App Link); opened in the in-app reset dialog. */
  private var pendingResetLink by mutableStateOf<String?>(null)

  private fun readResetLinkIntent(intent: Intent?) {
    val url = intent?.dataString ?: return
    if (com.example.util.PasswordResetLinks.parse(url) == null) return
    // Consume so a rotation / resume doesn't re-open the dialog.
    intent.data = null
    intent.action = Intent.ACTION_MAIN
    pendingResetLink = url
  }

  private fun readBackupIntent(intent: Intent?) {
    val uri = com.example.data.backup.BackupFiles.uriFromIntent(intent) ?: return
    // Consume so a rotation / resume doesn't re-open the same file.
    intent?.data = null
    intent?.action = Intent.ACTION_MAIN
    lifecycleScope.launch {
      val file = withContext(Dispatchers.IO) { com.example.data.backup.BackupFiles.readIncoming(applicationContext, uri) }
      pendingBackupImport = file ?: com.example.data.backup.IncomingBackup(
        name = "",
        bytes = ByteArray(0),
        error = "The app couldn't read this file. Save it to your phone's Downloads, then use Backup & Restore > Restore from file.",
      )
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    readPushTap(intent)
    readResetLinkIntent(intent)
    readBackupIntent(intent)
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    com.example.ui.theme.installSarimFonts()
    com.example.ui.theme.installSarimWindowEffects()
    com.example.ui.components.installSarimPhotoAttachments()
    com.example.ui.components.installAndroidPlatformUiHooks(applicationContext)
    val appCtx = applicationContext
    com.example.util.SarimProductionPhotoShare.handler = { entries, hidden, resolve ->
      com.example.util.ProductionPhotoSharer.shareCaptionedPhotos(appCtx, entries, hidden, resolve)
    }
    if (savedInstanceState == null) { readPushTap(intent); readResetLinkIntent(intent); readBackupIntent(intent) }
    setContent {
      val viewModel: SarimViewModel = viewModel(factory = com.example.viewmodel.SarimViewModelFactory(application))
      val state by viewModel.uiState.collectAsStateWithLifecycle()
      val context = LocalContext.current
      val scope = rememberCoroutineScope()
      val credentialManager = remember(context) { CredentialManager.create(context) }

      val firebaseUser by remember { viewModel.syncManager.authStateFlow() }.collectAsStateWithLifecycle(
        initialValue = viewModel.syncManager.currentUser(),
      )

      LaunchedEffect(credentialManager) {
        viewModel.registerSignOutHandler {
          viewModel.syncManager.signOut(credentialManager, scope)
        }
      }

      LaunchedEffect(firebaseUser?.uid) {
        viewModel.onFirebaseAuthChanged(firebaseUser?.let { com.example.data.remote.FirebaseSyncUser(it) })
      }

      val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) viewModel.registerPush()
      }
      LaunchedEffect(state.isAuthenticated, state.isAdmin, state.isOfflineSession) {
        if (state.isAuthenticated && !state.isOfflineSession) {
          if (SarimPush.canPostNotifications(context)) {
            if (state.isAdmin) viewModel.registerPush()
          } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
          }
        }
      }
      LaunchedEffect(pendingPushTarget, state.isAuthenticated, state.isAdmin, state.isLockedByFingerprint, state.showSplash) {
        val target = pendingPushTarget
        if (target != null && state.isAuthenticated && !state.showSplash && !state.isLockedByFingerprint) {
          viewModel.openNotificationTarget(target)
          pendingPushTarget = null
        }
      }

      LaunchedEffect(pendingResetLink) {
        val link = pendingResetLink
        if (link != null) {
          viewModel.onPasswordResetLink(link)
          if (state.showSplash && !state.isLockedByFingerprint) {
            viewModel.dismissSplash()
          }
          pendingResetLink = null
        }
      }

      LaunchedEffect(pendingBackupImport, state.isAuthenticated, state.showSplash, state.isLockedByFingerprint) {
        val file = pendingBackupImport
        if (file != null && state.isAuthenticated && !state.showSplash && !state.isLockedByFingerprint) {
          viewModel.openBackupImport(file)
          pendingBackupImport = null
        }
      }

      val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
      DisposableEffect(lifecycleOwner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, event ->
          when (event) {
            androidx.lifecycle.Lifecycle.Event.ON_START ->
              viewModel.onAppForegroundChanged(true)
            androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
              viewModel.onAppForegroundChanged(false)
              viewModel.onAppBackgrounded(this@MainActivity.isChangingConfigurations)
            }
            androidx.lifecycle.Lifecycle.Event.ON_RESUME ->
              viewModel.onAppResumed()
            else -> Unit
          }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
      }
      LaunchedEffect(Unit) {
        while (true) {
          kotlinx.coroutines.delay(60_000L)
          viewModel.checkDateRollover()
        }
      }

      androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.foundation.LocalOverscrollFactory provides null,
      ) {
      val useDarkBars = com.example.ui.theme.resolveSarimDarkTheme(state.prefs.themeMode)
      val hostView = androidx.compose.ui.platform.LocalView.current
      if (!hostView.isInEditMode) {
        SideEffect {
          val controller = androidx.core.view.WindowCompat.getInsetsController(window, hostView)
          controller.isAppearanceLightStatusBars = !useDarkBars
          controller.isAppearanceLightNavigationBars = !useDarkBars
        }
      }
      SarimTheme(themeMode = state.prefs.themeMode, photoRenderer = com.example.ui.components.CoilPhotoRenderer) {
        when {
          // The splash doubles as the lock screen (web parity): same screen, fingerprint prompt over it.
          state.showSplash || (state.isLockedByFingerprint && state.isAuthenticated) -> {
            SplashScreen(
              onFinished = { viewModel.dismissSplash() },
              locked = state.isLockedByFingerprint && !state.showSplash,
              onUnlocked = { viewModel.unlockFingerprint() },
            )
          }
          !state.isAuthenticated -> {
            AuthScreen(
              savedEmail = state.prefs.savedEmail,
              cloud = viewModel.syncManager,
              authErrorMessage = state.authErrorMessage,
              onClearAuthError = { viewModel.clearAuthError() },
              onAuthSuccess = { user ->
                viewModel.onFirebaseAuthChanged(user ?: viewModel.syncManager.currentSyncUser())
              },
            )
          }
          else -> {
            key(firebaseUser?.uid ?: "offline") {
              AppShell(
                state = state,
                viewModel = viewModel,
                onLogout = {
                  viewModel.logout(
                    onPerformFirebaseSignOut = {
                      viewModel.syncManager.signOut(credentialManager, scope)
                    },
                  )
                },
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
