package com.example

import com.example.ui.components.IconRole
import com.example.ui.components.SarimIcons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Guards the icon set ported from the web app (scripts/port_web_icons.py). Pure JVM: no Skia needed. */
class SarimIconsCatalogTest {
  private val pathChars = Regex("^[MmLlHhVvCcSsQqTtAaZz0-9eE+\\-., ]+$")

  @Test fun everyWebIconIsPortedWithUniqueNames() {
    val names = SarimIcons.all.map { it.name }
    assertEquals("duplicate icon names", names.size, names.toSet().size)
    assertTrue("expected the full web set, got ${names.size}", names.size >= 100)
    listOf(
      "Overview", "Production", "Sales", "Calculator", "Factory", "Payments", "RepSales", "Approvals", "DailyLedger",
      "StockTransfer", "PaymentTransfer", "AddEntity", "RawMaterial", "FormulaStore", "Settings", "Logout",
      "ToastSuccess", "ToastWarning", "ToastError", "ToastInfo",
    ).forEach { assertTrue("missing icon $it", it in names) }
  }

  @Test fun everyShapeHasValidPathDataAndIsVisible() {
    SarimIcons.all.forEach { icon ->
      assertTrue("${icon.name}: grid", icon.grid > 0f)
      assertTrue("${icon.name}: no shapes", icon.shapes.isNotEmpty())
      icon.shapes.forEach { s ->
        assertTrue("${icon.name}: path must start with a moveto: ${s.d}", s.d.startsWith("M") || s.d.startsWith("m"))
        assertTrue("${icon.name}: unsupported characters in path: ${s.d}", pathChars.matches(s.d))
        assertTrue("${icon.name}: shape has neither fill nor stroke", s.fill != null || s.stroke != null)
        if (s.stroke != null) assertTrue("${icon.name}: stroke width", s.strokeWidth > 0f)
        assertTrue("${icon.name}: alpha range", s.alpha in 0f..1f && s.fillAlpha in 0f..1f)
      }
    }
  }

  @Test fun navigationIconsAreDuotone() {
    listOf(SarimIcons.Production, SarimIcons.Sales, SarimIcons.Payments, SarimIcons.Calculator, SarimIcons.Settings).forEach { icon ->
      val roles = icon.shapes.flatMap { listOfNotNull(it.fill, it.stroke) }.toSet()
      assertTrue("${icon.name} should use accent colour", IconRole.ACCENT in roles)
      assertTrue("${icon.name} should use gold colour", IconRole.GOLD in roles)
    }
  }
}
