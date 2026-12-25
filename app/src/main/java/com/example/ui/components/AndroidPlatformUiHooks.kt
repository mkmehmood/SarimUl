package com.example.ui.components

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.location.Geocoder
import android.location.LocationManager
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.credentials.CredentialManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.util.resolveInsideDir
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.example.data.backup.BackupFiles
import com.example.data.remote.FirebaseSyncManager
import com.example.data.remote.UnifiedAuthOutcome
import com.example.util.security.AppLockGuard
import com.example.platform.AppUnlock
import com.example.platform.LocationHelper
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.example.ui.components.platform.AuthSignInOutcome
import com.example.ui.components.platform.SarimAuthController
import com.example.ui.components.platform.SarimPlatformUiHooks

/** Installs Android-specific UI hooks for back handling, biometric unlock, brand logo, auth, permissions, OSM maps, pickers, and backups. */
fun installAndroidPlatformUiHooks(appContext: Context) {
  SarimPlatformUiHooks.locationIsApproximate = false
  SarimPlatformUiHooks.platformBackHandler = { enabled, onBack ->
    BackHandler(enabled = enabled, onBack = onBack)
  }

  SarimPlatformUiHooks.rememberSplashUnlockController = { locked, onUnlocked ->
    val context = LocalContext.current
    var failures by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var retryTick by remember { mutableIntStateOf(0) }
    var retryDelayMs by remember { mutableLongStateOf(350L) }
    val currentOnUnlocked by rememberUpdatedState(onUnlocked)

    LaunchedEffect(locked, retryTick) {
      if (!locked) return@LaunchedEffect
      delay(retryDelayMs)
      if (busy) return@LaunchedEffect
      busy = true
      AppUnlock.authenticate(
        context,
        onSuccess = {
          busy = false
          failures = 0
          currentOnUnlocked()
        },
        onFailure = { kind, message ->
          busy = false
          when (kind) {
            AppUnlock.Failure.UNAVAILABLE -> {
              failures += 1
              if (failures == 1) {
                android.widget.Toast.makeText(
                  context,
                  message ?: "Strong biometric or device screen lock is required to unlock.",
                  android.widget.Toast.LENGTH_LONG,
                ).show()
              }
            }
            else -> {
              failures += 1
              // Say why on the first real failure (a cancelled prompt stays quiet).
              if (kind == AppUnlock.Failure.ERROR && failures == 1) {
                android.widget.Toast.makeText(context, message ?: "Authentication failed", android.widget.Toast.LENGTH_LONG).show()
              }
              if (failures < 5) {
                retryDelayMs = if (kind == AppUnlock.Failure.CANCELLED) 1200L else 2000L
                retryTick += 1
              }
            }
          }
        },
      )
    }

    DisposableEffect(locked) {
      onDispose { if (locked) AppUnlock.cancel() }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, locked) {
      val obs = LifecycleEventObserver { _, event ->
        if (locked && event == Lifecycle.Event.ON_RESUME && !busy) {
          failures = 0
          retryDelayMs = 250L
          retryTick += 1
        }
      }
      lifecycleOwner.lifecycle.addObserver(obs)
      onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    remember(locked) {
      {
        if (locked && !busy) {
          failures = 0
          retryDelayMs = 0L
          retryTick += 1
        }
      }
    }
  }

  // Prove the phone can unlock before the fingerprint lock is switched on.
  SarimPlatformUiHooks.rememberBiometricSetupVerifier = {
    val context = LocalContext.current
    val verify: (onResult: (Boolean, String?) -> Unit) -> Unit = { onResult ->
      AppUnlock.authenticate(
        context,
        onSuccess = { onResult(true, null) },
        onFailure = { kind, message ->
          when (kind) {
            AppUnlock.Failure.CANCELLED -> onResult(false, null)
            AppUnlock.Failure.UNAVAILABLE ->
              onResult(false, "This phone has no fingerprint, face or screen lock set up. Add one in the phone's Settings first.")
            AppUnlock.Failure.ERROR -> onResult(false, message ?: "Authentication failed.")
          }
        },
      )
    }
    verify
  }
  SarimPlatformUiHooks.splashQuoteStore = object : com.example.util.feedback.SplashQuoteStore {
    private val prefs = appContext.getSharedPreferences("splash_quotes", Context.MODE_PRIVATE)
    override fun get(key: String): String? = prefs.getString(key, null)
    override fun set(key: String, value: String) { prefs.edit().putString(key, value).apply() }
  }
  // brandLogo defaults in commonMain to Compose Multiplatform Res.drawable.brand_logo.
  SarimPlatformUiHooks.brandLogo = null

  SarimPlatformUiHooks.rememberAuthController = { cloud, onAuthSuccess ->
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }
    val syncManager = cloud as FirebaseSyncManager
    val currentOnAuthSuccess by rememberUpdatedState(onAuthSuccess)

    remember(context, credentialManager, syncManager) {
      SarimAuthController(
        supportsGoogleSignIn = true,
        attemptAutoSignIn = {
          syncManager.attemptAutoSignIn(
            context = context,
            credentialManager = credentialManager,
            scope = scope,
            onAuthSuccess = { currentOnAuthSuccess(syncManager.currentSyncUser()) },
            onUnauthenticated = {},
          )
        },
        signInWithEmailPassword = { email, password ->
          when (
            val outcome = syncManager.signInUnifiedWithEmailPassword(
              context = context,
              credentialManager = credentialManager,
              email = email,
              password = password,
            )
          ) {
            is UnifiedAuthOutcome.Success -> {
              currentOnAuthSuccess(syncManager.currentSyncUser())
              AuthSignInOutcome.Success
            }
            is UnifiedAuthOutcome.Cancelled -> AuthSignInOutcome.Cancelled(outcome.message)
            is UnifiedAuthOutcome.Failure -> AuthSignInOutcome.Failure(outcome.message)
          }
        },
        signInWithGoogle = { hintEmail, hintPassword, onSuccess, onError, onCancelled ->
          syncManager.onGoogleSignInClicked(
            context = context,
            credentialManager = credentialManager,
            scope = scope,
            onAuthSuccess = {
              onSuccess()
              currentOnAuthSuccess(syncManager.currentSyncUser())
            },
            onAuthError = onError,
            onAuthCancelled = onCancelled,
            hintEmail = hintEmail,
            hintPassword = hintPassword,
          )
        },
        sendPasswordReset = { targetEmail -> syncManager.sendPasswordReset(targetEmail) },
      )
    }
  }

  SarimPlatformUiHooks.rememberLocationSaveRunner = {
    val context = LocalContext.current
    var askedLocationOnce by remember { mutableStateOf(false) }
    var pendingSaveCallback by remember { mutableStateOf<(() -> Unit)?>(null) }
    val launcher = rememberLauncherForActivityResult(
      contract = ActivityResultContracts.RequestPermission(),
    ) { _ ->
      val run = pendingSaveCallback
      pendingSaveCallback = null
      run?.invoke()
    }
    remember(context) {
      { after ->
        if (!LocationHelper.hasLocationPermission(context) && !askedLocationOnce) {
          askedLocationOnce = true
          pendingSaveCallback = after
          launcher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
        } else {
          after()
        }
      }
    }
  }

  SarimPlatformUiHooks.rememberAddressLocator = { onResult ->
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    @SuppressLint("MissingPermission")
    fun fetchDeviceLocation() {
      scope.launch {
        onResult(null, "Locating GPS...")
        try {
          val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
          val loc = lm?.getLastKnownLocation(LocationManager.GPS_PROVIDER)
            ?: lm?.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
          if (loc == null) {
            onResult(null, "No cached GPS fix available right now.")
          } else {
            val resolved = withContext(Dispatchers.IO) {
              try {
                @Suppress("DEPRECATION")
                val list = Geocoder(context, Locale.getDefault()).getFromLocation(loc.latitude, loc.longitude, 1)
                list?.firstOrNull()?.let { addr ->
                  listOfNotNull(addr.subLocality, addr.locality, addr.adminArea).joinToString(", ")
                }
              } catch (_: Exception) {
                null
              }
            }
            val addr = resolved?.takeIf { it.isNotBlank() }
              ?: "${String.format(Locale.US, "%.4f", loc.latitude)}, ${String.format(Locale.US, "%.4f", loc.longitude)}"
            onResult(addr, "Location updated from GPS.")
          }
        } catch (e: Exception) {
          onResult(null, "Location unavailable: ${e.message ?: "error"}")
        }
      }
    }

    val permLauncher = rememberLauncherForActivityResult(
      contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
      if (granted) fetchDeviceLocation() else onResult(null, "Location permission denied.")
    }

    remember(context) {
      {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (granted) fetchDeviceLocation() else permLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
      }
    }
  }

  SarimPlatformUiHooks.decodeOsmTileBitmap = { bytes ->
    runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
  }

  SarimPlatformUiHooks.rememberBackupFilePicker = { onPicked, onError ->
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val openDocLauncher = rememberLauncherForActivityResult(
      contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
      if (uri != null) {
        scope.launch {
          try {
            val displayName = withContext(Dispatchers.IO) {
              context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
              } ?: uri.lastPathSegment
            }
            if (!displayName.isNullOrBlank() && !BackupFiles.hasBackupExtension(displayName)) {
              onError("Only encrypted .gznd backup files can be restored.")
              return@launch
            }
            val bytes = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } } ?: ByteArray(0)
            onPicked(displayName.orEmpty(), bytes)
          } catch (e: Exception) {
            onError(e.message ?: "Unable to read file.")
          }
        }
      }
    }
    remember(openDocLauncher) {
      {
        runCatching {
          AppLockGuard.suppressFor()
          openDocLauncher.launch(arrayOf("*/*"))
        }.onFailure { err ->
          onError(err.localizedMessage ?: "No file picker available.")
        }
      }
    }
  }

  SarimPlatformUiHooks.rememberBackupSaver = { preferDownloads, onSaved, onError ->
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pendingBackup by remember { mutableStateOf<ByteArray?>(null) }
    val createDocLauncher = rememberLauncherForActivityResult(
      contract = ActivityResultContracts.CreateDocument(if (preferDownloads) BackupFiles.MIME else "application/octet-stream"),
    ) { uri ->
      val bytes = pendingBackup
      pendingBackup = null
      if (uri != null && bytes != null) {
        scope.launch {
          try {
            withContext(Dispatchers.IO) {
              context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes); it.flush() }
            }
            onSaved("selected folder")
          } catch (e: Exception) {
            onError(e.message ?: "Unable to save backup file.")
          }
        }
      }
    }

    remember(context, preferDownloads, createDocLauncher) {
      { name, bytes ->
        if (preferDownloads) {
          scope.launch {
            val saved = withContext(Dispatchers.IO) { BackupFiles.saveToDownloads(context, name, bytes) }
            saved.fold(
              onSuccess = { where -> onSaved(where) },
              onFailure = {
                AppLockGuard.suppressFor()
                pendingBackup = bytes
                createDocLauncher.launch(name)
              },
            )
          }
        } else {
          runCatching {
            AppLockGuard.suppressFor()
            pendingBackup = bytes
            createDocLauncher.launch(name)
          }.onFailure { err ->
            pendingBackup = null
            onError(err.message ?: "Unable to open file saver.")
          }
        }
      }
    }
  }

  SarimPlatformUiHooks.shareBackupBytes = { fileName, bytes, chooserTitle ->
    runCatching {
      val dir = File(appContext.cacheDir, "exports").apply { mkdirs() }
      val safeName = com.example.util.security.SafeFileNames.sanitizeFileName(fileName, "backup.gznd")
      val file = com.example.util.security.SafeFileNames.resolveInsideDir(dir, safeName).apply { writeBytes(bytes) }
      val uri = FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", file)
      val intent = Intent(Intent.ACTION_SEND).apply {
        type = "application/octet-stream"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, safeName)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
      AppLockGuard.suppressFor()
      appContext.startActivity(Intent.createChooser(intent, chooserTitle).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
      ""
    }
  }

  SarimPlatformUiHooks.persistYearCloseBackup = { fileName, bytes ->
    withContext(Dispatchers.IO) {
      runCatching {
        val dir = File(appContext.filesDir, "year_close_backups").apply { mkdirs() }
        val safeName = com.example.util.security.SafeFileNames.sanitizeFileName(fileName, "year_close_backup.gznd")
        val file = com.example.util.security.SafeFileNames.resolveInsideDir(dir, safeName).apply { writeBytes(bytes) }
        file.absolutePath
      }
    }
  }

  SarimPlatformUiHooks.updateAccountPassword = { viewModel, acct, currentPassword, newPassword, onDismissDialog, onInlineError ->
    val credentialManager = CredentialManager.create(appContext)
    viewModel.updateRegisteredAccountPassword(
      context = appContext,
      credentialManager = credentialManager,
      acct = acct,
      currentPassword = currentPassword,
      newPassword = newPassword,
      onDismissDialog = onDismissDialog,
      onInlineError = onInlineError,
    )
  }
}
