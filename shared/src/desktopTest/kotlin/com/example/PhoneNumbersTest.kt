package com.example

import com.example.data.local.CustomerEntity
import com.example.data.local.PaymentEntityRecord
import com.example.util.CallerKind
import com.example.util.CallerLookup
import com.example.util.format.PhoneNumbers
import com.example.util.format.SarimFormat
import com.example.util.format.toInternationalDigits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneNumbersTest {
  @Test fun legacySingleNumberIsUnchanged() {
    assertEquals(listOf("0300-1234567"), PhoneNumbers.split("0300-1234567"))
    assertEquals("0300-1234567", PhoneNumbers.join(PhoneNumbers.split("0300-1234567")))
  }

  @Test fun joinDropsBlanksAndDuplicates() {
    assertEquals("0300-1234567, 0321-7654321", PhoneNumbers.join(listOf(" 0300-1234567 ", "", "03001234567", "0321-7654321")))
    assertEquals("", PhoneNumbers.join(listOf("", "  ")))
  }

  @Test fun primaryIsTheFirstNumber() {
    assertEquals("0321-1111111", PhoneNumbers.primary("0321-1111111, 0300-2222222"))
    assertEquals("923211111111", toInternationalDigits("0321-1111111, 0300-2222222"))
  }

  @Test fun matchesAnyNumberAcrossFormats() {
    val stored = "0300-1234567, 0321-7654321"
    assertTrue(PhoneNumbers.matches(stored, "+923217654321"))
    assertTrue(PhoneNumbers.matches(stored, "03001234567"))
    assertTrue(PhoneNumbers.matches(stored, "00923001234567"))
    assertFalse(PhoneNumbers.matches(stored, "03009999999"))
    assertFalse(PhoneNumbers.matches(stored, ""))
    assertFalse(PhoneNumbers.matches("", "03001234567"))
  }

  @Test fun validationChecksEveryNumber() {
    assertTrue(SarimFormat.isValidPhone("0300-1234567, +92 321 7654321"))
    assertFalse(SarimFormat.isValidPhone("0300-1234567, 123"))
  }

  @Test fun callerLookupFindsCustomerRepCustomerAndEntity() {
    val cust = CustomerEntity(id = "c1", name = "Ali", phone = "0300-1111111, 0301-2222222")
    val rep = CustomerEntity(id = "r1", name = "Bilal", phone = "0302-3333333", isRepCustomer = true)
    val ent = PaymentEntityRecord(id = "e1", name = "Supplier", phone = "0303-4444444", currentBalance = 1500.0)
    val all = { n: String -> CallerLookup.findAll(n, listOf(cust, rep), listOf(ent), emptyList(), emptyList()) }
    assertEquals(CallerKind.CUSTOMER, all("+92 301 2222222").single().kind)
    assertEquals(CallerKind.REP_CUSTOMER, all("03023333333").single().kind)
    val e = all("03034444444").single()
    assertEquals(CallerKind.ENTITY, e.kind)
    assertEquals("We owe", e.balanceLabel)
    assertTrue(all("03999999999").isEmpty())
  }
}
