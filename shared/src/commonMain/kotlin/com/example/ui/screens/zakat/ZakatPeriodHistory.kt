package com.example.ui.screens.zakat

import com.example.platform.randomUuid

import com.example.platform.epochMillis

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.repository.*
import com.example.ui.components.*
import com.example.ui.theme.LocalSarimPalette
import com.example.util.feedback.AppDialogRequest
import com.example.util.feedback.DialogTone
import com.example.util.format.SarimFormat
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel
import com.example.data.repository.zakat.*
import com.example.ui.components.dialogs.*
import com.example.ui.components.ledger.*
private fun rs(amount: Double, hideMoney: Boolean): String {
  return SarimFormat.formatRs(kotlin.math.abs(amount), false, hideMoney)
}

internal fun zakatSummaryFor(state: SarimUiState, period: ZakatPeriod): ZakatSummary =
  SarimZakatPeriodEngine.compute(
    period = period,
    config = state.zakatBook.configFor(period),
    paid = state.zakatBook.paidFor(period),
    sales = state.sales,
    settlements = state.settlements,
    payments = state.paymentTransactions,
    factoryBatches = state.factoryBatches,
    productionEntries = state.productionEntries,
    expenses = state.expenses,
    materials = state.rawMaterials,
    purchases = state.purchases,
    formulas = state.formulas,
    customers = state.customers,
    entities = state.paymentEntities,
  )

/** Every item behind [zakatSummaryFor]'s totals (materials, suppliers, customers, reps), for the itemised PDF. */
internal fun zakatDetailFor(state: SarimUiState, period: ZakatPeriod): ZakatDetail =
  SarimZakatPeriodEngine.computeDetailed(
    period = period,
    config = state.zakatBook.configFor(period),
    paid = state.zakatBook.paidFor(period),
    sales = state.sales,
    settlements = state.settlements,
    payments = state.paymentTransactions,
    factoryBatches = state.factoryBatches,
    productionEntries = state.productionEntries,
    expenses = state.expenses,
    materials = state.rawMaterials,
    purchases = state.purchases,
    formulas = state.formulas,
    customers = state.customers,
    entities = state.paymentEntities,
  ).second

@Composable
internal fun rememberZakatSummary(state: SarimUiState, period: ZakatPeriod): ZakatSummary = remember(
  period,
  state.zakatBook,
  listOf(state.sales, state.settlements, state.paymentTransactions, state.factoryBatches),
  listOf(state.productionEntries, state.expenses, state.rawMaterials, state.purchases),
  listOf(state.formulas, state.customers, state.paymentEntities),
) {
  zakatSummaryFor(state, period)
}

/** Islamic-calendar period picker: the month the Zakat year opens on, and which year to calculate. */
@Composable
internal fun ZakatPeriodCard(book: ZakatBook, period: ZakatPeriod, viewModel: SarimViewModel) {
  val palette = LocalSarimPalette.current
  val now = epochMillis()
  val current = ZakatPeriod.containing(now, book.startMonth)
  val years = remember(book, current) {
    ((current.startYear downTo current.startYear - 10) +
      book.historyPeriods(now).filter { it.startMonth == book.startMonth }.map { it.startYear } +
      period.startYear)
      .distinct()
      .sortedDescending()
  }
  SarimCard(modifier = Modifier.fillMaxWidth()) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
      SarimSectionHeader(title = "Zakat Period", icon = SolarIcons.CalendarMonth, subtitle = "Islamic (Hijri) calendar")
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      SarimPopoverSelector(
        modifier = Modifier.weight(1f),
        label = "Zakat year",
        selectedText = if (period == current) "${period.title} (current)" else period.title,
        options = years.map { y ->
          ZakatPeriod(y, book.startMonth).let { if (it == current) "${it.title} (current)" else it.title }
        },
        onSelect = { idx, _ -> viewModel.selectZakatPeriod(ZakatPeriod(years[idx], book.startMonth)) },
        testTag = "zakat_period_year",
      )
      SarimPopoverSelector(
        modifier = Modifier.weight(1f),
        label = "Starts on 1st of",
        selectedText = SarimHijriCalendar.MONTH_NAMES[period.startMonth - 1],
        options = SarimHijriCalendar.MONTH_NAMES,
        onSelect = { idx, _ -> viewModel.setZakatStartMonth(idx + 1) },
        testTag = "zakat_period_month",
      )
      }
      Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(period.hijriRange, color = palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Text(period.gregorianRange, color = palette.textMuted, fontSize = 12.sp)
      }
      if (now in period.startEpoch..period.endEpoch) {
        SarimCallout(
          text = "This Zakat year is still running. Figures will change until it ends.",
          toneColor = palette.amber,
        )
      }
    }
  }
}

