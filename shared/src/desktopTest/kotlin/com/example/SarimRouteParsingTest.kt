package com.example

import com.example.data.model.MainTab
import com.example.ui.navigation.SarimRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SarimRouteParsingTest {
  @Test
  fun createRouteAndExtractQueryArgsRoundTrip() {
    val entityRoute = SarimRoute.AddEntity.createRoute("cash bank/1")
    assertEquals("add_entity?entityId=cash%20bank%2F1", entityRoute)
    assertTrue(SarimRoute.fromRoute(entityRoute) is SarimRoute.AddEntity)
    assertEquals("cash bank/1", SarimRoute.extractArg(entityRoute, SarimRoute.AddEntity.ARG))

    val plainAdd = SarimRoute.AddEntity.createRoute(null)
    assertEquals("add_entity", plainAdd)
    assertTrue(SarimRoute.fromRoute(plainAdd) is SarimRoute.AddEntity)
    assertNull(SarimRoute.extractArg(plainAdd, SarimRoute.AddEntity.ARG))
  }

  @Test
  fun createRouteAndExtractPathArgsRoundTrip() {
    val detailsRoute = SarimRoute.CustomerDetails.createRoute("cust +42")
    assertEquals("customer_details/cust%20%2B42", detailsRoute)
    assertTrue(SarimRoute.fromRoute(detailsRoute) is SarimRoute.CustomerDetails)
    assertEquals("cust +42", SarimRoute.extractArg(detailsRoute))

    val patternPlaceholder = SarimRoute.CustomerDetails.ROUTE
    assertNull(SarimRoute.extractArg(patternPlaceholder))
  }

  @Test
  fun headerAndPrimaryRouteClassificationMatchesContract() {
    assertTrue(SarimRoute.isTopBarPrimaryRoute(SarimRoute.routeForTab(MainTab.OVERVIEW)))
    assertTrue(SarimRoute.isTopBarPrimaryRoute(SarimRoute.routeForTab(MainTab.REP_SALES)))
    assertTrue(SarimRoute.isTopBarPrimaryRoute(SarimRoute.Ledger.route))
    assertFalse(SarimRoute.isTopBarPrimaryRoute(SarimRoute.Settings.route))

    assertTrue(SarimRoute.hidesHeaderTitle("customer_details/123"))
    assertTrue(SarimRoute.hidesHeaderTitle("add_entity"))
    assertFalse(SarimRoute.hidesHeaderTitle(SarimRoute.Settings.route))

    assertEquals("DAILY LEDGER", SarimRoute.titleForRoute(SarimRoute.Ledger.route))
    assertEquals("PURCHASE ENTRY", SarimRoute.titleForRoute("add_raw_material?materialId=rm1"))
    assertEquals("DISTRIBUTION ENTRY", SarimRoute.titleForRoute("distribute_raw_material?materialId=rm1"))
    val distRoute = SarimRoute.DistributeRawMaterial.createRoute("rm 1")
    assertEquals("distribute_raw_material?materialId=rm%201", distRoute)
    assertTrue(SarimRoute.fromRoute(distRoute) is SarimRoute.DistributeRawMaterial)
    assertTrue(SarimRoute.fromRoute("add_raw_material") is SarimRoute.AddRawMaterial)
    assertEquals("distribute_raw_material", SarimRoute.routeForStandalone(com.example.data.model.StandaloneScreen.DistributeRawMaterial()))
    assertEquals("CLOSE FINANCIAL YEAR", SarimRoute.titleForRoute(SarimRoute.CloseFinancialYear.route))
    assertEquals("CLOSE FINANCIAL YEAR", SarimRoute.titleForRoute(null, isCloseFinYear = true))
  }
}
