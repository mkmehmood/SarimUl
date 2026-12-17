package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.data.repository.*
import com.example.ui.components.*
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.TabularNumberStyle
import com.example.util.SarimFormat
import java.util.Locale
import java.util.UUID
import kotlin.math.abs

private fun formatRsSigned(amount: Double, hideMoney: Boolean, alwaysPlus: Boolean = false): String {
  val sign = when {
    amount < -0.005 -> "-"
    alwaysPlus && amount > 0.005 -> "+"
    else -> ""
  }
  return "${sign}Rs ${SarimFormat.formatRs(abs(amount), false, hideMoney)}"
}

@Composable
internal fun ZakatVerdictHeroCard(
  summary: ZakatSummary,
  hideMoney: Boolean,
  onCopy: () -> Unit,
  onShare: () -> Unit,
) {
  val palette = LocalSarimPalette.current
  val cfg = summary.config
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
  val glowColor = statusColor.copy(alpha = 0.14f)

  val targetProgress = when {
    !summary.nisabConfigured || summary.nisabThreshold <= 0.0 -> 0f
    else -> (summary.netZakatableWealth / summary.nisabThreshold).toFloat().coerceIn(0f, 1f)
  }
  val animatedProgress by animateFloatAsState(
    targetValue = targetProgress,
    animationSpec = spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow),
    label = "nisabProgress",
  )

  SarimCard(
    borderColor = if (summary.status == ZakatEligibilityStatus.ZAKAT_DUE) palette.green else palette.border,
    tonalAccent = if (summary.status == ZakatEligibilityStatus.ZAKAT_DUE) palette.green else null,
  ) {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .drawBehind {
          drawCircle(
            brush = Brush.radialGradient(
              colors = listOf(glowColor, Color.Transparent),
              center = Offset(size.width * 0.88f, size.height * 0.12f),
              radius = size.maxDimension * 0.72f,
            ),
            center = Offset(size.width * 0.88f, size.height * 0.12f),
            radius = size.maxDimension * 0.72f,
          )
        },
    ) {
      Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SarimSectionHeader(
          title = "Hanafi Sharia Zakat",
          subtitle = "${cfg.hawlCalendar.shortLabel} · ${cfg.nisabStandard.shortLabel}",
          badge = statusBadge,
          accent = statusColor,
        )

        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text(
            text = if (summary.status == ZakatEligibilityStatus.RATE_REQUIRED) {
              "ESTIMATED ZAKAT (@ ${String.format(Locale.US, "%.3f", summary.ratePercent).trimEnd('0').trimEnd('.')}%)"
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
            style = TabularNumberStyle.copy(fontSize = 32.sp, fontWeight = FontWeight.ExtraBold),
            modifier = Modifier.testTag("zakat_payable_amount"),
          )
          if (summary.status == ZakatEligibilityStatus.ZAKAT_DUE && summary.advanceZakatPaid > 0.0) {
            Text(
              text = "Gross: Rs ${SarimFormat.formatRs(summary.grossZakatDue, false, hideMoney)} · Advance Paid: -Rs ${SarimFormat.formatRs(summary.advanceZakatPaid, false, hideMoney)}",
              color = palette.textMuted,
              fontSize = 11.5.sp,
            )
          }
        }

        if (summary.nisabConfigured) {
          Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text = "Nisab (${if (cfg.nisabStandard == ZakatNisabStandard.CUSTOM) "Custom" else "${cfg.nisabStandard.tolas} Tola"})",
                color = palette.textMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
              )
              Text(
                text = "Rs ${SarimFormat.formatRs(summary.nisabThreshold, false, hideMoney)}",
                color = statusColor,
                style = TabularNumberStyle.copy(fontSize = 12.sp, fontWeight = FontWeight.Bold),
              )
            }
            Box(
              modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
              Box(
                modifier = Modifier
                  .fillMaxHeight()
                  .fillMaxWidth(animatedProgress)
                  .clip(RoundedCornerShape(4.dp))
                  .background(statusColor),
              )
            }
            if (summary.status == ZakatEligibilityStatus.BELOW_NISAB) {
              val shortfall = (summary.nisabThreshold - summary.netZakatableWealth).coerceAtLeast(0.0)
              Text(
                text = "Short of Nisab by Rs ${SarimFormat.formatRs(shortfall, false, hideMoney)} — Zakat is not due.",
                color = palette.textMuted,
                fontSize = 11.sp,
              )
            }
          }
        } else {
          val rateSubject = when (cfg.nisabStandard) {
            ZakatNisabStandard.SILVER -> "Silver (${cfg.nisabStandard.tolas} tolas)"
            ZakatNisabStandard.GOLD -> "Gold (${cfg.nisabStandard.tolas} tolas)"
            ZakatNisabStandard.CUSTOM -> "Custom Nisab"
          }
          SarimCallout(
            text = "Enter current market $rateSubject rate above to check Nisab eligibility.",
            toneColor = palette.amber,
          )
        }

        Surface(
          modifier = Modifier.fillMaxWidth(),
          shape = RoundedCornerShape(12.dp),
          color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.65f),
          border = BorderStroke(1.dp, palette.border.copy(alpha = 0.55f)),
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 10.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            ZakatEquationCell(
              label = "Gross Assets",
              value = "Rs ${SarimFormat.formatRs(summary.grossAssetsAfterShare, false, hideMoney)}",
              color = palette.green,
              modifier = Modifier.weight(1f),
            )
            ZakatEquationCell(
              label = "Deductions",
              value = "Rs ${SarimFormat.formatRs(summary.totalDeductionsAfterShare, false, hideMoney)}",
              color = palette.red,
              modifier = Modifier.weight(1f),
            )
            ZakatEquationCell(
              label = "Net Wealth",
              value = "Rs ${SarimFormat.formatRs(summary.netZakatableWealth, false, hideMoney)}",
              color = palette.textPrimary,
              modifier = Modifier.weight(1f),
            )
          }
        }
        if (summary.rawNetZakatableWealth < 0.0) {
          Text(
            text = "Liabilities exceed assets by Rs ${SarimFormat.formatRs(-summary.rawNetZakatableWealth, false, hideMoney)}.",
            color = palette.red,
            fontSize = 11.sp,
          )
        }

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(SarimButtonDefaults.RowSpacing),
        ) {
          SarimSecondaryButton(
            text = "Copy Statement",
            onClick = onCopy,
            modifier = Modifier.weight(1f),
            testTag = "zakat_copy_btn",
          )
          SarimPrimaryButton(
            text = "Share Report",
            onClick = onShare,
            modifier = Modifier.weight(1f),
            testTag = "zakat_share_btn",
          )
        }
      }
    }
  }
}

