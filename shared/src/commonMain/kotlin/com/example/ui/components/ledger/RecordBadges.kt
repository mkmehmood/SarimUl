package com.example.ui.components.ledger

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.example.ui.theme.LocalSarimPalette
import androidx.compose.ui.unit.dp
import com.example.ui.components.SolarIcons

/** The flags / tags shown as badge chips on history rows (edited, MERGED, created-by, ...). */
enum class RecordBadgeKind { EDITED, MERGED, CREATOR, MANAGER, REP, TRANSFER, OLD_DEBT, SETTLED }

data class RecordBadge(val text: String, val kind: RecordBadgeKind, val icon: ImageVector? = null)

/**
 * Builds the badge list in the same order as the history rows:
 * OLD DEBT, MERGED, managed-by, created-by, sales rep (+ stock transfer), edited.
 */
fun recordBadges(
  isEdited: Boolean = false,
  isMerged: Boolean = false,
  createdBy: String? = null,
  managedBy: String? = null,
  salesRep: String? = null,
  transferFrom: String? = null,
  isOldDebt: Boolean = false,
  isSettled: Boolean = false,
): List<RecordBadge> = buildList {
  if (isOldDebt) add(RecordBadge("OLD DEBT", RecordBadgeKind.OLD_DEBT, SolarIcons.HistoryToggleOff))
  if (isMerged) add(RecordBadge("MERGED", RecordBadgeKind.MERGED, SolarIcons.MergeType))
  managedBy?.trim()?.takeIf { it.isNotBlank() }?.let {
    add(RecordBadge(it, RecordBadgeKind.MANAGER, SolarIcons.SupervisorAccount))
  }
  createdBy?.trim()?.takeIf { it.isNotBlank() }?.let {
    add(RecordBadge(it, RecordBadgeKind.CREATOR, SolarIcons.PersonOutline))
  }
  // First word of the rep name; "Direct" / admin sales carry no rep badge.
  salesRep?.trim()?.takeIf { it.isNotBlank() && !it.equals("Direct", true) && !it.equals("NONE", true) && !it.equals("ADMIN", true) }
    ?.let { add(RecordBadge(it.substringBefore(' '), RecordBadgeKind.REP, SolarIcons.LocalShipping)) }
  transferFrom?.trim()?.takeIf { it.isNotBlank() }?.let {
    add(RecordBadge("from ${it.substringBefore(' ')}", RecordBadgeKind.TRANSFER, SolarIcons.CompareArrows))
  }
  if (isSettled) add(RecordBadge("Settled", RecordBadgeKind.SETTLED, SolarIcons.CheckCircle))
  if (isEdited) add(RecordBadge("edited", RecordBadgeKind.EDITED, SolarIcons.Edit))
}

@Composable
fun recordBadgeColor(kind: RecordBadgeKind): Color {
  val p = LocalSarimPalette.current
  return when (kind) {
    RecordBadgeKind.EDITED -> p.amber
    RecordBadgeKind.MERGED -> p.purple
    RecordBadgeKind.CREATOR -> p.cyan
    RecordBadgeKind.MANAGER -> p.emerald
    RecordBadgeKind.REP -> p.green
    RecordBadgeKind.TRANSFER -> p.cyan
    RecordBadgeKind.OLD_DEBT -> p.red
    RecordBadgeKind.SETTLED -> p.green
  }
}

@Composable
fun RecordBadgeRow(badges: List<RecordBadge>, modifier: Modifier = Modifier) {
  if (badges.isEmpty()) return
  Row(
    modifier = modifier,
    horizontalArrangement = Arrangement.spacedBy(4.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    badges.forEach { HistoryStatusBadge(it.text, recordBadgeColor(it.kind), leadingIcon = it.icon) }
  }
}
