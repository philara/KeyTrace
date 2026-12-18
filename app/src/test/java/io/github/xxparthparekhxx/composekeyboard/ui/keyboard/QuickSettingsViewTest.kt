package io.github.xxparthparekhxx.composekeyboard.ui.keyboard

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import io.github.xxparthparekhxx.composekeyboard.data.KeyboardSettings
import io.github.xxparthparekhxx.composekeyboard.data.KeyboardThemeType
import io.github.xxparthparekhxx.composekeyboard.theme.ComposeKeyboardTheme
import io.github.xxparthparekhxx.composekeyboard.theme.buildKeyboardColors
import io.github.xxparthparekhxx.composekeyboard.theme.contrastRatio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class QuickSettingsViewTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun toggleRows_entireRowIncludingPaddingIsTappable() {
        var toggledTo: Boolean? = null
        composeRule.setContent {
            ComposeKeyboardTheme {
                QuickSettingsView(
                    settings = KeyboardSettings(swipeTypingEnabled = false),
                    hapticEnabled = false,
                    onHapticToggled = {},
                    onSoundToggled = {},
                    onNumberRowToggled = {},
                    onAutoCapsToggled = {},
                    onSwipeTypingToggled = { toggledTo = it },
                    onHeightMultiplierChanged = {},
                    onOpenFullSettings = {},
                    onClose = {}
                )
            }
        }

        // 14 dp from screen left sits inside the row's 12 dp left padding (Column
        // has 10 dp horizontal padding). Before U12 that padding was outside
        // .toggleable(...), so tapping there did not toggle the row.
        val row = composeRule.onNode(isToggleable() and hasText("Glide Typing"))
        val bounds = row.fetchSemanticsNode().boundsInRoot
        val paddingX = with(composeRule.density) { 14.dp.toPx() }
        composeRule.onRoot().performTouchInput { click(Offset(paddingX, bounds.center.y)) }
        composeRule.waitForIdle()

        assertEquals(true, toggledTo)
        row.assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun sizePresetChips_exposeSelectableRadioButtonSemantics() {
        composeRule.setContent {
            ComposeKeyboardTheme {
                QuickSettingsView(
                    settings = KeyboardSettings(heightMultiplier = 1.0f),
                    hapticEnabled = false,
                    onHapticToggled = {},
                    onSoundToggled = {},
                    onNumberRowToggled = {},
                    onAutoCapsToggled = {},
                    onSwipeTypingToggled = {},
                    onHeightMultiplierChanged = {},
                    onOpenFullSettings = {},
                    onClose = {}
                )
            }
        }

        val radioRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        composeRule.onAllNodes(radioRole and hasText("100%")).onFirst().assertIsSelected()
        composeRule.onNode(radioRole and hasText("75%")).assertIsNotSelected()
    }

    @Test
    @Config(qualifiers = "ar")
    fun presetChips_formatPercentWithLocaleDigits() {
        composeRule.setContent {
            ComposeKeyboardTheme {
                QuickSettingsView(
                    settings = KeyboardSettings(heightMultiplier = 1.0f),
                    hapticEnabled = false,
                    onHapticToggled = {},
                    onSoundToggled = {},
                    onNumberRowToggled = {},
                    onAutoCapsToggled = {},
                    onSwipeTypingToggled = {},
                    onHeightMultiplierChanged = {},
                    onOpenFullSettings = {},
                    onClose = {}
                )
            }
        }

        // Arabic locale formats %1$d%% using Arabic-Indic digits (٧٥%).
        composeRule.onNode(hasText("٧٥%")).assertExists()
    }

    @Test
    fun switchPalette_checkedTrackDiffersFromUncheckedAndMeetsContrastInEveryPreset() {
        val presets = listOf(
            KeyboardThemeType.MATERIAL_DARK,
            KeyboardThemeType.MATERIAL_LIGHT,
            KeyboardThemeType.AMOLED,
            KeyboardThemeType.NORD,
            KeyboardThemeType.SUNSET,
            KeyboardThemeType.CYBERPUNK
        )
        for (theme in presets) {
            val colors = buildKeyboardColors(theme)
            val palette = quickSettingsSwitchPalette(colors)
            assertNotEquals(
                "$theme: checked and unchecked switch tracks must differ",
                palette.uncheckedTrack,
                palette.checkedTrack
            )
            assertTrue(
                "$theme: checked track contrast against row must be >= 4.5:1",
                contrastRatio(palette.checkedTrack, colors.keyBackground) >= 4.5f
            )
            assertTrue(
                "$theme: checked thumb contrast against track must be >= 4.5:1",
                contrastRatio(palette.checkedThumb, palette.checkedTrack) >= 4.5f
            )
        }
    }
}
