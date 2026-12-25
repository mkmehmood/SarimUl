package com.example

import com.example.data.repository.SarimLinkEngine
import com.example.util.format.SarimFormat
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

  @Test fun editLeftAloneKeepsTheRecordDateAndTime() {
    val old = now - 5 * day
    val oldStr = SarimFormat.dateInput(old)
    for (mode in listOf("SALE", "COLLECTION", "MONEY_OUT")) {
      val r = SarimLinkEngine.recordDates(mode, false, old, now, old, oldStr, oldStr)
      assertEquals(old, r.recordEpoch)
      assertEquals(oldStr, r.dateStr)
      assertEquals(oldStr, r.supplyStr)
    }
    // A sale whose supply date differs from its record date: the picker shows the supply date, untouched keeps both.
    val supply = SarimFormat.dateInput(old - day)
    val r = SarimLinkEngine.recordDates("SALE", false, old - day, now, old, oldStr, supply)
    assertEquals(old, r.recordEpoch)
    assertEquals(oldStr, r.dateStr)
    assertEquals(supply, r.supplyStr)
  }

  @Test fun explicitlyChangingTheDateOnAnEditUpdatesIt() {
    val old = now - 5 * day
    val oldStr = SarimFormat.dateInput(old)
    // Customer sale: the supply date moves, the device record date stays.
    val sale = SarimLinkEngine.recordDates("SALE", false, yesterday, now, old, oldStr, oldStr)
    assertEquals(old, sale.recordEpoch)
    assertEquals(oldStr, sale.dateStr)
    assertEquals(SarimFormat.dateInput(yesterday), sale.supplyStr)
    // Collection / rep-tab sale: the record date moves to the picked day and keeps its time of day.
    for ((mode, rep) in listOf("COLLECTION" to false, "SALE" to true, "MONEY_OUT" to false)) {
      val r = SarimLinkEngine.recordDates(mode, rep, yesterday, now, old, oldStr, oldStr)
      assertEquals(SarimFormat.dateInput(yesterday), r.dateStr)
      assertEquals(r.dateStr, r.supplyStr)
      assertEquals(old - SarimFormat.startOfDay(old), r.recordEpoch - SarimFormat.startOfDay(r.recordEpoch))
    }
  }

  @Test fun moveToDayKeepsTheTimeOfDay() {
    val moved = SarimLinkEngine.moveToDay(now, now - 3 * day)
    assertEquals(SarimFormat.dateInput(now - 3 * day), SarimFormat.dateInput(moved))
    assertEquals(now - SarimFormat.startOfDay(now), moved - SarimFormat.startOfDay(moved))
  }
}
