package com.example.ui.theme

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.example.R

/** Hands the bundled `res/font` TTFs to the shared theme. Call once before `setContent`. */
fun installSarimFonts() {
  SarimFonts.install(
    playfairDisplay = FontFamily(
      Font(R.font.playfair_display, FontWeight.Normal),
      Font(R.font.playfair_display, FontWeight.SemiBold),
      Font(R.font.playfair_display, FontWeight.Bold),
    ),
    cinzel = FontFamily(
      Font(R.font.cinzel, FontWeight.Normal),
      Font(R.font.cinzel, FontWeight.SemiBold),
      Font(R.font.cinzel, FontWeight.Bold),
    ),
    plusJakarta = FontFamily(
      Font(R.font.plus_jakarta_sans, FontWeight.Normal),
      Font(R.font.plus_jakarta_sans, FontWeight.Medium),
      Font(R.font.plus_jakarta_sans, FontWeight.SemiBold),
      Font(R.font.plus_jakarta_sans, FontWeight.Bold),
    ),
    manrope = FontFamily(
      Font(R.font.manrope, FontWeight.Normal),
      Font(R.font.manrope, FontWeight.Medium),
      Font(R.font.manrope, FontWeight.SemiBold),
      Font(R.font.manrope, FontWeight.Bold),
    ),
    jetBrainsMono = FontFamily(
      Font(R.font.jetbrains_mono, FontWeight.Normal),
      Font(R.font.jetbrains_mono, FontWeight.Medium),
    ),
    notoNastaliqUrdu = FontFamily(Font(R.font.noto_nastaliq_urdu, FontWeight.Normal)),
    fraunces = FontFamily(
      Font(R.font.fraunces_semibold, FontWeight.Normal),
      Font(R.font.fraunces_semibold, FontWeight.SemiBold),
    ),
    ibmPlexMono = FontFamily(
      Font(R.font.ibm_plex_mono_medium, FontWeight.Normal),
      Font(R.font.ibm_plex_mono_medium, FontWeight.Medium),
      Font(R.font.ibm_plex_mono_semibold, FontWeight.SemiBold),
    ),
  )
}
