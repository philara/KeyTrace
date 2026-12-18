package io.github.xxparthparekhxx.composekeyboard.ui.keyboard

import android.view.inputmethod.EditorInfo
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.down
import androidx.compose.ui.test.up
import io.github.xxparthparekhxx.composekeyboard.data.KeyModel
import io.github.xxparthparekhxx.composekeyboard.data.KeyType
import io.github.xxparthparekhxx.composekeyboard.data.KeyboardMode
import io.github.xxparthparekhxx.composekeyboard.data.KeyboardThemeType
import io.github.xxparthparekhxx.composekeyboard.theme.ComposeKeyboardTheme
import io.github.xxparthparekhxx.composekeyboard.theme.MIN_INDICATOR_CONTRAST
import io.github.xxparthparekhxx.composekeyboard.theme.buildKeyboardColors
import io.github.xxparthparekhxx.composekeyboard.theme.contrastRatio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Press handling of [KeyboardKey], which runs through `pointerInput` rather
 * than a click modifier: a short tap types the key, a hold on a key with one
 * alternate commits the alternate, and a hold on a plain key still types that
 * key once (A1). Also the semantics a screen reader reads (F6): the click
 * action, shift's state and the enter key's field-specific name.
 *
 * The long-press timeout is a coroutine delay on the composition's scope, so
 * the tests advance the Compose clock rather than sleeping.
 */
