package io.github.xxparthparekhxx.composekeyboard.ui.app

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import io.github.xxparthparekhxx.composekeyboard.R
import io.github.xxparthparekhxx.composekeyboard.data.ClipboardHistoryManager
import io.github.xxparthparekhxx.composekeyboard.data.ClipboardItem
import io.github.xxparthparekhxx.composekeyboard.theme.CompanionTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClipboardScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = RuntimeEnvironment.getApplication()

    @Test
    fun pin21stClip_showsPinLimitMessage_andDoesNotPin() {
        val now = System.currentTimeMillis()
        val items = (1..ClipboardHistoryManager.MAX_PINNED).map { i ->
            ClipboardItem(
                id = "pin$i",
                text = "pinned $i",
                timestamp = now - i * 1_000L,
                isPinned = true
            )
        } + ClipboardItem(
            id = "clip21",
            text = "unpinned 21",
            timestamp = now,
            isPinned = false
        )
        val toggledIds = mutableListOf<String>()

        composeRule.setContent {
            CompanionTheme {
                ClipboardScreen(
                    clipboardItems = items,
                    onTogglePinClip = { toggledIds += it },
                    onDeleteClip = {},
                    onClearAllClips = {},
                    onCopyClip = {}
                )
            }
        }

        val pinAction = context.getString(R.string.action_pin)
        val limitMsg = context.resources.getQuantityString(
            R.plurals.clip_pin_limit,
            ClipboardHistoryManager.MAX_PINNED,
            ClipboardHistoryManager.MAX_PINNED
        )

        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("unpinned 21"))
        composeRule.onNodeWithContentDescription(pinAction).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(limitMsg).assertIsDisplayed()
        assertTrue("21st pin toggle should not be forwarded", toggledIds.isEmpty())
    }
}
