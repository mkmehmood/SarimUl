package com.example.ui.navigation

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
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
      // Standard Material motion (the same on every platform):
      //  - tab <-> tab: "fade through" (old fades out in 90 ms, new fades in and scales up from 92%),
      //  - opening/closing a screen: "shared axis X" (a short 1/12-width slide plus fade, forward or back).
      val fadeThroughIn = fadeIn(tween(210, delayMillis = 90, easing = LinearOutSlowInEasing)) +
        scaleIn(tween(210, delayMillis = 90, easing = LinearOutSlowInEasing), initialScale = 0.92f)
      val fadeThroughOut = fadeOut(tween(90, easing = FastOutLinearInEasing))
      val bothTabs = SarimRoute.isTopBarPrimaryRoute(targetState) && SarimRoute.isTopBarPrimaryRoute(initialState)
      val dir = if (navController.lastWasPop) -1 else 1
      when {
        bothTabs && !navController.lastWasPop -> fadeThroughIn togetherWith fadeThroughOut
        else -> (
          fadeIn(tween(210, delayMillis = 90, easing = LinearOutSlowInEasing)) +
            slideInHorizontally(tween(300, easing = FastOutSlowInEasing)) { dir * it / 12 }
          ) togetherWith (
          fadeOut(tween(90, easing = FastOutLinearInEasing)) +
            slideOutHorizontally(tween(300, easing = FastOutSlowInEasing)) { -dir * it / 12 }
          )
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
