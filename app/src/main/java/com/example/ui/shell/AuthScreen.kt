package com.example.ui.shell

import android.content.Context
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.util.Patterns
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.credentials.CredentialManager
import com.example.R
import com.example.data.remote.FirebaseSyncManager
import com.example.data.remote.UnifiedAuthOutcome
import com.example.ui.components.SarimCallout
import com.example.ui.components.SarimPrimaryButton
import com.example.ui.components.SarimSecondaryButton
import com.example.ui.components.SarimTextField
import com.example.ui.theme.CinzelFontFamily
import com.example.ui.theme.LocalSarimPalette
import kotlinx.coroutines.launch

@Composable
fun AuthScreen(
  savedEmail: String,
  syncManager: FirebaseSyncManager,
  authErrorMessage: String? = null,
  onClearAuthError: () -> Unit = {},
  onGoogleAuthSuccess: () -> Unit,
  onEnterOfflineMode: ((String) -> Unit)? = null,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val palette = LocalSarimPalette.current
  val credentialManager = remember(context) { CredentialManager.create(context) }

  var email by remember(savedEmail) { mutableStateOf(savedEmail) }
  var password by remember { mutableStateOf("") }
  var passwordVisible by remember { mutableStateOf(false) }
  var isLoading by remember { mutableStateOf(false) }
  var errorMessage by remember { mutableStateOf(authErrorMessage.orEmpty()) }
  var infoMessage by remember { mutableStateOf("") }

  LaunchedEffect(authErrorMessage) {
    if (!authErrorMessage.isNullOrBlank()) {
      errorMessage = authErrorMessage
    }
  }

  LaunchedEffect(Unit) {
    if (authErrorMessage.isNullOrBlank()) {
      syncManager.attemptAutoSignIn(
        context = context,
        credentialManager = credentialManager,
        scope = scope,
        onAuthSuccess = onGoogleAuthSuccess,
        onUnauthenticated = {},
      )
    }
  }

  val infinite = rememberInfiniteTransition(label = "orbs")
  val orbShift by infinite.animateFloat(
    initialValue = 0f,
    targetValue = 1f,
    animationSpec = infiniteRepeatable(tween(7000, easing = FastOutSlowInEasing), RepeatMode.Reverse),
    label = "orb_shift",
  )

  fun validateEmailAndPassword(): Boolean {
    val cleanEmail = email.trim()
    if (cleanEmail.isEmpty() || !Patterns.EMAIL_ADDRESS.matcher(cleanEmail).matches()) {
      errorMessage = "Enter a valid email address."
      return false
    }
    if (password.length < 6) {
      errorMessage = "Password must be at least 6 characters."
      return false
    }
    return true
  }

  Box(
    modifier = Modifier
      .fillMaxSize()
      .background(palette.background),
  ) {
    Canvas(modifier = Modifier.fillMaxSize()) {
      drawCircle(
        brush = Brush.radialGradient(
          listOf(palette.green.copy(alpha = 0.22f), Color.Transparent),
          center = Offset(size.width * (0.2f + orbShift * 0.25f), size.height * 0.16f),
          radius = size.width * 0.6f,
        ),
        center = Offset(size.width * (0.2f + orbShift * 0.25f), size.height * 0.16f),
        radius = size.width * 0.6f,
      )
      drawCircle(
        brush = Brush.radialGradient(
          listOf(palette.cyan.copy(alpha = 0.15f), Color.Transparent),
          center = Offset(size.width * (0.8f - orbShift * 0.2f), size.height * 0.84f),
          radius = size.width * 0.55f,
        ),
        center = Offset(size.width * (0.8f - orbShift * 0.2f), size.height * 0.84f),
        radius = size.width * 0.55f,
      )
    }

    Column(
      modifier = Modifier
        .fillMaxSize()
        .systemBarsPadding()
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 22.dp, vertical = 28.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center,
    ) {
      val scheme = MaterialTheme.colorScheme
      // Brand logo, same as the web `.auth-screen .auth-logo`: white 24dp card, full artwork (contain), soft shadow
      // and a 4dp translucent white ring; width min(86vw, 400) / min(70vw, 260) on short screens / min(86vw, 340) on wide ones.
      val cfg = androidx.compose.ui.platform.LocalConfiguration.current
      val logoW = when {
        cfg.screenWidthDp >= 560 -> minOf(340.dp, (cfg.screenWidthDp * 0.86f).dp)
        cfg.screenHeightDp <= 720 -> minOf(260.dp, (cfg.screenWidthDp * 0.70f).dp)
        else -> minOf(400.dp, (cfg.screenWidthDp * 0.86f).dp)
      }
      Box(
        modifier = Modifier
          .width(logoW + 8.dp)
          .shadow(
            elevation = 18.dp,
            shape = RoundedCornerShape(28.dp),
            ambientColor = Color.Black.copy(alpha = 0.22f),
            spotColor = Color.Black.copy(alpha = 0.22f),
          )
          .clip(RoundedCornerShape(28.dp))
          .background(Color.White.copy(alpha = 0.9f))
          .padding(4.dp),
      ) {
        Image(
          painter = painterResource(id = R.drawable.brand_logo),
          contentDescription = "Gull And Zubair Naswar Dealers",
          contentScale = ContentScale.Fit,
          modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1080f / 774f)
            .clip(RoundedCornerShape(24.dp))
            .background(Color.White),
        )
      }

      Spacer(Modifier.height(if (cfg.screenHeightDp <= 720) 14.dp else 22.dp))

      Text(
        text = "GULL AND ZUBAIR",
        color = palette.textPrimary,
        fontFamily = CinzelFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 21.sp,
        letterSpacing = 2.sp,
        textAlign = TextAlign.Center,
      )
      Spacer(Modifier.height(4.dp))
      Text(
        text = "NASWAR DEALERS",
        color = palette.green,
        fontSize = 11.5.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 2.2.sp,
      )

      Spacer(Modifier.height(22.dp))

      Surface(
        modifier = Modifier.widthIn(max = 440.dp).fillMaxWidth(),
        shape = RoundedCornerShape(32.dp),
        color = scheme.surfaceContainerLow.copy(alpha = 0.96f),
      ) {
        Column(
          modifier = Modifier.padding(22.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
          Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            Text(
              text = "Welcome back",
              color = palette.textPrimary,
              fontSize = 20.sp,
              fontWeight = FontWeight.Bold,
            )
            Text(
              text = "Sign in with Email & Password or Google — both open the same account and data.",
              color = palette.textMuted,
              fontSize = 13.sp,
            )
          }

          SarimTextField(
            value = email,
            onValueChange = { email = it; onClearAuthError() },
            label = "Email address",
            placeholder = "name@example.com",
            leadingIcon = Icons.Rounded.Email,
            keyboardType = KeyboardType.Email,
            testTag = "auth_email",
          )

          SarimTextField(
            value = password,
            onValueChange = { password = it; onClearAuthError() },
            label = "Password",
            placeholder = "Enter your password",
            leadingIcon = Icons.Rounded.Lock,
            keyboardType = KeyboardType.Password,
            isPassword = true,
            passwordVisible = passwordVisible,
            trailingContent = {
              IconButton(
                onClick = { passwordVisible = !passwordVisible },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("auth_toggle_password"),
              ) {
                Icon(
                  imageVector = if (passwordVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                  contentDescription = if (passwordVisible) "Hide password" else "Show password",
                  tint = palette.textMuted,
                )
              }
            },
            testTag = "auth_password",
          )

          // Reset link goes to the typed email; tapping it in the email opens the in-app "set a new password" screen.
          androidx.compose.material3.TextButton(
            onClick = {
              val address = email.trim()
              if (address.isBlank() || !address.contains('@')) {
                errorMessage = "Enter your email address above, then tap Forgot password."
                infoMessage = ""
              } else {
                scope.launch {
                  isLoading = true
                  errorMessage = ""
                  syncManager.sendPasswordReset(address).fold(
                    onSuccess = { infoMessage = "Password reset email sent to $address. Open the link on this phone to set a new password." },
                    onFailure = { errorMessage = it.message ?: "Could not send the reset email." },
                  )
                  isLoading = false
                }
              }
            },
            enabled = !isLoading,
            modifier = Modifier.testTag("auth_forgot_password"),
          ) {
            Text("Forgot password?", color = palette.cyan, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
          }

          SarimPrimaryButton(
            text = if (isLoading) "Signing in..." else "Sign in",
            enabled = !isLoading,
            testTag = "email_auth_submit_btn",
            onClick = {
              errorMessage = ""
              infoMessage = ""
              onClearAuthError()
              if (!validateEmailAndPassword()) return@SarimPrimaryButton
              isLoading = true
              scope.launch {
                val outcome = syncManager.signInUnifiedWithEmailPassword(
                  context = context,
                  credentialManager = credentialManager,
                  email = email,
                  password = password,
                )
                isLoading = false
                when (outcome) {
                  is UnifiedAuthOutcome.Success -> onGoogleAuthSuccess()
                  is UnifiedAuthOutcome.Cancelled -> infoMessage = outcome.message
                  is UnifiedAuthOutcome.Failure -> errorMessage = outcome.message
                }
              }
            },
          )

          if (errorMessage.isNotBlank()) {
            SarimCallout(text = errorMessage, toneColor = palette.red)
          }
          if (infoMessage.isNotBlank()) {
            SarimCallout(text = infoMessage, toneColor = palette.green)
          }

          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            HorizontalDivider(modifier = Modifier.weight(1f), color = palette.border)
            Text("or", color = palette.textMuted, fontSize = 12.sp)
            HorizontalDivider(modifier = Modifier.weight(1f), color = palette.border)
          }

          SarimSecondaryButton(
            text = "Continue with Google",
            modifier = Modifier.fillMaxWidth(),
            testTag = "google_sign_in_btn",
            onClick = {
              if (isLoading) return@SarimSecondaryButton
              isLoading = true
              errorMessage = ""
              infoMessage = ""
              onClearAuthError()
              syncManager.onGoogleSignInClicked(
                context = context,
                credentialManager = credentialManager,
                scope = scope,
                onAuthSuccess = {
                  isLoading = false
                  onGoogleAuthSuccess()
                },
                onAuthError = { err ->
                  isLoading = false
                  errorMessage = err
                },
                onAuthCancelled = {
                  isLoading = false
                  infoMessage = "Google sign-in cancelled."
                },
                hintEmail = email,
                hintPassword = password,
              )
            },
          )

          if (!syncManager.isFirebaseConfigured && onEnterOfflineMode != null) {
            SarimCallout(
              text = "Firebase is not configured (missing app/google-services.json). Use Offline Mode to test locally or add google-services.json for cloud sync.",
              toneColor = palette.amber,
            )
            SarimSecondaryButton(
              text = "Continue in Offline Mode",
              modifier = Modifier.fillMaxWidth(),
              testTag = "offline_mode_btn",
              onClick = { onEnterOfflineMode(email) },
            )
          }
        }
      }

      Spacer(Modifier.height(18.dp))

      Text(
        text = "No account? Contact the administrator to have yours added.",
        color = palette.textMuted,
        fontSize = 12.sp,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(horizontal = 12.dp),
      )
    }
  }
}
