package com.example.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.repository.*
import com.example.ui.components.*
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.TabularNumberStyle
import com.example.util.AppDialogRequest
import com.example.util.DialogTone
import com.example.util.SarimFormat
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel
import java.util.Locale

private fun plainDecimalString(v: Double): String {
  if (v <= 0.0) return ""
  return if (v % 1.0 == 0.0) v.toLong().toString() else SarimFormat.formatQty(v, 2).replace(",", "")
}

@Composable
fun ZakatCalculatorScreen(
  state: SarimUiState,
  viewModel: SarimViewModel,
) {
  val palette = LocalSarimPalette.current
  val clipboardManager = LocalClipboardManager.current
  val hideMoney = state.hideMoneyFigures
  val cfg = state.zakatConfig

  val summary = remember(
    state.snapshot,
    state.stores,
    state.dailyLedger,
    state.settlements,
    cfg,
  ) {
    SarimZakatEngine.compute(
      snapshot = state.snapshot,
      stores = state.stores,
      dailyLedger = state.dailyLedger,
      settlements = state.settlements,
      config = cfg,
    )
  }

  var editingCustomItem by remember { mutableStateOf<ZakatCustomItem?>(null) }
  var showCustomDialog by remember { mutableStateOf(false) }

  var silverText by remember { mutableStateOf(plainDecimalString(cfg.silverRate)) }
  var goldText by remember { mutableStateOf(plainDecimalString(cfg.goldRate)) }
  var customNisabText by remember { mutableStateOf(plainDecimalString(cfg.customNisabAmount)) }
  var shareText by remember {
    mutableStateOf(
      if (cfg.ownershipSharePercent % 1.0 == 0.0) cfg.ownershipSharePercent.toInt().toString()
      else SarimFormat.formatQty(cfg.ownershipSharePercent, 1).replace(",", "")
    )
  }
  var doubtfulText by remember { mutableStateOf(plainDecimalString(cfg.doubtfulDebtDeduction)) }
  var advancePaidText by remember { mutableStateOf(plainDecimalString(cfg.zakatAlreadyPaid)) }

  LaunchedEffect(cfg.updatedAt, cfg.priceUnit) {
    if ((SarimFormat.parseSafeDouble(silverText) ?: 0.0) != cfg.silverRate) {
      silverText = plainDecimalString(cfg.silverRate)
    }
    if ((SarimFormat.parseSafeDouble(goldText) ?: 0.0) != cfg.goldRate) {
      goldText = plainDecimalString(cfg.goldRate)
    }
    if ((SarimFormat.parseSafeDouble(customNisabText) ?: 0.0) != cfg.customNisabAmount) {
      customNisabText = plainDecimalString(cfg.customNisabAmount)
    }
    if ((SarimFormat.parseSafeDouble(shareText) ?: -1.0) != cfg.ownershipSharePercent) {
      shareText = if (cfg.ownershipSharePercent % 1.0 == 0.0) {
        cfg.ownershipSharePercent.toInt().toString()
      } else {
        SarimFormat.formatQty(cfg.ownershipSharePercent, 1).replace(",", "")
      }
    }
    if ((SarimFormat.parseSafeDouble(doubtfulText) ?: 0.0) != cfg.doubtfulDebtDeduction) {
      doubtfulText = plainDecimalString(cfg.doubtfulDebtDeduction)
    }
    if ((SarimFormat.parseSafeDouble(advancePaidText) ?: 0.0) != cfg.zakatAlreadyPaid) {
      advancePaidText = plainDecimalString(cfg.zakatAlreadyPaid)
    }
  }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(SarimLayout.ScreenPadding),
    verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
  ) {
    val statusBadge = when (summary.status) {
      ZakatEligibilityStatus.ZAKAT_DUE -> "ZAKAT OBLIGATORY"
      ZakatEligibilityStatus.BELOW_NISAB -> "BELOW NISAB"
      ZakatEligibilityStatus.RATE_REQUIRED -> "SET NISAB RATE"
    }
    val statusColor = when (summary.status) {
      ZakatEligibilityStatus.ZAKAT_DUE -> palette.green
      ZakatEligibilityStatus.BELOW_NISAB -> palette.textMuted
      ZakatEligibilityStatus.RATE_REQUIRED -> palette.amber
    }

    SarimCard(
      borderColor = if (summary.status == ZakatEligibilityStatus.ZAKAT_DUE) palette.green else palette.border,
      tonalAccent = if (summary.status == ZakatEligibilityStatus.ZAKAT_DUE) palette.green else null,
    ) {
      SarimSectionHeader(
        title = "Hanafi Sharia Zakat",
        subtitle = "${cfg.hawlCalendar.label} · ${cfg.nisabStandard.shortLabel}",
        badge = statusBadge,
        accent = statusColor,
      )

      Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
          text = if (summary.status == ZakatEligibilityStatus.RATE_REQUIRED) {
            "ESTIMATED ZAKAT (AT ${String.format(Locale.US, "%.3f", summary.ratePercent).trimEnd('0').trimEnd('.')}%)"
          } else {
            "REMAINING ZAKAT PAYABLE"
          },
          color = palette.textMuted,
          fontSize = 10.5.sp,
          fontWeight = FontWeight.SemiBold,
          letterSpacing = 0.8.sp,
        )
        val displayZakat = if (summary.status == ZakatEligibilityStatus.RATE_REQUIRED) {
          summary.estimatedZakatAtRate
        } else {
          summary.remainingZakatPayable
        }
        Text(
          text = "Rs ${SarimFormat.formatRs(displayZakat, false, hideMoney)}",
          color = if (summary.status == ZakatEligibilityStatus.ZAKAT_DUE) palette.green else palette.textPrimary,
          style = TabularNumberStyle.copy(fontSize = 28.sp, fontWeight = FontWeight.ExtraBold),
          modifier = Modifier.testTag("zakat_payable_amount"),
        )
        if (summary.status == ZakatEligibilityStatus.ZAKAT_DUE && summary.advanceZakatPaid > 0.0) {
          Text(
            text = "Gross Zakat: Rs ${SarimFormat.formatRs(summary.grossZakatDue, false, hideMoney)} · Advance Paid: -Rs ${SarimFormat.formatRs(summary.advanceZakatPaid, false, hideMoney)}",
            color = palette.textMuted,
            fontSize = 11.5.sp,
          )
        }
      }

      if (summary.status == ZakatEligibilityStatus.RATE_REQUIRED) {
        val rateSubject = when (cfg.nisabStandard) {
          ZakatNisabStandard.SILVER -> "Silver (${cfg.nisabStandard.tolas} tolas / ${cfg.nisabStandard.grams} g)"
          ZakatNisabStandard.GOLD -> "Gold (${cfg.nisabStandard.tolas} tolas / ${cfg.nisabStandard.grams} g)"
          ZakatNisabStandard.CUSTOM -> "Custom Nisab threshold"
        }
        SarimCallout(
          text = "Enter current market $rateSubject rate below to verify if Nisab is met.",
          toneColor = palette.amber,
        )
      } else if (summary.status == ZakatEligibilityStatus.BELOW_NISAB) {
        SarimCallout(
          text = "Net zakatable wealth (Rs ${SarimFormat.formatRs(summary.netZakatableWealth, false, hideMoney)}) is below Nisab (Rs ${SarimFormat.formatRs(summary.nisabThreshold, false, hideMoney)}). Zakat is not obligatory.",
          toneColor = palette.textMuted,
          icon = SolarIcons.CheckCircle,
        )
      }

      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SarimStatTile(
          label = "Net Zakatable Wealth",
          value = "Rs ${SarimFormat.formatRs(summary.netZakatableWealth, false, hideMoney)}",
          subText = if (summary.rawNetZakatableWealth < 0.0) "Liabilities exceed assets by Rs ${SarimFormat.formatRs(-summary.rawNetZakatableWealth, false, hideMoney)}" else null,
          accentColor = palette.textPrimary,
          modifier = Modifier.weight(1f),
        )
        SarimStatTile(
          label = "Nisab Threshold",
          value = if (summary.nisabConfigured) "Rs ${SarimFormat.formatRs(summary.nisabThreshold, false, hideMoney)}" else "Rate needed",
          subText = if (cfg.nisabStandard != ZakatNisabStandard.CUSTOM) "${cfg.nisabStandard.tolas} Tola / ${cfg.nisabStandard.grams} g" else "Custom",
          accentColor = statusColor,
          modifier = Modifier.weight(1f),
        )
      }
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SarimStatTile(
          label = "Gross Assets",
          value = "Rs ${SarimFormat.formatRs(summary.grossAssetsAfterShare, false, hideMoney)}",
          accentColor = palette.green,
          modifier = Modifier.weight(1f),
        )
        SarimStatTile(
          label = "Deductible Debts",
          value = "Rs ${SarimFormat.formatRs(summary.totalDeductionsAfterShare, false, hideMoney)}",
          accentColor = palette.red,
          modifier = Modifier.weight(1f),
        )
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(SarimButtonDefaults.RowSpacing),
      ) {
        SarimSecondaryButton(
          text = "Copy Statement",
          onClick = {
            val report = SarimZakatEngine.formatSummaryReport(summary, state.signedInDisplayName, hideMoney)
            clipboardManager.setText(AnnotatedString(report))
            viewModel.postStatus("Zakat statement copied")
          },
          modifier = Modifier.weight(1f),
          testTag = "zakat_copy_btn",
        )
        SarimPrimaryButton(
          text = "Share Report",
          onClick = {
            val report = SarimZakatEngine.formatSummaryReport(summary, state.signedInDisplayName, hideMoney)
            val shared = viewModel.platform.shareTextFile(
              fileName = "hanafi_zakat_statement.txt",
              mimeType = "text/plain",
              title = "Hanafi Zakat Statement",
              content = report,
            )
            if (!shared) {
              clipboardManager.setText(AnnotatedString(report))
              viewModel.postStatus("Zakat statement copied to clipboard")
            }
          },
          modifier = Modifier.weight(1f),
          testTag = "zakat_share_btn",
        )
      }
    }

    SarimCard {
      SarimSectionHeader(
        title = "Hanafi Nisab & Hawl Rules",
        subtitle = "Configure live silver/gold rates, calendar, and valuation basis",
      )

      SarimFieldLabel("Nisab Standard")
      SarimToggleGroup(
        options = ZakatNisabStandard.entries,
        selected = cfg.nisabStandard,
        labelOf = { it.shortLabel },
        subLabelOf = {
          when (it) {
            ZakatNisabStandard.SILVER -> "Hanafi Default"
            ZakatNisabStandard.GOLD -> "Gold Only"
            ZakatNisabStandard.CUSTOM -> "Fixed Rs"
          }
        },
        onSelect = { std -> viewModel.updateZakatConfig { it.copy(nisabStandard = std) } },
        testTagPrefix = "zakat_nisab",
      )
      Text(
        text = when (cfg.nisabStandard) {
          ZakatNisabStandard.SILVER -> "Hanafi rule (Anfa' lil-Fuqara'): Silver Nisab (52.5 tolas / 612.36 g) applies whenever cash, receivables, or trade goods exist."
          ZakatNisabStandard.GOLD -> "Use 7.5 tolas (87.48 g) Gold Nisab only if zakatable wealth consists solely of gold."
          ZakatNisabStandard.CUSTOM -> "Set an explicit Nisab currency threshold directly."
        },
        color = palette.textMuted,
        fontSize = 11.5.sp,
        lineHeight = 16.sp,
      )

      if (cfg.nisabStandard != ZakatNisabStandard.CUSTOM) {
        SarimFieldLabel("Bullion Price Unit")
        SarimToggleGroup(
          options = ZakatPriceUnit.entries,
          selected = cfg.priceUnit,
          labelOf = { it.label },
          onSelect = { targetUnit ->
            viewModel.updateZakatConfig { SarimZakatEngine.convertConfigUnit(it, targetUnit) }
          },
          testTagPrefix = "zakat_unit",
        )

        if (cfg.nisabStandard == ZakatNisabStandard.SILVER) {
          SarimTextField(
            value = silverText,
            onValueChange = { raw ->
              if (raw.isEmpty() || raw.matches(Regex("^\\d*(\\.\\d{0,2})?$"))) {
                silverText = raw
                val parsed = if (raw.isBlank()) 0.0 else raw.toDoubleOrNull()
                if (parsed != null) viewModel.updateZakatConfig { it.copy(silverRate = parsed) }
              }
            },
            label = "Silver Rate (${cfg.priceUnit.shortLabel})",
            placeholder = if (cfg.priceUnit == ZakatPriceUnit.PER_TOLA) "e.g. 3400" else "e.g. 291.50",
            prefixText = "Rs",
            keyboardType = KeyboardType.Decimal,
            groupDigits = true,
            testTag = "zakat_silver_rate",
          )
        } else {
          SarimTextField(
            value = goldText,
            onValueChange = { raw ->
              if (raw.isEmpty() || raw.matches(Regex("^\\d*(\\.\\d{0,2})?$"))) {
                goldText = raw
                val parsed = if (raw.isBlank()) 0.0 else raw.toDoubleOrNull()
                if (parsed != null) viewModel.updateZakatConfig { it.copy(goldRate = parsed) }
              }
            },
            label = "Gold Rate (${cfg.priceUnit.shortLabel})",
            placeholder = if (cfg.priceUnit == ZakatPriceUnit.PER_TOLA) "e.g. 280000" else "e.g. 24005",
            prefixText = "Rs",
            keyboardType = KeyboardType.Decimal,
            groupDigits = true,
            testTag = "zakat_gold_rate",
          )
        }
      } else {
        SarimTextField(
          value = customNisabText,
          onValueChange = { raw ->
            if (raw.isEmpty() || raw.matches(Regex("^\\d*(\\.\\d{0,2})?$"))) {
              customNisabText = raw
              val parsed = if (raw.isBlank()) 0.0 else raw.toDoubleOrNull()
              if (parsed != null) viewModel.updateZakatConfig { it.copy(customNisabAmount = parsed) }
            }
          },
          label = "Custom Nisab Amount",
          placeholder = "e.g. 178500",
          prefixText = "Rs",
          keyboardType = KeyboardType.Decimal,
          groupDigits = true,
          testTag = "zakat_custom_nisab",
        )
      }

      SarimFieldLabel("Hawl Calendar & Rate")
      SarimToggleGroup(
        options = ZakatHawlCalendar.entries,
        selected = cfg.hawlCalendar,
        labelOf = { it.label },
        onSelect = { cal -> viewModel.updateZakatConfig { it.copy(hawlCalendar = cal) } },
        testTagPrefix = "zakat_hawl",
      )

      SarimFieldLabel("Finished Stock Valuation (Amwal al-Tijarah)")
      SarimToggleGroup(
        options = ZakatStockValuation.entries,
        selected = cfg.stockValuation,
        labelOf = { it.label },
        subLabelOf = { if (it == ZakatStockValuation.SELLING_PRICE) "Hanafi Preferred" else "Reference Only" },
        onSelect = { basis -> viewModel.updateZakatConfig { it.copy(stockValuation = basis) } },
        testTagPrefix = "zakat_stock_basis",
      )

      SarimTextField(
        value = shareText,
        onValueChange = { raw ->
          if (raw.isEmpty() || raw.matches(Regex("^\\d{0,3}(\\.\\d{0,2})?$"))) {
            shareText = raw
            val parsed = raw.toDoubleOrNull()
            if (parsed != null && parsed in 0.0..100.0) {
              viewModel.updateZakatConfig { it.copy(ownershipSharePercent = parsed) }
            }
          }
        },
        label = "Your Business Ownership Share (%)",
        placeholder = "100",
        suffixText = "%",
        keyboardType = KeyboardType.Decimal,
        testTag = "zakat_ownership_share",
      )

      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SarimTextField(
          value = doubtfulText,
          onValueChange = { raw ->
            if (raw.isEmpty() || raw.matches(Regex("^\\d*(\\.\\d{0,2})?$"))) {
              doubtfulText = raw
              val parsed = if (raw.isBlank()) 0.0 else raw.toDoubleOrNull()
              if (parsed != null) viewModel.updateZakatConfig { it.copy(doubtfulDebtDeduction = parsed) }
            }
          },
          label = "Bad Debt Excluded",
          placeholder = "0",
          prefixText = "Rs",
          keyboardType = KeyboardType.Decimal,
          groupDigits = true,
          modifier = Modifier.weight(1f),
          testTag = "zakat_doubtful_debt",
        )
        SarimTextField(
          value = advancePaidText,
          onValueChange = { raw ->
            if (raw.isEmpty() || raw.matches(Regex("^\\d*(\\.\\d{0,2})?$"))) {
              advancePaidText = raw
              val parsed = if (raw.isBlank()) 0.0 else raw.toDoubleOrNull()
              if (parsed != null) viewModel.updateZakatConfig { it.copy(zakatAlreadyPaid = parsed) }
            }
          },
          label = "Advance Zakat Paid",
          placeholder = "0",
          prefixText = "Rs",
          keyboardType = KeyboardType.Decimal,
          groupDigits = true,
          modifier = Modifier.weight(1f),
          testTag = "zakat_advance_paid",
        )
      }
    }

    val app = summary.app
    SarimCard {
      SarimSectionHeader(
        title = "App Business Data",
        subtitle = "Full Net: Rs ${SarimFormat.formatRs(app.netBusinessWealthFull, false, hideMoney)} · Your ${SarimFormat.formatQty(cfg.ownershipSharePercent, 1)}% Share: Rs ${SarimFormat.formatRs(app.shareAdjustedBusinessWealth, false, hideMoney)}",
      )

      val cashSub = buildString {
        append("Cash: Rs ${SarimFormat.formatRs(app.cashChannelBalance, false, hideMoney)}")
        append(" · Bank: Rs ${SarimFormat.formatRs(app.bankChannelBalance, false, hideMoney)}")
        if (kotlin.math.abs(app.otherChannelBalance) > 0.5) {
          append(" · Other: Rs ${SarimFormat.formatRs(app.otherChannelBalance, false, hideMoney)}")
        }
        if (app.rawCashAndBankNet < 0.0) {
          append(" (Raw ledger net negative; clamped to 0)")
        }
      }
      ZakatSourceToggleRow(
        title = "Cash & Bank Balance",
        subtitle = cashSub,
        amount = app.cashAndBankAsset,
        isLiability = false,
        checked = cfg.includeCashAndBank,
        hideMoney = hideMoney,
        testTag = "zakat_src_cash",
      ) { v -> viewModel.updateZakatConfig { it.copy(includeCashAndBank = v) } }

      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

      val stockSub = if (app.storeLines.isEmpty()) {
        "No finished store stock remaining"
      } else {
        app.storeLines.joinToString(" · ") { line ->
          val tag = if (line.usedCostFallback) " (cost)" else ""
          "${line.storeName}: ${SarimFormat.formatKg(line.remainingKg)} × ${SarimFormat.formatRs(line.ratePerKg, false, hideMoney)}$tag"
        }
      }
      ZakatSourceToggleRow(
        title = "Finished Store Stock (${cfg.stockValuation.shortLabel})",
        subtitle = stockSub,
        amount = app.finishedStockTotal,
        isLiability = false,
        checked = cfg.includeFinishedStock,
        hideMoney = hideMoney,
        testTag = "zakat_src_finished_stock",
      ) { v -> viewModel.updateZakatConfig { it.copy(includeFinishedStock = v) } }

      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

      ZakatSourceToggleRow(
        title = "Factory Formula Units",
        subtitle = "Unconsumed factory batches available for production",
        amount = app.formulaUnitsTotal,
        isLiability = false,
        checked = cfg.includeFormulaUnits,
        hideMoney = hideMoney,
        testTag = "zakat_src_formula_units",
      ) { v -> viewModel.updateZakatConfig { it.copy(includeFormulaUnits = v) } }

      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

      ZakatSourceToggleRow(
        title = "Raw Materials Inventory",
        subtitle = "Closing stock held for manufacturing goods for sale",
        amount = app.rawMaterialsTotal,
        isLiability = false,
        checked = cfg.includeRawMaterials,
        hideMoney = hideMoney,
        testTag = "zakat_src_raw_materials",
      ) { v -> viewModel.updateZakatConfig { it.copy(includeRawMaterials = v) } }

      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

      ZakatSourceToggleRow(
        title = "Customer Receivables",
        subtitle = "Unpaid direct customer sales credit (Dayn Qawi)",
        amount = app.directReceivablesTotal,
        isLiability = false,
        checked = cfg.includeDirectReceivables,
        hideMoney = hideMoney,
        testTag = "zakat_src_direct_rec",
      ) { v -> viewModel.updateZakatConfig { it.copy(includeDirectReceivables = v) } }

      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

      ZakatSourceToggleRow(
        title = "Rep / Calculator Receivables",
        subtitle = "Outstanding balances owed from reps and settlements",
        amount = app.repReceivablesTotal,
        isLiability = false,
        checked = cfg.includeRepReceivables,
        hideMoney = hideMoney,
        testTag = "zakat_src_rep_rec",
      ) { v -> viewModel.updateZakatConfig { it.copy(includeRepReceivables = v) } }

      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

      ZakatSourceToggleRow(
        title = "Payment Entity Receivables",
        subtitle = "Advances & recoverable balances from payment entities",
        amount = app.entityReceivablesTotal,
        isLiability = false,
        checked = cfg.includeEntityReceivables,
        hideMoney = hideMoney,
        testTag = "zakat_src_entity_rec",
      ) { v -> viewModel.updateZakatConfig { it.copy(includeEntityReceivables = v) } }

      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

      ZakatSourceToggleRow(
        title = "Supplier Payables (Deductible)",
        subtitle = "Unpaid raw material purchases & supplier credit owed",
        amount = app.supplierPayablesTotal,
        isLiability = true,
        checked = cfg.includeSupplierPayables,
        hideMoney = hideMoney,
        testTag = "zakat_src_supplier_pay",
      ) { v -> viewModel.updateZakatConfig { it.copy(includeSupplierPayables = v) } }

      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

      ZakatSourceToggleRow(
        title = "Payment Entity Payables (Deductible)",
        subtitle = "Amounts owed to non-supplier entities in Payments",
        amount = app.entityPayablesTotal,
        isLiability = true,
        checked = cfg.includeEntityPayables,
        hideMoney = hideMoney,
        testTag = "zakat_src_entity_pay",
      ) { v -> viewModel.updateZakatConfig { it.copy(includeEntityPayables = v) } }

      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

      ZakatSourceToggleRow(
        title = "Unpaid Rep Commissions (Deductible)",
        subtitle = "Pending commissions owed across calculator settlements",
        amount = app.commissionPayablesTotal,
        isLiability = true,
        checked = cfg.includeCommissionPayables,
        hideMoney = hideMoney,
        testTag = "zakat_src_comm_pay",
      ) { v -> viewModel.updateZakatConfig { it.copy(includeCommissionPayables = v) } }
    }

    SarimCard {
      SarimSectionHeader(
        title = "Custom Additions & Debts",
        subtitle = "Assets: +Rs ${SarimFormat.formatRs(summary.customAssetsTotal, false, hideMoney)} · Debts: -Rs ${SarimFormat.formatRs(summary.customLiabilitiesTotal, false, hideMoney)}",
      )

      SarimPrimaryButton(
        text = "Add Custom Asset or Debt",
        onClick = {
          editingCustomItem = null
          showCustomDialog = true
        },
        testTag = "zakat_add_custom_btn",
      )

      if (cfg.customItems.isEmpty()) {
        SarimEmptyState(
          title = "No custom items added yet",
          subtitle = "Add gold, silver, personal savings, committee/BC cash, outside stock, or personal debts due.",
          icon = SolarIcons.Calculate,
        )
      } else {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          cfg.customItems.forEach { item ->
            ZakatCustomItemRow(
              item = item,
              hideMoney = hideMoney,
              onToggle = { enabled -> viewModel.toggleZakatCustomItem(item.id, enabled) },
              onEdit = {
                editingCustomItem = item
                showCustomDialog = true
              },
              onDelete = { viewModel.deleteZakatCustomItem(item.id) },
            )
          }
        }
      }
    }

    ZakatHanafiReferenceCard()

    SarimDangerButton(
      text = "Reset Zakat Settings",
      onClick = {
        viewModel.showDialog(
          AppDialogRequest(
            title = "Reset Zakat Calculator?",
            body = "Reset Nisab standard, bullion rates, toggles, and remove all custom items?",
            tone = DialogTone.WARNING,
            confirmLabel = "Reset",
            onConfirm = { viewModel.resetZakatConfig() },
          )
        )
      },
      modifier = Modifier.fillMaxWidth(),
      testTag = "zakat_reset_btn",
    )

    Spacer(Modifier.height(24.dp))
  }

  if (showCustomDialog) {
    ZakatCustomItemDialog(
      initial = editingCustomItem,
      onDismiss = { showCustomDialog = false },
      onSave = { item ->
        viewModel.upsertZakatCustomItem(item)
        showCustomDialog = false
      },
    )
  }
}
