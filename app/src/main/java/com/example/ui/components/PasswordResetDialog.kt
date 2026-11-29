package com.example.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.ui.theme.LocalSarimPalette
import com.example.viewmodel.PasswordResetStage
import com.example.viewmodel.PasswordResetUi

/**
 * Opened when the user taps the password reset link in the email: the link is an Android App Link, so it lands
 * here (in the app) instead of in the browser. Works while signed out, on top of the sign-in screen.
 */
@Composable
fun PasswordResetDialog(
  state: PasswordResetUi,
  onSubmit: (newPassword: String, confirmPassword: String) -> Unit,
  onDismiss: () -> Unit,
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  var password by remember(state.code) { mutableStateOf("") }
  var confirm by remember(state.code) { mutableStateOf("") }
  var visible by remember { mutableStateOf(false) }
  val busy = state.stage == PasswordResetStage.VERIFYING || state.stage == PasswordResetStage.SAVING

  Dialog(
    onDismissRequest = { if (!busy) onDismiss() },
    properties = DialogProperties(dismissOnBackPress = !busy, dismissOnClickOutside = false),
  ) {
    Surface(
      shape = RoundedCornerShape(28.dp),
      color = scheme.surfaceContainerHigh,
      modifier = Modifier.fillMaxWidth().testTag("password_reset_dialog"),
    ) {
      Column(
        modifier = Modifier.padding(22.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
      ) {
        Text("Set a new password", color = palette.textPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)

        when (state.stage) {
          PasswordResetStage.VERIFYING -> {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
              CircularProgressIndicator(modifier = Modifier.padding(2.dp), strokeWidth = 2.dp)
              Text("Checking your reset link…", color = palette.textMuted, fontSize = 14.sp)
            }
          }

          PasswordResetStage.ERROR -> {
            Text(state.message, color = palette.red, fontSize = 14.sp)
            SarimPrimaryButton(text = "Close", onClick = onDismiss, modifier = Modifier.fillMaxWidth(), testTag = "password_reset_close")
          }

          PasswordResetStage.DONE -> {
            Text(state.message, color = palette.green, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            SarimPrimaryButton(text = "Continue to sign in", onClick = onDismiss, modifier = Modifier.fillMaxWidth(), testTag = "password_reset_done")
          }

          PasswordResetStage.READY, PasswordResetStage.SAVING -> {
            if (state.email.isNotBlank()) {
              Text("For ${state.email}", color = palette.textMuted, fontSize = 13.sp)
            }
            SarimTextField(
              value = password,
              onValueChange = { password = it },
              label = "New password",
              placeholder = "At least 6 characters",
              leadingIcon = Icons.Rounded.Lock,
              keyboardType = KeyboardType.Password,
              isPassword = true,
              passwordVisible = visible,
              trailingContent = {
                IconButton(onClick = { visible = !visible }) {
                  Icon(
                    imageVector = if (visible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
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
              leadingIcon = Icons.Rounded.Lock,
              keyboardType = KeyboardType.Password,
              isPassword = true,
              passwordVisible = visible,
              testTag = "password_reset_confirm",
            )
            if (state.message.isNotBlank()) {
              Text(state.message, color = palette.red, fontSize = 13.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(SarimButtonDefaults.RowSpacing), modifier = Modifier.fillMaxWidth()) {
              SarimSecondaryButton(
                text = "Cancel",
                onClick = onDismiss,
                modifier = Modifier.weight(1f),
                testTag = "password_reset_cancel",
              )
              SarimPrimaryButton(
                text = if (state.stage == PasswordResetStage.SAVING) "Saving…" else "Update password",
                onClick = { if (state.stage == PasswordResetStage.READY) onSubmit(password, confirm) },
                modifier = Modifier.weight(1f),
                enabled = state.stage == PasswordResetStage.READY && password.isNotEmpty() && confirm.isNotEmpty(),
                testTag = "password_reset_submit",
              )
            }
          }
        }
      }
    }
  }
}
