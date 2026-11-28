package com.example.util

import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal

/**
 * Fingerprint / device-credential unlock shown over the splash screen (web: `checkBiometricLock`
 * -> `BiometricAuth.authenticate()` on `#splash-screen.splash-locked`). There is no separate lock
 * screen and no way around the prompt other than the system credential fallback.
 */
object AppUnlock {
  enum class Failure {
    /** The person dismissed / cancelled the prompt: retry later (web: NotAllowedError). */
    CANCELLED,
    /** A transient error (too many attempts, sensor busy): retry after a pause. */
    ERROR,
    /** The device has no biometric hardware or no screen lock, so locking is not possible. */
    UNAVAILABLE,
  }

  private var activeSignal: CancellationSignal? = null

  fun cancel() {
    activeSignal?.cancel()
    activeSignal = null
  }

  fun authenticate(
    context: Context,
    onSuccess: () -> Unit,
    onFailure: (Failure, String?) -> Unit,
  ) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
      // Framework BiometricPrompt needs Android 9+. Nothing to enforce on older devices.
      onFailure(Failure.UNAVAILABLE, null)
      return
    }
    cancel()
    try {
      val builder = BiometricPrompt.Builder(context)
        .setTitle("Unlock Gull & Zubair")
        .setSubtitle("Verify it's you to continue")
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        builder.setAllowedAuthenticators(
          BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL,
        )
      } else {
        @Suppress("DEPRECATION")
        builder.setDeviceCredentialAllowed(true)
      }
      val signal = CancellationSignal().also { activeSignal = it }
      builder.build().authenticate(
        signal,
        context.mainExecutor,
        object : BiometricPrompt.AuthenticationCallback() {
          override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
            activeSignal = null
            onSuccess()
          }

          override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
            activeSignal = null
            val kind = when (errorCode) {
              BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED,
              BiometricPrompt.BIOMETRIC_ERROR_CANCELED,
              BiometricPrompt.BIOMETRIC_ERROR_NEGATIVE_BUTTON -> Failure.CANCELLED
              BiometricPrompt.BIOMETRIC_ERROR_NO_BIOMETRICS,
              BiometricPrompt.BIOMETRIC_ERROR_HW_NOT_PRESENT,
              BiometricPrompt.BIOMETRIC_ERROR_HW_UNAVAILABLE,
              BiometricPrompt.BIOMETRIC_ERROR_NO_DEVICE_CREDENTIAL -> Failure.UNAVAILABLE
              else -> Failure.ERROR
            }
            onFailure(kind, errString?.toString())
          }
        },
      )
    } catch (e: Exception) {
      activeSignal = null
      onFailure(Failure.UNAVAILABLE, e.message)
    }
  }
}
