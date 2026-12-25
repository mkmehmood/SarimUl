package com.example.ui.components.ledger

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.EditHistoryChange
import com.example.data.model.EditHistoryEntry
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.TabularNumberStyle
import com.example.util.feedback.DialogTone
import com.example.util.format.SarimFormat
import com.example.ui.components.SarimSectionHeader
import com.example.ui.components.SolarIcons
import com.example.ui.components.dialogs.SarimGlassDialogButton
import com.example.ui.components.dialogs.SarimGlassDialogShell
private class FormulaHistoryItem(val index: Int, val entry: EditHistoryEntry)

private val EditHistoryChange.isIngredient get() = fieldKey.startsWith("ingredient:")
private val EditHistoryChange.isChanged get() = from != to

/**
 * A formula's edit history in the same dated list and entry popup as every other history in the app. Each entry's
 * popup shows what changed in the formula details and the whole recipe: every ingredient, with changed, added and
 * removed lines marked.
 */
@Composable
fun FormulaEditHistorySection(
  entries: List<EditHistoryEntry>,
  createdAt: Long?,
  onDeleteEntry: (Int, EditHistoryEntry) -> Unit,
  modifier: Modifier = Modifier,
) {
  if (entries.isEmpty() && (createdAt == null || createdAt <= 0L)) return
  val palette = LocalSarimPalette.current
  var sheet by remember { mutableStateOf<FormulaHistoryItem?>(null) }
  var confirmDelete by remember { mutableStateOf<FormulaHistoryItem?>(null) }

  Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    SarimSectionHeader("Edit History", icon = SolarIcons.History, accent = palette.cyan)
    val records = entries.mapIndexed { idx, e ->
      val details = e.changes.filter { !it.isIngredient && it.isChanged }
      val ingredients = e.changes.filter { it.isIngredient }
      val changedIngredients = ingredients.count { it.isChanged }
      HistoryRecordDisplay(
        item = FormulaHistoryItem(idx, e),
        dateEpoch = e.timestamp,
        createdTimeText = if (e.timestamp > 0L) SarimFormat.formatTime(e.timestamp) else "",
        title = e.summary.ifBlank { "Formula edited" },
        subtitle = listOfNotNull(
          if (ingredients.isNotEmpty()) "${ingredients.count { it.to != "Removed" }} ingredients" else null,
          (details.size + changedIngredients).takeIf { it > 0 }?.let { "$it changed" },
        ).joinToString(" · "),
        amountText = "",
        amountColor = palette.cyan,
        chipText = e.by,
        chipColor = palette.green,
      )
    }
    AccordionHistoryList(
      records = records,
      yearSummary = { items -> "${items.size} edit${if (items.size == 1) "" else "s"}" },
      monthSummary = { items -> "${items.size} edit${if (items.size == 1) "" else "s"}" },
      daySummary = { items -> "${items.size} edit${if (items.size == 1) "" else "s"}" },
      emptyTitle = "No edits recorded yet",
      emptySubtitle = "Changes to this formula will be listed here.",
      emptyIcon = SolarIcons.History,
      onItemClick = { rec -> sheet = rec.item },
    )
    if (createdAt != null && createdAt > 0L) {
      Text(
        "Added · ${SarimFormat.formatDate(createdAt)} · ${SarimFormat.formatTime(createdAt)}",
        color = palette.textMuted,
        fontSize = 11.5.sp,
        fontWeight = FontWeight.Medium,
      )
    }
  }

  sheet?.let { item ->
    val e = item.entry
    val details = e.changes.filter { !it.isIngredient && it.isChanged }
    val ingredients = e.changes.filter { it.isIngredient }
    SarimRecordBottomSheet(
      title = e.summary.ifBlank { "Formula edited" },
      subtitle = listOfNotNull(
        if (e.timestamp > 0L) SarimFormat.formatDate(e.timestamp) else null,
        if (e.timestamp > 0L) SarimFormat.formatTime(e.timestamp) else null,
      ).joinToString(" · "),
      amountText = "${ingredients.count { it.isChanged }} changed",
      amountColor = palette.cyan,
      metrics = buildList {
        if (e.by.isNotBlank()) add("Edited by" to e.by)
        details.forEach { add(it.label to "${it.from} → ${it.to}") }
        add("Ingredients" to ingredients.count { it.to != "Removed" }.toString())
      },
      onDismiss = { sheet = null },
      extraContent = if (ingredients.isNotEmpty()) {
        {
          SarimCollapsibleDropdownSection(
            title = "INGREDIENTS",
            accentColor = palette.cyan,
            countText = "${ingredients.size}",
            initiallyExpanded = true,
          ) {
            ingredients.forEach { ch ->
              val removed = ch.to == "Removed"
              val added = ch.from == "—"
              val color = when {
                removed -> palette.red
                added -> palette.green
                ch.isChanged -> palette.amber
                else -> palette.textPrimary
              }
              Row(
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 28.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(ch.label, color = if (ch.isChanged) color else palette.textMuted, fontSize = 12.sp)
                Text(
                  when {
                    removed -> "Removed (was ${ch.from})"
                    added -> "Added · ${ch.to}"
                    ch.isChanged -> "${ch.from} → ${ch.to}"
                    else -> ch.to
                  },
                  color = color,
                  style = TabularNumberStyle.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                )
              }
            }
          }
        }
      } else null,
      onDelete = { confirmDelete = item; sheet = null },
      deleteLabel = "Delete entry",
      tone = HistoryTone.INFO,
    )
  }

  confirmDelete?.let { target ->
    SarimGlassDialogShell(
      tone = DialogTone.PERMANENT,
      icon = SolarIcons.DeleteOutline,
      title = "Delete Edit Entry",
      dismissOnClickOutside = false,
      onDismiss = { confirmDelete = null },
      footerContent = {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          SarimGlassDialogButton(
            text = "Cancel", solid = false, tone = DialogTone.PERMANENT,
            onClick = { confirmDelete = null }, modifier = Modifier.weight(1f),
          )
          SarimGlassDialogButton(
            text = "Delete", solid = true, tone = DialogTone.PERMANENT,
            onClick = { confirmDelete = null; onDeleteEntry(target.index, target.entry) },
            modifier = Modifier.weight(3f), testTag = "confirm_delete_edit_history",
          )
        }
      },
    ) {
      Text(
        "Remove this audit trail entry? Only the history log entry is deleted; the formula itself is unchanged.",
        color = palette.textMuted, fontSize = 14.sp, lineHeight = 21.sp,
      )
    }
  }
}
