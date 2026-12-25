package com.example

import android.content.Intent
import android.net.Uri
import com.example.data.backup.BackupFiles
import com.example.util.security.PasswordResetLinks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PasswordResetLinkTest {

  @Test
  fun `parses standard firebaseapp action reset link`() {
    val url =
      "https://calculator-fabd3.firebaseapp.com/__/auth/action?mode=resetPassword&oobCode=AbC123_XyZ99&apiKey=AIzaFakeKey&lang=en"
    val parsed = PasswordResetLinks.parse(url)
    assertNotNull(parsed)
    assertEquals("AbC123_XyZ99", parsed?.oobCode)
  }

  @Test
  fun `parses firebase hosting app link wrapper with encoded action url`() {
    val inner =
      "https%3A%2F%2Fcalculator-fabd3.firebaseapp.com%2F__%2Fauth%2Faction%3FapiKey%3DAIzaFake%26mode%3DresetPassword%26oobCode%3DWrappedCode777%26continueUrl%3Dhttps%253A%252F%252Fcalculator-fabd3.firebaseapp.com%252Freset-password"
    val url = "https://calculator-fabd3.firebaseapp.com/__/auth/links?link=$inner&apn=com.gullzubair.sarim"
    val parsed = PasswordResetLinks.parse(url)
    assertNotNull(parsed)
    assertEquals("WrappedCode777", parsed?.oobCode)
  }

  @Test
  fun `parses hosted app host and dedicated reset-password path`() {
    val url = "https://calculator-fabd3.web.app/reset-password?oobCode=ResetCodeCalc456&email=user@example.com"
    val parsed = PasswordResetLinks.parse(url)
    assertNotNull(parsed)
    assertEquals("ResetCodeCalc456", parsed?.oobCode)
    assertEquals("user@example.com", parsed?.emailHint)
  }

  @Test
  fun `parses custom sarim scheme intent`() {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("sarim://reset-password?oobCode=CustomScheme999"))
    val parsed = PasswordResetLinks.parse(intent.dataString)
    assertNotNull(parsed)
    assertEquals("CustomScheme999", parsed?.oobCode)
  }

  @Test
  fun `rejects untrusted hosts insecure schemes and non reset modes`() {
    assertNull(PasswordResetLinks.parse("https://untrusted.example.com/__/auth/action?mode=resetPassword&oobCode=EvilCode123"))
    assertNull(PasswordResetLinks.parse("http://calculator-fabd3.firebaseapp.com/__/auth/action?mode=resetPassword&oobCode=Insecure123"))
    assertNull(PasswordResetLinks.parse("javascript:alert(1)"))
    assertNull(PasswordResetLinks.parse("https://calculator-fabd3.firebaseapp.com/__/auth/action?mode=verifyEmail&oobCode=VerifyCode123"))
    assertNull(PasswordResetLinks.parse("https://calculator-fabd3.firebaseapp.com/__/auth/action?mode=resetPassword&oobCode=abc"))
  }

  @Test
  fun `backup intent reader ignores https and sarim password reset links`() {
    val httpsIntent = Intent(
      Intent.ACTION_VIEW,
      Uri.parse("https://calculator-fabd3.firebaseapp.com/__/auth/action?mode=resetPassword&oobCode=AbC123456"),
    )
    val customIntent = Intent(
      Intent.ACTION_VIEW,
      Uri.parse("sarim://reset-password?oobCode=AbC123456"),
    )
    val contentIntent = Intent(
      Intent.ACTION_VIEW,
      Uri.parse("content://com.android.providers.downloads.documents/document/123"),
    )

    assertNull(BackupFiles.uriFromIntent(httpsIntent))
    assertNull(BackupFiles.uriFromIntent(customIntent))
    assertNotNull(BackupFiles.uriFromIntent(contentIntent))
  }
}
