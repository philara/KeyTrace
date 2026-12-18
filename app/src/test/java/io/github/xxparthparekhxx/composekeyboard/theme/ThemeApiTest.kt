package io.github.xxparthparekhxx.composekeyboard.theme

import io.github.xxparthparekhxx.composekeyboard.data.KeyboardThemeType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeApiTest {

    @Test
    fun dynamicThemesAreHiddenBelowApi31() {
        val themes = availableThemeTypes(apiLevel = 30)

        assertTrue(themes.contains(KeyboardThemeType.MATERIAL_DARK))
        assertTrue(themes.contains(KeyboardThemeType.MATERIAL_LIGHT))
        assertFalse(themes.any { it == KeyboardThemeType.DYNAMIC_DARK })
        assertFalse(themes.any { it == KeyboardThemeType.DYNAMIC_LIGHT })
    }

    @Test
    fun dynamicThemesAreShownOnApi31AndAbove() {
        val themes = availableThemeTypes(apiLevel = 31)

        assertTrue(themes.any { it == KeyboardThemeType.DYNAMIC_DARK })
        assertTrue(themes.any { it == KeyboardThemeType.DYNAMIC_LIGHT })
        assertEquals(KeyboardThemeType.entries.size, themes.size)
    }
}
