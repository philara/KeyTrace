package io.github.xxparthparekhxx.composekeyboard.ui.keyboard

import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import io.github.xxparthparekhxx.composekeyboard.R
import io.github.xxparthparekhxx.composekeyboard.data.CustomThemeColors
import io.github.xxparthparekhxx.composekeyboard.data.KeyboardThemeType
import io.github.xxparthparekhxx.composekeyboard.theme.ComposeKeyboardTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class ThemePickerTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun doneButton_hasAFullHeightTouchTarget() {
        // U12: Done was a ~32 dp pill. Like Quick Settings' Done it now asks for
        // 48 dp; the 44 dp header caps its height, and Compose's touch-target
        // expansion covers the rest.
        composeRule.setContent {
            ComposeKeyboardTheme {
                ThemePicker(
                    currentTheme = KeyboardThemeType.MATERIAL_DARK,
                    customColors = CustomThemeColors(),
                    hapticEnabled = false,
                    onThemeSelected = {},
                    onClose = {}
                )
            }
        }
        val done = RuntimeEnvironment.getApplication().getString(R.string.action_done)
        // A merged node's semantic bounds sit inside its padding, so measure the
        // clickable box's own layout.
        val box = composeRule.onNode(hasText(done) and hasClickAction()).fetchSemanticsNode().layoutInfo
        val (width, height) = with(composeRule.density) { box.width.toDp() to box.height.toDp() }
        assertTrue("Done is $width wide", width >= 48.dp)
        assertTrue("Done is $height tall", height >= 43.5.dp)
    }
}