@Composable
private fun ZakatEquationCell(
  label: String,
  value: String,
  color: Color,
  modifier: Modifier = Modifier,
) {
  val palette = LocalSarimPalette.current
  Column(
    modifier = modifier,
    verticalArrangement = Arrangement.spacedBy(2.dp),
  ) {
    Text(
      text = label.uppercase(),
      color = palette.textMuted,
      fontSize = 9.5.sp,
      fontWeight = FontWeight.SemiBold,
      letterSpacing = 0.5.sp,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
    Text(
      text = value,
      color = color,
      style = TabularNumberStyle.copy(fontSize = 12.5.sp, fontWeight = FontWeight.Bold),
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

@Composable
internal fun ZakatWealthGroupRow(
  title: String,
  subtitle: String,
  amount: Double,
  isLiability: Boolean,
  checked: Boolean,
  hideMoney: Boolean,
  testTag: String,
  onCheckedChange: (Boolean) -> Unit,
  extraContent: (@Composable ColumnScope.() -> Unit)? = null,
) {
  val palette = LocalSarimPalette.current
  val accent = if (isLiability) palette.red else palette.green
  val amountColor = when {
    !checked -> palette.textMuted
    isLiability -> palette.red
    else -> palette.textPrimary
  }
  val prefix = if (isLiability) "-Rs " else "+Rs "

  Column(modifier = Modifier.fillMaxWidth()) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .defaultMinSize(minHeight = 56.dp)
        .clip(RoundedCornerShape(12.dp))
        .clickable { onCheckedChange(!checked) }
        .padding(horizontal = 4.dp, vertical = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Column(
        modifier = Modifier.weight(1f),
        verticalArrangement = Arrangement.spacedBy(3.dp),
      ) {
        Text(
          text = title,
          color = if (checked) palette.textPrimary else palette.textMuted,
          fontSize = 13.5.sp,
          fontWeight = FontWeight.SemiBold,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = subtitle,
          color = palette.textMuted,
          fontSize = 11.5.sp,
          lineHeight = 15.sp,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
      }
      Column(
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(2.dp),
      ) {
        Text(
          text = "$prefix${SarimFormat.formatRs(amount, false, hideMoney)}",
          color = amountColor,
          style = TabularNumberStyle.copy(fontSize = 13.5.sp, fontWeight = FontWeight.Bold),
          maxLines = 1,
        )
      }
      Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = Modifier.testTag(testTag),
        colors = SwitchDefaults.colors(
          checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
          checkedTrackColor = accent,
        ),
      )
    }
    if (extraContent != null) {
      extraContent()
    }
  }
}

@Composable
internal fun ZakatFactoryCashBridgeSection(
  app: ZakatAppBreakdown,
  hideMoney: Boolean,
) {
  val palette = LocalSarimPalette.current
  var expanded by remember { mutableStateOf(false) }
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .padding(start = 4.dp, end = 4.dp, bottom = 4.dp),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .defaultMinSize(minHeight = 48.dp)
        .clip(RoundedCornerShape(10.dp))
        .testTag("zakat_cash_bridge_toggle")
        .clickable { expanded = !expanded }
        .padding(horizontal = 8.dp, vertical = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Text(
        text = if (expanded) "Hide factory production & cash flow breakdown" else "Inspect production → cash breakdown",
        color = palette.cyan,
        fontSize = 11.5.sp,
        fontWeight = FontWeight.SemiBold,
      )
      Icon(
        imageVector = if (expanded) SolarIcons.ArrowDropUp else SolarIcons.ArrowDropDown,
        contentDescription = if (expanded) "Hide breakdown" else "Show breakdown",
        tint = palette.cyan,
        modifier = Modifier.size(18.dp),
      )
    }

    AnimatedVisibility(visible = expanded) {
      Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, palette.border.copy(alpha = 0.5f)),
      ) {
        Column(
          modifier = Modifier.padding(10.dp),
          verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
          ZakatBridgeLine("Production Tab Output", formatRsSigned(app.productionTotalValue, hideMoney, alwaysPlus = true), palette.cyan)
          ZakatBridgeLine("Sold via Sales Tab (Direct & Rep-Linked)", formatRsSigned(-app.soldViaSalesTabValue, hideMoney), palette.red)
          if (app.productionReturnedValue > 0.01) {
            ZakatBridgeLine("Production Returns", formatRsSigned(app.productionReturnedValue, hideMoney, alwaysPlus = true), palette.green)
          }
          ZakatBridgeLine("Unsold Production (Assumed Sold at Factory)", formatRsSigned(app.factoryProductionNet, hideMoney), palette.textPrimary, bold = true)
          HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
          ZakatBridgeLine("Direct & Rep Cash Collected", formatRsSigned(app.salesAndRepCashNet, hideMoney, alwaysPlus = true), palette.green)
          ZakatBridgeLine("External Payments & Expenses Net", formatRsSigned(app.paymentsAndExpensesNet, hideMoney), if (app.paymentsAndExpensesNet < 0.0) palette.red else palette.textPrimary)
          ZakatBridgeLine("Net Business Cash in Hand", formatRsSigned(app.rawCashAndBankNet, hideMoney), palette.green, bold = true)
        }
      }
    }
  }
}

