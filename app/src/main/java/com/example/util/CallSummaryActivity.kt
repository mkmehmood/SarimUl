package com.example.util

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.example.data.local.SarimDatabaseProvider
import com.example.data.model.AppThemeMode
import com.example.data.remote.SarimPush
import com.example.ui.components.CallerSummaryCardView
import com.example.ui.components.CoilPhotoRenderer
import com.example.ui.components.SarimPrimaryButton
import com.example.ui.components.SarimSecondaryButton
import com.example.ui.theme.SarimTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Popup shown automatically over the incoming-call screen when the caller's number is saved on a customer, rep
 * customer or entity: the same ledger summary card as the account's detail screen. "Dismiss" (or a tap outside the
 * card) closes it and leaves the call untouched; "Open account" jumps into the app. It never shows over a locked
 * screen, so balances are not exposed on the lock screen.
 */
class CallSummaryActivity : ComponentActivity() {
  private var summaries by mutableStateOf<List<CallerSummary>>(emptyList())

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    load(intent)
    setContent {
      SarimTheme(themeMode = AppThemeMode.AUTO, photoRenderer = CoilPhotoRenderer) {
        Box(
          modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.55f))
            .clickable { finish() },
          contentAlignment = Alignment.Center,
        ) {
          Column(
            modifier = Modifier
              .statusBarsPadding()
              .padding(16.dp)
              .fillMaxWidth()
              .verticalScroll(rememberScrollState())
              // Swallow taps on the card itself so only the scrim dismisses.
              .clickable(enabled = false) {},
            verticalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            summaries.forEach { CallerSummaryCardView(it) }
            summaries.firstOrNull()?.let { first ->
              SarimPrimaryButton(
                text = "Open account",
                onClick = {
                  startActivity(SarimPush.activityTapIntent(applicationContext, first.target))
                  finish()
                },
                modifier = Modifier.fillMaxWidth(),
              )
            }
            SarimSecondaryButton(text = "Dismiss", onClick = { finish() }, modifier = Modifier.fillMaxWidth())
          }
        }
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    load(intent)
  }

  private fun load(intent: Intent?) {
    val number = intent?.getStringExtra(EXTRA_NUMBER).orEmpty()
    lifecycleScope.launch {
      val found = withContext(Dispatchers.IO) { IncomingCallReceiver.lookup(applicationContext, number) }
      if (found.isEmpty()) finish() else summaries = found
    }
  }

  companion object {
    const val EXTRA_NUMBER = "callerNumber"
  }
}
