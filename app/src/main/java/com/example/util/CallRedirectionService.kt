// ANDROID-ONLY: Android CallRedirectionService has no iOS or Desktop OS equivalent.
package com.example.util

import android.net.Uri
import android.os.Build
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import androidx.annotation.RequiresApi

/**
 * Telecom binds this directly when an outgoing call is placed, so the dialled number reaches the app even when the
 * OEM power manager blocks or delays the NEW_OUTGOING_CALL broadcast (seen on Infinix/Transsion "Hiber"). Every call
 * is placed unmodified; we only read the number. Needs the user to choose Sarim for the call redirection role.
 */
@RequiresApi(Build.VERSION_CODES.Q)
class CallRedirectionService : android.telecom.CallRedirectionService() {
  override fun onPlaceCall(handle: Uri, initialPhoneAccount: PhoneAccountHandle, allowInteractiveResponse: Boolean) {
    try {
      CallDiagnostics.attach(applicationContext)
      val number = handle.takeIf { it.scheme == PhoneAccount.SCHEME_TEL }?.schemeSpecificPart?.takeIf { it.isNotBlank() }
      IncomingCallReceiver.callLog("redirection onPlaceCall hasNumber=${number != null}")
      if (number != null) IncomingCallReceiver.handleCall(applicationContext, number, CallDirection.OUTGOING)
    } catch (e: Exception) {
      IncomingCallReceiver.callLog("redirection failed: $e")
    } finally {
      // Always let the call through, and do it even if the lookup above failed.
      placeCallUnmodified()
    }
  }
}
