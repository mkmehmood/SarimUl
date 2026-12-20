// ANDROID-ONLY: Android CallScreeningService has no iOS or Desktop OS equivalent.
package com.example.util

import android.os.Build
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
    CallDiagnostics.attach(applicationContext)
    IncomingCallReceiver.callLog("screening onScreenCall direction=${if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) callDetails.callDirection else -1} hasNumber=${callDetails.handle?.schemeSpecificPart?.isNotBlank() == true}")
    respondToCall(
      callDetails,
      CallResponse.Builder()
        .setDisallowCall(false)
        .setRejectCall(false)
        .setSkipCallLog(false)
        .setSkipNotification(false)
        .build(),
    )
    val number = callDetails.handle?.schemeSpecificPart?.takeIf { it.isNotBlank() } ?: return
    val direction = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      when (callDetails.callDirection) {
        Call.Details.DIRECTION_INCOMING -> CallDirection.INCOMING
        Call.Details.DIRECTION_OUTGOING -> CallDirection.OUTGOING
        else -> CallDirection.UNKNOWN
      }
    } else {
      CallDirection.UNKNOWN
    }
    IncomingCallReceiver.handleCall(applicationContext, number, direction)
  }
}
