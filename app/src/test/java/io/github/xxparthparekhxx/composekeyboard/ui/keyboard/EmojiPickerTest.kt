package io.github.xxparthparekhxx.composekeyboard.ui.keyboard

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.down
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.up
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import io.github.xxparthparekhxx.composekeyboard.data.RecentEmojiManager
import io.github.xxparthparekhxx.composekeyboard.R
import io.github.xxparthparekhxx.composekeyboard.data.KeyboardThemeType
import io.github.xxparthparekhxx.composekeyboard.theme.ComposeKeyboardTheme
import io.github.xxparthparekhxx.composekeyboard.theme.buildKeyboardColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class EmojiPickerTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun backspace_repeatsDeleteWhileHeld() {
        var deleteCount = 0
        composeRule.setContent {
            ComposeKeyboardTheme {
                EmojiPicker(
                    hapticEnabled = false,
                    onEmojiSelected = {},
                    onDelete = { deleteCount++ },
                    onSwitchToKeyboard = {}
                )
            }
        }
        composeRule.mainClock.autoAdvance = false

        composeRule.onNodeWithContentDescription("Delete").performTouchInput { down(center) }
        composeRule.mainClock.advanceTimeBy(650)
        composeRule.onNodeWithContentDescription("Delete").performTouchInput { up() }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        assertTrue("Expected holding Delete to repeat, got $deleteCount", deleteCount >= 3)
    }

    @Test
    fun backspace_exposesButtonRoleAndClickSemantics() {
        var deleteCount = 0
        composeRule.setContent {
            ComposeKeyboardTheme {
                EmojiPicker(
                    hapticEnabled = false,
                    onEmojiSelected = {},
                    onDelete = { deleteCount++ },
                    onSwitchToKeyboard = {}
                )
            }
        }

        val node = composeRule.onNodeWithContentDescription("Delete")
        node.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        node.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(1, deleteCount)
    }

    @Test
    fun searchRecentsStrip_staysPinnedWhileSearchIsOpen() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val recentManager = RecentEmojiManager.getInstance(context)
        recentManager.recordEmoji("🙌")
        recentManager.recordEmoji("💯")

        val isSearching = mutableStateOf(true)
        composeRule.setContent {
            ComposeKeyboardTheme {
                EmojiPicker(
                    hapticEnabled = false,
                    isSearching = isSearching.value,
                    searchQuery = "",
                    onSearchingChange = { isSearching.value = it },
                    onEmojiSelected = {},
                    onDelete = {},
                    onSwitchToKeyboard = {}
                )
            }
        }
        composeRule.waitForIdle()

        val initialHundredX = composeRule.onNodeWithText("💯").fetchSemanticsNode().positionInRoot.x
        val initialHandsX = composeRule.onNodeWithText("🙌").fetchSemanticsNode().positionInRoot.x
        assertTrue(initialHundredX < initialHandsX)

        composeRule.onNodeWithText("🙌").performClick()
        composeRule.waitForIdle()

        assertEquals("🙌", recentManager.recentEmojis.value.first())
        val afterTapHundredX = composeRule.onNodeWithText("💯").fetchSemanticsNode().positionInRoot.x
        val afterTapHandsX = composeRule.onNodeWithText("🙌").fetchSemanticsNode().positionInRoot.x
        assertTrue(
            "Search recents strip reordered while open ($afterTapHundredX vs $afterTapHandsX)",
            afterTapHundredX < afterTapHandsX
        )

        isSearching.value = false
        composeRule.waitForIdle()
        isSearching.value = true
        composeRule.waitForIdle()

        val reopenedHundredX = composeRule.onNodeWithText("💯").fetchSemanticsNode().positionInRoot.x
        val reopenedHandsX = composeRule.onNodeWithText("🙌").fetchSemanticsNode().positionInRoot.x
        assertTrue(
            "Reopening search should refresh recents order ($reopenedHandsX vs $reopenedHundredX)",
            reopenedHandsX < reopenedHundredX
        )
    }

    @Test
    fun categoryTabs_meetMinimumTouchTargetSize() {
        composeRule.setContent {
            ComposeKeyboardTheme {
                EmojiPicker(
                    hapticEnabled = false,
                    onEmojiSelected = {},
                    onDelete = {},
                    onSwitchToKeyboard = {}
                )
            }
        }
        composeRule.waitForIdle()

        // Tabs share the row instead of scrolling: the full 48 dp row height is
        // the touch target, and the last tab is on screen without scrolling.
        val recentTab = composeRule.onNodeWithContentDescription("Recent")
        recentTab.assertHeightIsAtLeast(48.dp)
        val flagsTab = composeRule.onNodeWithContentDescription("Flags")
        flagsTab.assertIsDisplayed()
        flagsTab.assertHeightIsAtLeast(48.dp)
        val root = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        val flagsRight = flagsTab.fetchSemanticsNode().boundsInRoot.right
        assertTrue("Flags tab is off screen at x=$flagsRight", flagsRight <= root.right)
    }

    @Test
    fun searchPopularChips_meetMinimumTouchTargetSize() {
        composeRule.setContent {
            ComposeKeyboardTheme {
                EmojiPicker(
                    hapticEnabled = false,
                    isSearching = true,
                    searchQuery = "",
                    onEmojiSelected = {},
                    onDelete = {},
                    onSwitchToKeyboard = {}
                )
            }
        }
        composeRule.waitForIdle()

        val chip = composeRule.onNode(hasText("laugh") and hasClickAction())
        chip.assertWidthIsAtLeast(48.dp)
        chip.assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun midGreyTheme_noResultsMessageReadsOnTheBoard() {
        // R3R-4: the message is drawn at 75 %; black at 75 % over #7A7A7A is ~3.9:1.
        val query = "zzqqxxjj"
        composeRule.setContent {
            ComposeKeyboardTheme(themeType = KeyboardThemeType.CUSTOM, customColors = MID_GREY_THEME) {
                EmojiPicker(
                    hapticEnabled = false,
                    isSearching = true,
                    searchQuery = query,
                    onSearchingChange = {},
                    onEmojiSelected = {},
                    onDelete = {},
                    onSwitchToKeyboard = {}
                )
            }
        }
        val context = ApplicationProvider.getApplicationContext<Context>()
        val message = context.getString(R.string.emoji_no_results, query)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty()
        }
        val board = buildKeyboardColors(KeyboardThemeType.CUSTOM, MID_GREY_THEME).background
        assertReadsOn("no results", composeRule.onNodeWithText(message, useUnmergedTree = true).textColor(), board)
    }
}
