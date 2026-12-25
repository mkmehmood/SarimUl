package com.example.ui.components

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.example.IosSarimPlatform
import com.example.platform.IosLocationHelper
import com.example.util.feedback.SplashQuoteStore
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.launch
import org.jetbrains.skia.Image
import platform.Foundation.NSData
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSURL
import platform.Foundation.NSUserDefaults
import platform.Foundation.NSUserDomainMask
import platform.Foundation.create
import platform.Foundation.dataWithContentsOfURL
import platform.Foundation.writeToFile
import platform.LocalAuthentication.LAContext
import platform.LocalAuthentication.LAPolicyDeviceOwnerAuthentication
import platform.UIKit.UIApplication
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UniformTypeIdentifiers.UTTypeData
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import com.example.ui.components.platform.AuthSignInOutcome
import com.example.ui.components.platform.SarimAuthController
import com.example.ui.components.platform.SarimPhotoAttachments
import com.example.ui.components.platform.SarimPlatformUiHooks

private class IosBackEntry(var enabled: Boolean, var onBack: () -> Unit)
private val iosBackStack = mutableListOf<IosBackEntry>()

/** Dispatches header/gesture back navigation to the innermost active composable handler on iOS. */
fun dispatchIosBack(): Boolean {
  val target = iosBackStack.lastOrNull { it.enabled } ?: return false
  target.onBack()
  return true
}

/**
 * Installs full native iOS UI hooks matching Android and Desktop parity:
 * LIFO back stack, LocalAuthentication (Face ID / Touch ID / passcode), CoreLocation + CLGeocoder,
 * Skia OSM tile decoder, UIDocumentPicker backup import/export, quotes, and password updates.
 */