@RunWith(RobolectricTestRunner::class)
class KeyboardKeyTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val presses = mutableListOf<KeyType>()
    private val alternates = mutableListOf<String>()

    // Read by the composition, so a test can change them without setting the
    // content a second time (the rule only allows one setContent per test).
    private val mode = mutableStateOf(KeyboardMode.LOWERCASE)
    private val imeAction = mutableStateOf(EditorInfo.IME_ACTION_UNSPECIFIED)

    private fun showKey(key: KeyModel) {
        composeRule.setContent {
            ComposeKeyboardTheme {
                KeyboardKey(
                    key = key,
                    mode = mode.value,
                    imeAction = imeAction.value,
                    hapticEnabled = false,
                    onKeyPress = { presses += it },
                    onPopupSelected = { alternates += it }
                )
            }
        }
    }

    @Test
    fun shortTap_typesTheKeyOnce() {
        showKey(KeyModel(KeyType.Character("x")))

        composeRule.onNodeWithContentDescription("x").performTouchInput {
            down(center)
            up()
        }
        composeRule.waitForIdle()

        assertEquals(listOf<KeyType>(KeyType.Character("x")), presses)
        assertEquals(emptyList<String>(), alternates)
    }

    @Test
    fun holdWithoutAlternates_stillTypesTheKeyOnce() {
        showKey(KeyModel(KeyType.Character("x")))
        composeRule.mainClock.autoAdvance = false

        composeRule.onNodeWithContentDescription("x").performTouchInput { down(center) }
        composeRule.mainClock.advanceTimeBy(600)
        composeRule.onNodeWithContentDescription("x").performTouchInput { up() }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        assertEquals(listOf<KeyType>(KeyType.Character("x")), presses)
        assertEquals(emptyList<String>(), alternates)
    }

    @Test
    fun holdWithOneAlternate_commitsTheAlternateInsteadOfTheKey() {
        showKey(KeyModel(KeyType.Character("r", listOf("4"))))
        composeRule.mainClock.autoAdvance = false

        composeRule.onNodeWithContentDescription("r").performTouchInput { down(center) }
        composeRule.mainClock.advanceTimeBy(600)
        composeRule.onNodeWithContentDescription("r").performTouchInput { up() }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        assertEquals(emptyList<KeyType>(), presses)
        assertEquals(listOf("4"), alternates)
    }

    @Test
    fun holdWithOneNonDigitAlternate_typesNothingByItself() {
        // "t" carries "þ" when the number row is shown. A slow press must not
        // type þ on its own; the alternate comes from the picker (M-3).
        showKey(KeyModel(KeyType.Character("t", listOf("þ"))))
        composeRule.mainClock.autoAdvance = false

        composeRule.onNodeWithContentDescription("t").performTouchInput { down(center) }
        composeRule.mainClock.advanceTimeBy(600)
        composeRule.onNodeWithContentDescription("t").performTouchInput { up() }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        assertEquals(emptyList<String>(), alternates)
    }

    // L-12 (Shift part): a long hold on Shift must not toggle shift a second
    // time. The long-press path does nothing for Shift, and release types the
    // key once, so a long hold ends in UPPERCASE — not back in LOWERCASE.
    @Test
    fun longHoldOnShift_togglesShiftOnlyOnce() {
        showKey(KeyModel(KeyType.Shift))
        composeRule.mainClock.autoAdvance = false

        composeRule.onNodeWithContentDescription("Shift").performTouchInput { down(center) }
        composeRule.mainClock.advanceTimeBy(600)
        composeRule.onNodeWithContentDescription("Shift").performTouchInput { up() }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        // Shift types itself once on release; a long hold must not toggle it
        // back to LOWERCASE a second time (L-12).
        assertEquals(listOf(KeyType.Shift), presses)
    }

    @Test
    fun clickSemanticsAction_pressesTheKey() {
        showKey(KeyModel(KeyType.Character("x")))

        // Taps reach the key through pointerInput, so TalkBack needs an action.
        composeRule.onNodeWithContentDescription("x")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(listOf<KeyType>(KeyType.Character("x")), presses)
    }

    @Test
    fun shiftKey_saysWhetherItIsOffOnOrLocked() {
        showKey(KeyModel(KeyType.Shift))
        assertShiftState("off")

        mode.value = KeyboardMode.UPPERCASE
        composeRule.waitForIdle()
        assertShiftState("on")

        mode.value = KeyboardMode.CAPS_LOCKED
        composeRule.waitForIdle()
        assertShiftState("Caps lock on")
    }

    private fun assertShiftState(expected: String) {
        composeRule.onNodeWithContentDescription("Shift")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, expected))
    }

    @Test
    fun enterKey_isNamedAfterTheFieldsAction() {
        imeAction.value = EditorInfo.IME_ACTION_SEARCH
        showKey(KeyModel(KeyType.Enter))
        composeRule.onNodeWithContentDescription("Search").assertExists()

        imeAction.value = EditorInfo.IME_ACTION_DONE
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Done").assertExists()

        imeAction.value = EditorInfo.IME_ACTION_UNSPECIFIED
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("New line").assertExists()
    }

    // T2: the picker shows the alternate in the case it will type, so a capital
    // accented letter is recognisable before it is picked. The pick itself is
    // passed as stored; TypingState applies the case it commits.
    @Test
    fun longPressPicker_showsTheAlternateInTheCaseItWillType() {
        mode.value = KeyboardMode.UPPERCASE
        showKey(KeyModel(KeyType.Character("n", listOf("ñ"))))
        composeRule.mainClock.autoAdvance = false

        composeRule.onNodeWithContentDescription("N").performTouchInput { down(center) }
        composeRule.mainClock.advanceTimeBy(600)
        composeRule.onNodeWithText("Ñ").performClick()
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        assertEquals(listOf("ñ"), alternates)
    }

    // U7: the preview's ring and alternate letter sit on the key surface, so
    // they need a colour that stands out there (Dark Slate's action colour was
    // 1.3:1 against it).
    @Test
    fun longPressPreview_markStandsOutOnTheKeySurface() {
        for (theme in STATIC_THEMES) {
            val colors = buildKeyboardColors(theme)
            assertTrue(
                "$theme: preview mark on the key",
                contrastRatio(keyMarkColor(colors), colors.keyBackground) >= MIN_INDICATOR_CONTRAST
            )
        }
    }

    // U8 (Shift): Dark Slate's accent and action key backgrounds are the same
    // colour, so the on state cannot be told from the off state by that pair;
    // the on state adds a mark derived from the indicator instead.
    @Test
    fun darkSlate_shiftOnStateIsMarkedApartFromTheOffState() {
        val slate = buildKeyboardColors(KeyboardThemeType.MATERIAL_DARK)
        assertEquals(slate.accentKeyBackground, slate.actionKeyBackground)
        assertTrue(
            "shift-on mark on the shift key",
            contrastRatio(keyMarkColor(slate), slate.actionKeyBackground) >= SHIFT_ON_MARK_CONTRAST
        )
    }

    private companion object {
        /** The presets that ship a fixed palette (the dynamic ones need the system). */
        val STATIC_THEMES = listOf(
            KeyboardThemeType.MATERIAL_DARK,
            KeyboardThemeType.MATERIAL_LIGHT,
            KeyboardThemeType.AMOLED,
            KeyboardThemeType.NORD,
            KeyboardThemeType.SUNSET,
            KeyboardThemeType.CYBERPUNK
        )

        /** WCAG AA for icons and other non-text marks. */
        const val SHIFT_ON_MARK_CONTRAST = 3f
    }
}
