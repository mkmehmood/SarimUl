package com.example.util

import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * Hardened biometric / device-credential unlock shown over the splash screen.
 * Uses Android Keystore (AES-256-GCM) with CryptoObject and BIOMETRIC_STRONG whenever enrolled
 * so callback-hooking alone cannot unlock, and refuses weak biometric sensors.
 */
object AppUnlock {
  enum class Failure {
    /** The person dismissed / cancelled the prompt. */
    CANCELLED,
    /** Transient hardware/lockout/cryptographic error, or newly altered biometrics: fail closed. */
    ERROR,
    /** Device lacks enrolled strong biometric / device credential hardware. */
    UNAVAILABLE,
  }

  private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
  private const val KEY_ALIAS = "sarim_biometric_unlock_v1"
  private val UNLOCK_CHALLENGE = "sarim_biometric_challenge".toByteArray(Charsets.UTF_8)

  private var activeSignal: CancellationSignal? = null

  fun cancel() {
    activeSignal?.cancel()
    activeSignal = null
  }

  private fun deleteBiometricKey() {
    runCatching {
      val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
      if (ks.containsAlias(KEY_ALIAS)) ks.deleteEntry(KEY_ALIAS)
    }
  }

  private fun getOrCreateBiometricKey(recreate: Boolean = false): SecretKey {
    val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
    if (recreate && ks.containsAlias(KEY_ALIAS)) {
      ks.deleteEntry(KEY_ALIAS)
    } else if (ks.containsAlias(KEY_ALIAS)) {
      (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
    }
    val specBuilder = KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT)
      .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
      .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
      .setKeySize(256)
      .setUserAuthenticationRequired(true)
      .setInvalidatedByBiometricEnrollment(true)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      specBuilder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
    } else {
      @Suppress("DEPRECATION")
      specBuilder.setUserAuthenticationValidityDurationSeconds(-1)
    }
    val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
    generator.init(specBuilder.build())
    return generator.generateKey()
  }

  private fun initBiometricCipher(): Cipher {
    val cipher = Cipher.getInstance(
      "${KeyProperties.KEY_ALGORITHM_AES}/${KeyProperties.BLOCK_MODE_GCM}/${KeyProperties.ENCRYPTION_PADDING_NONE}",
    )
    cipher.init(Cipher.ENCRYPT_MODE, getOrCreateBiometricKey())
    return cipher
  }

  fun authenticate(
    context: Context,
    onSuccess: () -> Unit,
    onFailure: (Failure, String?) -> Unit,
  ) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
      onFailure(Failure.UNAVAILABLE, "Biometric unlock requires Android 9 or newer.")
      return
    }
    cancel()
    try {
      var useStrongCrypto = true
      var deviceCredentialRecovery = false

      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val bm = context.getSystemService(BiometricManager::class.java)
        val strongStatus = bm?.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
          ?: BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE
        when (strongStatus) {
          BiometricManager.BIOMETRIC_SUCCESS -> useStrongCrypto = true
          BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE,
          BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED -> {
            onFailure(Failure.ERROR, "Biometric sensor temporarily unavailable.")
            return
          }
          else -> {
            useStrongCrypto = false
            val credStatus = bm?.canAuthenticate(
              BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            ) ?: BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE
            when (credStatus) {
              BiometricManager.BIOMETRIC_SUCCESS -> Unit
              BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE,
              BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED -> {
                onFailure(Failure.ERROR, "Security verification temporarily unavailable.")
                return
              }
              else -> {
                onFailure(Failure.UNAVAILABLE, "No strong biometric or device screen lock is configured.")
                return
              }
            }
          }
        }
      }

      var cryptoCipher: Cipher? = null
      if (useStrongCrypto) {
        try {
          cryptoCipher = initBiometricCipher()
        } catch (_: KeyPermanentlyInvalidatedException) {
          // Biometric enrollment changed on device: require device credential verification before re-binding key.
          useStrongCrypto = false
          deviceCredentialRecovery = true
          if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            deleteBiometricKey()
            onFailure(Failure.ERROR, "Biometrics changed on this device. Please verify again.")
            return
          }
        }
      }

      val builder = BiometricPrompt.Builder(context)
        .setTitle("Unlock Gull & Zubair")
        .setSubtitle(
          if (deviceCredentialRecovery) "Biometrics changed · verify device lock to continue"
          else "Verify your identity to continue",
        )
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        builder.setConfirmationRequired(true)
      }

      val negativeText = "Cancel"
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        if (cryptoCipher != null) {
          builder.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
          builder.setNegativeButton(negativeText, context.mainExecutor) { _, _ ->
            activeSignal = null
            onFailure(Failure.CANCELLED, null)
          }
        } else {
          val authenticators = if (deviceCredentialRecovery) {
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
          } else {
            BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL
          }
          builder.setAllowedAuthenticators(authenticators)
        }
      } else {
        if (cryptoCipher != null) {
          builder.setNegativeButton(negativeText, context.mainExecutor) { _, _ ->
            activeSignal = null
            onFailure(Failure.CANCELLED, null)
          }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
          @Suppress("DEPRECATION")
          builder.setDeviceCredentialAllowed(true)
        } else {
          builder.setNegativeButton(negativeText, context.mainExecutor) { _, _ ->
            activeSignal = null
            onFailure(Failure.CANCELLED, null)
          }
        }
      }

      val signal = CancellationSignal().also { activeSignal = it }
      val prompt = builder.build()
      val callback = object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
          activeSignal = null
          if (cryptoCipher != null) {
            val verifiedCipher = result?.cryptoObject?.cipher
            if (verifiedCipher == null) {
              onFailure(Failure.ERROR, "Cryptographic verification missing.")
              return
            }
            val ciphertext = runCatching { verifiedCipher.doFinal(UNLOCK_CHALLENGE) }.getOrNull()
            if (ciphertext == null || ciphertext.isEmpty()) {
              onFailure(Failure.ERROR, "Cryptographic verification failed.")
              return
            }
          } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val authType = result?.authenticationType ?: -1
            val verifiedType = authType == BiometricPrompt.AUTHENTICATION_RESULT_TYPE_BIOMETRIC ||
              authType == BiometricPrompt.AUTHENTICATION_RESULT_TYPE_DEVICE_CREDENTIAL
            if (!verifiedType) {
              onFailure(Failure.ERROR, "Unverified authentication result.")
              return
            }
            if (deviceCredentialRecovery) {
              runCatching { getOrCreateBiometricKey(recreate = true) }
            }
          } else if (deviceCredentialRecovery) {
            runCatching { getOrCreateBiometricKey(recreate = true) }
          }
          onSuccess()
        }

        override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
          activeSignal = null
          val kind = when (errorCode) {
            BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED,
            BiometricPrompt.BIOMETRIC_ERROR_CANCELED -> Failure.CANCELLED
            BiometricPrompt.BIOMETRIC_ERROR_NO_BIOMETRICS,
            BiometricPrompt.BIOMETRIC_ERROR_HW_NOT_PRESENT,
            BiometricPrompt.BIOMETRIC_ERROR_NO_DEVICE_CREDENTIAL -> Failure.UNAVAILABLE
            else -> Failure.ERROR
          }
          onFailure(kind, errString?.toString())
        }
      }

      if (cryptoCipher != null) {
        prompt.authenticate(BiometricPrompt.CryptoObject(cryptoCipher), signal, context.mainExecutor, callback)
      } else {
        prompt.authenticate(signal, context.mainExecutor, callback)
      }
    } catch (e: Exception) {
      activeSignal = null
      onFailure(Failure.ERROR, e.message ?: "Biometric authentication failed.")
    }
  }
}
