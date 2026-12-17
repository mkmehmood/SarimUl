package com.example.ui.screens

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
import com.example.util.AppDialogRequest
import com.example.util.DialogTone
import com.example.util.SarimFormat
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel
import java.util.UUID

private fun rs(amount: Double, hideMoney: Boolean): String {
  val sign = if (amount < -0.005) "-" else ""
  return "${sign}Rs ${SarimFormat.formatRs(kotlin.math.abs(amount), false, hideMoney)}"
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
  val now = System.currentTimeMillis()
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
      SarimPopoverSelector(
        label = "Zakat year",
        selectedText = if (period == current) "${period.title} (current)" else period.title,
        options = years.map { y ->
          ZakatPeriod(y, book.startMonth).let { if (it == current) "${it.title} (current)" else it.title }
        },
        onSelect = { idx, _ -> viewModel.selectZakatPeriod(ZakatPeriod(years[idx], book.startMonth)) },
        testTag = "zakat_period_year",
      )
      SarimPopoverSelector(
        label = "Year starts on 1st of",
        selectedText = SarimHijriCalendar.MONTH_NAMES[period.startMonth - 1],
        options = SarimHijriCalendar.MONTH_NAMES,
        onSelect = { idx, _ -> viewModel.setZakatStartMonth(idx + 1) },
        testTag = "zakat_period_month",
      )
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

@Composable
internal fun ZakatSummaryCard(
  summary: ZakatSummary,
  period: ZakatPeriod,
  hideMoney: Boolean,
  onRecordPayment: () -> Unit,
  onShare: () -> Unit,
) {
  val palette = LocalSarimPalette.current
  val due = summary.status == ZakatEligibilityStatus.ZAKAT_DUE
  val estimated = summary.status == ZakatEligibilityStatus.RATE_REQUIRED
  SarimCard(modifier = Modifier.fillMaxWidth()) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
      SarimSectionHeader(
        title = "Zakat for ${period.title}",
        icon = SolarIcons.Scale,
        subtitle = when (summary.status) {
          ZakatEligibilityStatus.ZAKAT_DUE -> "Above Nisab, Zakat is due"
          ZakatEligibilityStatus.BELOW_NISAB -> "Below Nisab, no Zakat due"
          ZakatEligibilityStatus.RATE_REQUIRED -> "Enter the Nisab rate below to confirm"
        },
      )
      Row(Modifier.fillMaxWidth()) {
        SarimStatTile("Assets", rs(summary.grossAssetsAfterShare, hideMoney), Modifier.weight(1f), palette.green)
        SarimStatTile("Deductions", rs(summary.totalDeductionsAfterShare, hideMoney), Modifier.weight(1f), palette.red)
      }
      Row(Modifier.fillMaxWidth()) {
        SarimStatTile("Net wealth", rs(summary.netZakatableWealth, hideMoney), Modifier.weight(1f), palette.cyan)
        SarimStatTile(
          "Nisab",
          if (summary.nisabConfigured) rs(summary.nisabThreshold, hideMoney) else "Not set",
          Modifier.weight(1f),
          palette.amber,
        )
      }
      Row(Modifier.fillMaxWidth()) {
        SarimStatTile(
          if (estimated) "Estimated at 2.5%" else "Zakat due (2.5%)",
          rs(if (estimated) summary.estimatedZakatAtRate else summary.grossZakatDue, hideMoney),
          Modifier.weight(1f),
          if (due) palette.green else palette.textMuted,
        )
        SarimStatTile("Paid", rs(summary.advanceZakatPaid, hideMoney), Modifier.weight(1f), palette.emerald)
      }
      SarimStatTile(
        "Remaining to pay",
        rs(summary.remainingZakatPayable, hideMoney),
        Modifier.fillMaxWidth(),
        if (summary.remainingZakatPayable > 0.005) palette.red else palette.green,
        subText = if (summary.status == ZakatEligibilityStatus.ZAKAT_DUE && summary.advanceZakatPaid > summary.grossZakatDue + 0.005) {
          "Paid ${rs(summary.advanceZakatPaid - summary.grossZakatDue, hideMoney)} more than due"
        } else null,
      )
      SarimPrimaryButton(
        text = "Record Zakat Payment",
        onClick = onRecordPayment,
        icon = SolarIcons.Add,
        modifier = Modifier.fillMaxWidth(),
        testTag = "zakat_add_payment_btn",
      )
      SarimSecondaryButton(
        text = "Urdu PDF",
        onClick = onShare,
        icon = SolarIcons.Share,
        modifier = Modifier.fillMaxWidth(),
        testTag = "zakat_share_btn",
      )
    }
  }
}

