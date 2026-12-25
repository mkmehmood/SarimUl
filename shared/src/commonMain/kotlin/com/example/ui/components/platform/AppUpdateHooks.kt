package com.example.ui.components.platform

import androidx.compose.runtime.Composable

import com.example.viewmodel.SarimViewModel

/**
 * Self-update card and auto-check hooks implemented on JVM targets (Android APK / Desktop MSI)
 * and rendered as no-ops on iOS (App Store / TestFlight distribution).
 */
@Composable
expect fun AppUpdateCard()

@Composable
expect fun AppUpdateAutoCheck(authenticated: Boolean, viewModel: SarimViewModel)
