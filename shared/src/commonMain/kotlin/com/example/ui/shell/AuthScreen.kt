package com.example.ui.shell

import com.example.ui.components.sarimDialogLook
import com.example.ui.components.sarimHairline
import com.example.ui.components.SarimShapes
import androidx.compose.foundation.BorderStroke
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.remote.CloudBackend
import com.example.data.remote.SyncUser
import com.example.ui.components.AuthSignInOutcome
import com.example.ui.components.ForgotPasswordDialog
import com.example.ui.components.SarimCallout
import com.example.ui.components.SarimLayout
import com.example.ui.components.SarimPlatformUiHooks
import com.example.ui.components.SarimPrimaryButton
import com.example.ui.components.SarimSecondaryButton
import com.example.ui.components.SarimTextField
import com.example.ui.components.SolarIcons
import com.example.shared.resources.Res
import com.example.shared.resources.brand_logo
import com.example.ui.theme.CinzelFontFamily
import com.example.ui.theme.LocalSarimPalette
import kotlinx.coroutines.launch

private val AUTH_EMAIL_REGEX = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")

/**
 * Shared multiplatform sign-in screen backed by [SarimPlatformUiHooks.rememberAuthController]
 * and optional [SarimPlatformUiHooks.brandLogo].
 */
@Composable
fun AuthScreen(
  savedEmail: String,
  cloud: CloudBackend,
  authErrorMessage: String? = null,
  onClearAuthError: () -> Unit = {},
  onAuthSuccess: (SyncUser?) -> Unit,
  onExit: (() -> Unit)? = null,
) {
  val scope = rememberCoroutineScope()
  val palette = LocalSarimPalette.current
  val authController = SarimPlatformUiHooks.rememberAuthController(cloud, onAuthSuccess)

  var email by remember(savedEmail) { mutableStateOf(savedEmail) }
  var password by remember { mutableStateOf("") }
  var passwordVisible by remember { mutableStateOf(false) }
  var isLoading by remember { mutableStateOf(false) }
  var errorMessage by remember { mutableStateOf(authErrorMessage.orEmpty()) }
  var infoMessage by remember { mutableStateOf("") }
  var showForgotPasswordDialog by remember { mutableStateOf(false) }

  LaunchedEffect(authErrorMessage) {
    if (!authErrorMessage.isNullOrBlank()) {
      errorMessage = authErrorMessage
    }
  }

  LaunchedEffect(authController, authErrorMessage) {
    if (authErrorMessage.isNullOrBlank()) {
      authController.attemptAutoSignIn()
    }
  }

  // Background orbs stay still: standard screens do not run a looping animation behind a form.
  val orbShift = 0.5f

  fun validateEmailAndPassword(): Boolean {
    val cleanEmail = email.trim()
    if (cleanEmail.isEmpty() || !AUTH_EMAIL_REGEX.matches(cleanEmail)) {
      errorMessage = "Enter a valid email address."
      return false
    }
    if (password.length < 6) {
      errorMessage = "Password must be at least 6 characters."
      return false
    }
    return true
  }

  BoxWithConstraints(
    modifier = Modifier
      .fillMaxSize()
      .background(palette.background),
  ) {
    val screenW = maxWidth
    val screenH = maxHeight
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
        .padding(horizontal = 10.dp, vertical = 20.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center,
    ) {
      val scheme = MaterialTheme.colorScheme
      val logoRenderer: @Composable (Modifier) -> Unit = SarimPlatformUiHooks.brandLogo ?: { mod ->
        androidx.compose.foundation.Image(
          painter = org.jetbrains.compose.resources.painterResource(Res.drawable.brand_logo),
          contentDescription = "Gull And Zubair Naswar Dealers",
          contentScale = androidx.compose.ui.layout.ContentScale.Fit,
          modifier = mod,
        )
      }
      run {
        val logoW = when {
          screenW >= 560.dp -> minOf(340.dp, screenW * 0.86f)
          screenH <= 720.dp -> minOf(260.dp, screenW * 0.70f)
          else -> minOf(400.dp, screenW * 0.86f)
        }
        Box(
          modifier = Modifier
            .width(logoW + 8.dp)
            .shadow(
              elevation = 18.dp,
              shape = SarimShapes.Card,
              ambientColor = Color.Black.copy(alpha = 0.22f),
              spotColor = Color.Black.copy(alpha = 0.22f),
            )
            .clip(SarimShapes.Card)
            .background(Color.White.copy(alpha = 0.9f))
            .padding(4.dp),
        ) {
          logoRenderer(
            Modifier
              .fillMaxWidth()
              .aspectRatio(1080f / 774f)
              .clip(SarimShapes.Card)
              .background(Color.White),
          )
        }
        Spacer(Modifier.height(if (screenH <= 720.dp) 14.dp else 22.dp))
      }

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
        modifier = Modifier.widthIn(max = 440.dp).fillMaxWidth().sarimDialogLook(scheme.surfaceContainerLow.copy(alpha = 0.96f), RoundedCornerShape(SarimLayout.CardCorner + 4.dp)),
        shape = RoundedCornerShape(SarimLayout.CardCorner + 4.dp),
        color = Color.Transparent,
        border = BorderStroke(1.dp, sarimHairline(0.10f)),
        contentColor = androidx.compose.material3.MaterialTheme.colorScheme.onSurface,
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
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
            if (logoRenderer == null) {
              Text(
                text = "Sign in with your approved account to sync records across Desktop and Android.",
                color = palette.textMuted,
                fontSize = 13.sp,
                lineHeight = 19.sp,
              )
            }
          }

          SarimTextField(
            value = email,
            onValueChange = { email = it; onClearAuthError() },
            label = "Email address",
            placeholder = "name@example.com",
            leadingIcon = SolarIcons.Email,
            keyboardType = KeyboardType.Email,
            testTag = "auth_email",
          )

          SarimTextField(
            value = password,
            onValueChange = { password = it; onClearAuthError() },
            label = "Password",
            placeholder = "Enter your password",
            leadingIcon = SolarIcons.Lock,
            keyboardType = KeyboardType.Password,
            isPassword = true,
            passwordVisible = passwordVisible,
            trailingContent = {
              IconButton(
                onClick = { passwordVisible = !passwordVisible },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("auth_toggle_password"),
              ) {
                Icon(
                  imageVector = if (passwordVisible) SolarIcons.VisibilityOff else SolarIcons.Visibility,
                  contentDescription = if (passwordVisible) "Hide password" else "Show password",
                  tint = palette.textMuted,
                )
              }
            },
            testTag = "auth_password",
          )

          TextButton(
            onClick = {
              errorMessage = ""
              infoMessage = ""
              onClearAuthError()
              showForgotPasswordDialog = true
            },
            enabled = !isLoading,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("auth_forgot_password"),
          ) {
            Icon(SolarIcons.LockReset, contentDescription = null, tint = palette.cyan, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("Forgot password?", color = palette.cyan, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
          }

          val submitSignIn: () -> Unit = {
            errorMessage = ""
            infoMessage = ""
            onClearAuthError()
            if (validateEmailAndPassword()) {
              isLoading = true
              scope.launch {
                val outcome = authController.signInWithEmailPassword(email, password)
                isLoading = false
                when (outcome) {
                  is AuthSignInOutcome.Success -> Unit
                  is AuthSignInOutcome.Cancelled -> infoMessage = outcome.message
                  is AuthSignInOutcome.Failure -> errorMessage = outcome.message
                }
              }
            }
          }

          if (onExit != null) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              SarimSecondaryButton(
                text = "Exit",
                onClick = onExit,
                icon = SolarIcons.ExitToApp,
                modifier = Modifier.weight(1f),
                testTag = "auth_exit_btn",
              )
              SarimPrimaryButton(
                text = if (isLoading) "Signing in..." else "Sign in",
                enabled = !isLoading,
                icon = SolarIcons.Login,
                testTag = "email_auth_submit_btn",
                modifier = Modifier.weight(2f),
                onClick = submitSignIn,
              )
            }
          } else {
            SarimPrimaryButton(
              text = if (isLoading) "Signing in..." else "Sign in",
              enabled = !isLoading,
              icon = SolarIcons.Login,
              testTag = "email_auth_submit_btn",
              onClick = submitSignIn,
            )
          }

          if (errorMessage.isNotBlank()) {
            SarimCallout(text = errorMessage, toneColor = palette.red)
          }
          if (infoMessage.isNotBlank()) {
            SarimCallout(text = infoMessage, toneColor = palette.green)
          }

          val googleHandler = authController.signInWithGoogle
          if (authController.supportsGoogleSignIn && googleHandler != null) {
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
              icon = SolarIcons.AccountCircle,
              testTag = "google_sign_in_btn",
              onClick = {
                if (isLoading) return@SarimSecondaryButton
                isLoading = true
                errorMessage = ""
                infoMessage = ""
                onClearAuthError()
                googleHandler(
                  email,
                  password,
                  { isLoading = false },
                  { err ->
                    isLoading = false
                    errorMessage = err
                  },
                  {
                    isLoading = false
                    infoMessage = "Google sign-in cancelled."
                  },
                )
              },
            )
          }
        }
      }
    }

    if (showForgotPasswordDialog) {
      ForgotPasswordDialog(
        initialEmail = email,
        onSendReset = { targetEmail -> authController.sendPasswordReset(targetEmail) },
        onDismiss = { showForgotPasswordDialog = false },
        onSent = { sentEmail ->
          showForgotPasswordDialog = false
          email = sentEmail
          errorMessage = ""
          infoMessage = "Password reset email sent to $sentEmail. Open the link on this device to set a new password inside the app."
        },
      )
    }
  }
}
