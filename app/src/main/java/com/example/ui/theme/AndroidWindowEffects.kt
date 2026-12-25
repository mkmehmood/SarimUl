package com.example.ui.theme

import android.os.Build
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import com.example.ui.components.platform.SarimWindowEffects
/** Installs the Android dim/blur-behind implementation used by shared dialogs and sheets. */
fun installSarimWindowEffects() {
  SarimWindowEffects.applier = { dim, blur ->
    val view = LocalView.current
    SideEffect {
      val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
      if (dim != null) {
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.setDimAmount(dim)
      }
      if (blur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
        val attrs = window.attributes
        attrs.blurBehindRadius = 14
        window.attributes = attrs
      }
    }
  }
}
