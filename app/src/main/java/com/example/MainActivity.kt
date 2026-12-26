package com.example

import androidx.compose.ui.graphics.toArgb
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
import com.example.ui.components.dialogs.FullScreenPhotoViewer
import com.example.ui.components.dialogs.GlassAlertDialog
import com.example.ui.components.dialogs.FailedOpsDialog
import com.example.ui.components.platform.InvoiceShareHost
import com.example.ui.components.dialogs.PasswordResetDialog
import com.example.ui.components.SolarIcons
import com.example.ui.shell.*
import com.example.ui.theme.SarimTheme
import com.example.viewmodel.SarimViewModel
import com.example.viewmodel.syncManager

class MainActivity : ComponentActivity() {
  /** Verified on launch and every resume; blocks untrusted/tampered release binaries. */
  private var integrityReport by mutableStateOf(IntegrityReport(true, emptyList(), emptyList()))

  /** Set when the user taps an approval or activity alert; consumed once the session is ready. */
  private var pendingPushTarget by mutableStateOf<com.example.data.remote.notifications.NotificationTarget?>(null)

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
        pendingPushTarget = com.example.data.remote.notifications.NotificationTarget("view", "approvals")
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
    if (com.example.util.security.PasswordResetLinks.parse(url) == null) return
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
    com.example.util.AppUpdater.platform = com.example.platform.AndroidUpdatePlatform(applicationContext)
    val appCtx = applicationContext
    com.example.util.SarimProductionPhotoShare.handler = { entries, hidden, resolve ->
      com.example.sharing.ProductionPhotoSharer.shareCaptionedPhotos(appCtx, entries, hidden, resolve)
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
      com.example.ui.components.platform.AppUpdateAutoCheck(state.isAuthenticated, viewModel)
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

      var callStatusTick by remember { mutableIntStateOf(0) }
      val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        callStatusTick += 1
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
      // Keep call-overlay theme in sync with the user's selected theme.
      LaunchedEffect(state.prefs.themeMode) {
        com.example.calls.CallOverlay.cacheThemeMode(context, state.prefs.themeMode)
      }

      // Live Call Summary setup state: refreshed whenever the app resumes from Android Settings.
      var showCallSetup by remember { mutableStateOf(false) }
      var callStatus by remember { mutableStateOf(com.example.util.IncomingCallReceiver.checkStatus(context)) }
      var callPreviewMessage by remember { mutableStateOf<String?>(null) }
      var callPreviewBusy by remember { mutableStateOf(false) }
      var guidingSequence by remember { mutableStateOf(false) }
      val setupPrefs = remember(context) { context.getSharedPreferences("sarim_share", android.content.Context.MODE_PRIVATE) }

      fun refreshCallStatus(): com.example.util.CallSummaryStatus {
        val next = com.example.util.IncomingCallReceiver.checkStatus(context)
        callStatus = next
        return next
      }

      LaunchedEffect(callStatusTick) {
        if (callStatusTick > 0) refreshCallStatus()
      }

      fun launchAppSettings() {
        com.example.util.security.AppLockGuard.suppressFor()
        runCatching {
          context.startActivity(
            Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${context.packageName}")),
          )
        }
      }

      fun launchBatterySettings() {
        val pm = context.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager
        if (pm != null && !pm.isIgnoringBatteryOptimizations(context.packageName)) {
          com.example.util.security.AppLockGuard.suppressFor()
          runCatching {
            context.startActivity(
              Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:${context.packageName}")),
            )
          }.onFailure { launchAppSettings() }
        } else {
          launchAppSettings()
        }
      }

      val screeningRole = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val next = refreshCallStatus()
        if (guidingSequence) {
          when {
            !next.hasNotifications && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
              guidingSequence = false
              notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            !next.hasUnrestrictedBattery -> {
              guidingSequence = false
              launchBatterySettings()
            }
            else -> guidingSequence = false
          }
        }
      }
      fun askScreeningRole(chain: Boolean) {
        val rm = context.getSystemService(android.app.role.RoleManager::class.java)
        if (rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_CALL_SCREENING) &&
          !rm.isRoleHeld(android.app.role.RoleManager.ROLE_CALL_SCREENING)
        ) {
          guidingSequence = chain
          runCatching {
            com.example.util.security.AppLockGuard.suppressFor()
            screeningRole.launch(rm.createRequestRoleIntent(android.app.role.RoleManager.ROLE_CALL_SCREENING))
          }.onFailure {
            guidingSequence = false
            if (chain && !refreshCallStatus().hasUnrestrictedBattery) launchBatterySettings()
          }
          return
        }
        if (chain) {
          val next = refreshCallStatus()
          guidingSequence = false
          if (!next.hasNotifications && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
          } else if (!next.hasUnrestrictedBattery) {
            launchBatterySettings()
          }
        }
      }

      val redirectionRole = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        refreshCallStatus()
      }
      fun askRedirectionRole() {
        val rm = context.getSystemService(android.app.role.RoleManager::class.java)
        if (rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_CALL_REDIRECTION) &&
          !rm.isRoleHeld(android.app.role.RoleManager.ROLE_CALL_REDIRECTION)
        ) {
          runCatching {
            com.example.util.security.AppLockGuard.suppressFor()
            redirectionRole.launch(rm.createRequestRoleIntent(android.app.role.RoleManager.ROLE_CALL_REDIRECTION))
          }
        }
      }

      val overlaySettings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val next = refreshCallStatus()
        if (guidingSequence) {
          if (next.screeningRoleAvailable && !next.hasScreeningRole) {
            askScreeningRole(chain = true)
          } else if (!next.hasNotifications && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            guidingSequence = false
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
          } else if (!next.hasUnrestrictedBattery) {
            guidingSequence = false
            launchBatterySettings()
          } else {
            guidingSequence = false
          }
        }
      }
      fun askOverlayPermission(chain: Boolean) {
        if (!android.provider.Settings.canDrawOverlays(context)) {
          guidingSequence = chain
          runCatching {
            com.example.util.security.AppLockGuard.suppressFor()
            overlaySettings.launch(
              Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:${context.packageName}")),
            )
          }.onFailure {
            guidingSequence = false
            if (chain) askScreeningRole(chain = true)
          }
        } else if (chain) {
          askScreeningRole(chain = true)
        }
      }

      val callPermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val next = refreshCallStatus()
        if (guidingSequence) {
          if (!next.hasOverlay) askOverlayPermission(chain = true)
          else askScreeningRole(chain = true)
        }
      }
      fun askPhonePermissions(chain: Boolean) {
        guidingSequence = chain
        callPermissions.launch(com.example.util.IncomingCallReceiver.PERMISSIONS_TO_REQUEST)
      }
      fun runNextSetupStep() {
        val st = refreshCallStatus()
        when {
          !st.hasPhoneAndCallLog -> askPhonePermissions(chain = true)
          !st.hasOverlay -> askOverlayPermission(chain = true)
          st.screeningRoleAvailable && !st.hasScreeningRole -> askScreeningRole(chain = true)
          !st.hasContacts || !st.hasOutgoingCalls -> askPhonePermissions(chain = false)
          st.redirectionRoleAvailable && !st.hasRedirectionRole -> askRedirectionRole()
          !st.hasNotifications && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
            guidingSequence = false
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
          }
          !st.hasUnrestrictedBattery -> {
            guidingSequence = false
            launchBatterySettings()
          }
        }
      }

      val setupLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
      DisposableEffect(setupLifecycle) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, event ->
          if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) refreshCallStatus()
        }
        setupLifecycle.lifecycle.addObserver(obs)
        onDispose { setupLifecycle.lifecycle.removeObserver(obs) }
      }

      // Manual entry point & live subtitle hook for Settings > CALL POPUP SETUP.
      DisposableEffect(Unit) {
        com.example.ui.components.platform.SarimPlatformUiHooks.callPopupSetup = {
          refreshCallStatus()
          callPreviewMessage = null
          showCallSetup = true
        }
        com.example.ui.components.platform.SarimPlatformUiHooks.callPopupStatus = {
          callStatus.summaryText()
        }
        onDispose {
          com.example.ui.components.platform.SarimPlatformUiHooks.callPopupSetup = null
          com.example.ui.components.platform.SarimPlatformUiHooks.callPopupStatus = null
        }
      }

      // Admin and Rep accounts get the call popup (Rep only for the rep customers assigned to the logged-in account).
      val canUseCallPopup = state.isAdmin || com.example.data.model.UserRole.REP in state.activeRoles
      LaunchedEffect(state.isAuthenticated, canUseCallPopup, state.showSplash) {
        if (state.isAuthenticated && canUseCallPopup && !state.showSplash) {
          val st = refreshCallStatus()
          val dismissed = setupPrefs.getBoolean("callSummaryDismissed", false)
          if (!st.coreReady && !dismissed) {
            showCallSetup = true
          }
        }
      }

      if (showCallSetup && state.isAuthenticated && canUseCallPopup) {
        com.example.ui.components.CallSummarySetupDialog(
          status = callStatus,
          previewMessage = callPreviewMessage,
          isPreviewBusy = callPreviewBusy,
          onFixPhonePermissions = { askPhonePermissions(chain = false) },
          onFixOverlay = { askOverlayPermission(chain = false) },
          onFixScreeningRole = { askScreeningRole(chain = false) },
          onFixRedirectionRole = { askRedirectionRole() },
          onShareLog = {
            val log = com.example.calls.CallDiagnostics.read(context).ifBlank { "No call events recorded yet." }
            runCatching {
              com.example.util.security.AppLockGuard.suppressFor()
              context.startActivity(
                Intent.createChooser(
                  Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "Sarim call log")
                    putExtra(Intent.EXTRA_TEXT, log.takeLast(40_000))
                  },
                  "Share call log",
                ),
              )
            }
          },
          onFixNotifications = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
              notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
              launchAppSettings()
            }
          },
          onFixBattery = { launchBatterySettings() },
          onOpenAppSettings = { launchAppSettings() },
          onSetUpAll = { runNextSetupStep() },
          onPreview = {
            callPreviewBusy = true
            callPreviewMessage = null
            scope.launch {
              val preview = withContext(Dispatchers.IO) {
                com.example.util.IncomingCallReceiver.loadPreviewSummaries(context)
              }
              callPreviewBusy = false
              if (preview.isEmpty()) {
                callPreviewMessage = "Add a phone number to a customer or entity first, then tap Test popup."
              } else if (android.provider.Settings.canDrawOverlays(context)) {
                com.example.calls.CallOverlay.show(context, preview, isPreview = true) { ok ->
                  callPreviewMessage = if (ok) {
                    "Showing preview card for ${preview.first().name}. Drag vertically to move it, or tap Dismiss in the menu."
                  } else {
                    "Overlay was blocked by this device. Check Display over other apps and try again."
                  }
                }
              } else if (SarimPush.canPostNotifications(context)) {
                com.example.util.IncomingCallReceiver.showNotification(context, preview)
                callPreviewMessage = "Sent a fallback notification preview for ${preview.first().name}. Allow Display over other apps for the floating card."
              } else {
                callPreviewMessage = "Allow Display over other apps (or Notifications) first to preview the popup."
              }
            }
          },
          onDismiss = { dontAskAgain ->
            if (dontAskAgain && !callStatus.allReady) {
              setupPrefs.edit().putBoolean("callSummaryDismissed", true).apply()
            }
            showCallSetup = false
          },
        )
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
        // The window itself wears the app theme: its base colour (behind dialogs and system sheets) and the status /
        // navigation bar icon shade follow the chosen theme, not the phone's.
        val themePalette = com.example.ui.theme.LocalSarimPalette.current
        androidx.compose.runtime.SideEffect {
          window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(themePalette.background.toArgb()))
          val controller = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
          controller.isAppearanceLightStatusBars = !themePalette.isDark
          controller.isAppearanceLightNavigationBars = !themePalette.isDark
        }
        androidx.compose.runtime.CompositionLocalProvider(
          com.example.ui.components.platform.LocalSarimFeedback provides { kind, tone -> viewModel.platform.feedback(kind, tone) },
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
