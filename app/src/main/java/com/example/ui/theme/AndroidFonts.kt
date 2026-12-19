package com.example.ui.theme

/**
 * Fonts are now loaded from Compose Multiplatform resources (`shared/src/commonMain/composeResources/font`)
 * via [InstallSharedSarimFonts] inside [SarimTheme]. This entrypoint is retained for startup clarity.
 */
fun installSarimFonts() {
  // No-op: SarimTheme calls InstallSharedSarimFonts() using shared CMP Res.font.* assets.
}
