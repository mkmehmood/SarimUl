package com.example

import com.example.ui.components.SolarIcons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The generated Solar icon set must build, stay on its 24dp / 24-unit grid and have unique names. */
class SolarIconsCatalogTest {

  @Test
  fun every_icon_builds_on_the_shared_grid_with_at_least_one_shape() {
    assertEquals(140, SolarIcons.all.size) // 139 Material replacements + the hamburger
    SolarIcons.all.forEach { icon ->
      assertEquals(icon.name, 24f, icon.defaultWidth.value, 0.001f)
      assertEquals(icon.name, 24f, icon.defaultHeight.value, 0.001f)
      assertEquals(icon.name, 24f, icon.viewportWidth, 0.001f)
      assertEquals(icon.name, 24f, icon.viewportHeight, 0.001f)
      assertTrue("${icon.name} has no shapes", icon.root.size > 0)
    }
  }

  @Test
  fun names_are_unique_and_only_direction_sensitive_icons_mirror() {
    val names = SolarIcons.all.map { it.name }
    assertEquals(names.size, names.toSet().size)
    val mirrored = SolarIcons.all.filter { it.autoMirror }.map { it.name.removePrefix("Solar.") }.toSet()
    assertEquals(
      setOf(
        "ArrowBack", "ArrowForward", "CompareArrows", "ExitToApp", "FactCheck", "FormatListBulleted", "HelpOutline",
        "KeyboardArrowLeft", "KeyboardArrowRight", "Login", "Logout", "MenuBook", "OpenInNew",
        "ChevronRight", "ReceiptLong", "SubdirectoryArrowRight",
      ),
      mirrored,
    )
  }

  @Test
  fun hamburger_is_three_outlined_lines() {
    assertEquals(3, SolarIcons.Menu.root.size)
  }
}
