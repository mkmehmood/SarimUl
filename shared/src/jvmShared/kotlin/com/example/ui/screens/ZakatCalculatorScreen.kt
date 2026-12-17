package com.example.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.data.repository.*
import com.example.ui.components.*
import com.example.util.AppDialogRequest
import com.example.util.DialogTone
import com.example.util.SarimFormat
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel

private fun plainDecimalString(v: Double): String {
  if (v <= 0.0) return ""
  return if (v % 1.0 == 0.0) v.toLong().toString() else SarimFormat.formatQty(v, 2).replace(",", "")
}

@Composable
fun ZakatCalculatorScreen(
  state: SarimUiState,
  viewModel: SarimViewModel,
) {
  val clipboardManager = LocalClipboardManager.current
  val hideMoney = state.hideMoneyFigures
  val cfg = state.zakatConfig

  val summary = remember(
    state.snapshot,
    state.stores,
    state.dailyLedger,
    state.settlements,
    state.sales,
    state.paymentTransactions,
    state.factoryBatches,
    state.productionEntries,
    state.expenses,
    cfg,
  ) {
    SarimZakatEngine.compute(
      snapshot = state.snapshot,
      stores = state.stores,
      dailyLedger = state.dailyLedger,
      settlements = state.settlements,
      config = cfg,
      sales = state.sales,
      payments = state.paymentTransactions,
      factoryBatches = state.factoryBatches,
      productionEntries = state.productionEntries,
      expenses = state.expenses,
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
    // 1. Rules Card ABOVE everything — crisp single-line toggles, zero sub-line texts
    SarimCard {
      SarimSectionHeader(title = "Hanafi Nisab & Hawl Rules")

      SarimFieldLabel("Nisab Standard")
      SarimToggleGroup(
        options = ZakatNisabStandard.entries,
        selected = cfg.nisabStandard,
        labelOf = { it.shortLabel },
        onSelect = { std -> viewModel.updateZakatConfig { it.copy(nisabStandard = std) } },
        testTagPrefix = "zakat_nisab",
      )

      if (cfg.nisabStandard != ZakatNisabStandard.CUSTOM) {
        SarimFieldLabel("Bullion Price Unit")
        SarimToggleGroup(
          options = ZakatPriceUnit.entries,
          selected = cfg.priceUnit,
          labelOf = { it.shortLabel },
          onSelect = { targetUnit ->
            viewModel.updateZakatConfig { SarimZakatEngine.convertConfigUnit(it, targetUnit) }
          },
          testTagPrefix = "zakat_unit",
        )
      }

      SarimFieldLabel("Hawl Rate")
      SarimToggleGroup(
        options = ZakatHawlCalendar.entries,
        selected = cfg.hawlCalendar,
        labelOf = { it.shortLabel },
        onSelect = { cal -> viewModel.updateZakatConfig { it.copy(hawlCalendar = cal) } },
        testTagPrefix = "zakat_hawl",
      )

      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (cfg.nisabStandard != ZakatNisabStandard.CUSTOM) {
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
              modifier = Modifier.weight(1.35f),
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
              modifier = Modifier.weight(1.35f),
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
            modifier = Modifier.weight(1.35f),
            testTag = "zakat_custom_nisab",
          )
        }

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
          label = "Your Share (%)",
          placeholder = "100",
          suffixText = "%",
          keyboardType = KeyboardType.Decimal,
          modifier = Modifier.weight(0.95f),
          testTag = "zakat_ownership_share",
        )
      }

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

    // 2. Hero Verdict Card with Nisab Progress Meter & Equation Strip
    ZakatVerdictHeroCard(
      summary = summary,
      hideMoney = hideMoney,
      onCopy = {
        val report = SarimZakatEngine.formatSummaryReport(summary, state.signedInDisplayName, hideMoney)
        clipboardManager.setText(AnnotatedString(report))
        viewModel.postStatus("Zakat statement copied")
      },
      onShare = {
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
    )

    // 3. Business Wealth Card — 4 clean grouped Switch rows
    val app = summary.app
    SarimCard {
      SarimSectionHeader(
        title = "Business Wealth",
        subtitle = "Full Net: Rs ${SarimFormat.formatRs(app.netBusinessWealthFull, false, hideMoney)} · Your ${SarimFormat.formatQty(cfg.ownershipSharePercent, 1)}% Share: Rs ${SarimFormat.formatRs(app.shareAdjustedBusinessWealth, false, hideMoney)}",
      )

      val cashSub = if (app.usedOperationalCashFormula) {
        buildString {
          append("Unsold Prod: Rs ${SarimFormat.formatRs(app.factoryProductionNet, false, hideMoney)}")
          append(" · Sales/Rep: Rs ${SarimFormat.formatRs(app.salesAndRepCashNet, false, hideMoney)}")
          append(" · Pay/Exp: Rs ${SarimFormat.formatRs(app.paymentsAndExpensesNet, false, hideMoney)}")
          if (app.rawCashAndBankNet < 0.0) append(" (Negative clamped to 0)")
        }
      } else {
        buildString {
          append("Cash: Rs ${SarimFormat.formatRs(app.cashChannelBalance, false, hideMoney)}")
          append(" · Bank: Rs ${SarimFormat.formatRs(app.bankChannelBalance, false, hideMoney)}")
          if (kotlin.math.abs(app.otherChannelBalance) > 0.5) {
            append(" · Other: Rs ${SarimFormat.formatRs(app.otherChannelBalance, false, hideMoney)}")
          }
          if (app.rawCashAndBankNet < 0.0) append(" (Negative clamped to 0)")
        }
      }
      ZakatWealthGroupRow(
        title = "Cash in Hand",
        subtitle = cashSub,
        amount = app.cashAndBankAsset,
        isLiability = false,
        checked = cfg.includeCashAndBank,
        hideMoney = hideMoney,
        testTag = "zakat_src_cash",
        onCheckedChange = { v -> viewModel.updateZakatConfig { it.copy(includeCashAndBank = v) } },
        extraContent = if (app.usedOperationalCashFormula) {
          { ZakatFactoryCashBridgeSection(app = app, hideMoney = hideMoney) }
        } else {
          null
        },
      )

      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

      ZakatWealthGroupRow(
        title = "Factory Inventory",
        subtitle = "Raw Materials: Rs ${SarimFormat.formatRs(app.rawMaterialsTotal, false, hideMoney)} · Formula Units: Rs ${SarimFormat.formatRs(app.formulaUnitsTotal, false, hideMoney)}",
        amount = app.factoryInventoryTotal,
        isLiability = false,
        checked = cfg.includeInventory,
        hideMoney = hideMoney,
        testTag = "zakat_src_inventory",
        onCheckedChange = { v -> viewModel.updateZakatConfig { it.copy(includeInventory = v) } },
      )

      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

      ZakatWealthGroupRow(
        title = "Receivables (Dayn)",
        subtitle = "Customers: Rs ${SarimFormat.formatRs(app.directReceivablesTotal, false, hideMoney)} · Reps: Rs ${SarimFormat.formatRs(app.repReceivablesTotal, false, hideMoney)} · Entities: Rs ${SarimFormat.formatRs(app.entityReceivablesTotal, false, hideMoney)}",
        amount = app.totalReceivables,
        isLiability = false,
        checked = cfg.includeReceivables,
        hideMoney = hideMoney,
        testTag = "zakat_src_receivables",
        onCheckedChange = { v -> viewModel.updateZakatConfig { it.copy(includeReceivables = v) } },
      )

      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

      ZakatWealthGroupRow(
        title = "Deductible Payables",
        subtitle = "Suppliers: Rs ${SarimFormat.formatRs(app.supplierPayablesTotal, false, hideMoney)} · Entities: Rs ${SarimFormat.formatRs(app.entityPayablesTotal, false, hideMoney)} · Rep Comm: Rs ${SarimFormat.formatRs(app.commissionPayablesTotal, false, hideMoney)}",
        amount = app.totalPayables,
        isLiability = true,
        checked = cfg.includePayables,
        hideMoney = hideMoney,
        testTag = "zakat_src_payables",
        onCheckedChange = { v -> viewModel.updateZakatConfig { it.copy(includePayables = v) } },
      )
    }

    // 4. Personal & Custom Items Card
    SarimCard {
      SarimSectionHeader(
        title = "Personal & Custom Items",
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

    // 5. Reference & Reset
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
