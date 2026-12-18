package com.example.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp

/** Height of the host window in dp (replaces Android's LocalConfiguration.screenHeightDp). */
@Composable
fun windowHeightDp(): Dp {
  val density = LocalDensity.current
  val px = LocalWindowInfo.current.containerSize.height
  return with(density) { px.toDp() }
}