@Composable
internal fun ZakatBusinessCard(
  summary: ZakatSummary,
  hideMoney: Boolean,
  viewModel: SarimViewModel,
) {
  val cfg = summary.config
  val app = summary.app
  SarimCard(modifier = Modifier.fillMaxWidth()) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
      SarimSectionHeader(
        title = "Business Wealth",
        icon = SolarIcons.AccountBalanceWallet,
        subtitle = "Only records dated inside this Zakat year",
      )
      SarimCheckboxRow(
        checked = cfg.includeCashAndBank,
        onCheckedChange = { v -> viewModel.updateZakatConfig { it.copy(includeCashAndBank = v) } },
        label = "Cash in hand · ${rs(app.cashAndBankAsset, hideMoney)}",
        testTag = "zakat_src_cash",
      )
      SarimCheckboxRow(
        checked = cfg.includeInventory,
        onCheckedChange = { v -> viewModel.updateZakatConfig { it.copy(includeInventory = v) } },
        label = "Factory inventory added · ${rs(app.factoryInventoryTotal, hideMoney)}",
        testTag = "zakat_src_inventory",
      )
      SarimCheckboxRow(
        checked = cfg.includeReceivables,
        onCheckedChange = { v -> viewModel.updateZakatConfig { it.copy(includeReceivables = v) } },
        label = "Receivables · ${rs(app.totalReceivables, hideMoney)}",
        testTag = "zakat_src_receivables",
      )
      SarimCheckboxRow(
        checked = cfg.includePayables,
        onCheckedChange = { v -> viewModel.updateZakatConfig { it.copy(includePayables = v) } },
        label = "Payables (deducted) · ${rs(app.totalPayables, hideMoney)}",
        testTag = "zakat_src_payables",
      )
      SarimCollapsibleDropdownSection(title = "How these were calculated", accentColor = LocalSarimPalette.current.cyan) {
        SarimGlassBulletList(
          tone = DialogTone.SUCCESS,
          items = listOf(
            "Production output: ${rs(app.productionTotalValue, hideMoney)}",
            "Sold via Sales tab: ${rs(app.soldViaSalesTabValue, hideMoney)}",
            "Production returns: ${rs(app.productionReturnedValue, hideMoney)}",
            "Unsold production, assumed sold at factory: ${rs(app.factoryProductionNet, hideMoney)}",
            "Sales and rep cash, incl. collections on older credit: ${rs(app.salesAndRepCashNet, hideMoney)}",
            "Payments and expenses, net: ${rs(app.paymentsAndExpensesNet, hideMoney)}",
            "Receivables: customers ${rs(app.directReceivablesTotal, hideMoney)}, reps ${rs(app.repReceivablesTotal, hideMoney)}, entities ${rs(app.entityReceivablesTotal, hideMoney)}",
            "Payables: suppliers ${rs(app.supplierPayablesTotal, hideMoney)}, entities ${rs(app.entityPayablesTotal, hideMoney)}, commission ${rs(app.commissionPayablesTotal, hideMoney)}",
          ),
        )
      }
    }
  }
}

