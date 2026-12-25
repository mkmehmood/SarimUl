package com.example.ui.components.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.example.data.local.AppAccountEntity
import com.example.data.local.SaleTransactionEntity
import com.example.data.remote.sync.CloudBackend
import com.example.data.remote.sync.SyncUser
import com.example.viewmodel.SarimViewModel
import com.example.ui.components.charts.SarimOsmMapCard

sealed interface AuthSignInOutcome {
  data object Success : AuthSignInOutcome
  data class Cancelled(val message: String) : AuthSignInOutcome
  data class Failure(val message: String) : AuthSignInOutcome
}

class SarimAuthController(
  val supportsGoogleSignIn: Boolean = false,
  val attemptAutoSignIn: suspend () -> Unit = {},
  val signInWithEmailPassword: suspend (email: String, password: String) -> AuthSignInOutcome,
  val signInWithGoogle: ((
    hintEmail: String,
    hintPassword: String,
    onSuccess: () -> Unit,
    onError: (String) -> Unit,
    onCancelled: () -> Unit,
  ) -> Unit)? = null,
  val sendPasswordReset: suspend (email: String) -> Result<Unit>,
)

/**
 * Platform UI hooks installed at startup by each platform environment (`app`, `desktopApp`, etc.)
 * so platform-specific integrations (maps, pickers, OS dialogs, permissions, credentials, back handling, biometrics)
 * execute natively in each platform's own module rather than inside `shared`.
 */
object SarimPlatformUiHooks {
  /** Registers a platform back handler (e.g., Android system back button/gesture) while [enabled] is true. */
  var platformBackHandler: @Composable (enabled: Boolean, onBack: () -> Unit) -> Unit = { _, _ -> }

  /**
   * Coordinates device unlock (e.g., Android BiometricPrompt) over the splash/lock screen while [locked] is true.
   * Returns a lambda to manually re-trigger the prompt on tap.
   */
  var rememberSplashUnlockController: @Composable (locked: Boolean, onUnlocked: () -> Unit) -> (() -> Unit) = { locked, onUnlocked ->
    LaunchedEffect(locked) {
      if (locked) onUnlocked()
    }
    remember { {} }
  }

  /** Shows an explicit top-bar back button on platforms without a hardware Back button (e.g., Desktop). */
  var showHeaderBackButton: Boolean = false

  /** Optional handler to parse/open a pasted password reset email link (used on Desktop where OS App Links don't exist). */
  var onPasteResetLink: ((String) -> Unit)? = null

  /**
   * Asks the phone to verify the person before the fingerprint lock is turned on, so a
   * phone with no fingerprint or screen lock is never locked out. The result is (ok, message); a null message with
   * ok = false means the person simply cancelled.
   */
  var rememberBiometricSetupVerifier: @Composable () -> ((onResult: (ok: Boolean, message: String?) -> Unit) -> Unit) =
    { { onResult -> onResult(true, null) } }

  /** Where the splash keeps the quotes it saved for later starts. */
  var splashQuoteStore: com.example.util.feedback.SplashQuoteStore = com.example.util.feedback.InMemorySplashQuoteStore()

  /** Android: re-runs the caller-summary permission/battery setup. Null elsewhere. */
  var callPopupSetup: (() -> Unit)? = null

  /** Android: optional live status label shown under "CALL POPUP SETUP" in Settings (e.g. "Ready" or "2 needed"). */
  var callPopupStatus: (@Composable () -> String?)? = null

  /** Optional brand logo artwork rendered inside the shared [com.example.ui.shell.AuthScreen]. */
  var brandLogo: (@Composable (Modifier) -> Unit)? = null

