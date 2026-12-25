package com.example

import com.example.util.format.PhoneNumbers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PhoneNumbersExtractTest {
  @Test fun findsMobilesWrittenInDifferentWays() {
    assertEquals(listOf("0300-1234567"), PhoneNumbers.extract("Call Ali on 0300-1234567 tomorrow"))
    assertEquals(listOf("0300-1234567"), PhoneNumbers.extract("+92 300 1234567"))
    assertEquals(listOf("0300-1234567"), PhoneNumbers.extract("0092-300-1234567"))
    assertEquals(listOf("0300-1234567"), PhoneNumbers.extract("03001234567"))
  }

  @Test fun keepsNeighbouringNumbersApart() {
    assertEquals(
      listOf("0300-1234567", "0321-7654321"),
      PhoneNumbers.extract("0300 1234567 0321 7654321"),
    )
    assertEquals(
      listOf("0300-1234567", "0321-7654321"),
      PhoneNumbers.extract("Ali: 0300-1234567\nBilal: 0321-7654321"),
    )
  }

  @Test fun ignoresDatesAmountsAndDuplicates() {
    assertTrue(PhoneNumbers.extract("Paid on 19-12-2026, Rs 1,50,399").isEmpty())
    assertEquals(
      listOf("0300-1234567"),
      PhoneNumbers.extract("0300-1234567 and again +92 300 1234567 for 12 pcs"),
    )
    assertTrue(PhoneNumbers.extract("").isEmpty())
    assertTrue(PhoneNumbers.extract(null).isEmpty())
  }

  @Test fun keepsLandlinesAndForeignNumbers() {
    assertEquals(listOf("04235761234"), PhoneNumbers.extract("Shop 042 35761234"))
    assertEquals(listOf("+14155552671"), PhoneNumbers.extract("US office +1 415 555 2671"))
  }
}