@Composable
private fun ZakatBridgeLine(
  label: String,
  value: String,
  color: Color,
  bold: Boolean = false,
) {
  val palette = LocalSarimPalette.current
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      text = label,
      color = if (bold) palette.textPrimary else palette.textMuted,
      fontSize = 11.5.sp,
      fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal,
      modifier = Modifier.weight(1f),
    )
    Text(
      text = value,
      color = color,
      style = TabularNumberStyle.copy(
        fontSize = 11.5.sp,
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Medium,
      ),
    )
  }
}

@Composable
internal fun ZakatCustomItemRow(
  item: ZakatCustomItem,
  hideMoney: Boolean,
  onToggle: (Boolean) -> Unit,
  onEdit: () -> Unit,
  onDelete: () -> Unit,
) {
  val palette = LocalSarimPalette.current
  val isDebt = item.category.isLiability
  val accent = if (isDebt) palette.red else palette.green
  val amountText = "${if (isDebt) "-Rs " else "+Rs "}${SarimFormat.formatRs(item.amount, false, hideMoney)}"
  Surface(
    modifier = Modifier.fillMaxWidth(),
    shape = RoundedCornerShape(12.dp),
    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (item.enabled) 0.72f else 0.35f),
    border = BorderStroke(1.dp, palette.border.copy(alpha = 0.6f)),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Column(
        modifier = Modifier
          .weight(1f)
          .clip(RoundedCornerShape(8.dp))
          .clickable(onClick = onEdit)
          .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Text(
            text = if (isDebt) "DEBT" else "ASSET",
            color = accent,
            fontSize = 10.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = 0.6.sp,
          )
          Text(
            text = item.title,
            color = if (item.enabled) palette.textPrimary else palette.textMuted,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        Text(
          text = if (item.note.isNotBlank()) "${item.category.label} · ${item.note}" else item.category.label,
          color = palette.textMuted,
          fontSize = 11.sp,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = amountText,
          color = if (item.enabled) accent else palette.textMuted,
          style = TabularNumberStyle.copy(fontSize = 13.5.sp, fontWeight = FontWeight.ExtraBold),
        )
      }
      Switch(
        checked = item.enabled,
        onCheckedChange = onToggle,
        modifier = Modifier.testTag("zakat_custom_toggle_${item.id}"),
        colors = SwitchDefaults.colors(
          checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
          checkedTrackColor = accent,
        ),
      )
      IconButton(
        onClick = onEdit,
        modifier = Modifier.size(48.dp).testTag("zakat_custom_edit_${item.id}"),
      ) {
        Icon(
          imageVector = SolarIcons.Edit,
          contentDescription = "Edit ${item.title}",
          tint = palette.textPrimary,
          modifier = Modifier.size(18.dp),
        )
      }
      IconButton(
        onClick = onDelete,
        modifier = Modifier.size(48.dp).testTag("zakat_custom_delete_${item.id}"),
      ) {
        Icon(
          imageVector = SolarIcons.DeleteOutline,
          contentDescription = "Delete ${item.title}",
          tint = palette.red,
          modifier = Modifier.size(18.dp),
        )
      }
    }
  }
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

  Dialog(onDismissRequest = onDismiss) {
    SarimCard(
      borderColor = palette.border,
      contentPadding = 16.dp,
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        SarimSectionHeader(
          title = if (initial == null) "Add Custom Zakat Item" else "Edit Custom Zakat Item",
          subtitle = "Added to your business wealth at 100%",
        )

        SarimToggleGroup(
          options = listOf(false, true),
          selected = isLiability,
          labelOf = { debt -> if (debt) "Deductible Debt (-)" else "Zakatable Asset (+)" },
          onSelect = { isLiability = it },
          colorOf = { debt -> if (debt) palette.red else palette.green },
          testTagPrefix = "zakat_dialog_kind",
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

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(SarimButtonDefaults.RowSpacing),
        ) {
          SarimSecondaryButton(
            text = "Cancel",
            onClick = onDismiss,
            modifier = Modifier.weight(1f),
            testTag = "zakat_dialog_cancel",
          )
          SarimPrimaryButton(
            text = if (initial == null) "Add Item" else "Save",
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
      }
    }
  }
}

