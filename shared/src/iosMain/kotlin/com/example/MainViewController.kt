package com.example

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ComposeUIViewController
import com.example.ui.shell.AppShell
import com.example.ui.theme.SarimTheme
import com.example.viewmodel.SarimViewModel
import platform.UIKit.UIViewController

/**
 * UIKit entry point for `iosApp/ContentView.swift`.
 * Pass a configured [SarimViewModel] wired with [com.example.data.local.IosDatabase],
 * `IosCryptoRegistry.bridge`, `IosHttpRegistry.bridge`, and a Firebase iOS `CloudBackend` adapter.
 */
fun MainViewController(
  viewModel: SarimViewModel? = null,
  onLogout: () -> Unit = {},
): UIViewController = ComposeUIViewController {
  if (viewModel != null) {
    val state by viewModel.uiState.collectAsState()
    SarimTheme(themeMode = state.themeMode) {
      AppShell(
        state = state,
        viewModel = viewModel,
        onLogout = onLogout,
      )
    }
  } else {
    SarimTheme {
      Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
          modifier = Modifier.fillMaxSize().padding(32.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.Center,
        ) {
          Text(
            text = "Gull & Zubair",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
          )
          Text(
            text = "Wire the iOS CloudBackend (Firebase SPM) and IosDatabase builder in iosApp to launch the shared app shell.",
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 12.dp),
          )
        }
      }
    }
  }
}
