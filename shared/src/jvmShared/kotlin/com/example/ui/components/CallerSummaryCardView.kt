package com.example.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.example.ui.theme.LocalSarimPalette
import com.example.util.CallerSummary
import com.example.util.CallerTone

/** The full ledger summary card for a caller, identical in look to the account's detail screen card. */
@Composable
fun CallerSummaryCardView(summary: CallerSummary, modifier: Modifier = Modifier, menuItems: (@Composable (close: () -> Unit) -> Unit)? = null) {
  val palette = LocalSarimPalette.current
  fun tone(t: CallerTone) = when (t) {
    CallerTone.NEUTRAL -> palette.textPrimary
    CallerTone.GOOD -> palette.green
    CallerTone.BAD -> palette.red
    CallerTone.WARN -> palette.amber
  }
  LedgerSummaryCard(
    name = summary.name,
    page = summary.ledgerPage,
    contactLine = summary.numbers,
    address = summary.address,
    tone = tone(summary.balanceTone),
    badge = summary.badge,
    lines = summary.lines.map { LedgerLine(it.label, it.value, tone(it.tone)) },
    headLabel = summary.headLabel,
    amountText = if (summary.balanceAmount.isBlank()) "Settled" else summary.balanceAmount,
    stamp = summary.stamp,
    tallyPercent = summary.tallyPercent,
    photoUri = summary.photoUri,
    menuDescription = "Caller menu",
    menuItems = menuItems,
    inlineMenu = true,
    modifier = modifier,
  )
}
