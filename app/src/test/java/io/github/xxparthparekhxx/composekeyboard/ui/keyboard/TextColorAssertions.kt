package io.github.xxparthparekhxx.composekeyboard.ui.keyboard

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.text.TextLayoutResult
import io.github.xxparthparekhxx.composekeyboard.data.CustomThemeColors
import io.github.xxparthparekhxx.composekeyboard.theme.MIN_INDICATOR_CONTRAST
import io.github.xxparthparekhxx.composekeyboard.theme.contrastRatio
import org.junit.Assert.assertTrue

/**
 * R3R-4's palette: a #7A7A7A board and keys. Its secondary roles are pure
 * black, which reaches 4.5:1 only when opaque.
 */
val MID_GREY_THEME = CustomThemeColors(
    background = 0xFF7A7A7A,
    keyBackground = 0xFF7A7A7A,
    keyTextColor = 0xFF000000,
    accentKeyBackground = 0xFF7A7A7A,
    accentKeyTextColor = 0xFFFFFFFF,
    actionKeyBackground = 0xFF6366F1,
    actionKeyTextColor = 0xFFFFFFFF
)

/**
 * The colour a Text node was laid out with, alpha included. Query the node
 * with `useUnmergedTree = true`: a clickable row merges its texts, and the
 * merged node reports the first one's layout.
 */
fun SemanticsNodeInteraction.textColor(): Color {
    val layouts = mutableListOf<TextLayoutResult>()
    fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
    return layouts.single().layoutInput.style.color
}

/** Asserts that [color], drawn over the opaque [surface], reaches text-level contrast. */
fun assertReadsOn(label: String, color: Color, surface: Color) {
    val ratio = contrastRatio(color.compositeOver(surface), surface)
    assertTrue("$label: $ratio:1 (alpha ${color.alpha})", ratio >= MIN_INDICATOR_CONTRAST)
}
