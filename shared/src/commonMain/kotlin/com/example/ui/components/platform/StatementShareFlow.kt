package com.example.ui.components.platform

import com.example.platform.epochMillis

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.LocalSarimPalette
import com.example.util.feedback.AppDialogRequest
import com.example.util.feedback.DialogChoice
import com.example.util.feedback.DialogTone
import com.example.util.pdf.ReportSpec
import com.example.util.format.SarimFormat
import com.example.util.pdf.StatementFormat
import com.example.util.pdf.StatementSpec
import com.example.viewmodel.SarimViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.example.ui.components.SarimToggleGroup
import com.example.ui.components.SolarIcons
import com.example.ui.components.dialogs.SarimDatePickerField
import com.example.ui.components.dialogs.SarimGlassDialogButton
import com.example.ui.components.dialogs.SarimGlassDialogShell

/** Pick the From / To dates a statement should cover. */
@Composable
fun StatementRangeDialog(
  title: String,
  minEpoch: Long,
  maxEpoch: Long,
  onDismiss: () -> Unit,
  onConfirm: (from: Long, to: Long) -> Unit,
) {
  val palette = LocalSarimPalette.current
  val now = remember { epochMillis() }
  val validMax = remember(maxEpoch, now) {
    if (maxEpoch > 0L) minOf(maxEpoch, now) else now
  }
  val validMin = remember(minEpoch, validMax) {
    when {
      minEpoch > 0L && SarimFormat.startOfDay(minEpoch) <= SarimFormat.startOfDay(validMax) -> SarimFormat.startOfDay(minEpoch)
      else -> SarimFormat.startOfDay(validMax)
    }
  }
  var from by remember(validMin) { mutableLongStateOf(validMin) }
  var to by remember(validMax) { mutableLongStateOf(SarimFormat.endOfDay(validMax)) }
  var error by remember(validMin, validMax) { mutableStateOf<String?>(null) }

  val presets = remember(validMin, validMax, now) {
    val monthStart = run {
      val parts = com.example.platform.PlatformTime.calendarParts(now)
      com.example.platform.PlatformTime.epochFromParts(parts.year, parts.month, 1)
    }
    listOf(
      "All" to (validMin to SarimFormat.endOfDay(validMax)),
      "30 Days" to (SarimFormat.daysAgo(30) to SarimFormat.endOfDay(now)),
      "This Month" to (monthStart to SarimFormat.endOfDay(now)),
      "Today" to (SarimFormat.startOfDay(now) to SarimFormat.endOfDay(now)),
    )
  }

  SarimGlassDialogShell(
    tone = DialogTone.CONFIRM,
    icon = SolarIcons.DateRange,
    title = title,
    chipLabel = "Date Range",
    subtitle = "Pick the From – To dates to include",
    maxWidth = 460.dp,
    onDismiss = onDismiss,
    footerContent = {
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SarimGlassDialogButton(
          text = "Cancel",
          solid = false,
          tone = DialogTone.CONFIRM,
          onClick = onDismiss,
          modifier = Modifier.weight(1f),
        )
        SarimGlassDialogButton(
          text = "Continue",
          solid = true,
          tone = DialogTone.CONFIRM,
          onClick = {
            when {
              SarimFormat.startOfDay(from) > SarimFormat.startOfDay(to) -> error = "The From date must be on or before the To date."
              SarimFormat.isFutureDate(to) -> error = "Future dates are not allowed."
              else -> onConfirm(SarimFormat.startOfDay(from), SarimFormat.endOfDay(to))
            }
          },
          modifier = Modifier.weight(3f),
          testTag = "stmt_range_continue",
        )
      }
    },
  ) {
    val selectedPreset: String? = presets.firstOrNull { (_, range) ->
      SarimFormat.startOfDay(from) == SarimFormat.startOfDay(range.first) &&
        SarimFormat.startOfDay(to) == SarimFormat.startOfDay(range.second)
    }?.first
    SarimToggleGroup(
      options = presets.map { it.first as String? },
      selected = selectedPreset,
      labelOf = { it.orEmpty() },
      onSelect = { chosen ->
        val range = presets.firstOrNull { it.first == chosen }?.second ?: return@SarimToggleGroup
        from = range.first
        to = range.second
        error = null
      },
      testTagPrefix = "stmt_preset",
    )
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
      SarimDatePickerField(
        label = "From",
        dateEpoch = from,
        onDateSelected = {
          val s = SarimFormat.startOfDay(it)
          from = s
          if (SarimFormat.startOfDay(to) < s) to = SarimFormat.endOfDay(s)
          error = null
        },
        modifier = Modifier.weight(1f),
        testTag = "stmt_from",
      )
      SarimDatePickerField(
        label = "To",
        dateEpoch = to,
        onDateSelected = {
          val e = SarimFormat.endOfDay(it)
          to = e
          if (SarimFormat.startOfDay(from) > SarimFormat.startOfDay(e)) from = SarimFormat.startOfDay(e)
          error = null
        },
        modifier = Modifier.weight(1f),
        testTag = "stmt_to",
      )
    }
    error?.let { Text(it, color = palette.red, fontSize = 13.sp) }
  }
}

