package com.example

import com.example.viewmodel.SyncReport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class SyncReportTest {
  @Test
  fun pendingUploadsAreNeverReportedAsUpToDate() {
    val report = SyncReport.of(synced = 0, left = 1, failed = 0, gated = false)
    assertFalse(report.complete)
    assertFalse("up to date" in report.body)
  }

  @Test
  fun nothingLeftIsUpToDate() {
    assertEquals("All records are up to date.", SyncReport.of(0, 0, 0, false).body)
  }
}
