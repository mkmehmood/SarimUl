package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.repository.SarimLinkEngine
import com.example.data.repository.SarimLinkEngine.BalanceStatus
import com.example.ui.theme.IbmPlexMonoFontFamily
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.TabularNumberStyle
import com.example.util.AppDialogRequest
import com.example.util.DialogTone
import com.example.util.SarimFormat

/** "1,200 Debt", "Settled" or "300 Credit" for a signed party balance (> 0 debt, < 0 credit). */
fun balanceStatusText(balance: Double, hideMoney: Boolean = false, showSymbol: Boolean = true): String =
  when (SarimLinkEngine.balanceStatus(balance)) {
    BalanceStatus.DEBT -> "${SarimFormat.formatRs(balance, showSymbol, hideMoney)} Debt"
    BalanceStatus.CREDIT -> "${SarimFormat.formatRs(-balance, showSymbol, hideMoney)} Credit"
    BalanceStatus.SETTLED -> "Settled"
  }

@Composable
fun balanceStatusColor(balance: Double): Color {
  val palette = LocalSarimPalette.current
  return when (SarimLinkEngine.balanceStatus(balance)) {
    BalanceStatus.DEBT -> palette.amber
    BalanceStatus.SETTLED -> palette.emerald
    BalanceStatus.CREDIT -> palette.red
  }
}

/** One step of the balance maths. [amount] is positive for money/goods credit added to the debt, negative for what reduces it. */
class BalanceStep(val label: String, val amount: Double)

/**
 * Debt / Settled / Credit arithmetic: current balance, each step (+ adds debt, - reduces it), and the resulting
 * balance with its status. A result below zero (credit) is shown in red because the Sales and Rep Sales tabs block it.
 */
@Composable
fun BalanceMathCard(
  currentLabel: String,
  current: Double,
  steps: List<BalanceStep>,
  afterLabel: String,
  after: Double,
  hideMoney: Boolean,
  modifier: Modifier = Modifier,
) {
  val palette = LocalSarimPalette.current
  val tone = balanceStatusColor(after)
  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = RoundedCornerShape(16.dp),
    color = tone.copy(alpha = 0.08f),
    border = BorderStroke(1.dp, tone.copy(alpha = 0.34f)),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .height(IntrinsicSize.Min)
        .padding(horizontal = 12.dp, vertical = 10.dp),
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Box(
        modifier = Modifier
          .width(3.dp)
          .fillMaxHeight()
          .clip(RoundedCornerShape(50))
          .background(tone),
      )
      Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        MathRow(currentLabel, balanceStatusText(current, hideMoney), balanceStatusColor(current), bold = false)
        steps.filter { kotlin.math.abs(it.amount) > 0.004 }.forEach { st ->
          val stepColor = if (st.amount >= 0) palette.amber else palette.green
          MathRow(st.label, SarimFormat.formatRs(kotlin.math.abs(st.amount), true, hideMoney), stepColor, bold = false)
        }
        HorizontalDivider(color = palette.border.copy(alpha = 0.55f))
        MathRow(afterLabel, balanceStatusText(after, hideMoney), tone, bold = true)
      }
    }
  }
}

@Composable
private fun MathRow(label: String, value: String, valueColor: Color, bold: Boolean) {
  val palette = LocalSarimPalette.current
  Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
    Text(label, color = if (bold) palette.textPrimary else palette.textMuted, fontSize = 12.5.sp, fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal)
    Text(
      value,
      color = valueColor,
      fontFamily = IbmPlexMonoFontFamily,
      fontSize = if (bold) 13.sp else 12.5.sp,
      fontWeight = if (bold) FontWeight.ExtraBold else FontWeight.Medium,
    )
  }
}

/**
 * Dialog shown when a save/edit/delete would move a party from debt or zero into credit. When [asOfEpoch] is given
 * the credit is only reached on that date (the running balance dips below zero before later entries are counted),
 * so the message says so instead of implying the current balance goes negative.
 */
fun creditBlockDialog(block: SarimLinkEngine.CreditBlock, hideMoney: Boolean, asOfEpoch: Long? = null): AppDialogRequest {
  val credit = SarimFormat.formatRs(-block.lowestBalance, true, hideMoney)
  val body = if (asOfEpoch != null) {
    "On ${SarimFormat.formatDate(asOfEpoch)} ${block.party}'s balance would be $credit Credit, because the entries " +
      "dated before it add up to less than this amount (later entries are not counted). " +
      "Choose a later date or reduce the amount so the balance stays Debt or Settled on every date."
  } else {
    "This would move ${block.party} from Debt/Settled into Credit ($credit Credit). " +
      "Reduce the amount so the balance stays Debt or Settled."
  }
  return AppDialogRequest(
    title = "Credit Balance Not Allowed",
    body = body,
    tone = DialogTone.ERROR,
    confirmLabel = "OK",
    cancelLabel = null,
  )
}
