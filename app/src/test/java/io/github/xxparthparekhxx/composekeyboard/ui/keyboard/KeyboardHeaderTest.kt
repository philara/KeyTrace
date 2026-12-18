package io.github.xxparthparekhxx.composekeyboard.ui.keyboard

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import io.github.xxparthparekhxx.composekeyboard.data.KeyboardMode
import io.github.xxparthparekhxx.composekeyboard.theme.ComposeKeyboardTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class KeyboardHeaderTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun headerButtons_meetMinimumTouchTargetSize() {
        composeRule.setContent {
            ComposeKeyboardTheme {
                KeyboardHeader(
                    currentMode = KeyboardMode.LOWERCASE,
                    onEmojiClick = {},
                    onClipboardClick = {},
                    onThemeClick = {},
                    onSettingsClick = {}
                )
            }
        }

        val labels = listOf(
            "Number Pad",
            "Emoji",
            "Voice typing",
            "Clipboard History",
            "Choose Theme",
            "Settings"
        )
        for (label in labels) {
            val node = composeRule.onNodeWithContentDescription(label)
            node.assertWidthIsAtLeast(48.dp)
            node.assertHeightIsAtLeast(48.dp)
        }
    }

    @Test
    fun headerButtons_tapAtOuterMarginInvokesClick() {
        var emojiClicks = 0
        composeRule.setContent {
            ComposeKeyboardTheme {
                KeyboardHeader(
                    currentMode = KeyboardMode.LOWERCASE,
                    onEmojiClick = { emojiClicks++ },
                    onClipboardClick = {},
                    onThemeClick = {},
                    onSettingsClick = {}
                )
            }
        }

        // Outer top-left corner of the 48 dp touch target (outside the 38 dp visual icon).
        composeRule.onNodeWithContentDescription("Emoji").performTouchInput {
            click(Offset(2f, centerY))
        }
        composeRule.waitForIdle()

        assertEquals(1, emojiClicks)
    }
}
