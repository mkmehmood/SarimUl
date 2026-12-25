package com.example.util.format

/** Same value as android.graphics.Color.rgb(r, g, b): opaque ARGB packed into an Int. */
fun rgbInt(r: Int, g: Int, b: Int): Int = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