  /** Builds platform auth actions (CredentialManager/Google on Android; email/password via CloudBackend elsewhere). */
  var rememberAuthController: @Composable (
    cloud: CloudBackend,
    onAuthSuccess: (SyncUser?) -> Unit,
  ) -> SarimAuthController = { cloud, onAuthSuccess ->
    remember(cloud) {
      SarimAuthController(
        supportsGoogleSignIn = false,
        attemptAutoSignIn = {},
        signInWithEmailPassword = { email, password ->
          cloud.signInWithCredentials(email.trim(), password).fold(
            onSuccess = { user ->
              onAuthSuccess(user)
              AuthSignInOutcome.Success
            },
            onFailure = { err ->
              AuthSignInOutcome.Failure(err.message ?: "Sign-in failed.")
            },
          )
        },
        signInWithGoogle = null,
        sendPasswordReset = { targetEmail -> cloud.sendPasswordReset(targetEmail) },
      )
    }
  }

  /** Wraps an action that benefits from location permission on mobile; runs directly elsewhere. */
  var rememberLocationSaveRunner: @Composable () -> ((after: () -> Unit) -> Unit) = {
    { after -> after() }
  }

  /** True when the host resolves coarse IP-based location rather than device GPS. */
  var locationIsApproximate: Boolean = false

  /** Requests/resolves the user's current address for the customer editor screen. */
  var rememberAddressLocator: @Composable (onResult: (address: String?, status: String) -> Unit) -> (() -> Unit) = { onResult ->
    { onResult(null, "GPS address lookup is available on mobile devices.") }
  }

  /** Decodes PNG/JPEG tile bytes into Compose [ImageBitmap] natively on Android/Desktop. */
  var decodeOsmTileBitmap: (ByteArray) -> androidx.compose.ui.graphics.ImageBitmap? = { null }

  /** Renders the interactive rep route map provided by each platform's own environment. */
  var repMapCard: @Composable (
    mappedPins: List<SaleTransactionEntity>,
    dayPinsCount: Int,
    selectedDateEpoch: Long,
    selectedPinId: String?,
    hideMoney: Boolean,
    onSelectPin: (String?) -> Unit,
  ) -> Unit = { mappedPins, dayPinsCount, selectedDateEpoch, selectedPinId, hideMoney, onSelectPin ->
    SarimOsmMapCard(
      mappedPins = mappedPins,
      dayPinsCount = dayPinsCount,
      selectedDateEpoch = selectedDateEpoch,
      selectedPinId = selectedPinId,
      hideMoney = hideMoney,
      onSelectPin = onSelectPin,
    )
  }

  /** Opens a file picker to read an encrypted `.gznd` backup file. */
  var rememberBackupFilePicker: @Composable (
    onPicked: (name: String, bytes: ByteArray) -> Unit,
    onError: (String) -> Unit,
  ) -> (() -> Unit) = { _, onError ->
    { onError("File picker is not installed on this platform.") }
  }

  /** Saves backup bytes to Downloads/default backup folder or prompts the user with a Save dialog. */
  var rememberBackupSaver: @Composable (
    preferDownloads: Boolean,
    onSaved: (location: String) -> Unit,
    onError: (String) -> Unit,
  ) -> ((name: String, bytes: ByteArray) -> Unit) = { _, _, onError ->
    { _, _ -> onError("File saver is not installed on this platform.") }
  }

  /** Shares/exports a backup file. Return non-blank string on success if the UI should show a confirmation dialog. */
  var shareBackupBytes: (fileName: String, bytes: ByteArray, chooserTitle: String) -> Result<String> = { _, _, _ ->
    Result.failure(UnsupportedOperationException("Sharing backups is unavailable on this platform."))
  }

  /** Persists a pre-year-close encrypted backup snapshot to durable app/user storage before mutating records. */
  var persistYearCloseBackup: suspend (fileName: String, bytes: ByteArray) -> Result<String> = { _, _ ->
    Result.failure(UnsupportedOperationException("Year-close backup storage is unavailable."))
  }

  /** Updates a registered account's password using platform auth/credential providers. */
  var updateAccountPassword: (
    viewModel: SarimViewModel,
    acct: AppAccountEntity,
    currentPassword: String,
    newPassword: String,
    onDismissDialog: () -> Unit,
    onInlineError: (String) -> Unit,
  ) -> Unit = { _, _, _, _, _, onInlineError ->
    onInlineError("Account password updates require Firebase on Android.")
  }
}
