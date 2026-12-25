package com.example.ui.components.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp

/**
 * Platform hook for dialog/sheet window effects (dim amount, blur-behind).
 * Android installs a real implementation at startup; elsewhere it is a no-op.
 * Call [Apply] from inside a Dialog / ModalBottomSheet content block.
 */
object SarimWindowEffects {
  var applier: @Composable (dim: Float?, blur: Boolean) -> Unit = { _, _ -> }

  @Composable
  fun Apply(dim: Float?, blur: Boolean) = applier(dim, false) // standard scrim only: no blur-behind
}

/** Height of the host window in dp (replaces Android's LocalConfiguration.screenHeightDp). */
@Composable
fun windowHeightDp(): Dp {
  val density = LocalDensity.current
  val px = LocalWindowInfo.current.containerSize.height
  return with(density) { px.toDp() }
}
