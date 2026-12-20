package com.example.ui.navigation

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.example.ui.shell.SarimRouteContent
import com.example.viewmodel.BaseLedgerViewModel
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel

/**
 * Pure Compose Multiplatform navigation stack & host managing transitions between Dashboard,
 * Ledger, operational tabs, and detail screens while delegating rendering to [SarimRouteContent].
 */
@Stable
class SarimNavController(private val startDestination: String) {
  private val backStack = mutableStateListOf(startDestination)
  private val savedTabStacks = mutableStateMapOf<String, List<String>>()

  var lastWasPop by mutableStateOf(false)
    private set

  val currentRoute: String
    get() = backStack.lastOrNull() ?: startDestination

  val canNavigateBack: Boolean
    get() = backStack.size > 1

  fun navigate(action: SarimNavAction.Navigate) {
    val target = action.route
    lastWasPop = false
    if (action.popUpToStart) {
      val currentRoot = backStack.firstOrNull()
      if (currentRoot != null && currentRoot != target) {
        savedTabStacks[currentRoot] = backStack.toList()
      }
      backStack.clear()
      if (action.clearSubScreens) {
        savedTabStacks.remove(target)
        backStack.add(target)
      } else {
        val restored = savedTabStacks.remove(target)
        if (!restored.isNullOrEmpty()) {
          backStack.addAll(restored)
        } else {
          backStack.add(target)
        }
      }
    } else {
      if (action.clearSubScreens && backStack.size > 1) {
        backStack.removeAt(backStack.lastIndex)
      }
      if (backStack.lastOrNull() != target) {
        backStack.add(target)
      }
    }
  }

  fun popBack(): Boolean {
    if (backStack.size > 1) {
      lastWasPop = true
      backStack.removeAt(backStack.lastIndex)
      return true
    }
    return false
  }
}

@Composable
fun rememberSarimNavController(startDestination: String): SarimNavController =
  remember(startDestination) { SarimNavController(startDestination) }

@Composable
fun SarimNavHost(
  navController: SarimNavController,
  state: SarimUiState,
  viewModel: SarimViewModel,
  ledgerViewModel: BaseLedgerViewModel,
  modifier: Modifier = Modifier,
) {
  AnimatedContent(
    targetState = navController.currentRoute,
    modifier = modifier,
    transitionSpec = {
      // Both screens animate at the same time (no gap where neither is visible), on a decelerating curve, with a short
      // slide so the motion reads as direction rather than as a fade. Only alpha/translation change, so it stays on the GPU.
      val enteringPrimary = SarimRoute.isTopBarPrimaryRoute(targetState)
      val exitingPrimary = SarimRoute.isTopBarPrimaryRoute(initialState)
      when {
        navController.lastWasPop -> {
          val exit = if (exitingPrimary) {
            fadeOut(animationSpec = tween(160, easing = FastOutSlowInEasing))
          } else {
            slideOutHorizontally(animationSpec = tween(240, easing = FastOutSlowInEasing)) { it / 6 } +
              fadeOut(animationSpec = tween(180, easing = FastOutSlowInEasing))
          }
          // The screen being closed stays on top while it slides away over the one coming back.
          (fadeIn(animationSpec = tween(220, easing = FastOutSlowInEasing)) togetherWith exit).apply { targetContentZIndex = -1f }
        }
        enteringPrimary -> {
          fadeIn(animationSpec = tween(170, easing = FastOutSlowInEasing)) togetherWith
            fadeOut(animationSpec = tween(170, easing = FastOutSlowInEasing))
        }
        else -> {
          (
            slideInHorizontally(animationSpec = tween(260, easing = FastOutSlowInEasing)) { it / 6 } +
              fadeIn(animationSpec = tween(200, easing = FastOutSlowInEasing))
            ) togetherWith fadeOut(animationSpec = tween(200, easing = FastOutSlowInEasing))
        }
      }
    },
    label = "sarim_nav_host",
  ) { route ->
    SarimRouteContent(
      route = route,
      state = state,
      viewModel = viewModel,
      ledgerViewModel = ledgerViewModel,
    )
  }
}
