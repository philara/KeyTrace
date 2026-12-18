package io.github.xxparthparekhxx.composekeyboard.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import io.github.xxparthparekhxx.composekeyboard.data.CustomThemeColors
import io.github.xxparthparekhxx.composekeyboard.data.KeyboardThemeType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardColorsTest {

    private fun colors(background: Color, keyBackground: Color, action: Color) = KeyboardColors(
        background = background,
        keyBackground = keyBackground,
        keyTextColor = Color.White,
        accentKeyBackground = keyBackground,
        accentKeyTextColor = Color.White,
        actionKeyBackground = action,
        actionKeyTextColor = Color.White,
        headerBackground = background,
        headerIconColor = Color.White,
        keyShadow = Color.Black,
        popupBackground = keyBackground,
        popupTextColor = Color.White,
        spaceBarText = Color.White
    )

    @Test
    fun darkSlateIndicator_standsOutFromBoardAndKeys() {
        // Dark Slate: the action colour is 1.3:1 against the board.
        val slate = colors(DarkBg, DarkKeyBg, DarkActionKeyBg)
        assertTrue(contrastRatio(slate.indicator, slate.background) >= MIN_INDICATOR_CONTRAST)
        assertTrue(contrastRatio(slate.indicator, slate.keyBackground) >= MIN_INDICATOR_CONTRAST)
    }

    @Test
    fun lightThemeIndicator_darkensInsteadOfLightening() {
        val light = colors(Color(0xFFF1F3F4), Color.White, Color(0xFFE8EAED))
        assertTrue(contrastRatio(light.indicator, light.background) >= MIN_INDICATOR_CONTRAST)
        assertTrue(light.indicator.red < light.actionKeyBackground.red)
    }

    @Test
    fun actionColourThatAlreadyContrasts_isKept() {
        val vivid = colors(Color.Black, Color(0xFF111111), Color(0xFFFFD54F))
        assertTrue(vivid.indicator == vivid.actionKeyBackground)
    }

    @Test
    fun customTheme_headerIconsAndSpaceLabelReadOnTheirOwnSurfaces() {
        // U3: white board, white keys and a dark accent. The accent text is
        // derived as white for the dark accent, which used to colour the header
        // icons (on the white board) and the Space label (on the white keys).
        val custom = buildKeyboardColors(
            KeyboardThemeType.CUSTOM,
            CustomThemeColors(
                background = 0xFFFFFFFF,
                keyBackground = 0xFFFFFFFF,
                keyTextColor = 0xFF000000,
                accentKeyBackground = 0xFF3B3B3B,
                accentKeyTextColor = 0xFFFFFFFF,
                actionKeyBackground = 0xFF6366F1,
                actionKeyTextColor = 0xFFFFFFFF
            )
        )
        assertTrue(contrastRatio(custom.headerIconColor, custom.background) >= 3f)
        assertTrue(custom.spaceBarText.alpha == 1f)
        assertTrue(contrastRatio(custom.spaceBarText, custom.keyBackground) >= 4.5f)
    }

    @Test
    fun customTheme_keepsTheAccentTextWhereItIsAlreadyReadable() {
        // The default custom palette: its accent text reads on both the board
        // and the keys, so the header and Space label keep it.
        val defaults = CustomThemeColors()
        val custom = buildKeyboardColors(KeyboardThemeType.CUSTOM, defaults)
        assertEquals(Color(defaults.accentKeyTextColor), custom.headerIconColor)
        assertEquals(Color(defaults.accentKeyTextColor), custom.spaceBarText)
    }

    @Test
    fun customTheme_secondaryTextReadsOnTheBoardAndOnTheKeys() {
        // R2R-1: U3's palette. The accent text is white (derived for the dark
        // accent key), but the clipboard, emoji and quick-settings panels draw
        // it on the white board and on the white keys.
        val custom = buildKeyboardColors(
            KeyboardThemeType.CUSTOM,
            CustomThemeColors(
                background = 0xFFFFFFFF,
                keyBackground = 0xFFFFFFFF,
                keyTextColor = 0xFF000000,
                accentKeyBackground = 0xFF3B3B3B,
                accentKeyTextColor = 0xFFFFFFFF,
                actionKeyBackground = 0xFF6366F1,
                actionKeyTextColor = 0xFFFFFFFF
            )
        )
        assertTrue(contrastRatio(custom.secondaryOnBoard, custom.background) >= MIN_INDICATOR_CONTRAST)
        assertTrue(contrastRatio(custom.secondaryOnBoard, custom.headerBackground) >= MIN_INDICATOR_CONTRAST)
        assertTrue(contrastRatio(custom.secondaryOnKey, custom.keyBackground) >= MIN_INDICATOR_CONTRAST)
    }

    @Test
    fun customTheme_darkBoardWithLightAccent_secondaryTextReads() {
        // The mirror case: a dark board and keys with a light accent key, whose
        // derived accent text is near-black.
        val custom = buildKeyboardColors(
            KeyboardThemeType.CUSTOM,
            CustomThemeColors(
                background = 0xFF101010,
                keyBackground = 0xFF202020,
                keyTextColor = 0xFFFFFFFF,
                accentKeyBackground = 0xFFE0E0E0,
                accentKeyTextColor = 0xFF1A1A1A,
                actionKeyBackground = 0xFF6366F1,
                actionKeyTextColor = 0xFFFFFFFF
            )
        )
        assertTrue(contrastRatio(custom.secondaryOnBoard, custom.background) >= MIN_INDICATOR_CONTRAST)
        assertTrue(contrastRatio(custom.secondaryOnKey, custom.keyBackground) >= MIN_INDICATOR_CONTRAST)
    }

    @Test
    fun presets_keepTheirAccentTextWhereItIsAlreadyReadable() {
        for (theme in KeyboardThemeType.entries) {
            val colors = buildKeyboardColors(theme)
            if (contrastRatio(colors.accentKeyTextColor, colors.background) >= MIN_INDICATOR_CONTRAST) {
                assertEquals("$theme board", colors.accentKeyTextColor, colors.secondaryOnBoard)
            }
            if (contrastRatio(colors.accentKeyTextColor, colors.keyBackground) >= MIN_INDICATOR_CONTRAST) {
                assertEquals("$theme keys", colors.accentKeyTextColor, colors.secondaryOnKey)
            }
        }
        // Two presets spelled out, so a silent re-derivation can't pass by
        // also changing the accent text.
        val dark = buildKeyboardColors(KeyboardThemeType.MATERIAL_DARK)
        assertEquals(DarkAccentKeyText, dark.secondaryOnBoard)
        assertEquals(DarkAccentKeyText, dark.secondaryOnKey)
        val nord = buildKeyboardColors(KeyboardThemeType.NORD)
        assertEquals(NordAccentKeyText, nord.secondaryOnBoard)
        assertEquals(NordAccentKeyText, nord.secondaryOnKey)
    }

    @Test
    fun readableOn_midGrey_fallsBackToPureBlackWhenNearBlackIsTooFaint() {
        // On #7A7A7A neither white (4.3:1) nor #1A1A1A (4.0:1) reaches 4.5:1,
        // but pure black (4.9:1) does.
        val grey = Color(0xFF7A7A7A)
        val picked = readableOn(Color(0xFF808080), grey)
        assertEquals(Color.Black, picked)
        assertTrue(contrastRatio(picked, grey) >= MIN_INDICATOR_CONTRAST)
    }

    @Test
    fun fadedTextOn_midGreyBoardAndKeys_raisesTheAlphaUntilTheTextReads() {
        // R3R-4: on #7A7A7A the secondary roles are pure black (4.9:1 opaque),
        // but black at 60 % blends to #313131, about 3:1.
        val grey = buildKeyboardColors(
            KeyboardThemeType.CUSTOM,
            CustomThemeColors(background = 0xFF7A7A7A, keyBackground = 0xFF7A7A7A, accentKeyTextColor = 0xFFFFFFFF)
        )
        val faded = listOf(
            Triple("board 60 %", grey.secondaryOnBoard, 0.6f) to grey.background,
            Triple("keys 60 %", grey.secondaryOnKey, 0.6f) to grey.keyBackground,
            Triple("board 75 %", grey.secondaryOnBoard, 0.75f) to grey.background
        )
        for ((role, surface) in faded) {
            val (label, color, alpha) = role
            val drawn = fadedTextOn(color, surface, alpha)
            val ratio = contrastRatio(drawn.compositeOver(surface), surface)
            assertTrue("$label: $ratio:1", ratio >= MIN_INDICATOR_CONTRAST)
            assertTrue("$label keeps its hue", drawn.copy(alpha = 1f) == color)
            assertTrue("$label only gets more opaque", drawn.alpha >= alpha)
        }
    }

    @Test
    fun fadedTextOn_presetThatAlreadyReads_keepsTheRequestedAlpha() {
        val dark = buildKeyboardColors(KeyboardThemeType.MATERIAL_DARK)
        assertEquals(
            dark.secondaryOnBoard.copy(alpha = 0.6f),
            fadedTextOn(dark.secondaryOnBoard, dark.background, 0.6f)
        )
        assertEquals(
            dark.secondaryOnBoard.copy(alpha = 0.75f),
            fadedTextOn(dark.secondaryOnBoard, dark.background, 0.75f)
        )
    }

    @Test
    fun fadedTextOn_colourThatNeverReads_isDrawnOpaque() {
        val grey = Color(0xFF7A7A7A)
        assertEquals(Color.White, fadedTextOn(Color.White, grey, 0.6f))
    }
}
