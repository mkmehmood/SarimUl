package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AlternateEmail
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockReset
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.LocalSarimPalette
import com.example.util.DialogTone
import com.example.util.PasswordResetLinks
import com.example.viewmodel.PasswordResetStage
import com.example.viewmodel.PasswordResetUi
import kotlinx.coroutines.launch

/**
 * Opened when the user taps the password reset link in the email: the link is an Android App Link,
 * so it lands inside the app instead of in the browser. Styled with [SarimGlassDialogShell].
 */
@Composable
fun PasswordResetDialog(
  state: PasswordResetUi,
  onSubmit: (newPassword: String, confirmPassword: String) -> Unit,
  onDismiss: () -> Unit,
) {
  val palette = LocalSarimPalette.current
  var password by remember(state.code) { mutableStateOf("") }
  var confirm by remember(state.code) { mutableStateOf("") }
  var visible by remember { mutableStateOf(false) }
  val busy = state.stage == PasswordResetStage.VERIFYING || state.stage == PasswordResetStage.SAVING

  val tone = when (state.stage) {
    PasswordResetStage.ERROR -> DialogTone.ERROR
    PasswordResetStage.DONE -> DialogTone.SUCCESS
    else -> DialogTone.CONFIRM
  }
  val icon = when (state.stage) {
    PasswordResetStage.ERROR -> Icons.Outlined.ErrorOutline
    PasswordResetStage.DONE -> Icons.Outlined.CheckCircle
    else -> Icons.Outlined.LockReset
  }

  SarimGlassDialogShell(
    tone = tone,
    icon = icon,
    title = "Set a New Password",
    chipLabel = "Email Reset",
    subtitle = state.email.takeIf { it.isNotBlank() } ?: when (state.stage) {
      PasswordResetStage.VERIFYING -> "Verifying your password reset link"
      PasswordResetStage.DONE -> "Password updated"
      PasswordResetStage.ERROR -> "Reset link problem"
      else -> "Choose your new login password"
    },
    dismissOnClickOutside = !busy,
    maxWidth = 440.dp,
    containerTestTag = "password_reset_dialog",
    onDismiss = { if (!busy) onDismiss() },
    footerContent = {
      when (state.stage) {
        PasswordResetStage.VERIFYING -> {
          SarimGlassDialogButton(
            text = "Cancel",
            solid = false,
            tone = tone,
            onClick = onDismiss,
            modifier = Modifier.fillMaxWidth(),
            testTag = "password_reset_cancel",
          )
        }

        PasswordResetStage.ERROR -> {
          SarimGlassDialogButton(
            text = "Close",
            solid = true,
            tone = DialogTone.ERROR,
            onClick = onDismiss,
            modifier = Modifier.fillMaxWidth(),
            testTag = "password_reset_close",
          )
        }

        PasswordResetStage.DONE -> {
          SarimGlassDialogButton(
            text = "Continue to Sign In",
            solid = true,
            tone = DialogTone.SUCCESS,
            onClick = onDismiss,
            modifier = Modifier.fillMaxWidth(),
            testTag = "password_reset_done",
          )
        }

        PasswordResetStage.READY, PasswordResetStage.SAVING -> {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            SarimGlassDialogButton(
              text = "Cancel",
              solid = false,
              tone = tone,
              enabled = !busy,
              onClick = onDismiss,
              modifier = Modifier.weight(1f),
              testTag = "password_reset_cancel",
            )
            SarimGlassDialogButton(
              text = if (state.stage == PasswordResetStage.SAVING) "Saving…" else "Update Password",
              solid = true,
              tone = tone,
              enabled = state.stage == PasswordResetStage.READY && password.isNotEmpty() && confirm.isNotEmpty(),
              onClick = { if (state.stage == PasswordResetStage.READY) onSubmit(password, confirm) },
              modifier = Modifier.weight(2.2f),
              testTag = "password_reset_submit",
            )
          }
        }
      }
    },
  ) {
    when (state.stage) {
      PasswordResetStage.VERIFYING -> {
        Row(
          modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          CircularProgressIndicator(
            modifier = Modifier.size(22.dp),
            strokeWidth = 2.4.dp,
            color = palette.accent,
          )
          Text("Checking your reset link…", color = palette.textMuted, fontSize = 14.sp)
        }
      }

      PasswordResetStage.ERROR -> {
        SarimCallout(text = state.message.ifBlank { "This reset link is invalid or expired." }, toneColor = palette.red)
      }

      PasswordResetStage.DONE -> {
        SarimCallout(
          text = state.message.ifBlank { "Your password was updated. Sign in with your new password." },
          toneColor = palette.green,
        )
      }

      PasswordResetStage.READY, PasswordResetStage.SAVING -> {
        if (state.email.isNotBlank()) {
          Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = palette.green.copy(alpha = 0.12f),
            border = BorderStroke(1.dp, palette.green.copy(alpha = 0.28f)),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Icon(
                imageVector = Icons.Outlined.AlternateEmail,
                contentDescription = null,
                tint = palette.accentText,
                modifier = Modifier.size(18.dp),
              )
              Text(
                text = state.email,
                color = palette.textPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
              )
            }
          }
        }

        Text(
          text = "Choose a new login password for this account. Email & Password and Google Sign-In both open the same workspace.",
          color = palette.textMuted,
          fontSize = 12.5.sp,
          lineHeight = 18.sp,
        )

        SarimTextField(
          value = password,
          onValueChange = { password = it },
          label = "New password",
          placeholder = "At least 6 characters",
          leadingIcon = Icons.Outlined.Lock,
          keyboardType = KeyboardType.Password,
          isPassword = true,
          passwordVisible = visible,
          trailingContent = {
            IconButton(
              onClick = { visible = !visible },
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("password_reset_toggle"),
            ) {
              Icon(
                imageVector = if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                contentDescription = if (visible) "Hide password" else "Show password",
                tint = palette.textMuted,
              )
            }
          },
          testTag = "password_reset_new",
        )

        SarimTextField(
          value = confirm,
          onValueChange = { confirm = it },
          label = "Confirm new password",
          placeholder = "Repeat the password",
          leadingIcon = Icons.Outlined.Lock,
          keyboardType = KeyboardType.Password,
          isPassword = true,
          passwordVisible = visible,
          testTag = "password_reset_confirm",
        )

        if (state.message.isNotBlank()) {
          SarimCallout(text = state.message, toneColor = palette.red)
        }
      }
    }
  }
}

