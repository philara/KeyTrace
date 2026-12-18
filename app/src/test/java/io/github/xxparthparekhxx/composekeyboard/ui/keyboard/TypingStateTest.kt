package io.github.xxparthparekhxx.composekeyboard.ui.keyboard

import android.view.inputmethod.EditorInfo
import io.github.xxparthparekhxx.composekeyboard.data.FieldInputKind
import io.github.xxparthparekhxx.composekeyboard.data.KeyType
import io.github.xxparthparekhxx.composekeyboard.data.KeyboardMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TypingStateTest {

    /** Records what the state machine asked the editor to do. */
    private class Recorder : TypingActions {
        val log = mutableListOf<String>()
        override fun commitText(text: String) { log += "text:$text" }
        override fun deleteBackward() { log += "delete" }
        override fun performAction(actionId: Int) { log += "action:$actionId" }
        override fun switchIme() { log += "switchIme" }
        override fun commitSwipeWord(word: String) { log += "swipe:$word" }
        override fun replaceSwipeWord(word: String) { log += "replace:$word" }
        override fun pickSuggestion(word: String) { log += "pick:$word" }
        override fun doubleSpacePeriod() { log += "period" }
    }

    private var now = 10_000L
    private val actions = Recorder()

    private fun state(
        mode: KeyboardMode = KeyboardMode.LOWERCASE,
        displayForm: (String) -> String = { it }
    ) =
        TypingState(mode, actions, clock = { now }, displayForm = displayForm)

    private fun TypingState.type(text: String) {
        for (c in text) onKey(if (c == ' ') KeyType.Space else KeyType.Character(c.toString()))
    }

    @Test
    fun shift_capitalizesOneLetterThenReleases() {
        val s = state()
        s.onKey(KeyType.Shift)
        assertEquals(KeyboardMode.UPPERCASE, s.mode)
        s.type("hi")
        assertEquals(listOf("text:H", "text:i"), actions.log)
        assertEquals(KeyboardMode.LOWERCASE, s.mode)
    }

    @Test
    fun doubleTapShift_locksCapsAndAThirdTapReleases() {
        val s = state()
        s.onKey(KeyType.Shift)
        now += 100
        s.onKey(KeyType.Shift)
        assertEquals(KeyboardMode.CAPS_LOCKED, s.mode)
        s.type("ab")
        assertEquals(KeyboardMode.CAPS_LOCKED, s.mode)
        assertEquals(listOf("text:A", "text:B"), actions.log)
        now += 1_000
        s.onKey(KeyType.Shift)
        assertEquals(KeyboardMode.LOWERCASE, s.mode)
    }

// S-double-shift: double-tap timing uses the time of the tap, not the time it
// is processed, so two Shift taps parked behind a slow decode are spaced by
// their real gap.
    @Test
    fun doubleShiftTiming_usesTapTimeNotProcessingTime() {
        val s = state()
        // Two Shift taps a second apart, parked behind a slow decode and then
        // processed back to back at the same clock reading: they are two
        // single taps, not a double tap into caps lock (S-double-shift).
        now = 100_000L
        s.onKey(KeyType.Shift, 10_000L)
        assertEquals(KeyboardMode.UPPERCASE, s.mode)
        s.onKey(KeyType.Shift, 11_000L)
        assertEquals(KeyboardMode.LOWERCASE, s.mode)
    }

    @Test
    fun pickThenSpace_parkedBehindADecode_useTheirTapTimes() {
        // R3-L4: a pick and a space a second apart, processed back to back,
        // are a pick and a space, not a double-space period.
        val s = state()
        val shown = s.suggestions("hel", null, true, { listOf("hello") }, { emptyList() })
        now = 100_000L
        s.onSuggestionTapped(0, shown, 10_000L)
        s.onKey(KeyType.Space, 11_000L)
        assertEquals("text: ", actions.log.last())
    }

    @Test
    fun doubleSpaceTiming_usesTapTimeNotProcessingTime() {
        // Two spaces a second apart, processed back to back behind a decode,
        // are two spaces, not a double-space period (R2-L4).
        val s = state()
        s.type("ok")
        now = 100_000L
        s.onKey(KeyType.Space, 10_000L)
        s.onKey(KeyType.Space, 11_000L)
        assertEquals(listOf("text: ", "text: "), actions.log.takeLast(2))
    }

    @Test
    fun slowShiftTaps_doNotLockCaps() {
        val s = state()
        s.onKey(KeyType.Shift)
        now += TypingState.DOUBLE_TAP_MS + 1
        s.onKey(KeyType.Shift)
        assertEquals(KeyboardMode.LOWERCASE, s.mode)
    }

    // T5: only two Shift taps in a row are a double tap. A key typed in between
    // ends the pair, even inside the timing window, so Shift, O, Shift is two
    // one-shot shifts and not caps lock.
    @Test
    fun shiftLetterShift_insideTheWindow_isTwoSingleTaps() {
        val s = state()
        s.onKey(KeyType.Shift, 1_000L)
        s.onKey(KeyType.Character("o"), 1_050L)
        s.onKey(KeyType.Shift, 1_100L)
        assertEquals(KeyboardMode.UPPERCASE, s.mode)
    }

    @Test
    fun otherKeys_breakTheShiftDoubleTap() {
        // The space leaves shift on, so the Shift after it is a single tap that
        // turns shift off — not the second tap of a double tap into caps lock.
        val space = state()
        space.onKey(KeyType.Shift, 1_000L)
        space.onKey(KeyType.Space, 1_050L)
        space.onKey(KeyType.Shift, 1_100L)
        assertEquals("space", KeyboardMode.LOWERCASE, space.mode)

        val popup = state()
        popup.onKey(KeyType.Shift, 1_000L)
        popup.onPopup("ñ")
        popup.onKey(KeyType.Shift, 1_100L)
        assertEquals("popup pick", KeyboardMode.UPPERCASE, popup.mode)

        val pick = state()
        pick.onKey(KeyType.Shift, 1_000L)
        val shown = pick.suggestions("hel", null, true, { listOf("hello") }, { emptyList() })
        pick.onSuggestionTapped(0, shown, 1_050L)
        pick.onKey(KeyType.Shift, 1_100L)
        assertEquals("suggestion pick", KeyboardMode.UPPERCASE, pick.mode)

        val swipe = state()
        swipe.onKey(KeyType.Shift, 1_000L)
        swipe.onSwipeResult(listOf("hello"))
        swipe.onKey(KeyType.Shift, 1_100L)
        assertEquals("swipe result", KeyboardMode.UPPERCASE, swipe.mode)

        // Tapping an alternative of the last gesture is a pick too, even though
        // it only swaps the word already in the text.
        val alternative = state()
        alternative.onSwipeResult(listOf("hello", "jello"))
        alternative.onKey(KeyType.Shift, 1_000L)
        alternative.onSuggestionTapped(1, alternative.swipeAlternatives, 1_050L)
        alternative.onKey(KeyType.Shift, 1_100L)
        assertEquals("swipe alternative", KeyboardMode.LOWERCASE, alternative.mode)
    }

    @Test
    fun doubleSpace_becomesPeriodAndCapitalizesNextWord() {
        val s = state()
        s.type("ok ")
        now += 100
        s.onKey(KeyType.Space)
        // One action, so the service can send the delete and the ". " as a
        // single batched edit (A9).
        assertEquals(listOf("text:o", "text:k", "text: ", "period"), actions.log)
        assertEquals(KeyboardMode.UPPERCASE, s.mode)
    }

    // T6: the double-space period is a full stop, so it needs a word to stop:
    // after a comma, colon or opening bracket there is nothing to end.
    @Test
    fun doubleSpace_isNotAPeriodAfterPunctuationThatOpensOrJoins() {
        for (tail in listOf(",", ":", "(", "-", "§", "…")) {
            actions.log.clear()
            val s = state()
            s.type("foo$tail")
            s.onKey(KeyType.Space)
            now += 100
            s.onKey(KeyType.Space)
            assertEquals("after '$tail'", "text: ", actions.log.last())
        }
    }

    @Test
    fun doubleSpace_isAPeriodAfterAWordDigitBracketOrClosingQuote() {
        for (tail in listOf("k", "7", ")", "]", "}", "\"", "'", "”", "’", "»")) {
            actions.log.clear()
            val s = state()
            s.type("foo$tail")
            s.onKey(KeyType.Space)
            now += 100
            s.onKey(KeyType.Space)
            assertEquals("after '$tail'", "period", actions.log.last())
        }
    }

    @Test
    fun doubleSpace_isNotAPeriodAfterPunctuationOrWhenSlow() {
        val s = state()
        s.type("ok")
        s.onKey(KeyType.Character("."))
        s.onKey(KeyType.Space)
        now += 100
        s.onKey(KeyType.Space)
        assertEquals("text: ", actions.log.last())

        actions.log.clear()
        s.type("so ")
        now += TypingState.DOUBLE_TAP_MS + 1
        s.onKey(KeyType.Space)
        assertTrue("period" !in actions.log)
    }

    // A9: the shortcuts are for prose. Password, PIN, phone, terminal, e-mail
    // and URL fields get a plain space and no shift after a full stop.
    @Test
    fun doubleSpaceAndSentenceShift_areSkippedInNonProseFields() {
        for (kind in listOf(
            FieldInputKind.PASSWORD,
            FieldInputKind.TERMINAL,
            FieldInputKind.EMAIL,
            FieldInputKind.URI
        )) {
            actions.log.clear()
            val s = state().apply { onFieldStart(kind) }
            s.type("ok")
            s.onKey(KeyType.Character("."))
            s.onKey(KeyType.Space)
            assertEquals("$kind: no shift after a full stop", KeyboardMode.LOWERCASE, s.mode)

            s.onKey(KeyType.Space)
            now += 100
            assertTrue("$kind: no period shortcut", "period" !in actions.log)
        }
    }

    @Test
    fun doubleSpace_inAFieldWithoutCapsFlags_typesThePeriodWithoutShifting() {
        // A plain inputType="text" field has no CAP_SENTENCES: the period
        // still comes, the capital after it does not (M-1).
        val s = state().apply { fieldAllowsCaps = false }
        s.type("ok ")
        now += 100
        s.onKey(KeyType.Space)
        assertEquals("period", actions.log.last())
        assertEquals(KeyboardMode.LOWERCASE, s.mode)
    }

    // A5: picking a suggestion commits a space, so the next space tap is the
    // second one of the double-space period — not a second space.
    @Test
    fun spaceAfterPickedSuggestion_becomesPeriod() {
        val s = state()
        val shown = s.suggestions("hel", null, true, { listOf("hello") }, { emptyList() })
        s.onSuggestionTapped(0, shown)
        assertEquals("pick:hello", actions.log.last())

        s.onKey(KeyType.Space)
        assertEquals("period", actions.log.last())
        assertEquals(KeyboardMode.UPPERCASE, s.mode)
    }

    @Test
    fun spaceAfterPickedSuggestion_isAPlainSpaceOnceTheCaretMoved() {
        val s = state()
        val shown = s.suggestions("hel", null, true, { listOf("hello") }, { emptyList() })
        s.onSuggestionTapped(0, shown)
        s.onExternalCaretMove()

        s.onKey(KeyType.Space)
        assertEquals("text: ", actions.log.last())
    }

    // A field without sentence shortcuts gets no period; the tap is a space.
    @Test
    fun spaceAfterPickedSuggestion_outsideProse_isAPlainSpace() {
        val s = state().apply { onFieldStart(FieldInputKind.EMAIL) }
        val shown = s.suggestions("hel", null, true, { listOf("hello") }, { emptyList() })
        s.onSuggestionTapped(0, shown)

        s.onKey(KeyType.Space)
        assertEquals("text: ", actions.log.last())
    }

    // The pick only stands in for the first tap of a double-space: a space
    // long after it is an ordinary space, not a full stop.
    @Test
    fun spaceLongAfterPickedSuggestion_isAPlainSpace() {
        val s = state()
        val shown = s.suggestions("hel", null, true, { listOf("hello") }, { emptyList() })
        s.onSuggestionTapped(0, shown)
        now += 10_000L

        s.onKey(KeyType.Space)
        assertEquals("text: ", actions.log.last())
    }

    @Test
    fun spaceAfterSentenceEnd_shiftsOnlyWithAutoCaps() {
        val s = state()
        s.type("hi")
        s.onKey(KeyType.Character("!"))
        s.onKey(KeyType.Space)
        assertEquals(KeyboardMode.UPPERCASE, s.mode)

        val off = state().apply { autoCapitalization = false }
        off.type("hi")
        off.onKey(KeyType.Character("!"))
        off.onKey(KeyType.Space)
        assertEquals(KeyboardMode.LOWERCASE, off.mode)
    }

    // T3: caps lock is a deliberate lock; the sentence-end shift after ". " and
    // the double-space period may only promote lowercase, never unlock.
    @Test
    fun capsLock_survivesTheSentencePeriod() {
        val s = state()
        s.onKey(KeyType.Shift)
        now += 100
        s.onKey(KeyType.Shift)
        assertEquals(KeyboardMode.CAPS_LOCKED, s.mode)

        s.type("ok")
        s.onKey(KeyType.Character("."))
        now += 1_000
        s.onKey(KeyType.Space)
        assertEquals(KeyboardMode.CAPS_LOCKED, s.mode)
    }

    @Test
    fun capsLock_survivesTheDoubleSpacePeriod() {
        val s = state()
        s.onKey(KeyType.Shift)
        now += 100
        s.onKey(KeyType.Shift)
        assertEquals(KeyboardMode.CAPS_LOCKED, s.mode)

        s.type("ok ")
        now += 100
        s.onKey(KeyType.Space)
        assertEquals("period", actions.log.last())
        assertEquals(KeyboardMode.CAPS_LOCKED, s.mode)
    }

    @Test
    fun onTextInput_commitsTheTextAndResetsTheSpaceTimer() {
        val s = state()
        s.onTextInput("😀")
        assertEquals(listOf("text:😀"), actions.log)
        // A space right after a picked emoji is a plain space, not the second
        // tap of a double-space period.
        s.onKey(KeyType.Space)
        assertEquals(listOf("text:😀", "text: "), actions.log)
    }

    @Test
    fun enter_performsTheFieldsAction() {
        val s = state().apply { imeAction = EditorInfo.IME_ACTION_SEND }
        s.onKey(KeyType.Enter)
        assertEquals(listOf("action:${EditorInfo.IME_ACTION_SEND}"), actions.log)
    }

    @Test
    fun swipeResult_commitsBestWordCasedForShiftAndOffersAlternatives() {
        val s = state()
        s.onKey(KeyType.Shift)
        s.onSwipeResult(listOf("hello", "jello"))
        assertEquals(listOf("swipe:Hello"), actions.log)
        assertEquals(listOf("Hello", "Jello"), s.swipeAlternatives)
        assertEquals(0, s.selectedSuggestion)
        assertEquals(KeyboardMode.LOWERCASE, s.mode)

        s.onSuggestionTapped(1, s.swipeAlternatives)
        assertEquals("replace:Jello", actions.log.last())
        assertEquals(1, s.selectedSuggestion)

        // Tapping the word already in the text dismisses the alternatives.
        s.onSuggestionTapped(1, s.swipeAlternatives)
        assertTrue(s.swipeAlternatives.isEmpty())
    }

    @Test
    fun anyKey_dropsSwipeAlternatives() {
        val s = state()
        s.onSwipeResult(listOf("hello", "jello"))
        s.onKey(KeyType.Backspace)
        assertTrue(s.swipeAlternatives.isEmpty())
    }

    @Test
    fun suggestions_completeTheCurrentWord() {
        val s = state()
        val shown = s.suggestions(
            currentWord = "hel",
            previousWord = "say",
            allowsSuggestions = true,
            completions = { listOf("${it}lo", "${it}p") },
            predictions = { error("not between words") }
        )
        assertEquals(listOf("hello", "help"), shown)
    }

    @Test
    fun suggestions_predictTheNextWordBetweenWords() {
        val s = state()
        val shown = s.suggestions(
            currentWord = "",
            previousWord = "good",
            allowsSuggestions = true,
            completions = { error("no word to complete") },
            predictions = { if (it == "good") listOf("morning", "night") else emptyList() }
        )
        assertEquals(listOf("morning", "night"), shown)

        s.onSuggestionTapped(0, shown)
        assertEquals("pick:morning", actions.log.last())
    }

    @Test
    fun suggestions_predictionsFollowShift() {
        val s = state(KeyboardMode.UPPERCASE)
        val shown = s.suggestions("", "good", true, { emptyList() }, { listOf("morning") })
        assertEquals(listOf("Morning"), shown)
    }

    @Test
    fun suggestions_uppercaseThePrefixWhenShiftIsOnMidWord() {
        val s = state()
        s.onKey(KeyType.Shift)
        var asked = ""
        s.suggestions("hel", null, true, { asked = it; emptyList() }, { emptyList() })
        assertEquals("HEL", asked)
    }

    @Test
    fun suggestions_areHiddenWhenTheFieldDisallowsThemOrOffLetters() {
        val s = state()
        assertTrue(s.suggestions("hel", "a", false, { listOf("x") }, { listOf("y") }).isEmpty())
        s.onKey(KeyType.SymbolToggle)
        assertTrue(s.suggestions("hel", "a", true, { listOf("x") }, { listOf("y") }).isEmpty())
    }

    @Test
    fun suggestions_preferSwipeAlternatives() {
        val s = state()
        s.onSwipeResult(listOf("hello", "jello"))
        val shown = s.suggestions("", "say", true, { listOf("x") }, { listOf("y") })
        assertEquals(listOf("hello", "jello"), shown)
    }

    @Test
    fun emojiSearch_capturesKeysInsteadOfTyping() {
        val s = state()
        s.onKey(KeyType.EmojiToggle)
        s.emojiSearching = true
        s.type("cat")
        s.onKey(KeyType.Backspace)
        assertEquals("ca", s.emojiSearchQuery)
        assertTrue(actions.log.isEmpty())

        s.onKey(KeyType.AlphabetToggle)
        assertEquals(KeyboardMode.LOWERCASE, s.mode)
        assertEquals("", s.emojiSearchQuery)
    }

    @Test
    fun clipboardSearch_capturesKeysInsteadOfPastingIntoTheField() {
        val s = state()
        s.togglePanel(KeyboardMode.CLIPBOARD)
        s.startClipboardSearch()
        s.type("note")
        s.onKey(KeyType.Backspace)
        assertEquals("not", s.clipboardSearchQuery)

        s.onKey(KeyType.Space)
        s.onPopup("?")
        assertEquals("not ?", s.clipboardSearchQuery)
        assertTrue(actions.log.isEmpty())
    }

    @Test
    fun clipboardSearch_enterEndsTheSearchWithoutTouchingTheField() {
        val s = state()
        s.togglePanel(KeyboardMode.CLIPBOARD)
        s.startClipboardSearch()
        s.type("x")
        s.onKey(KeyType.Enter)
        assertFalse(s.clipboardSearching)
        assertEquals("", s.clipboardSearchQuery)
        assertTrue(actions.log.isEmpty())
    }

    @Test
    fun clipboardSearch_endsWhenAnotherLayoutOpens() {
        val s = state()
        s.togglePanel(KeyboardMode.CLIPBOARD)
        s.startClipboardSearch()
        s.onKey(KeyType.AlphabetToggle)
        assertEquals(KeyboardMode.LOWERCASE, s.mode)
        assertFalse(s.clipboardSearching)

        s.togglePanel(KeyboardMode.CLIPBOARD)
        s.startClipboardSearch()
        s.togglePanel(KeyboardMode.CLIPBOARD)
        assertEquals(KeyboardMode.LOWERCASE, s.mode)
        assertFalse(s.clipboardSearching)

        s.togglePanel(KeyboardMode.CLIPBOARD)
        s.startClipboardSearch()
        s.onKey(KeyType.EmojiToggle)
        assertEquals(KeyboardMode.EMOJI, s.mode)
        assertFalse(s.clipboardSearching)
    }

    @Test
    fun clipboardSearch_onlyOpensFromTheClipboardPanel() {
        val s = state()
        s.startClipboardSearch()
        assertFalse(s.clipboardSearching)
    }

    @Test
    fun clipboardSearch_clearingTheQueryKeepsSearching() {
        val s = state()
        s.togglePanel(KeyboardMode.CLIPBOARD)
        s.startClipboardSearch()
        s.type("abc")
        s.clearClipboardSearchQuery()
        assertEquals("", s.clipboardSearchQuery)
        assertTrue(s.clipboardSearching)
    }

    @Test
    fun togglePanel_opensAndClosesBackToLetters() {
        val s = state()
        s.togglePanel(KeyboardMode.CLIPBOARD)
        assertEquals(KeyboardMode.CLIPBOARD, s.mode)
        s.togglePanel(KeyboardMode.CLIPBOARD)
        assertEquals(KeyboardMode.LOWERCASE, s.mode)
    }

    @Test
    fun fieldStart_opensNumpadForNumericFields() {
        val s = state()
        s.onFieldStart(FieldInputKind.PHONE)
        assertEquals(KeyboardMode.NUMPAD, s.mode)
    }

    @Test
    fun cursorWantsShift_followsTheCaretButLeavesCapsLockAlone() {
        val s = state()
        s.onCursorWantsShift(true)
        assertEquals(KeyboardMode.UPPERCASE, s.mode)
        s.onCursorWantsShift(false)
        assertEquals(KeyboardMode.LOWERCASE, s.mode)

        s.onKey(KeyType.Shift)
        now += 100
        s.onKey(KeyType.Shift)
        s.onCursorWantsShift(true)
        assertEquals(KeyboardMode.CAPS_LOCKED, s.mode)
    }

    @Test
    fun languageSwitch_switchesIme() {
        state().onKey(KeyType.LanguageSwitch)
        assertEquals(listOf("switchIme"), actions.log)
    }

    // A2: reopening at the start of a sentence shows shift on — cursorWantsShift
    // seeds the initial mode, then the first letter releases it (like a normal
    // one-shot shift). cursorWantsShift stays true only while the editor's caps
    // mode says so; after the first letter it reports mid-word and shift goes off.
    @Test
    fun reopenedSession_seedsShiftFromCaret() {
        val s = state()
        s.cursorWantsShift = true
        s.onCursorWantsShift(true)
        assertEquals(KeyboardMode.UPPERCASE, s.mode)
        // First letter capitalised; then the editor reports mid-word and
        // cursorWantsShift flips off, so the rest of the word is lowercase
        // (sentence start, not caps-lock).
        s.onKey(KeyType.Character("h"))
        assertEquals(listOf("text:H"), actions.log)
        s.onCursorWantsShift(false)
        s.type("ello")
        assertEquals(listOf("text:H", "text:e", "text:l", "text:l", "text:o"), actions.log)
    }

    // A3: CAP_CHARACTERS fields capitalise every letter: the caret's caps mode
    // never changes there, so shift stays on after each letter.
    @Test
    fun capsCharactersField_capitalisesEveryLetter() {
        val s = state()
        s.fieldCapsCharacters = true
        s.cursorWantsShift = true
        s.onCursorWantsShift(true)
        assertEquals(KeyboardMode.UPPERCASE, s.mode)
        s.type("abc")
        assertEquals(listOf("text:A", "text:B", "text:C"), actions.log)
        assertEquals(KeyboardMode.UPPERCASE, s.mode)
    }

    // T2: a long-press pick types the alternate in the case a letter key would:
    // capital under shift or caps lock, and one-shot shift drops after it.
    @Test
    fun popupWithShift_typesTheCapitalAndReleasesShift() {
        val s = state()
        s.onKey(KeyType.Shift)
        s.onPopup("ñ")
        assertEquals(listOf("text:Ñ"), actions.log)
        assertEquals(KeyboardMode.LOWERCASE, s.mode)
    }

    @Test
    fun popupWithCapsLock_typesTheCapitalAndStaysLocked() {
        val s = state()
        s.onKey(KeyType.Shift)
        now += 100
        s.onKey(KeyType.Shift)
        assertEquals(KeyboardMode.CAPS_LOCKED, s.mode)

        s.onPopup("é")
        assertEquals(listOf("text:É"), actions.log)
        assertEquals(KeyboardMode.CAPS_LOCKED, s.mode)
    }

    // R1T-6: "ß".uppercase() is "SS", two characters. A pick types one
    // character, so an alternate without a one-character capital stays as is,
    // and the picker shows exactly what it types.
    @Test
    fun popupOfSharpS_underShiftOrCapsLock_typesOneCharacter() {
        val s = state()
        s.onKey(KeyType.Shift)
        assertEquals("ß", TypingState.alternateCase("ß", s.mode))
        s.onPopup("ß")
        assertEquals(listOf("text:ß"), actions.log)

        s.onKey(KeyType.Shift)
        now += 100
        s.onKey(KeyType.Shift)
        assertEquals(KeyboardMode.CAPS_LOCKED, s.mode)
        assertEquals("ß", TypingState.alternateCase("ß", s.mode))
        s.onPopup("ß")
        assertEquals(listOf("text:ß", "text:ß"), actions.log)
    }

    @Test
    fun popupInAnAllCapsField_keepsShiftOn() {
        val s = state()
        s.fieldCapsCharacters = true
        s.onKey(KeyType.Shift)
        s.onPopup("ñ")
        assertEquals(listOf("text:Ñ"), actions.log)
        assertEquals(KeyboardMode.UPPERCASE, s.mode)
    }

    // H-3: at a sentence start the caret wants shift, and that value only
    // changes once the editor reports the caret after the first letter. A
    // second letter typed before that report must not be capitalised too.
    @Test
    fun sentenceStart_secondLetterBeforeTheCaretReport_isLowercase() {
        val s = state()
        s.cursorWantsShift = true
        s.onCursorWantsShift(true)
        s.type("hi")
        assertEquals(listOf("text:H", "text:i"), actions.log)
    }

    // A6: a mid-sentence swipe of "im" commits "I'm" — its own preferred
    // display casing before any shift applied by the live mode. With the
    // caret at a sentence start (cursorWantsShift), shift is also re-applied
    // after the preferred form, so "i am" becomes "I am".
    @Test
    fun swipeResult_appliesPreferredDisplayForm() {
        val s = state(displayForm = { word ->
            when (word) {
                "i'm" -> "I'm"
                "i'll" -> "I'll"
                else -> word
            }
        })
        s.cursorWantsShift = true
        s.onCursorWantsShift(true)
        assertEquals(KeyboardMode.UPPERCASE, s.mode)
        s.onSwipeResult(listOf("i'm", "i am"))
        assertEquals(listOf("swipe:I'm"), actions.log)
        assertEquals(listOf("I'm", "I am"), s.swipeAlternatives)
    }

    @Test
    fun swipeResult_capitalisesIButNotItsContractionTwice() {
        val s = state(displayForm = { word ->
            if (word == "i") "I" else word
        })
        s.onSwipeResult(listOf("i", "a"))
        assertEquals(listOf("swipe:I"), actions.log)
    }

    // A12: a tap that drifted far enough to be recognised as a swipe types the
    // letter it began on, cased exactly as a tap on that key would be.
    @Test
    fun shortGesture_commitsTheLetterItStartedOnWithShiftApplied() {
        val s = state()
        s.onKey(KeyType.Shift)
        s.onShortGestureLetter('h' - 'a')
        assertEquals(listOf("text:H"), actions.log)
        assertEquals(KeyboardMode.LOWERCASE, s.mode)
    }

    @Test
    fun shortGesture_ignoresKeysThatAreNotLetters() {
        val s = state()
        s.onShortGestureLetter(-1)
        s.onShortGestureLetter(26)
        assertTrue(actions.log.isEmpty())
    }
}
