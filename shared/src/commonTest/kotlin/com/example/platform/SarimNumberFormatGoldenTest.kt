package com.example.platform

import kotlin.test.Test
import kotlin.test.assertEquals

class SarimNumberFormatGoldenTest {

  @Test
  fun fixedDecimalsRoundHalfUpWithoutLocaleDrift() {
    assertEquals("0.00", SarimNumberFormat.fixed(0.0, 2))
    assertEquals("1.23", SarimNumberFormat.fixed(1.234, 2))
    assertEquals("1.24", SarimNumberFormat.fixed(1.235, 2))
    assertEquals("-1.24", SarimNumberFormat.fixed(-1.235, 2))
    assertEquals("33.684431", SarimNumberFormat.fixed(33.6844314, 6))
    assertEquals("71.500", SarimNumberFormat.fixed(71.5, 3))
    assertEquals("42", SarimNumberFormat.fixed(41.6, 0))
    assertEquals("NaN", SarimNumberFormat.fixed(Double.NaN, 2))
    assertEquals("Infinity", SarimNumberFormat.fixed(Double.POSITIVE_INFINITY, 2))
  }

  @Test
  fun plainDecimalStripsTrailingZerosWithoutScientificNotation() {
    assertEquals("0", SarimNumberFormat.plainDecimal(0.0, 6))
    assertEquals("NaN", SarimNumberFormat.plainDecimal(Double.NaN, 6))
    assertEquals("1.5", SarimNumberFormat.plainDecimal(1.500000, 6))
    assertEquals("100", SarimNumberFormat.plainDecimal(100.0, 2))
    assertEquals("0.000125", SarimNumberFormat.plainDecimal(0.000125, 6))
  }

  @Test
  fun padZeroAndHexLowerMatchStandardFormatting() {
    assertEquals("04", SarimNumberFormat.padZero(4, 2))
    assertEquals("0009", SarimNumberFormat.padZero(9, 4))
    assertEquals("2026", SarimNumberFormat.padZero(2026, 4))
    assertEquals("000fffab", SarimNumberFormat.toHexLower(byteArrayOf(0x00, 0x0f, 0xff.toByte(), 0xab.toByte())))
  }
}
