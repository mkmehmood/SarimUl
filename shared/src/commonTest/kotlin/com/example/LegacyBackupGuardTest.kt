package com.example

import com.example.data.backup.LegacyBackupGuard
import com.example.platform.SarimJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LegacyBackupGuardTest {
  private fun guard(json: String) = LegacyBackupGuard.findLegacyShapes(SarimJsonObject(json))

  @Test
  fun currentSingleRecordBackupPasses() {
    val json = """{"version":2,
      "production":[{"id":"t1","isTransfer":true,"transferDirection":"pair","fromStoreKey":"a","toStoreKey":"b"}],
      "transactions":[{"id":"p1","type":"PAYMENT_OUT","isTransfer":false,"expenseId":""}],
      "expenses":[{"id":"e1"}],"returns":[{"id":"r1"}],"calculator":[{"id":"c1","returnLogId":""}]}"""
    assertTrue(guard(json).isEmpty())
  }

  @Test
  fun splitTransferBackupIsRejected() {
    val json = """{"version":2,"production":[
      {"id":"o","isTransfer":true,"transferDirection":"out","transferPairId":"x"},
      {"id":"i","isTransfer":true,"transferDirection":"in","transferPairId":"x"}]}"""
    assertEquals(1, guard(json).size)
  }

  @Test
  fun mirrorExpenseAndDuplicateReturnBackupIsRejected() {
    val json = """{"version":2,
      "transactions":[{"id":"p1","type":"PAYMENT_OUT","expenseId":"e1"}],
      "expenses":[{"id":"e1"}],
      "returns":[{"id":"r1"}],"calculator":[{"id":"c1","returnLogId":"r1"}]}"""
    assertEquals(2, guard(json).size)
  }
}
