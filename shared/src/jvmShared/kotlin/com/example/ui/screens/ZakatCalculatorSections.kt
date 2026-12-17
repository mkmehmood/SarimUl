package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.data.repository.ZakatCustomCategory
import com.example.data.repository.ZakatCustomItem
import com.example.ui.components.*
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.TabularNumberStyle
import com.example.ui.theme.contrastInkOn
import com.example.util.SarimFormat
import java.util.UUID

@Composable
internal fun ZakatSourceToggleRow(
  title: String,
  subtitle: String,
  amount: Double,
  isLiability: Boolean,
  checked: Boolean,
  hideMoney: Boolean,
  testTag: String,
  onCheckedChange: (Boolean) -> Unit,
) {
  val palette = LocalSarimPalette.current
  val amountColor = when {
    !checked -> palette.textMuted
    isLiability -> palette.red
    else -> palette.textPrimary
  }
  val prefix = if (isLiability) "-Rs " else "+Rs "
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .defaultMinSize(minHeight = 52.dp)
      .clip(RoundedCornerShape(12.dp))
      .testTag(testTag)
      .clickable { onCheckedChange(!checked) }
      .padding(horizontal = 4.dp, vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Checkbox(
      checked = checked,
      onCheckedChange = onCheckedChange,
      colors = CheckboxDefaults.colors(
        checkedColor = if (isLiability) palette.red else palette.green,
        uncheckedColor = palette.textMuted,
        checkmarkColor = contrastInkOn(if (isLiability) palette.red else palette.green),
      ),
    )
    Column(
      modifier = Modifier.weight(1f),
      verticalArrangement = Arrangement.spacedBy(2.dp),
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
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
      )
    }
    Text(
      text = "$prefix${SarimFormat.formatRs(amount, false, hideMoney)}",
      color = amountColor,
      style = TabularNumberStyle.copy(fontSize = 13.5.sp, fontWeight = FontWeight.Bold),
      maxLines = 1,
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
        .padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      Checkbox(
        checked = item.enabled,
        onCheckedChange = onToggle,
        modifier = Modifier.testTag("zakat_custom_toggle_${item.id}"),
        colors = CheckboxDefaults.colors(
          checkedColor = accent,
          uncheckedColor = palette.textMuted,
          checkmarkColor = contrastInkOn(accent),
        ),
      )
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

    if (expanded) {
      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
      val rules = listOf(
        "Nisab (Anfa' lil-Fuqara')" to "Under Hanafi fiqh, whenever cash, receivables, or trade inventory exist alongside gold or alone, Silver Nisab (52.5 tolas / 612.36 g) applies because it benefits eligible recipients most. Gold Nisab (7.5 tolas / 87.48 g) applies only when owning gold exclusively.",
        "Hawl Rate (2.5% vs 2.577%)" to "Zakat is 1/40th (2.5%) per Islamic lunar year (354 days). Businesses closing on a 365-day solar fiscal year apply 2.577% pro-rata to remain compliant.",
        "Trade Goods (Amwal al-Tijarah)" to "Finished stock, formula units, and raw materials bought for sale or manufacturing goods for sale are zakatable. Hanafi scholars value saleable stock at prevailing market/sale price on the Zakat due date.",
        "Fixed Assets (Exempt)" to "Factory machinery, tools, equipment, vehicles, buildings, and furniture used to run the business are NOT zakatable (0%).",
        "Debts & Receivables (Dayn)" to "Short-term business and personal payables due are deducted. Strong trade receivables are zakatable, whereas doubtful or disputed irrecoverable debts (Dayn Da'if) can be excluded until collected.",
        "Gold & Silver Jewelry" to "In the Hanafi school, all gold and silver jewelry is zakatable regardless of personal wear or storage.",
      )
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
