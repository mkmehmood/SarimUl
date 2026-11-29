package com.example

import com.example.util.PasswordResetLinks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PasswordResetLinksTest {
  @Test
  fun parsesPlainActionLink() {
    val l = PasswordResetLinks.parse("https://calculator-fabd3.firebaseapp.com/__/auth/action?mode=resetPassword&oobCode=ABC123&apiKey=k&lang=en")
    assertNotNull(l)
    assertEquals("ABC123", l!!.oobCode)
  }

  @Test
  fun parsesWrappedInAppLink() {
    val inner = "https://calculator-fabd3.firebaseapp.com/__/auth/action?apiKey=k&mode=resetPassword&oobCode=XyZ-9&continueUrl=https%3A%2F%2Fexample.com&lang=en"
    val enc = java.net.URLEncoder.encode(inner, "UTF-8")
    val l = PasswordResetLinks.parse("https://calculator-fabd3.firebaseapp.com/__/auth/links?link=$enc&apn=com.gullzubair.sarim")
    assertNotNull(l)
    assertEquals("XyZ-9", l!!.oobCode)
    assertEquals("https://example.com", l.continueUrl)
  }

  @Test
  fun ignoresOtherModesAndJunk() {
    assertNull(PasswordResetLinks.parse("https://x.firebaseapp.com/__/auth/action?mode=verifyEmail&oobCode=1"))
    assertNull(PasswordResetLinks.parse("https://x.firebaseapp.com/__/auth/action?mode=resetPassword"))
    assertNull(PasswordResetLinks.parse(null))
    assertNull(PasswordResetLinks.parse(""))
  }
}
