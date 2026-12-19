package com.example.platform

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.round

/**
 * Pure Kotlin Multiplatform replacements for fixed-decimal and plain-decimal formatting
 * using exact US/invariant decimal formatting (`.` separator, no grouping).
 */
object SarimNumberFormat {
  private val HEX_LOWER = "0123456789abcdef".toCharArray()

  /** Formats [value] with exactly [decimals] digits after `.`, half-up rounding, invariant US decimal point. */
  fun fixed(value: Double, decimals: Int): String {
    if (value.isNaN()) return "NaN"
    if (value.isInfinite()) return if (value > 0) "Infinity" else "-Infinity"
    val d = decimals.coerceIn(0, 12)
    val neg = value < 0.0 || (value == 0.0 && (1.0 / value) < 0.0)
    val absVal = abs(value)
    if (d == 0) {
      val rounded = roundHalfUp(absVal).toLong()
      return if (neg && rounded == 0L) "-0" else if (neg) "-$rounded" else rounded.toString()
    }
    val factor = 10.0.pow(d)
    val scaled = absVal * factor
    // Guard against huge magnitudes that overflow Long.
    if (scaled >= 9.0e15) {
      val raw = absVal.toString()
      return if (neg) "-$raw" else raw
    }
    val roundedScaled = roundHalfUp(scaled).toLong()
    val factorLong = factor.toLong()
    val intPart = roundedScaled / factorLong
    val fracPart = roundedScaled % factorLong
    val fracStr = fracPart.toString().padStart(d, '0')
    val sign = if (neg) "-" else ""
    return "$sign$intPart.$fracStr"
  }

  /**
   * Formats [value] as a plain non-scientific decimal string with trailing fractional zeros stripped,
   * matching `BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()` for typical ledger quantities.
   */
  fun plainDecimal(value: Double, maxDecimals: Int = 8): String {
    if (value.isNaN()) return "NaN"
    if (value.isInfinite()) return if (value > 0) "Infinity" else "-Infinity"
    if (value == 0.0) return "0"
    val neg = value < 0.0
    val absVal = abs(value)
    if (absVal >= 1e-6 && absVal < 1e15) {
      val s = absVal.toString()
      val exp = if (!s.contains('E') && !s.contains('e')) {
        s
      } else {
        fixed(absVal, maxDecimals)
      }
      val trimmed = if (exp.contains('.')) {
        exp.trimEnd('0').trimEnd('.')
      } else exp
      return if (neg && trimmed != "0") "-$trimmed" else trimmed
    }
    val s = fixed(absVal, maxDecimals.coerceIn(0, 12))
    val trimmed = if (s.contains('.')) s.trimEnd('0').trimEnd('.') else s
    if (trimmed.isEmpty() || trimmed == "0") return "0"
    return if (neg) "-$trimmed" else trimmed
  }

  fun padZero(value: Int, width: Int): String {
    val neg = value < 0
    val digits = abs(value.toLong()).toString().padStart(if (neg) (width - 1).coerceAtLeast(0) else width, '0')
    return if (neg) "-$digits" else digits
  }

  fun padZero(value: Long, width: Int): String {
    val neg = value < 0L
    val digits = abs(value).toString().padStart(if (neg) (width - 1).coerceAtLeast(0) else width, '0')
    return if (neg) "-$digits" else digits
  }

  fun toHexLower(bytes: ByteArray): String {
    val out = CharArray(bytes.size * 2)
    for (i in bytes.indices) {
      val v = bytes[i].toInt() and 0xFF
      out[i * 2] = HEX_LOWER[v ushr 4]
      out[i * 2 + 1] = HEX_LOWER[v and 0x0F]
    }
    return out.concatToString()
  }

  fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return "${fixed(kb, 1)} KB"
    val mb = kb / 1024.0
    if (mb < 1024.0) return "${fixed(mb, 1)} MB"
    val gb = mb / 1024.0
    return "${fixed(gb, 2)} GB"
  }

  private fun roundHalfUp(v: Double): Double {
    val f = kotlin.math.floor(v)
    return if (v - f >= 0.5 - 1e-12) f + 1.0 else round(v)
  }
}
