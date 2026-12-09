package com.example.ui.components

import androidx.compose.runtime.staticCompositionLocalOf
import com.example.util.FeedbackKind
import com.example.util.FeedbackTone

/** Lets any component make the web app's tap, select, toggle and dialog cues. Does nothing until the app provides it. */
val LocalSarimFeedback = staticCompositionLocalOf<(FeedbackKind, FeedbackTone) -> Unit> { { _, _ -> } }
