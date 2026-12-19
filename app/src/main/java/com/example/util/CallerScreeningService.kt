// ANDROID-ONLY: Android CallScreeningService has no iOS or Desktop OS equivalent.
package com.example.util

import android.telecom.Call
import android.telecom.CallScreeningService

/**
 * Android calls this for every incoming call at the moment it starts ringing, and for outgoing calls as they are
 * placed, even when the app is closed and without any call-log permission. That makes the caller summary appear
 * reliably, before the call is picked up. Every call is allowed through untouched; we only read the number.
 * Needs the user to choose Sarim as the "Caller ID & spam app" (call screening role), requested during setup.
 */
class CallerScreeningService : CallScreeningService() {
  override fun onScreenCall(callDetails: Call.Details) {
    respondToCall(callDetails, CallResponse.Builder().build())
    val number = callDetails.handle?.schemeSpecificPart?.takeIf { it.isNotBlank() } ?: return
    IncomingCallReceiver.handleCall(applicationContext, number)
  }
}
