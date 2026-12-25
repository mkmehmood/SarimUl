package com.example.ui.components.platform

import androidx.compose.runtime.staticCompositionLocalOf
import com.example.util.feedback.FeedbackKind
import com.example.util.feedback.FeedbackTone
/** Lets any component make tap, select, toggle and dialog cues. Does nothing until the app provides it. */
val LocalSarimFeedback = staticCompositionLocalOf<(FeedbackKind, FeedbackTone) -> Unit> { { _, _ -> } }