/** Paid-Zakat history, one collapsible block per Zakat period. */
@Composable
internal fun ZakatHistoryCard(
  state: SarimUiState,
  selected: ZakatPeriod,
  onRecordPayment: () -> Unit,
  onOpenPayment: (ZakatPayment) -> Unit,
) {
  val palette = LocalSarimPalette.current
  val hideMoney = state.hideMoneyFigures
  val book = state.zakatBook
  val periods = remember(book, selected) {
    (book.historyPeriods() + selected).distinct().sortedByDescending { it.startEpoch }
  }
  SarimCard(modifier = Modifier.fillMaxWidth()) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
      SarimSectionHeader(title = "Zakat History", icon = SolarIcons.Payments, subtitle = "Calculation and payments for each period")
      SarimSecondaryButton(
        text = "Record Zakat Payment",
        onClick = onRecordPayment,
        icon = SolarIcons.Add,
        modifier = Modifier.fillMaxWidth(),
        testTag = "zakat_add_payment_btn",
      )
      periods.forEach { period ->
        key(period.id) {
          val payments = book.paymentsFor(period)
          SarimCollapsibleDropdownSection(
            title = "${period.title} · ${SarimHijriCalendar.MONTH_NAMES[period.startMonth - 1]}",
            accentColor = if (period == selected) palette.green else palette.cyan,
            countText = if (payments.size == 1) "1 payment" else "${payments.size} payments",
            initiallyExpanded = period == selected,
          ) {
            Text(period.hijriRange, color = palette.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            Text(period.gregorianRange, color = palette.textMuted, fontSize = 11.5.sp)
            val summary = rememberZakatSummary(state, period)
            Row(Modifier.fillMaxWidth()) {
              SarimStatTile("Due", rs(summary.grossZakatDue, hideMoney), Modifier.weight(1f), palette.amber)
              SarimStatTile("Paid", rs(summary.advanceZakatPaid, hideMoney), Modifier.weight(1f), palette.green)
              SarimStatTile("Remaining", rs(summary.remainingZakatPayable, hideMoney), Modifier.weight(1f), palette.red)
            }
            SarimRecordTable(
              rows = payments.map { p ->
                RecordRow(
                  key = p.id,
                  name = p.name,
                  details = listOfNotNull(
                    RecordDetail(p.phone),
                    p.address.takeIf { it.isNotBlank() }?.let { RecordDetail(it) },
                    RecordDetail("${SarimHijriCalendar.format(SarimHijriCalendar.fromMillis(p.dateEpoch))} AH · ${SarimFormat.formatDateFriendly(p.dateEpoch)}"),
                  ),
                  amount = rs(p.amount, hideMoney),
                  amountColor = palette.green,
                  onClick = { onOpenPayment(p) },
                )
              },
              stats = if (payments.isEmpty()) emptyList() else listOf(RecordStat("Total paid", rs(payments.sumOf { it.amount }, hideMoney), palette.green)),
              emptyTitle = "No Zakat paid in this period",
              emptyHint = "Payments you record for this period appear here.",
              maxListHeight = 320.dp,
            )
          }
        }
      }
    }
  }
}

