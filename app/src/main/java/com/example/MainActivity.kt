package com.example

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.example.security.AndroidIntegrityGuard
import com.example.security.IntegrityReport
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
import com.example.ui.components.SolarIcons
import com.example.ui.shell.*
import com.example.ui.theme.SarimTheme
import com.example.viewmodel.SarimViewModel
import com.example.viewmodel.syncManager

class MainActivity : ComponentActivity() {
  /** Verified on launch and every resume; blocks untrusted/tampered release binaries. */
  private var integrityReport by mutableStateOf(IntegrityReport(true, emptyList(), emptyList()))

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

  override fun onResume() {
    super.onResume()
    integrityReport = AndroidIntegrityGuard.verify(applicationContext)
    if (integrityReport.isTrusted) {
      // Back from the "install unknown apps" screen: carry on with the downloaded update.
      com.example.util.AppUpdater.resumePendingInstall()
    }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    integrityReport = AndroidIntegrityGuard.verify(applicationContext)
    com.example.ui.theme.installSarimFonts()
    com.example.ui.theme.installSarimWindowEffects()
    com.example.ui.components.installSarimPhotoAttachments()
    com.example.ui.components.installAndroidPlatformUiHooks(applicationContext)
    com.example.util.AppUpdater.platform = com.example.util.AndroidUpdatePlatform(applicationContext)
    val appCtx = applicationContext
    com.example.util.SarimProductionPhotoShare.handler = { entries, hidden, resolve ->
      com.example.util.ProductionPhotoSharer.shareCaptionedPhotos(appCtx, entries, hidden, resolve)
    }
    if (savedInstanceState == null) { readPushTap(intent); readResetLinkIntent(intent); readBackupIntent(intent) }
    setContent {
      LaunchedEffect(Unit) {
        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
      }
      val report = integrityReport
      if (!report.isTrusted) {
        SarimTheme {
          Surface(modifier = Modifier.fillMaxSize()) {
            Column(
              modifier = Modifier.fillMaxSize().padding(28.dp),
              verticalArrangement = Arrangement.Center,
              horizontalAlignment = Alignment.CenterHorizontally,
            ) {
              Icon(
                imageVector = SolarIcons.Security,
                contentDescription = "Security verification alert",
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(56.dp),
              )
              Spacer(modifier = Modifier.height(16.dp))
              Text(
                text = "Security Verification Required",
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
              )
              Spacer(modifier = Modifier.height(8.dp))
              Text(
                text = "This copy of Sarim could not be verified. Please install the official release build on a clean device.",
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              Spacer(modifier = Modifier.height(24.dp))
              Button(
                onClick = { finishAffinity() },
                modifier = Modifier.testTag("integrity_exit_button"),
              ) {
                Text("Close App")
              }
            }
          }
        }
        return@setContent
      }
      val viewModel: SarimViewModel = viewModel(factory = com.example.viewmodel.SarimViewModelFactory(application))
      val state by viewModel.uiState.collectAsStateWithLifecycle()
      com.example.ui.components.AppUpdateAutoCheck(state.isAuthenticated, viewModel)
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
      // Caller summary popup: ask once (after sign-in, admins only) for the permissions that let us see who is calling
      // and for "Display over other apps" so the card can pop up over the call screen.
      // Last step: let the app run in the background so the popup also works when the app is closed.
      val batteryGuide = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
      fun askBatteryExemption() { batteryGuide.value = true }
      if (batteryGuide.value) {
        androidx.compose.material3.AlertDialog(
          onDismissRequest = { batteryGuide.value = false },
          title = { androidx.compose.material3.Text("Keep the call popup working") },
          text = {
            androidx.compose.material3.Text(
              "So the caller summary appears even when Sarim is closed, set this app to \"No restrictions\" " +
                "(Battery) and turn on \"Auto-start\" if your phone has it (Xiaomi, Oppo, Vivo, Huawei, Samsung).\n\n" +
                "Tap \"Allow\" for the quick battery prompt, or \"App settings\" to open this app's settings and choose " +
                "Battery > No restrictions / Unrestricted.",
            )
          },
          confirmButton = {
            androidx.compose.material3.TextButton(onClick = {
              batteryGuide.value = false
              val pm = context.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager
              if (pm != null && !pm.isIgnoringBatteryOptimizations(context.packageName)) {
                runCatching {
                  com.example.util.AppLockGuard.suppressFor()
                  context.startActivity(
                    Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:${context.packageName}")),
                  )
                }
              }
            }) { androidx.compose.material3.Text("Allow") }
          },
          dismissButton = {
            androidx.compose.material3.TextButton(onClick = {
              batteryGuide.value = false
              runCatching {
                com.example.util.AppLockGuard.suppressFor()
                context.startActivity(
                  Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${context.packageName}")),
                )
              }
            }) { androidx.compose.material3.Text("App settings") }
          },
        )
      }
      // Call-screening role ("Caller ID & spam app"): Android then tells the app about every call as it rings, even when closed.
      val screeningRole = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        askBatteryExemption()
      }
      fun askScreeningRole() {
        // Holding this role lets Android tell Sarim about every call (even when the app is closed) so the caller summary
        // popup is reliable. It makes Sarim the phone's \"Caller ID & spam app\"; it does no spam detection itself.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
          val rm = context.getSystemService(android.app.role.RoleManager::class.java)
          if (rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_CALL_SCREENING) &&
            !rm.isRoleHeld(android.app.role.RoleManager.ROLE_CALL_SCREENING)
          ) {
            runCatching {
              com.example.util.AppLockGuard.suppressFor()
              screeningRole.launch(rm.createRequestRoleIntent(android.app.role.RoleManager.ROLE_CALL_SCREENING))
            }.onFailure { askBatteryExemption() }
            return
          }
        }
        askBatteryExemption()
      }
      val overlaySettings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        askScreeningRole()
      }
      fun askOverlayPermission() {
        if (!android.provider.Settings.canDrawOverlays(context)) {
          runCatching {
            com.example.util.AppLockGuard.suppressFor()
            overlaySettings.launch(
              Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:${context.packageName}")),
            )
          }.onFailure { askScreeningRole() }
        } else {
          askScreeningRole()
        }
      }
      val callPermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        askOverlayPermission()
      }
      fun startCallSetup() {
        if (com.example.util.IncomingCallReceiver.hasPermissions(context)) askOverlayPermission()
        else callPermissions.launch(com.example.util.IncomingCallReceiver.PERMISSIONS)
      }
      // Manual entry point (Settings > Call popup setup) so the setup can always be re-run.
      androidx.compose.runtime.DisposableEffect(Unit) {
        com.example.ui.components.SarimPlatformUiHooks.callPopupSetup = { startCallSetup() }
        onDispose { com.example.ui.components.SarimPlatformUiHooks.callPopupSetup = null }
      }
      LaunchedEffect(state.isAuthenticated, state.isAdmin, state.showSplash) {
        if (state.isAuthenticated && state.isAdmin && !state.showSplash) {
          // Ask again on each app start until everything is granted (max 4 times), instead of once ever,
          // so an update or reinstall that reset the permissions does not leave the popup silently dead.
          val prefs = context.getSharedPreferences("sarim_share", android.content.Context.MODE_PRIVATE)
          val asked = prefs.getInt("callSummarySetupAsks", 0)
          val missing = !com.example.util.IncomingCallReceiver.hasPermissions(context) ||
            !android.provider.Settings.canDrawOverlays(context)
          if (missing && asked < 4) {
            prefs.edit().putInt("callSummarySetupAsks", asked + 1).apply()
            startCallSetup()
          } else if (!prefs.getBoolean("callSummaryPermissionAsked7", false)) {
            prefs.edit().putBoolean("callSummaryPermissionAsked7", true).apply()
            startCallSetup()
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

      // Limited navigation memory: remember the open tab/detail screen for a short while, so a relaunch after
      // Android reclaims the app (and the fingerprint prompt) lands back where the person was.
      val navMemory = remember { context.getSharedPreferences("nav_memory", android.content.Context.MODE_PRIVATE) }
      val pendingRestore by viewModel.pendingRestore.collectAsStateWithLifecycle()
      LaunchedEffect(Unit) {
        val raw = navMemory.getString("loc", null)
        val savedAt = navMemory.getLong("at", 0L)
        viewModel.offerLastBackgrounded(navMemory.getLong("bg", 0L))
        viewModel.offerNavMemory(if (raw != null && com.example.ui.navigation.NavMemory.isFresh(savedAt)) raw else null)
      }
      LaunchedEffect(state.activeTab, state.activeStandalone, state.isAuthenticated, state.showSplash, pendingRestore) {
        if (!state.isAuthenticated) {
          navMemory.edit().clear().apply() // signed out: never carry a location over to the next account
        } else if (!state.showSplash && pendingRestore == null) {
          val encoded = com.example.ui.navigation.NavMemory.encode(state.activeTab, state.activeStandalone)
          if (encoded == null) navMemory.edit().clear().apply()
          else navMemory.edit().putString("loc", encoded).putLong("at", System.currentTimeMillis()).apply()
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
              val stoppedAt = System.currentTimeMillis()
              navMemory.edit().putLong("bg", stoppedAt).also { if (navMemory.contains("loc")) it.putLong("at", stoppedAt) }.apply()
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
      SarimTheme(themeMode = state.prefs.themeMode, photoRenderer = com.example.ui.components.CoilPhotoRenderer) {
        androidx.compose.runtime.CompositionLocalProvider(
          com.example.ui.components.LocalSarimFeedback provides { kind, tone -> viewModel.platform.feedback(kind, tone) },
          com.example.ui.components.LocalSarimAppLocked provides state.isLockedByFingerprint,
        ) {
        when {
          // Cold start: the splash. With the lock on, this same splash waits for the fingerprint, so it is shown
          // once instead of splash + lock overlay.
          state.showSplash -> {
            SplashScreen(
              onFinished = { viewModel.dismissSplash() },
              locked = viewModel.coldStartLockActive(),
              onUnlocked = { viewModel.dismissSplash(alreadyUnlocked = true) },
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
            // The fingerprint lock covers the app instead of replacing it, so the open screen and its back stack
            // are still there, untouched, after unlocking. The overlay swallows touches and Back while it is up.
            if (state.isLockedByFingerprint) {
              BackHandler(enabled = true) { }
              Box(
                modifier = Modifier
                  .fillMaxSize()
                  .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
              ) {
                SplashScreen(
                  onFinished = {},
                  locked = true,
                  onUnlocked = { viewModel.unlockFingerprint() },
                )
              }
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
}