@OptIn(ExperimentalForeignApi::class)
fun installIosPlatformUiHooks(
  platform: IosSarimPlatform,
  prefs: com.example.data.local.IosPrefs? = null,
) {
  SarimPlatformUiHooks.showHeaderBackButton = true
  SarimPlatformUiHooks.locationIsApproximate = false
  // brandLogo automatically falls back to shared Compose Multiplatform Res.drawable.brand_logo.
  SarimPlatformUiHooks.brandLogo = null

  SarimPlatformUiHooks.rememberAuthController = { backend, onAuthSuccess ->
    val currentOnAuthSuccess by rememberUpdatedState(onAuthSuccess)
    remember(backend, prefs) {
      SarimAuthController(
        supportsGoogleSignIn = false,
        attemptAutoSignIn = {},
        signInWithEmailPassword = { email, password ->
          backend.signInWithCredentials(email.trim(), password).fold(
            onSuccess = { user ->
              prefs?.saveLockSecret(user.uid, password)
              currentOnAuthSuccess(user)
              AuthSignInOutcome.Success
            },
            onFailure = { err ->
              AuthSignInOutcome.Failure(err.message ?: "Sign-in failed.")
            },
          )
        },
        signInWithGoogle = null,
        sendPasswordReset = { targetEmail -> backend.sendPasswordReset(targetEmail) },
      )
    }
  }

  SarimPhotoAttachments.bar = { photoUris, onAddUris, onClearAll, onViewPhotos, modifier, onError, compact ->
    IosPhotoAttachmentBar(photoUris, onAddUris, onClearAll, onViewPhotos, modifier, onError, compact)
  }

  com.example.util.SarimProductionPhotoShare.handler = { entries, privacyHidden, resolve ->
    shareIosCaptionedPhotos(platform, entries, privacyHidden, resolve)
  }

  SarimPlatformUiHooks.platformBackHandler = { enabled, onBack ->
    val entry = remember { IosBackEntry(enabled, onBack) }
    entry.enabled = enabled
    entry.onBack = onBack
    DisposableEffect(entry) {
      iosBackStack.add(entry)
      onDispose { iosBackStack.remove(entry) }
    }
  }

  SarimPlatformUiHooks.splashQuoteStore = object : SplashQuoteStore {
    private val defaults = NSUserDefaults.standardUserDefaults
    override fun get(key: String): String? = defaults.stringForKey("sarim.quote.$key")
    override fun set(key: String, value: String) {
      defaults.setObject(value, forKey = "sarim.quote.$key")
    }
  }

  SarimPlatformUiHooks.decodeOsmTileBitmap = { bytes ->
    runCatching { Image.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()
  }

  SarimPlatformUiHooks.rememberLocationSaveRunner = { { after -> after() } }

  SarimPlatformUiHooks.rememberAddressLocator = { onResult ->
    val scope = rememberCoroutineScope()
    val currentOnResult by rememberUpdatedState(onResult)
    remember {
      {
        scope.launch {
          currentOnResult(null, "Locating current GPS address...")
          val (addr, status) = IosLocationHelper.resolveCurrentAddress()
          currentOnResult(addr, status)
        }
      }
    }
  }

  SarimPlatformUiHooks.rememberSplashUnlockController = { locked, onUnlocked ->
    val trigger = remember(locked) {
      {
        if (locked) {
          val ctx = LAContext()
          if (ctx.canEvaluatePolicy(LAPolicyDeviceOwnerAuthentication, error = null)) {
            ctx.evaluatePolicy(
              LAPolicyDeviceOwnerAuthentication,
              localizedReason = "Unlock Sarim business ledger",
            ) { success, _ ->
              if (success) {
                dispatch_async(dispatch_get_main_queue()) { onUnlocked() }
              }
            }
          } else {
            onUnlocked()
          }
        }
      }
    }
    LaunchedEffect(locked) {
      if (locked) trigger()
    }
    trigger
  }

  SarimPlatformUiHooks.rememberBiometricSetupVerifier = {
    { onResult ->
      val ctx = LAContext()
      if (!ctx.canEvaluatePolicy(LAPolicyDeviceOwnerAuthentication, error = null)) {
        onResult(false, "Set up Face ID, Touch ID, or a device passcode in iOS Settings first.")
      } else {
        ctx.evaluatePolicy(
          LAPolicyDeviceOwnerAuthentication,
          localizedReason = "Verify identity to enable app lock",
        ) { success, _ ->
          dispatch_async(dispatch_get_main_queue()) {
            onResult(success, if (success) null else "Authentication cancelled.")
          }
        }
      }
    }
  }

  SarimPlatformUiHooks.rememberBackupFilePicker = { onPicked, onError ->
    val currentOnPicked by rememberUpdatedState(onPicked)
    val currentOnError by rememberUpdatedState(onError)
    remember {
      {
        dispatch_async(dispatch_get_main_queue()) {
          val root = UIApplication.sharedApplication.keyWindow?.rootViewController
          if (root == null) {
            currentOnError("Unable to present file picker.")
            return@dispatch_async
          }
          val picker = UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeData))
          val delegate = object : NSObject(), UIDocumentPickerDelegateProtocol {
            override fun documentPicker(
              controller: UIDocumentPickerViewController,
              didPickDocumentsAtURLs: List<*>,
            ) {
              activePickerDelegate = null
              val url = didPickDocumentsAtURLs.firstOrNull() as? NSURL ?: return
              val accessing = url.startAccessingSecurityScopedResource()
              try {
                val data = NSData.dataWithContentsOfURL(url)
                if (data == null) {
                  currentOnError("Unable to read selected backup file.")
                  return
                }
                val bytes = data.bytes?.readBytes(data.length.toInt()) ?: ByteArray(0)
                val name = url.lastPathComponent ?: "backup.gznd"
                currentOnPicked(name, bytes)
              } finally {
                if (accessing) url.stopAccessingSecurityScopedResource()
              }
            }

            override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) {
              activePickerDelegate = null
            }
          }
          activePickerDelegate = delegate
          picker.delegate = delegate
          root.presentViewController(picker, animated = true, completion = null)
        }
      }
    }
  }

  SarimPlatformUiHooks.rememberBackupSaver = { preferDownloads, onSaved, onError ->
    val currentOnSaved by rememberUpdatedState(onSaved)
    val currentOnError by rememberUpdatedState(onError)
    remember(preferDownloads) {
      { name, bytes ->
        runCatching { writeIosBackupFile(name, bytes) }
          .fold(
            onSuccess = { path ->
              if (!preferDownloads) {
                platform.presentShareSheet(listOf(NSURL.fileURLWithPath(path)))
              }
              currentOnSaved(path)
            },
            onFailure = { err ->
              currentOnError(err.message ?: "Unable to save backup file.")
            },
          )
      }
    }
  }

  SarimPlatformUiHooks.shareBackupBytes = { fileName, bytes, _ ->
    runCatching {
      val path = writeIosBackupFile(fileName, bytes)
      platform.presentShareSheet(listOf(NSURL.fileURLWithPath(path)))
      path
    }
  }

  SarimPlatformUiHooks.persistYearCloseBackup = { fileName, bytes ->
    runCatching { writeIosBackupFile(fileName, bytes) }
  }

  SarimPlatformUiHooks.updateAccountPassword = { viewModel, acct, currentPassword, newPassword, onDismissDialog, onInlineError ->
    viewModel.updateRegisteredAccountPassword(
      context = Unit,
      credentialManager = Unit,
      acct = acct,
      currentPassword = currentPassword,
      newPassword = newPassword,
      onDismissDialog = onDismissDialog,
      onInlineError = onInlineError,
    )
  }
}

private var activePickerDelegate: NSObject? = null

@OptIn(ExperimentalForeignApi::class)
private fun writeIosBackupFile(fileName: String, bytes: ByteArray): String {
  val docs = NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, true)
    .firstOrNull() as? String ?: error("Documents directory unavailable")
  val dir = if (docs.endsWith("/")) "${docs}SarimBackups" else "$docs/SarimBackups"
  NSFileManager.defaultManager.createDirectoryAtPath(dir, withIntermediateDirectories = true, attributes = null, error = null)
  val safeName = fileName.replace("/", "_").replace("\\", "_").ifBlank { "backup.gznd" }
  val path = "$dir/$safeName"
  val data = bytes.usePinnedData()
  check(data.writeToFile(path, atomically = true)) { "Failed writing backup to $path" }
  return path
}

@OptIn(ExperimentalForeignApi::class)
private fun ByteArray.usePinnedData(): NSData = kotlinx.cinterop.memScoped {
  val arr = this@usePinnedData
  arr.usePinned { pinned ->
    NSData.create(bytes = pinned.addressOf(0), length = arr.size.toULong())
  }
}