private fun statementChoices() = listOf(
  DialogChoice(StatementFormat.PDF, "PDF", "Share as a PDF file"),
  DialogChoice(StatementFormat.PDF_WHATSAPP, "PDF to WhatsApp", "Send the PDF straight to their chat"),
  DialogChoice(StatementFormat.IMAGE_WHATSAPP, "Image to WhatsApp", "Send it as pictures"),
  DialogChoice(StatementFormat.WHATSAPP_TEXT, "WhatsApp message", "Send it as text"),
  DialogChoice(StatementFormat.SMS, "SMS", "Open Messages with the text"),
)

/** The PDF / PDF to WhatsApp / image / WhatsApp text / SMS picker shared by statements and reports. */
fun showShareChoices(viewModel: SarimViewModel, title: String, body: String, send: (String) -> String?) {
  viewModel.showDialog(
    AppDialogRequest(
      title = title,
      body = body,
      tone = DialogTone.CONFIRM,
      choices = statementChoices(),
      onChoiceSelected = { fmt ->
        send(fmt)?.let { err ->
          // the choice dialog dismisses itself right after this callback, so show the error on the next frame
          viewModel.viewModelScope.launch {
            delay(60)
            viewModel.showDialog(AppDialogRequest("Share Failed", err, tone = DialogTone.ERROR, cancelLabel = null))
          }
        }
      },
    )
  )
}

/** Share any [ReportSpec] (customer list, unified records, expense history, daily ledger) like a statement. */
fun shareReportChoices(viewModel: SarimViewModel, spec: ReportSpec) {
  showShareChoices(viewModel, "Share Report", "Choose how you want to share \"${spec.title}\".") { fmt ->
    viewModel.platform.sendReport(spec, fmt)
  }
}

/**
 * The "Share Statement" flow for a customer, rep customer or payment entity:
 * date range, then PDF / PDF to WhatsApp / image to WhatsApp / WhatsApp text / SMS.
 */
@Composable
fun StatementShareFlow(
  viewModel: SarimViewModel,
  personName: String,
  minEpoch: Long,
  maxEpoch: Long,
  buildSpec: (from: Long, to: Long) -> StatementSpec,
  onDismiss: () -> Unit,
) {
  StatementRangeDialog(
    title = "Statement Range",
    minEpoch = minEpoch,
    maxEpoch = maxEpoch,
    onDismiss = onDismiss,
    onConfirm = { from, to ->
      onDismiss()
      val spec = buildSpec(from, to)
      showShareChoices(viewModel, "Share Statement", "Choose how you want to share $personName's statement.") { fmt ->
        viewModel.platform.sendStatement(spec, fmt)
      }
    },
  )
}
