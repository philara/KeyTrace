package io.github.xxparthparekhxx.composekeyboard.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import io.github.xxparthparekhxx.composekeyboard.data.CustomThemeColors
import io.github.xxparthparekhxx.composekeyboard.data.KeyboardThemeType
import io.github.xxparthparekhxx.composekeyboard.theme.buildKeyboardColors
import io.github.xxparthparekhxx.composekeyboard.theme.contrastRatio
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The custom-theme editor's unsaved-changes check and contrast warning. */
class CustomThemeEditorLogicTest {

    /** A colour as the picker hands it back: `toArgb().toLong()` sign-extends. */
    private fun picked(argb: Long): Long = Color(argb).toArgb().toLong()

    @Test
    fun repickingTheSavedColour_isNotAnUnsavedEdit() {
        // U6: the defaults are positive longs (0xFF181824 = 4,279,769,124),
        // a picked colour is the same ARGB sign-extended (-15,198,172).
        val saved = CustomThemeColors()
        val edited = saved.copy(background = picked(saved.background))
        assertTrue(edited.background != saved.background)
        assertFalse(hasUnsavedEdits(edited, saved))
    }

    @Test
    fun aSavedSignExtendedColour_matchesThePositiveForm() {
        // Older saves hold the sign-extended form; both forms must compare equal.
        val saved = CustomThemeColors(keyBackground = picked(0xFF242436))
        assertFalse(hasUnsavedEdits(CustomThemeColors(), saved))
    }

    @Test
    fun aDifferentColour_isAnUnsavedEdit() {
        val saved = CustomThemeColors()
        assertTrue(hasUnsavedEdits(saved.copy(accentKeyBackground = picked(0xFF000000)), saved))
    }

    @Test
    fun defaultPalette_showsNoWarning() {
        assertFalse(showsContrastWarning(buildKeyboardColors(KeyboardThemeType.CUSTOM, CustomThemeColors())))
    }

    @Test
    fun midGreyBoard_headerFallsBackToPureBlack_withoutAWarning() {
        // U3 used this board to show the warning: neither white nor near-black
        // header icons reach 4.5:1 on it. Since R2R-1 readableOn falls back to
        // pure black (5.3:1), and pure black or white always reaches 4.5:1, so
        // the derived header and Space colours never trigger the warning.
        val colors = buildKeyboardColors(
            KeyboardThemeType.CUSTOM,
            CustomThemeColors(
                background = 0xFF808080,
                keyBackground = 0xFF000000,
                keyTextColor = 0xFFFFFFFF,
                accentKeyBackground = 0xFF000000,
                accentKeyTextColor = 0xFFFFFFFF,
                actionKeyBackground = 0xFF000000,
                actionKeyTextColor = 0xFFFFFFFF
            )
        )
        assertTrue(contrastRatio(colors.headerIconColor, colors.headerBackground) >= 4.5f)
        assertFalse(showsContrastWarning(colors))
    }

    @Test
    fun midGreyKeys_spaceLabelFallsBackToPureBlack_withoutAWarning() {
        val colors = buildKeyboardColors(
            KeyboardThemeType.CUSTOM,
            CustomThemeColors(
                background = 0xFF000000,
                keyBackground = 0xFF808080,
                keyTextColor = 0xFF000000,
                accentKeyBackground = 0xFF000000,
                accentKeyTextColor = 0xFFFFFFFF,
                actionKeyBackground = 0xFF000000,
                actionKeyTextColor = 0xFFFFFFFF
            )
        )
        assertTrue(contrastRatio(colors.spaceBarText, colors.keyBackground) >= 4.5f)
        assertFalse(showsContrastWarning(colors))
    }
}