@Composable
internal fun ZakatCustomItemsCard(
  items: List<ZakatCustomItem>,
  hideMoney: Boolean,
  viewModel: SarimViewModel,
  onAdd: () -> Unit,
  onEdit: (ZakatCustomItem) -> Unit,
) {
  val palette = LocalSarimPalette.current
  var openId by remember { mutableStateOf<String?>(null) }
  SarimCard(modifier = Modifier.fillMaxWidth()) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
      SarimSectionHeader(title = "Personal & Custom Items", icon = SolarIcons.Scale, subtitle = "Saved for this Zakat year")
      SarimRecordTable(
        rows = items.map { item ->
          val debt = item.category.isLiability
          RecordRow(
            key = item.id,
            name = item.title,
            showAvatar = false,
            details = listOfNotNull(
              RecordDetail(item.category.label),
              item.note.takeIf { it.isNotBlank() }?.let { RecordDetail(it) },
              if (item.enabled) null else RecordDetail("Not counted"),
            ),
            amount = (if (debt) "-" else "+") + rs(item.amount, hideMoney),
            amountColor = when {
              !item.enabled -> palette.textMuted
              debt -> palette.red
              else -> palette.green
            },
            onClick = { openId = item.id },
          )
        },
        stats = emptyList(),
        emptyTitle = "No items for this year",
        emptyHint = "Add gold, silver, savings, committee/BC or personal debts.",
      )
      SarimSecondaryButton(
        text = "Add Item",
        onClick = onAdd,
        icon = SolarIcons.Add,
        modifier = Modifier.fillMaxWidth(),
        testTag = "zakat_add_custom_btn",
      )
    }
  }
  items.firstOrNull { it.id == openId }?.let { item ->
    SarimRecordBottomSheet(
      title = item.title,
      subtitle = item.category.label,
      amountText = rs(item.amount, hideMoney),
      amountColor = if (item.category.isLiability) palette.red else palette.green,
      metrics = listOfNotNull(
        "Counted" to if (item.enabled) "Yes" else "No",
        item.note.takeIf { it.isNotBlank() }?.let { "Note" to it },
      ),
      onDismiss = { openId = null },
      onEdit = {
        openId = null
        onEdit(item)
      },
      onDelete = {
        openId = null
        viewModel.showDialog(
          AppDialogRequest(
            title = "Delete item?",
            body = "Remove \"${item.title}\" from this Zakat year?",
            tone = DialogTone.WARNING,
            confirmLabel = "Delete",
            onConfirm = { viewModel.deleteZakatCustomItem(item.id) },
          )
        )
      },
      extraActionLabel = if (item.enabled) "Don't count" else "Count",
      onExtraAction = {
        openId = null
        viewModel.toggleZakatCustomItem(item.id, !item.enabled)
      },
    )
  }
}

/** Paid-Zakat history, one collapsible block per Zakat period. */
@Composable
internal fun ZakatHistoryCard(
  state: SarimUiState,
  selected: ZakatPeriod,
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
  var dateEpoch by remember { mutableStateOf(initial?.dateEpoch ?: System.currentTimeMillis()) }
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
                  id = initial?.id ?: "zkp_${UUID.randomUUID()}",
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
        SarimPopoverSelector(
          label = "Zakat period",
          selectedText = label(period),
          options = periods.map { label(it) },
          onSelect = { idx, _ -> period = periods[idx] },
          testTag = "zakat_payment_period",
        )
        SarimTextField(
          value = name,
          onValueChange = { name = it; errorText = null },
          label = "Name",
          placeholder = "Recipient name",
          maxLength = 80,
          testTag = "zakat_payment_name",
        )
        SarimTextField(
          value = phone,
          onValueChange = { phone = it; errorText = null },
          label = "Phone number",
          placeholder = "03xx xxxxxxx",
          keyboardType = KeyboardType.Phone,
          maxLength = 24,
          testTag = "zakat_payment_phone",
        )
        SarimTextField(
          value = address,
          onValueChange = { address = it },
          label = "Address (Optional)",
          placeholder = "Street, area, city",
          maxLength = 160,
          testTag = "zakat_payment_address",
        )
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
          prefixText = "Rs",
          keyboardType = KeyboardType.Decimal,
          groupDigits = true,
          testTag = "zakat_payment_amount",
        )
        SarimDatePickerField(
          label = "Date paid",
          dateEpoch = dateEpoch,
          onDateSelected = { dateEpoch = it },
          testTag = "zakat_payment_date",
        )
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

