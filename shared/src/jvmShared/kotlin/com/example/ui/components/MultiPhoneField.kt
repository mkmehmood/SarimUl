package com.example.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.LocalSarimPalette
import com.example.util.PhoneNumbers

/**
 * Edits several mobile numbers while keeping the single stored string ([PhoneNumbers] format) as the source of truth.
 * The first number is the primary one. Blank rows are only kept locally until they are filled in.
 *
 * @param value stored form, e.g. "0300-1234567, 0321-7654321"
 * @param onValueChange called with the normalised stored form after every edit
 */
@Composable
fun MultiPhoneField(
  value: String,
  onValueChange: (String) -> Unit,
  modifier: Modifier = Modifier,
  label: String = "Phone number",
  testTagPrefix: String = "phone",
) {
  val palette = LocalSarimPalette.current
  var slots by remember { mutableStateOf(PhoneNumbers.split(value).ifEmpty { listOf("") }) }

  // Re-seed when the record is loaded / replaced from outside (hydration after the screen opens).
  LaunchedEffect(value) {
    if (PhoneNumbers.join(slots) != PhoneNumbers.join(PhoneNumbers.split(value))) {
      slots = PhoneNumbers.split(value).ifEmpty { listOf("") }
    }
  }

  fun commit(next: List<String>) {
    slots = next.ifEmpty { listOf("") }
    onValueChange(PhoneNumbers.join(slots))
  }

  Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
    slots.forEachIndexed { index, number ->
      val removeButton: (@Composable () -> Unit)? = if (slots.size > 1) {
        @Composable {
          SarimTonalIconButton(
            icon = SolarIcons.Delete,
            contentDescription = "Remove number ${index + 1}",
            accent = palette.red,
            onClick = { commit(slots.toMutableList().also { it.removeAt(index) }) },
            testTag = "${testTagPrefix}_remove_${index + 1}",
          )
        }
      } else null
      SarimTextField(
        value = number,
        onValueChange = { typed ->
          // Plain edit of one row. Commas are the stored separator, so typing one is ignored rather than splitting the row.
          val cleaned = typed.filter { it != ',' && it != ';' && it != '\n' }
          slots = slots.toMutableList().also { it[index] = cleaned }
          onValueChange(PhoneNumbers.join(slots))
        },
        label = when {
          index == 0 && slots.size == 1 -> label
          index == 0 -> "$label 1 (primary)"
          else -> "$label ${index + 1}"
        },
        placeholder = "03XX-XXXXXXX",
        keyboardType = KeyboardType.Phone,
        maxLength = 20,
        testTag = if (index == 0) "${testTagPrefix}" else "${testTagPrefix}_${index + 1}",
        trailingContent = removeButton,
      )
    }
    if (slots.size < PhoneNumbers.MAX_NUMBERS) {
      SarimSecondaryButton(
        text = "Add another number",
        onClick = { slots = slots + "" },
        modifier = Modifier.fillMaxWidth(),
        testTag = "${testTagPrefix}_add",
      )
    }
    if (slots.size > 1) {
      Text(
        "Only the first number is shown in lists, cards and statements. The others are used just to recognise calls and show this account's summary.",
        color = palette.textMuted,
        fontSize = 11.5.sp,
      )
    }
  }
}
