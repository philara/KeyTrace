package io.github.xxparthparekhxx.composekeyboard.ui.app

import android.content.Context
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import io.github.xxparthparekhxx.composekeyboard.R
import io.github.xxparthparekhxx.composekeyboard.data.CustomThemeColors
import io.github.xxparthparekhxx.composekeyboard.data.KeyboardSettings
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * Leaving the custom-theme page: the top-bar arrow asks before discarding
 * edits, like system Back (U4), and a discarded edit does not come back when
 * the page is opened again (U5), while the tabs keep their own state (G7).
 */
@RunWith(RobolectricTestRunner::class)
class CompanionAppNavigationTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = RuntimeEnvironment.getApplication()
    private fun text(id: Int): String = context.getString(id)

    private var backDispatcher: OnBackPressedDispatcher? = null

    /** A saved custom palette with a black board, so Reset counts as an edit. */
    private val saved = CustomThemeColors(background = 0xFF000000)

    private fun showApp() {
        composeRule.setContent {
            backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            CompanionApp(
                settings = KeyboardSettings(customColors = saved),
                isImeEnabled = true,
                isImeSelected = true,
                clipboardItems = emptyList(),
                onRefreshStatus = {},
                onTogglePinClip = {},
                onDeleteClip = {},
                onClearAllClips = {},
                onCopyClip = {},
                onSaveCustomTheme = {},
                onUpdateSettings = {}
            )
        }
    }

    private fun openCustomThemePage() {
        composeRule.onNode(hasScrollAction())
            .performScrollToNode(hasText(text(R.string.appearance_custom_open)))
        composeRule.onNodeWithText(text(R.string.appearance_custom_open)).performClick()
        composeRule.waitForIdle()
    }

    /** Opens the editor from the Themes tab and makes an unsaved edit. */
    private fun editCustomTheme() {
        composeRule.onNodeWithText(text(R.string.nav_themes)).performClick()
        composeRule.waitForIdle()
        openCustomThemePage()
        // Reset puts the default board colour back over the saved black one.
        composeRule.onNodeWithContentDescription(text(R.string.desc_reset)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("#181824").assertExists()
    }

    @Test
    fun topBarArrow_withUnsavedEdits_asksBeforeDiscarding() {
        showApp()
        editCustomTheme()

        composeRule.onNodeWithContentDescription(text(R.string.nav_back)).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(text(R.string.custom_theme_discard_title)).assertExists()
    }

    @Test
    fun discardedEdits_doNotComeBackWhenThePageReopens() {
        showApp()
        editCustomTheme()

        val dispatcher = backDispatcher
        assertNotNull(dispatcher)
        composeRule.runOnUiThread { dispatcher?.onBackPressed() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(text(R.string.custom_theme_discard_discard)).performClick()
        composeRule.waitForIdle()

        openCustomThemePage()
        composeRule.onNodeWithText("#000000").assertExists()
    }

    @Test
    fun closingAPage_keepsTheTabsState() {
        // G7 still holds: only the closed page's state is dropped.
        showApp()
        composeRule.onNode(hasScrollToIndexAction()).performScrollToNode(hasSetTextAction())
        composeRule.onAllNodes(hasSetTextAction())[0].performTextInput("kept")
        composeRule.waitForIdle()

        editCustomTheme()
        composeRule.runOnUiThread { backDispatcher?.onBackPressed() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(text(R.string.custom_theme_discard_discard)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(text(R.string.nav_home)).performClick()
        composeRule.waitForIdle()

        composeRule.onNode(hasScrollToIndexAction()).performScrollToNode(hasSetTextAction())
        composeRule.onNodeWithText("kept").assertExists()
    }
}
