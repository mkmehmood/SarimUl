package com.example

import com.example.ui.components.IosIcons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The generated iOS-style icon set must build, stay on its 24dp / 512-unit grid and have unique names. */
class IosIconsCatalogTest {

  @Test
  fun every_icon_builds_on_the_shared_grid_with_at_least_one_shape() {
    assertTrue("expected the full set, got ${IosIcons.all.size}", IosIcons.all.size >= 96)
    IosIcons.all.forEach { icon ->
      assertEquals(icon.name, 24f, icon.defaultWidth.value, 0.001f)
      assertEquals(icon.name, 24f, icon.defaultHeight.value, 0.001f)
      assertEquals(icon.name, 512f, icon.viewportWidth, 0.001f)
      assertEquals(icon.name, 512f, icon.viewportHeight, 0.001f)
      assertTrue("${icon.name} has no shapes", icon.root.size > 0)
    }
  }

  @Test
  fun names_are_unique_and_only_direction_sensitive_icons_mirror() {
    val names = IosIcons.all.map { it.name }
    assertEquals(names.size, names.toSet().size)
    val mirrored = IosIcons.all.filter { it.autoMirror }.map { it.name.removePrefix("Ios.") }.toSet()
    assertEquals(
      setOf(
        "ArrowBack", "ArrowForward", "ChevronRight", "KeyboardArrowLeft", "KeyboardArrowRight",
        "Logout", "OpenInNew", "ReceiptLong", "SubdirectoryArrowRight",
      ),
      mirrored,
    )
  }
}
