package com.example.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.repository.FailedOp
import com.example.data.repository.FailedOpsQueue
import com.example.ui.theme.LocalSarimPalette
import com.example.util.DialogTone
import com.example.platform.PlatformTime
import com.example.viewmodel.SarimViewModel
/** "Failed Uploads" dialog: Retry / Dismiss per operation, Export JSON and Dismiss all. */
@Composable
fun FailedOpsDialog(ops: List<FailedOp>, viewModel: SarimViewModel) {
  val palette = LocalSarimPalette.current
  val formatStamp: (Long) -> String = { ts -> PlatformTime.formatPattern(ts, "dd MMM yyyy, hh:mm a") }

  SarimGlassDialogShell(
    tone = DialogTone.ERROR,
    icon = SolarIcons.CloudOff,
    title = "Failed Uploads",
    headline = "Uploads",
    chipLabel = "${ops.size} Failed",
    subtitle = "These operations exhausted all ${FailedOpsQueue.MAX_RETRIES} retry attempts. Retry to re-attempt upload, or dismiss to discard.",
    maxWidth = 520.dp,
    containerTestTag = "failed_ops_dialog",
    onDismiss = { viewModel.closeFailedOps() },
    footerContent = {
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SarimGlassDialogButton(
          text = "Export JSON",
          solid = false,
          tone = DialogTone.ERROR,
          onClick = { viewModel.exportFailedOps() },
          modifier = Modifier.weight(1f),
          testTag = "failed_ops_export",
        )
        SarimGlassDialogButton(
          text = "Dismiss all",
          solid = true,
          tone = DialogTone.ERROR,
          onClick = { viewModel.dismissAllFailedOps() },
          modifier = Modifier.weight(1f),
          testTag = "failed_ops_dismiss_all",
        )
      }
    },
  ) {
    LazyColumn(modifier = Modifier.heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      items(ops, key = { it.id }) { op ->
        Surface(
          shape = SarimShapes.Panel,
          color = Color.Transparent,
          border = BorderStroke(1.dp, palette.border),
          modifier = Modifier.sarimDialogLook(palette.surfaceElevated, SarimShapes.Panel),
          contentColor = androidx.compose.material3.MaterialTheme.colorScheme.onSurface,
        ) {
          Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(op.label, color = palette.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
            Text(
              if (op.failedAt > 0L) formatStamp(op.failedAt) else "—",
              color = palette.textMuted,
              fontSize = 11.5.sp,
            )
            if (op.finalError.isNotBlank()) {
              Text(op.finalError, color = palette.red, fontSize = 11.5.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              SarimPrimaryButton("Retry", onClick = { viewModel.retryFailedOp(op.id) }, modifier = Modifier.weight(1f), testTag = "failed_op_retry")
              SarimSecondaryButton("Dismiss", onClick = { viewModel.dismissFailedOp(op.id) }, modifier = Modifier.weight(1f), testTag = "failed_op_dismiss")
            }
          }
        }
      }
    }
  }
}