@Composable
internal fun ZakatCustomItemDialog(
  initial: ZakatCustomItem?,
  onDismiss: () -> Unit,
  onSave: (ZakatCustomItem) -> Unit,
) {
  val palette = LocalSarimPalette.current
  var isLiability by remember(initial) { mutableStateOf(initial?.category?.isLiability ?: false) }
  var selectedCategory by remember(initial) {
    mutableStateOf(initial?.category ?: ZakatCustomCategory.CASH_SAVINGS)
  }
  var title by remember(initial) { mutableStateOf(initial?.title.orEmpty()) }
  var amountText by remember(initial) {
    mutableStateOf(initial?.amount?.takeIf { it > 0.0 }?.let { SarimFormat.formatQty(it, 2).replace(",", "") }.orEmpty())
  }
  var note by remember(initial) { mutableStateOf(initial?.note.orEmpty()) }
  var errorText by remember(initial) { mutableStateOf<String?>(null) }

  val categoriesForSide = remember(isLiability) {
    ZakatCustomCategory.entries.filter { it.isLiability == isLiability }
  }

  LaunchedEffect(isLiability) {
    if (selectedCategory.isLiability != isLiability) {
      selectedCategory = categoriesForSide.first()
    }
  }

  val dlgTone = if (isLiability) DialogTone.WARNING else DialogTone.SUCCESS
  SarimGlassDialogShell(
    tone = dlgTone,
    icon = if (initial == null) SolarIcons.Add else SolarIcons.Edit,
    title = if (initial == null) "Add Custom Zakat Item" else "Edit Custom Zakat Item",
    chipLabel = if (isLiability) "Deductible debt" else "Zakatable asset",
    maxWidth = 460.dp,
    onDismiss = onDismiss,
    footerContent = {
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SarimGlassDialogButton(
          text = "Cancel",
          solid = false,
          tone = dlgTone,
          onClick = onDismiss,
          modifier = Modifier.weight(1f),
          testTag = "zakat_dialog_cancel",
        )
        SarimGlassDialogButton(
          text = if (initial == null) "Add Item" else "Save",
          solid = true,
          tone = dlgTone,
          onClick = {
            val cleanTitle = title.trim()
            val parsedAmount = SarimFormat.parseSafeDouble(amountText)
            when {
              cleanTitle.isBlank() -> errorText = "Enter a title for this item."
              parsedAmount == null || parsedAmount <= 0.0 -> errorText = "Enter a valid amount greater than zero."
              else -> onSave(
                ZakatCustomItem(
                  id = initial?.id ?: "zk_${UUID.randomUUID().toString().take(12)}",
                  title = cleanTitle,
                  category = selectedCategory,
                  amount = parsedAmount,
                  note = note.trim(),
                  enabled = initial?.enabled ?: true,
                )
              )
            }
          },
          modifier = Modifier.weight(1f),
          testTag = "zakat_dialog_save",
        )
      }
    },
    bodyContent = {
      Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SarimToggleGroup(
          options = listOf(false, true),
          selected = isLiability,
          labelOf = { debt -> if (debt) "Deductible Debt (-)" else "Zakatable Asset (+)" },
          onSelect = { isLiability = it },
          colorOf = { debt -> if (debt) palette.red else palette.green },
          testTagOf = { debt -> "zakat_dialog_kind_${if (debt) 1 else 0}" },
        )

        SarimPopoverSelector(
          label = "Category",
          selectedText = selectedCategory.label,
          options = categoriesForSide.map { it.label },
          onSelect = { idx, _ -> selectedCategory = categoriesForSide.getOrElse(idx) { categoriesForSide.first() } },
          testTag = "zakat_dialog_category",
        )

        Text(
          text = selectedCategory.description,
          color = palette.textMuted,
          fontSize = 11.5.sp,
          lineHeight = 16.sp,
        )

        SarimTextField(
          value = title,
          onValueChange = {
            title = it
            errorText = null
          },
          label = "Item Title",
          placeholder = if (isLiability) "e.g. Unpaid utility bill" else "e.g. Family gold, Meezan savings",
          maxLength = 60,
          testTag = "zakat_dialog_title",
        )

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
          prefixText = "Rs",
          keyboardType = KeyboardType.Decimal,
          groupDigits = true,
          testTag = "zakat_dialog_amount",
        )

        SarimTextField(
          value = note,
          onValueChange = { note = it },
          label = "Note (Optional)",
          placeholder = "Weight in tolas / grams or reference",
          maxLength = 120,
          testTag = "zakat_dialog_note",
        )

        if (!errorText.isNullOrBlank()) {
          SarimCallout(text = errorText!!, toneColor = palette.red)
        }
      }
    },
  )
}

@Composable
internal fun ZakatHanafiReferenceCard() {
  SarimCollapsibleDropdownSection(
    title = "Hanafi Sharia Principles Applied",
    accentColor = LocalSarimPalette.current.green,
  ) {
    SarimGlassBulletList(
      tone = DialogTone.SUCCESS,
      items = listOf(
        "Nisab: silver (52.5 tolas / 612.36 g) applies whenever cash, receivables or trade stock exist. Gold (7.5 tolas / 87.48 g) applies when owning gold exclusively.",
        "Rate: 2.5% (1/40th) for one Islamic lunar year.",
        "Production sold through the Sales tab flows into cash or receivables; remaining unsold production is assumed sold at factory level.",
        "Raw materials and formula units are zakatable. Machinery, tools, vehicles and buildings are exempt.",
        "Strong receivables are zakatable; payables due and irrecoverable debts are deducted.",
      ),
    )
  }
}
