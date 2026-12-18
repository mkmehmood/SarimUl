package com.example.ui.theme

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.example.R

/**
 * Hands the bundled `res/font` TTFs to the shared theme. Call once before `setContent`.
 * The UI uses three families (Plus Jakarta Sans, Playfair Display, JetBrains Mono) plus Noto Nastaliq
 * for Urdu. `cinzel.ttf` stays in `res/font` only for the PDF exporters.
 */
fun installSarimFonts() {
  SarimFonts.install(
    playfairDisplay = FontFamily(
      Font(R.font.playfair_display, FontWeight.Normal),
      Font(R.font.playfair_display, FontWeight.Medium),
      Font(R.font.playfair_display, FontWeight.SemiBold),
      Font(R.font.playfair_display, FontWeight.Bold),
    ),
    plusJakarta = FontFamily(
      Font(R.font.plus_jakarta_sans, FontWeight.Normal),
      Font(R.font.plus_jakarta_sans, FontWeight.Medium),
      Font(R.font.plus_jakarta_sans, FontWeight.SemiBold),
      Font(R.font.plus_jakarta_sans, FontWeight.Bold),
    ),
    jetBrainsMono = FontFamily(
      Font(R.font.jetbrains_mono, FontWeight.Normal),
      Font(R.font.jetbrains_mono, FontWeight.Medium),
      Font(R.font.jetbrains_mono, FontWeight.SemiBold),
      Font(R.font.jetbrains_mono, FontWeight.Bold),
    ),
    notoNastaliqUrdu = FontFamily(Font(R.font.noto_nastaliq_urdu, FontWeight.Normal)),
  )
}
