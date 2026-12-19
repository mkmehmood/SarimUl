package com.example.util

import android.os.Build
import android.telecom.Call
import android.telecom.CallScreeningService

/**
 * Android calls this for every incoming call at the moment it starts ringing, and for outgoing calls as they are
 * placed, even when the app is closed and without any call-log permission. That makes the caller summary (and the
 * spam warning) appear reliably, before the call is picked up. Calls are allowed through untouched, except incoming
 * calls from numbers the user blocked from the spam warning, which are rejected.
 * Needs the user to choose Sarim as the "Caller ID & spam app" (call screening role), requested during setup.
 */
class CallerScreeningService : CallScreeningService() {
  override fun onScreenCall(callDetails: Call.Details) {
    val number = callDetails.handle?.schemeSpecificPart?.takeIf { it.isNotBlank() }
    val outgoing = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && callDetails.callDirection == Call.Details.DIRECTION_OUTGOING
    if (!outgoing && number != null && SpamCheck.isBlocked(applicationContext, number)) {
      respondToCall(
        callDetails,
        CallResponse.Builder().setDisallowCall(true).setRejectCall(true).setSkipNotification(true).build(),
      )
      return
    }
    respondToCall(callDetails, CallResponse.Builder().build())
    number ?: return
    IncomingCallReceiver.handleCall(applicationContext, number, incoming = !outgoing)
  }
}
