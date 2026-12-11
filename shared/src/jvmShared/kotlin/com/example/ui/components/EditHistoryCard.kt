package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.EditHistoryEntry
import com.example.ui.theme.LocalSarimPalette
import com.example.util.DialogTone
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
  val scheme = MaterialTheme.colorScheme
  var confirmDelete by remember { mutableStateOf<Pair<Int, EditHistoryEntry>?>(null) }
  val dateTimeFmt = remember { SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.US) }

  SarimEntryComposerCard(
    badge = "AUDIT LOG",
    title = "Edit History",
    subtitle = if (createdAt != null && createdAt > 0L) "Added · ${dateTimeFmt.format(Date(createdAt))}" else null,
    accent = palette.cyan,
    icon = SolarIcons.History,
    modifier = modifier,
    headerTrailing = {
      if (entries.isNotEmpty()) {
        SarimChip("${entries.size} edit${if (entries.size == 1) "" else "s"}", palette.cyan)
      }
    },
  ) {
    if (entries.isEmpty()) {
      Text(
        "No edits recorded yet.",
        color = palette.textMuted,
        fontSize = 12.sp,
      )
    } else {
      Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        entries.forEachIndexed { idx, entry ->
          val hasNext = idx < entries.lastIndex
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Top,
          ) {
            // Vertical timeline node & connector stem
            Column(
              modifier = Modifier.fillMaxHeight().width(10.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
            ) {
              Box(
                modifier = Modifier
                  .padding(top = 5.dp)
                  .size(8.dp)
                  .clip(CircleShape)
                  .background(palette.cyan.copy(alpha = 0.25f))
                  .border(1.5.dp, palette.cyan, CircleShape),
              )
              if (hasNext) {
                Box(
                  modifier = Modifier
                    .padding(vertical = 2.dp)
                    .width(1.5.dp)
                    .weight(1f)
                    .background(palette.border),
                )
              }
            }

            Surface(
              modifier = Modifier
                .weight(1f)
                .padding(bottom = if (hasNext) 5.dp else 0.dp),
              shape = RoundedCornerShape(10.dp),
              color = scheme.surfaceContainerLow,
              border = BorderStroke(0.7.dp, palette.border.copy(alpha = 0.65f)),
            ) {
              Row(
                modifier = Modifier.fillMaxWidth().padding(start = 8.dp, end = 2.dp, top = 5.dp, bottom = 5.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
              ) {
                Column(
                  modifier = Modifier.weight(1f),
                  verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                  Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                  ) {
                    Text(
                      text = if (entry.timestamp > 0L) dateTimeFmt.format(Date(entry.timestamp)) else "—",
                      color = palette.textMuted,
                      fontSize = 10.5.sp,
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
                      Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = lerp(scheme.surfaceContainerHigh, palette.cyan, 0.06f),
                      ) {
                        FlowRow(
                          modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                          horizontalArrangement = Arrangement.spacedBy(3.dp),
                          verticalArrangement = Arrangement.Center,
                          itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                          Text(
                            text = "${ch.label}: $fromTxt",
                            color = palette.textPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                          )
                          Icon(
                            imageVector = SolarIcons.ArrowForward,
                            contentDescription = "to",
                            tint = palette.cyan,
                            modifier = Modifier.size(11.dp),
                          )
                          Text(
                            text = toTxt,
                            color = palette.textPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                          )
                        }
                      }
                    }
                  } else if (entry.summary.isNotBlank()) {
                    Text(
                      text = entry.summary,
                      color = palette.textPrimary,
                      fontSize = 11.sp,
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
