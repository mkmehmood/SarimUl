package com.example

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.example.data.model.AppThemeMode
import com.example.ui.components.SarimAtelierEquationStrip
import com.example.ui.components.SarimAtelierHeroSurface
import com.example.ui.components.SarimAtelierStatusPill
import com.example.ui.components.SarimPrimaryButton
import com.example.ui.components.SarimSectionHeader
import com.example.ui.components.SarimStatTile
import com.example.ui.components.SarimTonalIconButton
import com.example.ui.components.SolarIcons
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.SarimTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ZakatAtelierUiTest {

  @get:Rule
  val composeRule = createComposeRule()

  @Test
  fun atelierPrimitivesRenderInDarkThemeAndMeetTouchTargets() {
    var primaryClicked = false
    var iconClicked = false

    composeRule.setContent {
      SarimTheme(themeMode = AppThemeMode.DARK) {
        val palette = LocalSarimPalette.current
        Column(
          modifier = Modifier
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          SarimSectionHeader(
            title = "Overview",
            icon = SolarIcons.Analytics,
            accent = palette.green,
            shimmer = true,
            badge = "LIVE",
          )
          SarimAtelierHeroSurface(accent = palette.green) {
            SarimAtelierStatusPill(
              text = "All Clear",
              color = palette.green,
            )
            Text("Net Balance")
            SarimAtelierEquationStrip(
              items = listOf(
                Triple("Cash In", "12,500", palette.green),
                Triple("Cash Out", "4,200", palette.red),
                Triple("Net", "8,300", palette.cyan),
              ),
            )
          }
          SarimStatTile(
            label = "Net Sales",
            value = "250,000",
            accentColor = palette.green,
          )
          SarimTonalIconButton(
            icon = SolarIcons.Refresh,
            contentDescription = "Refresh summary",
            accent = palette.cyan,
            onClick = { iconClicked = true },
            testTag = "atelier_icon_btn",
          )
          SarimPrimaryButton(
            text = "Save Entry",
            onClick = { primaryClicked = true },
            testTag = "atelier_primary_btn",
          )
        }
      }
    }

    composeRule.onNodeWithText("Overview").assertIsDisplayed()
    composeRule.onNodeWithText("ALL CLEAR").assertIsDisplayed()
    composeRule.onNodeWithText("CASH IN").assertIsDisplayed()
    composeRule.onNodeWithText("12,500").assertIsDisplayed()
    composeRule.onNodeWithText("NET SALES").performScrollTo().assertIsDisplayed()
    composeRule.onNodeWithContentDescription("Refresh summary").performScrollTo().assertIsDisplayed()

    composeRule.onNodeWithTag("atelier_icon_btn")
      .performScrollTo()
      .assertWidthIsAtLeast(48.dp)
      .assertHeightIsAtLeast(48.dp)
      .performClick()
    composeRule.onNodeWithTag("atelier_primary_btn")
      .performScrollTo()
      .assertHeightIsAtLeast(48.dp)
      .performClick()

    assertTrue(iconClicked)
    assertTrue(primaryClicked)
  }

  @Test
  fun atelierPrimitivesRenderInLightTheme() {
    composeRule.setContent {
      SarimTheme(themeMode = AppThemeMode.LIGHT) {
        val palette = LocalSarimPalette.current
        SarimAtelierHeroSurface(accent = palette.amber) {
          SarimAtelierStatusPill(text = "Below Threshold", color = palette.amber)
          SarimStatTile(label = "Obligation", value = "0", accentColor = palette.amber)
        }
      }
    }

    composeRule.onNodeWithText("BELOW THRESHOLD").assertIsDisplayed()
    composeRule.onNodeWithText("OBLIGATION").assertIsDisplayed()
  }
}
