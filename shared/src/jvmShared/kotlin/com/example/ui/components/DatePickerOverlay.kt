package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.contrastInkOn
import com.example.util.DialogTone
import com.example.util.SarimFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

@Composable
fun SarimDatePickerField(
  label: String,
  dateEpoch: Long,
  onDateSelected: (Long) -> Unit,
  modifier: Modifier = Modifier,
  testTag: String = "date_picker",
) {
  val palette = LocalSarimPalette.current
  var open by remember { mutableStateOf(false) }

  Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    if (label.isNotBlank()) SarimFieldLabel(label)
    val scheme = MaterialTheme.colorScheme
    Surface(
      modifier = Modifier
        .fillMaxWidth()
        .defaultMinSize(minHeight = SarimFieldDefaults.MinHeight)
        .clip(SarimFieldDefaults.Shape)
        .testTag(testTag)
        .clickable { open = true },
      shape = SarimFieldDefaults.Shape,
      color = scheme.surfaceContainerHigh,
    ) {
      Row(
        modifier = Modifier
          .defaultMinSize(minHeight = SarimFieldDefaults.MinHeight)
          .padding(horizontal = SarimFieldDefaults.HorizontalPadding),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = SarimFormat.formatDate(dateEpoch),
          color = palette.textPrimary,
          fontSize = SarimFieldDefaults.TextSize,
          fontWeight = FontWeight.SemiBold,
          modifier = Modifier.weight(1f),
        )
        Icon(SolarIcons.CalendarMonth, contentDescription = "Select date", tint = palette.green, modifier = Modifier.size(18.dp))
      }
    }
  }

  if (open) {
    CustomCalendarDialog(
      initialEpoch = dateEpoch,
      onDismiss = { open = false },
      onSelect = {
        onDateSelected(it)
        open = false
      },
    )
  }
}

/** Material 3 [DatePicker] works in UTC-midnight millis; the app stores local epochs. */
private fun localDayToUtcMillis(epoch: Long): Long {
  val local = Calendar.getInstance().apply { timeInMillis = epoch }
  return Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
    clear()
    set(local.get(Calendar.YEAR), local.get(Calendar.MONTH), local.get(Calendar.DAY_OF_MONTH))
  }.timeInMillis
}

/** Picked UTC day -> local noon of that day (what the old calendar returned, so day keys stay stable). */
private fun utcDayToLocalNoon(utcMillis: Long): Long {
  val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = utcMillis }
  return Calendar.getInstance().apply {
    set(utc.get(Calendar.YEAR), utc.get(Calendar.MONTH), utc.get(Calendar.DAY_OF_MONTH), 12, 0, 0)
    set(Calendar.MILLISECOND, 0)
  }.timeInMillis
}

/** Stock Material 3 date picker dialog (OK / Today / Cancel). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomCalendarDialog(
  initialEpoch: Long,
  onDismiss: () -> Unit,
  onSelect: (Long) -> Unit,
) {
  if (LocalSarimAppLocked.current) return
  val state = rememberDatePickerState(initialSelectedDateMillis = localDayToUtcMillis(initialEpoch))
  DatePickerDialog(
    onDismissRequest = onDismiss,
    confirmButton = {
      TextButton(
        onClick = {
          val picked = state.selectedDateMillis
          if (picked != null) onSelect(utcDayToLocalNoon(picked)) else onDismiss()
        },
      ) { Text("OK") }
    },
    dismissButton = {
      Row {
        TextButton(onClick = { onSelect(System.currentTimeMillis()) }) { Text("Today") }
        TextButton(onClick = onDismiss) { Text("Cancel") }
      }
    },
  ) {
    DatePicker(state = state)
  }
}
