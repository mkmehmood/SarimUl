package com.example.ui.screens

import androidx.compose.ui.graphics.Color
import com.example.ui.components.sarimDialogLook
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.repository.*
import com.example.ui.components.*
import com.example.ui.theme.FrauncesFontFamily
import com.example.ui.theme.IbmPlexMonoFontFamily
import com.example.ui.theme.LocalSarimPalette
import androidx.compose.ui.text.input.KeyboardType
import com.example.util.AppDialogRequest
import com.example.util.DialogTone
import com.example.util.SarimFormat
import com.example.util.StatementFormat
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
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val hideMoney = state.hideMoneyFigures
  val book = state.zakatBook
  LaunchedEffect(Unit) { viewModel.reloadZakatBook() }
  val period = book.selectedPeriod()
  val cfg = remember(book, period) { book.configFor(period) }
  val summary = rememberZakatSummary(state, period)

  var showPaymentDialog by remember { mutableStateOf(false) }
  var editingPayment by remember { mutableStateOf<ZakatPayment?>(null) }
  var openPaymentId by remember { mutableStateOf<String?>(null) }

  var editingCustomItem by remember { mutableStateOf<ZakatCustomItem?>(null) }
  var showCustomDialog by remember { mutableStateOf(false) }
  var showAdjustments by remember {
    mutableStateOf(cfg.doubtfulDebtDeduction > 0.0 || cfg.zakatAlreadyPaid > 0.0)
  }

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

  LaunchedEffect(period.id, cfg.updatedAt, cfg.priceUnit) {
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

  Box(
    modifier = Modifier.fillMaxSize(),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .widthIn(max = 640.dp)
        .verticalScroll(rememberScrollState())
        .padding(SarimLayout.ScreenPadding),
      verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
      ZakatPeriodCard(book = book, period = period, viewModel = viewModel)

      // 1. TOP (ABOVE HERO) — Strictly ONE group of toggles
      SarimToggleGroup(
        options = ZakatNisabStandard.entries,
        selected = cfg.nisabStandard,
        labelOf = { it.shortLabel },
        onSelect = { std -> viewModel.updateZakatConfig { it.copy(nisabStandard = std) } },
        testTagOf = { "zakat_nisab_${ZakatNisabStandard.entries.indexOf(it)}" },
      )

      // 2. HERO VERDICT CARD (Arc Gauge + Fraunces Payable + Urdu PDF Share)
      ZakatAtelierHeroCard(
        summary = summary,
        hideMoney = hideMoney,
        onShare = {
          val pdfSpec = SarimZakatEngine.buildUrduPdfSpec(
            summary = summary,
            businessName = state.signedInDisplayName,
            hideMoney = hideMoney,
            periodLabel = period.title,
          )
          val err = viewModel.platform.sendPdfReport(pdfSpec, StatementFormat.PDF)
          if (err != null) {
            viewModel.platform.notifyFailure("Urdu PDF Export", err)
            viewModel.postStatus(err)
          }
        },
      )

      // 3. ALL OTHER RULE TOGGLES, RATES & ADJUSTMENTS (BELOW HERO)
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          if (cfg.nisabStandard != ZakatNisabStandard.CUSTOM) {
            SarimToggleGroup(
              options = ZakatPriceUnit.entries,
              selected = cfg.priceUnit,
              labelOf = { if (it == ZakatPriceUnit.PER_TOLA) "Tola" else "Gram" },
              onSelect = { targetUnit ->
                viewModel.updateZakatConfig { SarimZakatEngine.convertConfigUnit(it, targetUnit) }
              },
              colorOf = { palette.cyan },
              modifier = Modifier.weight(0.76f),
              testTagOf = { "zakat_unit_${ZakatPriceUnit.entries.indexOf(it)}" },
            )
          }
          SarimToggleGroup(
            options = ZakatHawlCalendar.entries,
            selected = cfg.hawlCalendar,
            labelOf = { it.shortLabel },
            onSelect = { cal -> viewModel.updateZakatConfig { it.copy(hawlCalendar = cal) } },
            colorOf = { palette.green },
            modifier = Modifier.weight(1.24f),
            testTagOf = { "zakat_hawl_${ZakatHawlCalendar.entries.indexOf(it)}" },
          )
        }

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          when (cfg.nisabStandard) {
            ZakatNisabStandard.SILVER -> SarimTextField(
              value = silverText,
              onValueChange = { raw ->
                if (raw.isEmpty() || raw.matches(Regex("^\\d*(\\.\\d{0,2})?$"))) {
                  silverText = raw
                  val parsed = if (raw.isBlank()) 0.0 else raw.toDoubleOrNull()
                  if (parsed != null) viewModel.updateZakatConfig { it.copy(silverRate = parsed) }
                }
              },
              label = "Silver (${cfg.priceUnit.shortLabel})",
              keyboardType = KeyboardType.Decimal,
              placeholder = if (cfg.priceUnit == ZakatPriceUnit.PER_TOLA) "3400" else "291.50",
              modifier = Modifier.weight(1f),
              testTag = "zakat_silver_rate",
            )
            ZakatNisabStandard.GOLD -> SarimTextField(
              value = goldText,
              onValueChange = { raw ->
                if (raw.isEmpty() || raw.matches(Regex("^\\d*(\\.\\d{0,2})?$"))) {
                  goldText = raw
                  val parsed = if (raw.isBlank()) 0.0 else raw.toDoubleOrNull()
                  if (parsed != null) viewModel.updateZakatConfig { it.copy(goldRate = parsed) }
                }
              },
              label = "Gold (${cfg.priceUnit.shortLabel})",
              keyboardType = KeyboardType.Decimal,
              placeholder = if (cfg.priceUnit == ZakatPriceUnit.PER_TOLA) "280000" else "24005",
              modifier = Modifier.weight(1f),
              testTag = "zakat_gold_rate",
            )
            ZakatNisabStandard.CUSTOM -> SarimTextField(
              value = customNisabText,
              onValueChange = { raw ->
                if (raw.isEmpty() || raw.matches(Regex("^\\d*(\\.\\d{0,2})?$"))) {
                  customNisabText = raw
                  val parsed = if (raw.isBlank()) 0.0 else raw.toDoubleOrNull()
                  if (parsed != null) viewModel.updateZakatConfig { it.copy(customNisabAmount = parsed) }
                }
              },
              label = "Custom Nisab",
              keyboardType = KeyboardType.Decimal,
              placeholder = "178500",
              modifier = Modifier.weight(1f),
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
            label = "Share",
            keyboardType = KeyboardType.Decimal,
            placeholder = "100",
            suffixText = "%",
            modifier = Modifier.weight(1f),
            testTag = "zakat_ownership_share",
          )
        }

        Surface(
          modifier = Modifier.fillMaxWidth().sarimDialogLook(scheme.surfaceContainerLow, SarimShapes.Tile),
          shape = SarimShapes.Tile,
          color = Color.Transparent,
          border = BorderStroke(1.dp, palette.border.copy(alpha = 0.45f)),
          contentColor = androidx.compose.material3.MaterialTheme.colorScheme.onSurface,
        ) {
          Column(modifier = Modifier.fillMaxWidth()) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .clip(SarimShapes.Tile)
                .testTag("zakat_adjustments_toggle")
                .clickable { showAdjustments = !showAdjustments }
                .padding(horizontal = 12.dp, vertical = 8.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
              ) {
                Icon(
                  imageVector = SolarIcons.Tune,
                  contentDescription = null,
                  tint = palette.textMuted,
                  modifier = Modifier.size(16.dp),
                )
                val adjLabel = buildString {
                  append("Bad Debt & Advance Paid")
                  if (cfg.doubtfulDebtDeduction > 0.0 || cfg.zakatAlreadyPaid > 0.0) {
                    append(" · ")
                    if (cfg.doubtfulDebtDeduction > 0.0) {
                      append("Debt ${SarimFormat.formatRs(cfg.doubtfulDebtDeduction, false, hideMoney)}")
                    }
                    if (cfg.doubtfulDebtDeduction > 0.0 && cfg.zakatAlreadyPaid > 0.0) append(", ")
                    if (cfg.zakatAlreadyPaid > 0.0) {
                      append("Paid ${SarimFormat.formatRs(cfg.zakatAlreadyPaid, false, hideMoney)}")
                    }
                  }
                }
                Text(
                  text = adjLabel,
                  color = if (cfg.doubtfulDebtDeduction > 0.0 || cfg.zakatAlreadyPaid > 0.0) {
                    palette.textPrimary
                  } else {
                    palette.textMuted
                  },
                  fontSize = 12.sp,
                  fontWeight = FontWeight.Medium,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
              Icon(
                imageVector = if (showAdjustments) SolarIcons.ExpandLess else SolarIcons.ExpandMore,
                contentDescription = if (showAdjustments) "Hide adjustments" else "Show adjustments",
                tint = palette.textMuted,
                modifier = Modifier.size(18.dp),
              )
            }

            AnimatedVisibility(visible = showAdjustments) {
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
              ) {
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
                  keyboardType = KeyboardType.Decimal,
                  placeholder = "0",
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
                  label = "Advance Paid",
                  keyboardType = KeyboardType.Decimal,
                  placeholder = "0",
                  modifier = Modifier.weight(1f),
                  testTag = "zakat_advance_paid",
                )
              }
            }
          }
        }
      }

      // 4. BUSINESS WEALTH 2x2 INTERACTIVE BENTO GRID
      val app = summary.app
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = "Business Wealth",
            color = palette.textPrimary,
            fontFamily = FrauncesFontFamily,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
          )
          Surface(
            shape = CircleShape,
            color = Color.Transparent,
            border = BorderStroke(1.dp, palette.border.copy(alpha = 0.5f)),
            modifier = Modifier.sarimDialogLook(scheme.surfaceContainerLow, CircleShape),
            contentColor = androidx.compose.material3.contentColorFor(scheme.surfaceContainerLow),
          ) {
            val shareStr = if (cfg.ownershipSharePercent < 99.95) {
              "Your ${SarimFormat.formatQty(cfg.ownershipSharePercent, 1)}%: ${SarimFormat.formatRs(app.shareAdjustedBusinessWealth, false, hideMoney)}"
            } else {
              "Net: ${SarimFormat.formatRs(app.netBusinessWealthFull, false, hideMoney)}"
            }
            Text(
              text = shareStr,
              color = palette.textPrimary,
              fontFamily = IbmPlexMonoFontFamily,
              fontSize = 11.sp,
              fontWeight = FontWeight.SemiBold,
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
          }
        }

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          val cashDetail = if (app.usedOperationalCashFormula) {
            "Unsold Prod · Sales & Rep Cash"
          } else {
            "Cash · Bank · Other Channels"
          }
          ZakatWealthBentoTile(
            title = "Cash in Hand",
            detail = cashDetail,
            amount = app.cashAndBankAsset,
            icon = SolarIcons.AccountBalanceWallet,
            accent = palette.green,
            isLiability = false,
            checked = cfg.includeCashAndBank,
            hideMoney = hideMoney,
            testTag = "zakat_src_cash",
            onToggle = { viewModel.updateZakatConfig { it.copy(includeCashAndBank = !it.includeCashAndBank) } },
            modifier = Modifier.weight(1f),
          )

          ZakatWealthBentoTile(
            title = "Factory Inventory",
            detail = "Raw: ${SarimFormat.formatRs(app.rawMaterialsTotal, false, hideMoney)} · Units: ${SarimFormat.formatRs(app.formulaUnitsTotal, false, hideMoney)}",
            amount = app.factoryInventoryTotal,
            icon = SolarIcons.Factory,
            accent = palette.cyan,
            isLiability = false,
            checked = cfg.includeInventory,
            hideMoney = hideMoney,
            testTag = "zakat_src_inventory",
            onToggle = { viewModel.updateZakatConfig { it.copy(includeInventory = !it.includeInventory) } },
            modifier = Modifier.weight(1f),
          )
        }

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          ZakatWealthBentoTile(
            title = "Receivables (Dayn)",
            detail = "Cust · Reps · Payment Entities",
            amount = app.totalReceivables,
            icon = SolarIcons.TrendingUp,
            accent = palette.emerald,
            isLiability = false,
            checked = cfg.includeReceivables,
            hideMoney = hideMoney,
            testTag = "zakat_src_receivables",
            onToggle = { viewModel.updateZakatConfig { it.copy(includeReceivables = !it.includeReceivables) } },
            modifier = Modifier.weight(1f),
          )

          ZakatWealthBentoTile(
            title = "Payables (Deduct)",
            detail = "Suppliers · Entities · Comm",
            amount = app.totalPayables,
            icon = SolarIcons.Payments,
            accent = palette.red,
            isLiability = true,
            checked = cfg.includePayables,
            hideMoney = hideMoney,
            testTag = "zakat_src_payables",
            onToggle = { viewModel.updateZakatConfig { it.copy(includePayables = !it.includePayables) } },
            modifier = Modifier.weight(1f),
          )
        }

        if (app.usedOperationalCashFormula) {
          val itemised = remember(summary) { zakatDetailFor(state, period) }
          ZakatFactoryCashBridgeSection(app = app, hideMoney = hideMoney, bridge = itemised.bridge)
        }
      }

      // 5. PERSONAL & CUSTOM ITEMS STREAM
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = "Personal & Custom Items",
              color = palette.textPrimary,
              fontFamily = FrauncesFontFamily,
              fontSize = 18.sp,
              fontWeight = FontWeight.Bold,
            )
            Text(
              text = "${SarimFormat.formatRs(summary.customAssetsTotal, false, hideMoney)} assets · ${SarimFormat.formatRs(summary.customLiabilitiesTotal, false, hideMoney)} debts",
              color = palette.textMuted,
              fontFamily = IbmPlexMonoFontFamily,
              fontSize = 11.sp,
            )
          }

          SarimSecondaryButton(
            text = "Add Item",
            onClick = {
              editingCustomItem = null
              showCustomDialog = true
            },
            icon = SolarIcons.Add,
            testTag = "zakat_add_custom_btn",
          )
        }

        if (cfg.customItems.isEmpty()) {
          Surface(
            modifier = Modifier
              .fillMaxWidth()
              .clip(SarimShapes.Panel)
              .clickable {
                editingCustomItem = null
                showCustomDialog = true
              }.sarimDialogLook(scheme.surfaceContainerLow, SarimShapes.Panel),
            shape = SarimShapes.Panel,
            color = Color.Transparent,
            border = BorderStroke(1.dp, palette.border.copy(alpha = 0.4f)),
            contentColor = androidx.compose.material3.MaterialTheme.colorScheme.onSurface,
          ) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 14.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
              Icon(
                imageVector = SolarIcons.Scale,
                contentDescription = null,
                tint = palette.textMuted,
                modifier = Modifier.size(20.dp),
              )
              Text(
                text = "Tap + Add Item for family gold, silver, savings, committee/BC, or personal debts.",
                color = palette.textMuted,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                modifier = Modifier.weight(1f),
              )
            }
          }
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

      ZakatHistoryCard(
        state = state,
        selected = period,
        onRecordPayment = {
          editingPayment = null
          showPaymentDialog = true
        },
        onOpenPayment = { openPaymentId = it.id },
      )

      // 6. REFERENCE & RESET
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
        icon = SolarIcons.LockReset,
        modifier = Modifier.fillMaxWidth(),
        testTag = "zakat_reset_btn",
      )

      Spacer(Modifier.height(24.dp))
    }
  }

  if (showPaymentDialog) {
    ZakatPaymentDialog(
      initial = editingPayment,
      defaultPeriod = period,
      book = book,
      onDismiss = { showPaymentDialog = false },
      onSave = {
        viewModel.upsertZakatPayment(it)
        showPaymentDialog = false
      },
    )
  }

  book.payments.firstOrNull { it.id == openPaymentId }?.let { payment ->
    SarimRecordBottomSheet(
      title = payment.name,
      subtitle = ZakatPeriod.fromId(payment.periodId)?.title.orEmpty(),
      amountText = "${SarimFormat.formatRs(payment.amount, false, hideMoney)}",
      amountColor = palette.green,
      metrics = listOfNotNull(
        "Phone" to payment.phone,
        payment.address.takeIf { it.isNotBlank() }?.let { "Address" to it },
        "Islamic date" to "${SarimHijriCalendar.format(SarimHijriCalendar.fromMillis(payment.dateEpoch))} AH",
        "Date" to SarimFormat.formatDateFriendly(payment.dateEpoch),
      ),
      onDismiss = { openPaymentId = null },
      onEdit = {
        openPaymentId = null
        editingPayment = payment
        showPaymentDialog = true
      },
      onDelete = {
        openPaymentId = null
        viewModel.showDialog(
          AppDialogRequest(
            title = "Delete Zakat payment?",
            body = "Remove the payment to ${payment.name} from the history?",
            tone = DialogTone.WARNING,
            confirmLabel = "Delete",
            onConfirm = { viewModel.deleteZakatPayment(payment.id) },
          )
        )
      },
    )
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
