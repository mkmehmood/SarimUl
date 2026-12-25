package com.example.ui.components.platform

import androidx.compose.runtime.Composable
import com.example.viewmodel.SarimViewModel

/** Self-update APK/MSI UI is intentionally disabled on iOS (App Store / TestFlight distribution). */
@Composable
actual fun AppUpdateCard() = Unit

@Composable
actual fun AppUpdateAutoCheck(authenticated: Boolean, viewModel: SarimViewModel) = Unit
