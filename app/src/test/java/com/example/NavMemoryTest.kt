package com.example

import com.example.data.model.MainTab
import com.example.data.model.StandaloneScreen
import com.example.ui.navigation.NavMemory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavMemoryTest {
  private fun roundTrip(tab: MainTab, screen: StandaloneScreen?): NavMemory.Target? =
    NavMemory.encode(tab, screen)?.let { NavMemory.decode(it) }

  @Test fun remembersTabsAndDetailScreens() {
    assertEquals(NavMemory.Target.Tab(MainTab.PAYMENTS), roundTrip(MainTab.PAYMENTS, null))
    assertEquals(NavMemory.Target.Screen(StandaloneScreen.Settings), roundTrip(MainTab.OVERVIEW, StandaloneScreen.Settings))
    assertEquals(NavMemory.Target.Screen(StandaloneScreen.DailyLedger), roundTrip(MainTab.OVERVIEW, StandaloneScreen.DailyLedger))
    assertEquals(
      NavMemory.Target.Screen(StandaloneScreen.EntityDetails("ent-1")),
      roundTrip(MainTab.PAYMENTS, StandaloneScreen.EntityDetails("ent-1")),
    )
    assertEquals(
      NavMemory.Target.Screen(StandaloneScreen.CustomerDetails("cus-9")),
      roundTrip(MainTab.SALES, StandaloneScreen.CustomerDetails("cus-9")),
    )
    assertEquals(
      NavMemory.Target.Screen(StandaloneScreen.RepCustomerDetails("rep-3")),
      roundTrip(MainTab.REP_SALES, StandaloneScreen.RepCustomerDetails("rep-3")),
    )
  }

  @Test fun idsWithSpecialCharactersSurvive() {
    val name = "Zubair & Sons: 50% / \"fuel\""
    assertEquals(
      NavMemory.Target.Screen(StandaloneScreen.ExpenseDetails(name)),
      roundTrip(MainTab.PAYMENTS, StandaloneScreen.ExpenseDetails(name)),
    )
  }

  @Test fun neverRemembersFormsOrOneShotFlows() {
    assertNull(NavMemory.encode(MainTab.OVERVIEW, StandaloneScreen.CloseFinancialYear))
    assertNull(NavMemory.encode(MainTab.OVERVIEW, StandaloneScreen.BackupRestore))
    assertNull(NavMemory.encode(MainTab.SALES, StandaloneScreen.CustomerEdit("c1")))
    assertNull(NavMemory.encode(MainTab.PAYMENTS, StandaloneScreen.AddEntity(null)))
  }

  @Test fun rejectsGarbage() {
    assertNull(NavMemory.decode(""))
    assertNull(NavMemory.decode("nonsense:1"))
    assertNull(NavMemory.decode("entity:"))
    assertNull(NavMemory.decode("tab:NOT_A_TAB"))
  }

  @Test fun memoryExpires() {
    val now = 10_000_000L
    assertTrue(NavMemory.isFresh(now - 60_000L, now))
    assertTrue(NavMemory.isFresh(now - NavMemory.MAX_AGE_MS, now))
    assertFalse(NavMemory.isFresh(now - NavMemory.MAX_AGE_MS - 1, now))
    assertFalse(NavMemory.isFresh(0L, now))
    assertFalse(NavMemory.isFresh(now + 5_000L, now)) // a clock that moved backwards is not trusted
  }
}
