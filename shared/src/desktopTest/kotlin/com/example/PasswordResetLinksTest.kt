package com.example

import com.example.util.security.PasswordResetLinks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.URLEncoder

class PasswordResetLinksTest {
  @Test
  fun parsesPlainActionLink() {
    val l = PasswordResetLinks.parse("https://calculator-fabd3.firebaseapp.com/__/auth/action?mode=resetPassword&oobCode=ABC123&apiKey=k&lang=en")
    assertNotNull(l)
    assertEquals("ABC123", l!!.oobCode)
  }

  @Test
  fun parsesWrappedInAppLink() {
    val inner = "https://calculator-fabd3.firebaseapp.com/__/auth/action?apiKey=k&mode=resetPassword&oobCode=XyZ-999&continueUrl=https%3A%2F%2Fexample.com&lang=en"
    val enc = URLEncoder.encode(inner, "UTF-8")
    val l = PasswordResetLinks.parse("https://calculator-fabd3.firebaseapp.com/__/auth/links?link=$enc&apn=com.gullzubair.sarim")
    assertNotNull(l)
    assertEquals("XyZ-999", l!!.oobCode)
    assertEquals("https://example.com", l.continueUrl)
  }

  @Test
  fun parsesCustomSchemeAndResetPath() {
    val calcLink = PasswordResetLinks.parse("https://calculator-fabd3.web.app/reset-password?oobCode=ResetCodeCalc456&email=user@example.com")
    assertNotNull(calcLink)
    assertEquals("ResetCodeCalc456", calcLink!!.oobCode)
    assertEquals("user@example.com", calcLink.emailHint)

    val custom = PasswordResetLinks.parse("sarim://reset-password?oobCode=CustomScheme999")
    assertNotNull(custom)
    assertEquals("CustomScheme999", custom!!.oobCode)

    val projectFirebaseApp = PasswordResetLinks.parse("https://gull-and-zubair-3207d.firebaseapp.com/__/auth/action?mode=resetPassword&oobCode=GzOobCode123")
    assertNotNull(projectFirebaseApp)
    assertEquals("GzOobCode123", projectFirebaseApp!!.oobCode)

    val projectLink = PasswordResetLinks.parse("https://gull-and-zubair-3207d.web.app/reset-password?oobCode=ResetCodeProject456")
    assertNotNull(projectLink)
    assertEquals("ResetCodeProject456", projectLink!!.oobCode)
  }

  @Test
  fun ignoresUntrustedHostsOtherModesAndJunk() {
    assertNull(PasswordResetLinks.parse("https://untrusted.example.com/__/auth/action?mode=resetPassword&oobCode=EvilCode123"))
    assertNull(PasswordResetLinks.parse("http://calculator-fabd3.firebaseapp.com/__/auth/action?mode=resetPassword&oobCode=Insecure123"))
    assertNull(PasswordResetLinks.parse("javascript:alert(1)"))
    assertNull(PasswordResetLinks.parse("https://calculator-fabd3.firebaseapp.com/__/auth/action?mode=verifyEmail&oobCode=VerifyCode123"))
    assertNull(PasswordResetLinks.parse("https://calculator-fabd3.firebaseapp.com/__/auth/action?mode=resetPassword"))
    assertNull(PasswordResetLinks.parse("https://calculator-fabd3.firebaseapp.com/__/auth/action?mode=resetPassword&oobCode=abc"))
    assertNull(PasswordResetLinks.parse(null))
    assertNull(PasswordResetLinks.parse(""))
  }
}
