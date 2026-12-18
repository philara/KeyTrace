package io.github.xxparthparekhxx.composekeyboard.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import io.github.xxparthparekhxx.composekeyboard.data.KeyboardThemeType
import org.junit.Assert.assertTrue
import org.junit.Test

/** WCAG contrast of the shipped preset themes, measured on the colours users actually see. */
class PresetContrastTest {

    private val presets = listOf(
        KeyboardThemeType.MATERIAL_DARK,
        KeyboardThemeType.MATERIAL_LIGHT,
        KeyboardThemeType.AMOLED,
        KeyboardThemeType.NORD,
        KeyboardThemeType.SUNSET,
        KeyboardThemeType.CYBERPUNK
    )

    /** A translucent text colour composited over its background, as drawn on screen. */
    private fun blended(foreground: Color, background: Color): Color {
        val a = foreground.alpha
        return Color(
            foreground.red * a + background.red * (1 - a),
            foreground.green * a + background.green * (1 - a),
            foreground.blue * a + background.blue * (1 - a),
            1f
        )
    }

    private fun check(theme: KeyboardThemeType, label: String, actual: Float, minimum: Float) {
        assertTrue("$theme: $label contrast $actual:1 is below $minimum:1", actual >= minimum)
    }

    private fun checkAll(theme: KeyboardThemeType, colors: KeyboardColors) {
        // Key letter text on key background.
        check(theme, "key text on key background",
            contrastRatio(colors.keyTextColor, colors.keyBackground), 4.5f)

        // Accent key text (shift, backspace, ?123) on accent background.
        check(theme, "accent text on accent background",
            contrastRatio(colors.accentKeyTextColor, colors.accentKeyBackground), 4.5f)

        // Action text/icon (Enter) on action background.
        check(theme, "action text on action background",
            contrastRatio(colors.actionKeyTextColor, colors.actionKeyBackground), 3.0f)

        // Space-bar label on key background (spaceBarText is translucent).
        check(theme, "space-bar label on key background",
            contrastRatio(blended(colors.spaceBarText, colors.keyBackground), colors.keyBackground), 4.5f)

        // Indicator (selection markers, carets) on the board background.
        check(theme, "indicator on background",
            contrastRatio(colors.indicator, colors.background), 4.5f)
    }

    @Test
    fun everyPresetMeetsContrastMinimums() {
        for (theme in presets) {
            checkAll(theme, buildKeyboardColors(theme))
        }
    }

    /**
     * The Material You themes take their colours from the wallpaper, so they are
     * checked against the Material 3 baseline tones, the scheme the system
     * derives its dynamic palettes from (U9).
     */
    @Test
    fun dynamicThemesMeetContrastMinimumsOnTheBaselineScheme() {
        checkAll(KeyboardThemeType.DYNAMIC_DARK, dynamicKeyboardColors(darkColorScheme(), isDark = true))
        checkAll(KeyboardThemeType.DYNAMIC_LIGHT, dynamicKeyboardColors(lightColorScheme(), isDark = false))
    }
}
