package com.example

import com.example.ui.components.SarimToastLogic as T
import com.example.ui.components.SarimToastType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SarimToastLogicTest {
  @Test fun errorsWarningsAndInfoAreToldApartByWording() {
    assertEquals(SarimToastType.Error, T.classify("Unable to open the share sheet"))
    assertEquals(SarimToastType.Warning, T.classify("Moved to Recycle Bin"))
    assertEquals(SarimToastType.Info, T.classify("Shared 3 captioned photo(s)"))
    assertEquals(SarimToastType.Success, T.classify("Ledger entry saved"))
  }

  @Test fun errorWinsOverOtherWords() {
    assertEquals(SarimToastType.Error, T.classify("Sync failed, data not updated"))
  }

  @Test fun onlyMessagesOverFortyEightCharactersWrap() {
    assertFalse(T.isLong("x".repeat(48)))
    assertTrue(T.isLong("x".repeat(49)))
  }

  @Test fun durationsMatchExpectedAndStayBounded() {
    assertEquals(3_000L, T.durationMs("Saved", SarimToastType.Success))
    assertEquals(4_500L, T.durationMs("Saved", SarimToastType.Error))
    assertEquals(7_000L, T.durationMs("x".repeat(500), SarimToastType.Success))
    assertTrue(T.durationMs("x".repeat(100), SarimToastType.Info) > 3_000L)
  }

  @Test fun foregroundMessagesAlwaysShowAsInAppBubbles() {
    assertTrue(T.shouldShowInApp("Transaction Saved Successfully", isForeground = true, osDelivered = true))
    assertTrue(T.shouldShowInApp("Sale deleted", isForeground = true, osDelivered = false))
    assertFalse(T.shouldShowInApp("   ", isForeground = true, osDelivered = false))
    assertFalse(T.shouldShowInApp("Transaction Saved Successfully", isForeground = false, osDelivered = true))
    assertTrue(T.shouldShowInApp("Transaction Saved Successfully", isForeground = false, osDelivered = false))
  }
}
