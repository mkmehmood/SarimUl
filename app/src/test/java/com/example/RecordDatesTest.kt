package com.example

import com.example.data.repository.SarimLinkEngine
import com.example.util.SarimFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordDatesTest {
  private val day = 86_400_000L
  private val now = 1_800_000_000_000L + 7 * 3_600_000L // some time during a local day
  private val yesterday = now - day

  @Test fun customerSaleIsRecordedTodayAndThePickedDateIsTheSupplyDate() {
    val r = SarimLinkEngine.recordDates("SALE", false, yesterday, now, null, null)
    assertEquals(now, r.recordEpoch)
    assertEquals(SarimFormat.dateInput(now), r.dateStr)
    assertEquals(SarimFormat.dateInput(yesterday), r.supplyStr)
  }

  @Test fun collectionIsRecordedOnThePickedDateWithNoSeparateSupplyDate() {
    val r = SarimLinkEngine.recordDates("COLLECTION", false, yesterday, now, null, null)
    assertEquals(SarimFormat.dateInput(yesterday), r.dateStr)
    assertEquals(r.dateStr, r.supplyStr)
    // keeps today's time of day so same-day entries still sort by entry time
    assertEquals(now - SarimFormat.startOfDay(now), r.recordEpoch - SarimFormat.startOfDay(r.recordEpoch))
    assertTrue(r.recordEpoch < now)
  }

  @Test fun moneyOutAndRepTabSalesFollowThePickedDateToo() {
    assertEquals(SarimFormat.dateInput(yesterday), SarimLinkEngine.recordDates("MONEY_OUT", false, yesterday, now, null, null).dateStr)
    val rep = SarimLinkEngine.recordDates("SALE", true, yesterday, now, null, null)
    assertEquals(SarimFormat.dateInput(yesterday), rep.dateStr)
    assertEquals(rep.dateStr, rep.supplyStr)
  }

  @Test fun pickingTodayRecordsExactlyNow() {
    assertEquals(now, SarimLinkEngine.recordDates("COLLECTION", false, now, now, null, null).recordEpoch)
  }

  @Test fun editingKeepsTheOriginalRecordDateAndOnlyAFreshSaleMovesItsSupplyDate() {
    val old = now - 5 * day
    val oldStr = SarimFormat.dateInput(old)
    val sale = SarimLinkEngine.recordDates("SALE", false, yesterday, now, old, oldStr)
    assertEquals(old, sale.recordEpoch)
    assertEquals(oldStr, sale.dateStr)
    assertEquals(SarimFormat.dateInput(yesterday), sale.supplyStr)
    val coll = SarimLinkEngine.recordDates("COLLECTION", false, yesterday, now, old, oldStr)
    assertEquals(old, coll.recordEpoch)
    assertEquals(oldStr, coll.supplyStr)
  }
}
