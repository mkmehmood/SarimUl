package com.example.util

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.components.SarimPrimaryButton
import com.example.ui.components.SarimSecondaryButton
import com.example.ui.theme.IbmPlexMonoFontFamily
import com.example.ui.theme.LocalSarimPalette

/** Warning shown for an unsaved caller that [SpamCheck] finds suspicious. */
@Composable
internal fun SpamWarningCard(number: String, verdict: SpamCheck.Verdict, onBlock: () -> Unit, onDismiss: () -> Unit) {
  val palette = LocalSarimPalette.current
  val shape = RoundedCornerShape(topStart = 10.dp, topEnd = 26.dp, bottomEnd = 26.dp, bottomStart = 10.dp)
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = 10.dp)
      .clip(shape)
      .background(MaterialTheme.colorScheme.surfaceContainer)
      .border(1.5.dp, palette.red, shape)
      .padding(16.dp),
    verticalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    Text("Possible spam call", color = palette.red, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
    Text(number, color = palette.textPrimary, fontFamily = IbmPlexMonoFontFamily, fontWeight = FontWeight.Medium, fontSize = 16.sp)
    Text(verdict.reason, color = palette.textMuted, fontSize = 13.sp)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
      if (!verdict.blocked) SarimPrimaryButton(text = "Block number", onClick = onBlock, modifier = Modifier.weight(1f))
      SarimSecondaryButton(text = "Dismiss", onClick = onDismiss, modifier = Modifier.weight(1f))
    }
  }
}
