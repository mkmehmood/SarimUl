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
    val outgoing = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q &&
      callDetails.callDirection == Call.Details.DIRECTION_OUTGOING
    if (outgoing) CallOverlay.onOutgoing() else CallOverlay.onRinging()
    IncomingCallReceiver.handleCall(applicationContext, number)
  }
}
