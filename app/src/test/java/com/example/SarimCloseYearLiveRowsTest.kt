package com.example

import com.example.viewmodel.CloseYearLiveRow
import com.example.viewmodel.CloseYearUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** Web `liveUpdate` parity: finished collections show up one by one while the close runs. */
class SarimCloseYearLiveRowsTest {
  @Test fun finishedCollectionsAreAddedOneByOne() {
    var s = CloseYearUiState(running = true)
    s = s.copy(liveRows = s.liveRows + ("sales" to CloseYearLiveRow(merged = 3, removed = 40)))
    s = s.copy(liveRows = s.liveRows + ("production" to CloseYearLiveRow(merged = 2, removed = 12)))
    assertEquals(listOf("sales", "production"), s.liveRows.keys.toList())
    assertEquals(3, s.liveRows.getValue("sales").merged)
  }

  @Test fun aNewRowIsAStateChangeSoTheScreenRedraws() {
    val a = CloseYearUiState(running = true)
    val b = a.copy(liveRows = mapOf("sales" to CloseYearLiveRow(1, 5)))
    assertNotEquals(a, b)
    assertNotEquals(a.hashCode(), b.hashCode())
    assertEquals(b, b.copy())
  }
}
