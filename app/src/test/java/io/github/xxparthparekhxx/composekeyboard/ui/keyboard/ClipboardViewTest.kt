package io.github.xxparthparekhxx.composekeyboard.ui.keyboard

import android.content.Context
import android.provider.Settings
import android.text.format.DateFormat
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import io.github.xxparthparekhxx.composekeyboard.R
import io.github.xxparthparekhxx.composekeyboard.data.ClipboardHistoryManager
import io.github.xxparthparekhxx.composekeyboard.data.KeyboardThemeType
import io.github.xxparthparekhxx.composekeyboard.data.awaitHistory
import io.github.xxparthparekhxx.composekeyboard.theme.ComposeKeyboardTheme
import io.github.xxparthparekhxx.composekeyboard.theme.buildKeyboardColors
import io.github.xxparthparekhxx.composekeyboard.ui.app.clipboardTimestampPattern
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClipboardViewTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = RuntimeEnvironment.getApplication()
    private val historyFile get() = File(context.filesDir, "clipboard_history.json")

    @Before
    fun resetHistoryFile() {
        historyFile.delete()
    }

    @Test
    fun pin21stClip_showsPinLimitBannerInPanel() {
        val now = System.currentTimeMillis()
        val persisted = JSONArray()
        for (i in 1..ClipboardHistoryManager.MAX_PINNED) {
            persisted.put(
                JSONObject()
                    .put("id", "pin$i")
                    .put("text", "pinned $i")
                    .put("timestamp", now - i * 1_000L)
                    .put("isPinned", true)
            )
        }
        persisted.put(
            JSONObject()
                .put("id", "clip21")
                .put("text", "unpinned 21")
                .put("timestamp", now)
                .put("isPinned", false)
        )
        historyFile.writeText(persisted.toString())

        val manager = ClipboardHistoryManager(context)
        awaitHistory(manager) { it.size == ClipboardHistoryManager.MAX_PINNED + 1 }

        composeRule.setContent {
            ComposeKeyboardTheme {
                ClipboardView(
                    clipboardManager = manager,
                    hapticEnabled = false,
                    isSearching = false,
                    searchQuery = "",
                    onStartSearch = {},
                    onClearQuery = {},
                    onEndSearch = {},
                    onClipSelected = {},
                    onClose = {}
                )
            }
        }

        val pinDesc = context.getString(R.string.desc_pin_clip)
        val limitMsg = context.resources.getQuantityString(
            R.plurals.clip_pin_limit,
            ClipboardHistoryManager.MAX_PINNED,
            ClipboardHistoryManager.MAX_PINNED
        )

        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("unpinned 21"))
        composeRule.onNodeWithContentDescription(pinDesc).performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            runCatching { composeRule.onNodeWithText(limitMsg).assertIsDisplayed() }.isSuccess
        }
        composeRule.onNodeWithText(limitMsg).assertIsDisplayed()
    }

    @Test
    fun clearButton_asksForConfirmation_cancelKeepsUnpinnedClips() {
        val manager = seedPinnedAndUnpinned()
        composeRule.setContent {
            ComposeKeyboardTheme {
                ClipboardView(
                    clipboardManager = manager,
                    hapticEnabled = false,
                    isSearching = false,
                    searchQuery = "",
                    onStartSearch = {},
                    onClearQuery = {},
                    onEndSearch = {},
                    onClipSelected = {},
                    onClose = {}
                )
            }
        }

        val clearLabel = context.getString(R.string.action_clear)
        val cancelLabel = context.getString(R.string.action_cancel)
        val confirmTitle = context.getString(R.string.clip_confirm_title)

        composeRule.onNodeWithText(clearLabel).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(confirmTitle).assertIsDisplayed()
        composeRule.onNodeWithText(cancelLabel).assertIsDisplayed()
        assertEquals(2, manager.history.value.size)

        composeRule.onNodeWithText(cancelLabel).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(confirmTitle).assertDoesNotExist()
        assertEquals(2, manager.history.value.size)
    }

    @Test
    fun clearButton_confirmClearsOnlyUnpinnedClips() {
        val manager = seedPinnedAndUnpinned()
        composeRule.setContent {
            ComposeKeyboardTheme {
                ClipboardView(
                    clipboardManager = manager,
                    hapticEnabled = false,
                    isSearching = false,
                    searchQuery = "",
                    onStartSearch = {},
                    onClearQuery = {},
                    onEndSearch = {},
                    onClipSelected = {},
                    onClose = {}
                )
            }
        }

        val clearLabel = context.getString(R.string.action_clear)
        val confirmTitle = context.getString(R.string.clip_confirm_title)

        composeRule.onNodeWithText(clearLabel).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(confirmTitle).assertIsDisplayed()

        composeRule.onNodeWithText(clearLabel).performClick()
        val remaining = awaitHistory(manager) { it.size == 1 }
        assertEquals(listOf("pinned keep"), remaining.map { it.text })
        assertTrue(remaining.single().isPinned)
    }

    @Test
    fun touchTargets_headerAndClipActions_areAtLeast48dp() {
        val manager = seedPinnedAndUnpinned()
        composeRule.setContent {
            ComposeKeyboardTheme {
                ClipboardView(
                    clipboardManager = manager,
                    hapticEnabled = false,
                    isSearching = false,
                    searchQuery = "",
                    onStartSearch = {},
                    onClearQuery = {},
                    onEndSearch = {},
                    onClipSelected = {},
                    onClose = {}
                )
            }
        }

        val searchButton = composeRule.onNodeWithContentDescription(
            context.getString(R.string.desc_search_clipboard)
        )
        searchButton.assertWidthIsAtLeast(48.dp)
        searchButton.assertHeightIsAtLeast(48.dp)

        val clearButton = composeRule.onNodeWithText(context.getString(R.string.action_clear))
        clearButton.assertWidthIsAtLeast(48.dp)
        clearButton.assertHeightIsAtLeast(48.dp)

        val abcButton = composeRule.onNodeWithText(context.getString(R.string.key_abc))
        abcButton.assertWidthIsAtLeast(48.dp)
        abcButton.assertHeightIsAtLeast(48.dp)

        val pinButton = composeRule.onNodeWithContentDescription(context.getString(R.string.desc_pin_clip))
        pinButton.assertWidthIsAtLeast(48.dp)
        pinButton.assertHeightIsAtLeast(48.dp)

        val deleteButton = composeRule.onAllNodesWithContentDescription(
            context.getString(R.string.desc_delete_clip)
        )[0]
        deleteButton.assertWidthIsAtLeast(48.dp)
        deleteButton.assertHeightIsAtLeast(48.dp)

        clearButton.performClick()
        composeRule.waitForIdle()

        val confirmCancel = composeRule.onNodeWithText(context.getString(R.string.action_cancel))
        confirmCancel.assertWidthIsAtLeast(48.dp)
        confirmCancel.assertHeightIsAtLeast(48.dp)

        val confirmClear = composeRule.onNodeWithText(context.getString(R.string.action_clear))
        confirmClear.assertWidthIsAtLeast(48.dp)
        confirmClear.assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun touchTargets_searchBarControls_areAtLeast48dp() {
        val manager = seedPinnedAndUnpinned()
        composeRule.setContent {
            ComposeKeyboardTheme {
                ClipboardView(
                    clipboardManager = manager,
                    hapticEnabled = false,
                    isSearching = true,
                    searchQuery = "pin",
                    onStartSearch = {},
                    onClearQuery = {},
                    onEndSearch = {},
                    onClipSelected = {},
                    onClose = {}
                )
            }
        }

        val clearQueryButton = composeRule.onNodeWithContentDescription(
            context.getString(R.string.desc_clear_search)
        )
        clearQueryButton.assertWidthIsAtLeast(48.dp)
        clearQueryButton.assertHeightIsAtLeast(48.dp)

        val cancelSearchButton = composeRule.onNodeWithText(context.getString(R.string.action_cancel))
        cancelSearchButton.assertWidthIsAtLeast(48.dp)
        cancelSearchButton.assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun clipTimestamp_honours12HourSettingAndLocale() {
        val originalLocale = Locale.getDefault()
        val originalTimeFormat = Settings.System.getString(
            context.contentResolver,
            Settings.System.TIME_12_24
        )
        try {
            Locale.setDefault(Locale.US)
            Settings.System.putString(
                context.contentResolver,
                Settings.System.TIME_12_24,
                "12"
            )
            val timestamp = recentTimestamp()
            val manager = seedSingleClip(timestamp)
            val expected = SimpleDateFormat(
                clipboardTimestampPattern(is24Hour = false, locale = Locale.US),
                Locale.US
            ).format(Date(timestamp))

            composeRule.setContent {
                ComposeKeyboardTheme {
                    ClipboardView(
                        clipboardManager = manager,
                        hapticEnabled = false,
                        isSearching = false,
                        searchQuery = "",
                        onStartSearch = {},
                        onClearQuery = {},
                        onEndSearch = {},
                        onClipSelected = {},
                        onClose = {}
                    )
                }
            }

            composeRule.onNodeWithText(expected).assertIsDisplayed()
            val twentyFourHour = SimpleDateFormat(
                clipboardTimestampPattern(is24Hour = true, locale = Locale.US),
                Locale.US
            ).format(Date(timestamp))
            composeRule.onNodeWithText(twentyFourHour).assertDoesNotExist()
        } finally {
            Locale.setDefault(originalLocale)
            Settings.System.putString(
                context.contentResolver,
                Settings.System.TIME_12_24,
                originalTimeFormat
            )
        }
    }

    @Test
    fun clipTimestamp_honours24HourSettingAndLocale() {
        val originalLocale = Locale.getDefault()
        val originalTimeFormat = Settings.System.getString(
            context.contentResolver,
            Settings.System.TIME_12_24
        )
        try {
            Locale.setDefault(Locale.US)
            Settings.System.putString(
                context.contentResolver,
                Settings.System.TIME_12_24,
                "24"
            )
            val timestamp = recentTimestamp()
            val manager = seedSingleClip(timestamp)
            val expected = SimpleDateFormat(
                clipboardTimestampPattern(is24Hour = true, locale = Locale.US),
                Locale.US
            ).format(Date(timestamp))

            composeRule.setContent {
                ComposeKeyboardTheme {
                    ClipboardView(
                        clipboardManager = manager,
                        hapticEnabled = false,
                        isSearching = false,
                        searchQuery = "",
                        onStartSearch = {},
                        onClearQuery = {},
                        onEndSearch = {},
                        onClipSelected = {},
                        onClose = {}
                    )
                }
            }

            composeRule.onNodeWithText(expected).assertIsDisplayed()
        } finally {
            Locale.setDefault(originalLocale)
            Settings.System.putString(
                context.contentResolver,
                Settings.System.TIME_12_24,
                originalTimeFormat
            )
        }
    }

    @Test
    fun midGreyTheme_emptyStateBodyReadsOnTheBoard() {
        // R3R-4: the body is drawn faded; at 60 % black over #7A7A7A it was ~3:1.
        val manager = ClipboardHistoryManager(context)
        setGreyClipboardView(manager)

        val body = context.getString(R.string.clip_empty_body_ime)
        val board = buildKeyboardColors(KeyboardThemeType.CUSTOM, MID_GREY_THEME).background
        assertReadsOn("empty-state body", composeRule.onNodeWithText(body, useUnmergedTree = true).textColor(), board)
    }

    @Test
    fun midGreyTheme_clipTimestampReadsOnTheKey() {
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            val timestamp = recentTimestamp()
            val manager = seedSingleClip(timestamp)
            setGreyClipboardView(manager)

            val is24Hour = DateFormat.is24HourFormat(context)
            val time = SimpleDateFormat(clipboardTimestampPattern(is24Hour, Locale.US), Locale.US)
                .format(Date(timestamp))
            val key = buildKeyboardColors(KeyboardThemeType.CUSTOM, MID_GREY_THEME).keyBackground
            assertReadsOn("clip timestamp", composeRule.onNodeWithText(time, useUnmergedTree = true).textColor(), key)
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    private fun setGreyClipboardView(manager: ClipboardHistoryManager) {
        composeRule.setContent {
            ComposeKeyboardTheme(themeType = KeyboardThemeType.CUSTOM, customColors = MID_GREY_THEME) {
                ClipboardView(
                    clipboardManager = manager,
                    hapticEnabled = false,
                    isSearching = false,
                    searchQuery = "",
                    onStartSearch = {},
                    onClearQuery = {},
                    onEndSearch = {},
                    onClipSelected = {},
                    onClose = {}
                )
            }
        }
    }

    /**
     * A clip copied a few minutes ago, on a whole minute. Unpinned clips expire
     * an hour after they were copied ([ClipboardHistoryManager.UNPINNED_TTL_MS]),
     * so a fixed time of day only rendered while the clock was within an hour
     * of it and these tests failed for the rest of the day.
     */
    private fun recentTimestamp(): Long =
        (System.currentTimeMillis() - 5 * 60_000L).let { it - it % 60_000L }

    private fun seedSingleClip(timestamp: Long): ClipboardHistoryManager {
        val persisted = JSONArray().put(
            JSONObject()
                .put("id", "c1")
                .put("text", "sample clip")
                .put("timestamp", timestamp)
                .put("isPinned", false)
        )
        historyFile.writeText(persisted.toString())
        return ClipboardHistoryManager(context).also { manager ->
            awaitHistory(manager) { it.size == 1 }
        }
    }

    private fun seedPinnedAndUnpinned(): ClipboardHistoryManager {
        val now = System.currentTimeMillis()
        val persisted = JSONArray()
            .put(
                JSONObject()
                    .put("id", "pin1")
                    .put("text", "pinned keep")
                    .put("timestamp", now - 1_000L)
                    .put("isPinned", true)
            )
            .put(
                JSONObject()
                    .put("id", "unpin1")
                    .put("text", "unpinned drop")
                    .put("timestamp", now)
                    .put("isPinned", false)
            )
        historyFile.writeText(persisted.toString())
        return ClipboardHistoryManager(context).also { manager ->
            awaitHistory(manager) { it.size == 2 }
        }
    }
}
