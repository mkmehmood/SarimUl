package com.example.ui.components

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.LocationManager
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.credentials.CredentialManager
import com.example.data.backup.BackupFiles
import com.example.util.AppLockGuard
import com.example.util.LocationHelper
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Installs Android-specific UI hooks for permissions, OSM maps, pickers, backups, and credentials. */
fun installAndroidPlatformUiHooks(appContext: Context) {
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

  SarimPlatformUiHooks.repMapCard = { mappedPins, dayPinsCount, selectedDateEpoch, selectedPinId, hideMoney, onSelectPin ->
    RepOsmMapCard(
      mappedPins = mappedPins,
      dayPinsCount = dayPinsCount,
      selectedDateEpoch = selectedDateEpoch,
      selectedPinId = selectedPinId,
      hideMoney = hideMoney,
      onSelectPin = onSelectPin,
    )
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
      val file = File(dir, fileName).apply { writeBytes(bytes) }
      val uri = FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", file)
      val intent = Intent(Intent.ACTION_SEND).apply {
        type = "application/octet-stream"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, fileName)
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
        val file = File(dir, fileName).apply { writeBytes(bytes) }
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