private val EMAIL_SIMPLE_REGEX = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")

/** Shared "Forgot password" glass modal usable on both Android and Desktop. */
@Composable
fun ForgotPasswordDialog(
  initialEmail: String,
  onSendReset: suspend (String) -> Result<Unit>,
  onDismiss: () -> Unit,
  onSent: (email: String) -> Unit,
) {
  val palette = LocalSarimPalette.current
  val scope = rememberCoroutineScope()
  var email by remember(initialEmail) { mutableStateOf(initialEmail.trim()) }
  var isSending by remember { mutableStateOf(false) }
  var inlineError by remember { mutableStateOf("") }
  var showPasteLink by remember { mutableStateOf(false) }
  var pastedLink by remember { mutableStateOf("") }
  val onPasteReset = SarimPlatformUiHooks.onPasteResetLink

  SarimGlassDialogShell(
    tone = DialogTone.CONFIRM,
    icon = Icons.Outlined.Email,
    title = "Reset Password",
    chipLabel = "Email Link",
    subtitle = "Receive a reset link that opens right inside Gull & Zubair",
    dismissOnClickOutside = !isSending,
    maxWidth = 420.dp,
    containerTestTag = "forgot_password_dialog",
    onDismiss = { if (!isSending) onDismiss() },
    footerContent = {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        SarimGlassDialogButton(
          text = "Cancel",
          solid = false,
          tone = DialogTone.CONFIRM,
          enabled = !isSending,
          onClick = onDismiss,
          modifier = Modifier.weight(1f),
          testTag = "forgot_pwd_cancel_btn",
        )
        SarimGlassDialogButton(
          text = if (isSending) "Sending…" else "Send Reset Link",
          solid = true,
          tone = DialogTone.CONFIRM,
          enabled = !isSending,
          onClick = {
            inlineError = ""
            val clean = email.trim()
            if (clean.isEmpty() || !EMAIL_SIMPLE_REGEX.matches(clean)) {
              inlineError = "Enter a valid email address."
              return@SarimGlassDialogButton
            }
            isSending = true
            scope.launch {
              onSendReset(clean).fold(
                onSuccess = {
                  isSending = false
                  onSent(clean.lowercase())
                },
                onFailure = { err ->
                  isSending = false
                  inlineError = err.message ?: "Unable to send password reset email."
                },
              )
            }
          },
          modifier = Modifier.weight(2f),
          testTag = "forgot_pwd_send_btn",
        )
      }
    },
  ) {
    Text(
      text = "Enter your account email address. When you tap the link in the email, it opens Set a New Password directly inside the app.",
      color = palette.textMuted,
      fontSize = 12.5.sp,
      lineHeight = 18.sp,
    )

    SarimTextField(
      value = email,
      onValueChange = { email = it; inlineError = "" },
      label = "Email address",
      placeholder = "name@example.com",
      leadingIcon = Icons.Outlined.Email,
      keyboardType = KeyboardType.Email,
      testTag = "forgot_pwd_email_input",
    )

    if (inlineError.isNotBlank()) {
      SarimCallout(text = inlineError, toneColor = palette.red)
    }

    if (onPasteReset != null) {
      Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        TextButton(
          onClick = { showPasteLink = !showPasteLink; inlineError = "" },
          modifier = Modifier.testTag("forgot_pwd_paste_toggle"),
        ) {
          Text(
            text = if (showPasteLink) "Hide reset link field" else "Already have a reset link from email? Paste link",
            color = palette.accentText,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
          )
        }
        if (showPasteLink) {
          SarimTextField(
            value = pastedLink,
            onValueChange = { pastedLink = it; inlineError = "" },
            label = "Paste password reset URL",
            placeholder = "https://.../resetPassword?oobCode=...",
            leadingIcon = Icons.Outlined.Link,
            keyboardType = KeyboardType.Uri,
            testTag = "forgot_pwd_paste_input",
          )
          SarimGlassDialogButton(
            text = "Open Reset Link",
            solid = false,
            tone = DialogTone.CONFIRM,
            enabled = pastedLink.isNotBlank() && !isSending,
            onClick = {
              val parsed = PasswordResetLinks.parse(pastedLink.trim())
              if (parsed == null) {
                inlineError = "That does not look like a valid Firebase password reset link."
              } else {
                onDismiss()
                onPasteReset(pastedLink.trim())
              }
            },
            modifier = Modifier.fillMaxWidth(),
            testTag = "forgot_pwd_paste_open_btn",
          )
        }
      }
    }
  }
}