@Composable
internal fun ZakatHanafiReferenceCard() {
  val palette = LocalSarimPalette.current
  var expanded by remember { mutableStateOf(false) }
  SarimCard {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .defaultMinSize(minHeight = 48.dp)
        .clip(RoundedCornerShape(10.dp))
        .testTag("zakat_fiqh_toggle")
        .clickable { expanded = !expanded }
        .padding(vertical = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = "Hanafi Sharia Principles Applied",
          color = palette.textPrimary,
          fontSize = 14.5.sp,
          fontWeight = FontWeight.Bold,
        )
        Text(
          text = if (expanded) "Tap to collapse rules" else "Silver Nisab, Amwal al-Tijarah, Dayn & Fixed Assets",
          color = palette.textMuted,
          fontSize = 11.5.sp,
        )
      }
      Icon(
        imageVector = if (expanded) SolarIcons.ArrowDropUp else SolarIcons.ArrowDropDown,
        contentDescription = if (expanded) "Collapse rules" else "Expand rules",
        tint = palette.textMuted,
      )
    }

    AnimatedVisibility(visible = expanded) {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
        val rules = listOf(
          "Nisab (Anfa' lil-Fuqara')" to "Under Hanafi fiqh, whenever cash, receivables, or trade inventory exist alongside gold or alone, Silver Nisab (52.5 tolas / 612.36 g) applies because it benefits eligible recipients most. Gold Nisab (7.5 tolas / 87.48 g) applies only when owning gold exclusively.",
          "Hawl Rate (2.5% vs 2.577%)" to "Zakat is 1/40th (2.5%) per Islamic lunar year (354 days). Businesses closing on a 365-day solar fiscal year apply 2.577% pro-rata to remain compliant.",
          "Trade Goods (Amwal al-Tijarah)" to "Raw materials and formula units held for manufacturing goods for sale are zakatable. Unsold factory production not sold through the Sales tab is assumed sold at factory level and is already included inside Cash in Hand.",
          "Fixed Assets (Exempt)" to "Factory machinery, tools, equipment, vehicles, buildings, and furniture used to run the business are NOT zakatable (0%).",
          "Debts & Receivables (Dayn)" to "Short-term business and personal payables due are deducted. Strong trade receivables are zakatable, whereas doubtful or disputed irrecoverable debts (Dayn Da'if) can be excluded until collected.",
          "Gold & Silver Jewelry" to "In the Hanafi school, all gold and silver jewelry is zakatable regardless of personal wear or storage.",
        )
        rules.forEach { (heading, body) ->
          Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(heading, color = palette.textPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
            Text(body, color = palette.textMuted, fontSize = 11.5.sp, lineHeight = 16.sp)
          }
        }
      }
    }
  }
}