@Composable
internal fun ZakatPaymentDialog(
  initial: ZakatPayment?,
  defaultPeriod: ZakatPeriod,
  book: ZakatBook,
  onDismiss: () -> Unit,
  onSave: (ZakatPayment) -> Unit,
) {
  val palette = LocalSarimPalette.current
  var name by remember { mutableStateOf(initial?.name.orEmpty()) }
  var phone by remember { mutableStateOf(initial?.phone.orEmpty()) }
  var address by remember { mutableStateOf(initial?.address.orEmpty()) }
  var amountText by remember {
    mutableStateOf(initial?.amount?.let { SarimFormat.formatQty(it, 2).replace(",", "") }.orEmpty())
  }
  var dateEpoch by remember { mutableStateOf(initial?.dateEpoch ?: epochMillis()) }
  var period by remember { mutableStateOf(initial?.let { ZakatPeriod.fromId(it.periodId) } ?: defaultPeriod) }
  var errorText by remember { mutableStateOf<String?>(null) }
  val periods = remember(book, defaultPeriod) {
    (book.historyPeriods() + defaultPeriod + period).distinct().sortedByDescending { it.startEpoch }
  }
  fun label(p: ZakatPeriod) = "${p.title} · ${SarimHijriCalendar.MONTH_NAMES[p.startMonth - 1]}"

  SarimGlassDialogShell(
    tone = DialogTone.SUCCESS,
    icon = if (initial == null) SolarIcons.Add else SolarIcons.Edit,
    title = if (initial == null) "Record Zakat Payment" else "Edit Zakat Payment",
    chipLabel = "Paid Zakat",
    maxWidth = 460.dp,
    dismissOnClickOutside = false,
    onDismiss = onDismiss,
    footerContent = {
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SarimGlassDialogButton(
          text = "Cancel",
          solid = false,
          tone = DialogTone.SUCCESS,
          onClick = onDismiss,
          modifier = Modifier.weight(1f),
          testTag = "zakat_payment_cancel",
        )
        SarimGlassDialogButton(
          text = "Save",
          solid = true,
          tone = DialogTone.SUCCESS,
          onClick = {
            val amount = SarimFormat.parseSafeDouble(amountText)
            when {
              name.isBlank() -> errorText = "Enter the recipient's name."
              phone.count { it.isDigit() } < 7 -> errorText = "Enter a valid phone number."
              amount == null || amount <= 0.0 -> errorText = "Enter a valid amount greater than zero."
              else -> onSave(
                ZakatPayment(
                  id = initial?.id ?: "zkp_${randomUuid()}",
                  periodId = period.id,
                  name = name,
                  phone = phone,
                  address = address,
                  amount = amount,
                  dateEpoch = dateEpoch,
                )
              )
            }
          },
          modifier = Modifier.weight(1f),
          testTag = "zakat_payment_save",
        )
      }
    },
    bodyContent = {
      Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val gap = Arrangement.spacedBy(8.dp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = gap) {
          SarimTextField(
            value = name,
            onValueChange = { name = it; errorText = null },
            label = "Name",
            placeholder = "Recipient",
            maxLength = 80,
            modifier = Modifier.weight(1f),
            testTag = "zakat_payment_name",
          )
          SarimTextField(
            value = phone,
            onValueChange = { phone = it; errorText = null },
            label = "Phone",
            placeholder = "03xx xxxxxxx",
            keyboardType = KeyboardType.Phone,
            maxLength = 24,
            modifier = Modifier.weight(1f),
            testTag = "zakat_payment_phone",
          )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = gap) {
          SarimTextField(
            value = amountText,
            onValueChange = { raw ->
              if (raw.isEmpty() || raw.matches(Regex("^\\d*(\\.\\d{0,2})?$"))) {
                amountText = raw
                errorText = null
              }
            },
            label = "Amount",
            placeholder = "0",
            keyboardType = KeyboardType.Decimal,
            groupDigits = true,
            modifier = Modifier.weight(1f),
            testTag = "zakat_payment_amount",
          )
          SarimTextField(
            value = address,
            onValueChange = { address = it },
            label = "Address (Optional)",
            placeholder = "Area, city",
            maxLength = 160,
            modifier = Modifier.weight(1f),
            testTag = "zakat_payment_address",
          )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = gap) {
          SarimPopoverSelector(
            label = "Zakat period",
            selectedText = label(period),
            options = periods.map { label(it) },
            onSelect = { idx, _ -> period = periods[idx] },
            modifier = Modifier.weight(1f),
            testTag = "zakat_payment_period",
          )
          SarimDatePickerField(
            label = "Date paid",
            dateEpoch = dateEpoch,
            onDateSelected = { dateEpoch = it },
            modifier = Modifier.weight(1f),
            testTag = "zakat_payment_date",
          )
        }
        Text(
          "${SarimHijriCalendar.format(SarimHijriCalendar.fromMillis(dateEpoch))} AH",
          color = palette.textMuted,
          fontSize = 12.sp,
        )
        if (!errorText.isNullOrBlank()) {
          SarimCallout(text = errorText!!, toneColor = palette.red)
        }
      }
    },
  )
}

