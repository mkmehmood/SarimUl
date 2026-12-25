package com.example.ui.components.ledger

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.EditHistoryEntry
import com.example.platform.PlatformTime
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.SarimShapes
import com.example.util.feedback.DialogTone
import com.example.util.format.SarimFormat
import com.example.ui.components.SarimCard
import com.example.ui.components.SarimChip
import com.example.ui.components.SarimFieldLabel
import com.example.ui.components.SolarIcons
import com.example.ui.components.dialogs.SarimGlassDialogButton
import com.example.ui.components.dialogs.SarimGlassDialogShell
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditHistoryCard(
  entries: List<EditHistoryEntry>,
  createdAt: Long?,
  /** Called with the entry's index and the entry itself, so the delete can check the list has not changed since. */
  onDeleteEntry: (Int, EditHistoryEntry) -> Unit,
  modifier: Modifier = Modifier,
) {
  if (entries.isEmpty() && (createdAt == null || createdAt <= 0L)) return
  val palette = LocalSarimPalette.current
  var confirmDelete by remember { mutableStateOf<Pair<Int, EditHistoryEntry>?>(null) }
  val formatDateTime: (Long) -> String = { ts -> PlatformTime.formatPattern(ts, "dd MMM yyyy, hh:mm a") }
  // Collapsed by default, like every other history.
  var expanded by remember { mutableStateOf(false) }
  val chevronRot by animateFloatAsState(if (expanded) 0f else -90f, label = "editHistoryChevron")

  SarimCard(modifier = modifier) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .defaultMinSize(minHeight = 40.dp)
        .clickable { expanded = !expanded }
        .testTag("edit_history_toggle"),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Icon(
          SolarIcons.History,
          contentDescription = null,
          tint = palette.cyan,
          modifier = Modifier.size(16.dp),
        )
        SarimFieldLabel("Edit History")
      }
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (entries.isNotEmpty()) {
          SarimChip("${entries.size} edit${if (entries.size == 1) "" else "s"}", palette.cyan)
        }
        Icon(
          SolarIcons.ExpandMore,
          contentDescription = if (expanded) "Collapse" else "Expand",
          tint = if (expanded) palette.green else palette.textMuted,
          modifier = Modifier.size(22.dp).rotate(chevronRot),
        )
      }
    }

    AnimatedVisibility(visible = expanded) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    if (entries.isEmpty()) {
      Text(
        "No edits recorded yet.",
        color = palette.textMuted,
        fontSize = 12.sp,
      )
    } else {
      Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val scheme = MaterialTheme.colorScheme
        entries.forEachIndexed { idx, entry ->
          if (idx > 0) {
            HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.35f))
          }
          Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Box(
              modifier = Modifier
                .padding(top = 4.dp)
                .width(3.dp)
                .height(26.dp)
                .clip(SarimShapes.Pill)
                .background(palette.cyan.copy(alpha = 0.75f)),
            )
            Column(
              modifier = Modifier.weight(1f),
              verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(
                  text = if (entry.timestamp > 0L) formatDateTime(entry.timestamp) else "—",
                  color = palette.textMuted,
                  fontSize = 11.sp,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
                if (entry.by.isNotBlank()) {
                  SarimChip(entry.by, palette.green)
                }
              }
              if (entry.changes.isNotEmpty()) {
                entry.changes.forEach { ch ->
                  val fromTxt = ch.from.ifBlank { "—" }
                  val toTxt = ch.to.ifBlank { "—" }
                  FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.Center,
                    itemVerticalAlignment = Alignment.CenterVertically,
                  ) {
                    Text(
                      text = "${ch.label}: $fromTxt",
                      color = palette.textPrimary,
                      fontSize = 12.5.sp,
                      fontWeight = FontWeight.Medium,
                    )
                    Icon(
                      imageVector = SolarIcons.ArrowForward,
                      contentDescription = "to",
                      tint = palette.textMuted,
                      modifier = Modifier.size(14.dp),
                    )
                    Text(
                      text = toTxt,
                      color = palette.textPrimary,
                      fontSize = 12.5.sp,
                      fontWeight = FontWeight.Medium,
                    )
                  }
                }
              } else if (entry.summary.isNotBlank()) {
                Text(
                  text = entry.summary,
                  color = palette.textPrimary,
                  fontSize = 12.5.sp,
                )
              }
            }
            IconButton(
              onClick = { confirmDelete = idx to entry },
              modifier = Modifier
                .size(48.dp)
                .testTag("edit_history_delete_$idx"),
            ) {
              Icon(
                SolarIcons.DeleteOutline,
                contentDescription = "Delete history entry",
                tint = palette.red,
                modifier = Modifier.size(18.dp),
              )
            }
          }
        }
      }
    }

    if (createdAt != null && createdAt > 0L) {
      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
      Text(
        text = "Added · ${formatDateTime(createdAt)}",
        color = palette.textMuted,
        fontSize = 11.5.sp,
        fontWeight = FontWeight.Medium,
      )
    }
    }
    }
  }

  confirmDelete?.let { (targetIdx, targetEntry) ->
    SarimGlassDialogShell(
      tone = DialogTone.PERMANENT,
      icon = SolarIcons.DeleteOutline,
      title = "Delete Edit Entry",
      dismissOnClickOutside = false,
      onDismiss = { confirmDelete = null },
      footerContent = {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          SarimGlassDialogButton(
            text = "Cancel",
            solid = false,
            tone = DialogTone.PERMANENT,
            onClick = { confirmDelete = null },
            modifier = Modifier.weight(1f),
          )
          SarimGlassDialogButton(
            text = "Delete",
            solid = true,
            tone = DialogTone.PERMANENT,
            onClick = {
              confirmDelete = null
              onDeleteEntry(targetIdx, targetEntry)
            },
            modifier = Modifier.weight(3f),
            testTag = "confirm_delete_edit_history",
          )
        }
      },
    ) {
      Text(
        "Remove this audit trail entry? Only the history log entry is deleted; current profile data is unchanged.",
        color = palette.textMuted,
        fontSize = 14.sp,
        lineHeight = 21.sp,
      )
    }
  }
}
