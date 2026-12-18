package io.github.xxparthparekhxx.composekeyboard.service

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.view.KeyEvent
import android.view.inputmethod.CompletionInfo
import android.view.inputmethod.CorrectionInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputContentInfo
import io.github.xxparthparekhxx.composekeyboard.data.InlineChipSpec
import io.github.xxparthparekhxx.composekeyboard.data.SwipeDictionaryTest
import java.io.File
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/**
 * Tests the editing and selection-tracking logic of [ComposeInputMethodService]:
 * whole-word backspace after a swipe, grapheme-cluster deletes, raw-key (terminal)
 * fields, the [io.github.xxparthparekhxx.composekeyboard.data.SelectionTracker]
 * echo-vs-external-move distinction, and the API 30+ inline-suggestion request.
 *
 * The service runs under Robolectric via [Robolectric.buildService]. The framework
 * normally installs the client [InputConnection] inside `InputMethodService.doStartInput`,
 * which is package-private, so [attachInput] sets the same framework fields
 * (`mStartedInputConnection` / `mInputEditorInfo`) via reflection.
 *
 * The dictionary/decoder that `onCreate` loads on a background thread is never
 * waited on or asserted against; these tests only exercise the foreground edit
 * path, which the async load cannot affect.
 */
@RunWith(RobolectricTestRunner::class)
class ComposeInputMethodServiceTest {

    private lateinit var controller: ServiceController<ComposeInputMethodService>
    private lateinit var service: ComposeInputMethodService

    @get:Rule
    val tmp = TemporaryFolder()

    @Before
    fun setUp() {
        controller = Robolectric.buildService(ComposeInputMethodService::class.java).create()
        service = controller.get()
    }

    @After
    fun tearDown() {
        controller.destroy()
    }

    // ---------------------------------------------------------------------
    // 1. Swipe commit + whole-word backspace
    // ---------------------------------------------------------------------

    @Test
    fun backspace_afterSwipe_commitRemovesWholeWordAndSpace() {
        val fake = FakeInputConnection()
        fake.seed("hi")
        val info = textFieldInfo(caret = 2)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        // The caret sits right after "hi", so the decoder word needs its own space.
        service.commitSwipeWord("there")
        assertEquals("hi there", fake.text)
        assertEquals(listOf(" there"), fake.committedTexts)
        assertEquals(1, fake.batchBegins)
        assertEquals(1, fake.batchEnds)

        // First backspace after the gesture takes the word plus the inserted space.
        service.handleDelete()
        assertEquals(listOf(6 to 0), fake.deletions)
        assertEquals("hi", fake.text)

        // The swipe state is consumed: the next delete is an ordinary one-unit delete.
        service.handleDelete()
        assertEquals(listOf(6 to 0, 1 to 0), fake.deletions)
        assertEquals("h", fake.text)
    }

    // ---------------------------------------------------------------------
    // 2. Grapheme-cluster deletes on plain text
    // ---------------------------------------------------------------------

    @Test
    fun backspace_normalText_removesSingleGrapheme() {
        val fake = FakeInputConnection()
        fake.seed("hi")
        val info = textFieldInfo(caret = 2)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        service.handleDelete()
        assertEquals(listOf(1 to 0), fake.deletions)
        assertEquals("h", fake.text)

        // An emoji is a surrogate pair: one cluster, two UTF-16 units.
        val emojiFake = FakeInputConnection()
        emojiFake.seed("h👍")
        val emojiInfo = textFieldInfo(caret = 3)
        attachInput(emojiFake, emojiInfo)
        service.onStartInputView(emojiInfo, false)

        service.handleDelete()
        assertEquals(listOf(2 to 0), emojiFake.deletions)
        assertEquals("h", emojiFake.text)
    }

    // ---------------------------------------------------------------------
    // 3. Raw-key editors (terminals)
    // ---------------------------------------------------------------------

    @Test
    fun backspace_terminalField_neverCallsDeleteSurrounding() {
        val fake = FakeInputConnection()
        fake.seed("")
        val info = terminalFieldInfo()
        attachInput(fake, info)
        service.onStartInputView(info, false)

        service.handleDelete()

        // A terminal has no text buffer: the delete must go out as a key event,
        // never as deleteSurroundingText (or a text commit).
        assertTrue("deleteSurroundingText must not be called", fake.deletions.isEmpty())
        assertTrue("commitText must not be called", fake.committedTexts.isEmpty())
        assertEquals(
            listOf(KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_DEL),
            fake.sentKeyCodes
        )
    }

    // ---------------------------------------------------------------------
    // 4. Selection echoes of our own edits
    // ---------------------------------------------------------------------

    @Test
    fun selectionEcho_isNotCountedAsExternalMove() {
        val fake = FakeInputConnection()
        fake.seed("hi")
        val info = textFieldInfo(caret = 2)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        service.commitSwipeWord("there")

        // Our commit moved the caret from 2 to 8; the editor reports that move as
        // an update. It matches the tracker's prediction, so it is our echo.
        service.onUpdateSelection(2, 2, 8, 8, -1, -1)

        // If the echo had been misclassified as an external move, the swipe state
        // would have been cleared and this delete would remove only one unit.
        service.handleDelete()
        assertEquals(listOf(6 to 0), fake.deletions)
        assertEquals("hi", fake.text)
    }

    // ---------------------------------------------------------------------
    // 5. A real external caret move invalidates the swipe state
    // ---------------------------------------------------------------------

    @Test
    fun externalCaretMove_resetsSwipeState() {
        val fake = FakeInputConnection()
        fake.seed("hi")
        val info = textFieldInfo(caret = 2)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        service.commitSwipeWord("there")

        // The user taps the start of the line: old=(8,8) is where our commit left
        // the caret, new=(0,0) is nowhere near the prediction.
        service.onUpdateSelection(8, 8, 0, 0, -1, -1)

        // The swipe state is gone, so this is an ordinary one-grapheme delete.
        service.handleDelete()
        assertEquals(listOf(1 to 0), fake.deletions)
        assertEquals("hi ther", fake.text)
    }

    // ---------------------------------------------------------------------
    // 6. Inline suggestion request (API 30+)
    // ---------------------------------------------------------------------

    // `android.widget.inline.*` exists only on API 30+, while the default
    // Robolectric SDK for this suite resolves to the framework floor (API 23,
    // because unit tests cannot read the app manifest to learn targetSdk).
    // This test pins SDK 35 — the newest SDK this Robolectric version runs on
    // the project's Java 17 (SDK 36+ requires Java 21).
    @Test
    @Config(sdk = [35])
    fun inlineSuggestionsRequest_specMatchesChipDpBounds() {
        val raw = service.onCreateInlineSuggestionsRequest(Bundle())
        assertNotNull(raw)
        val request = raw!!

        assertEquals(6, request.maxSuggestionCount)
        val specs = request.inlinePresentationSpecs
        assertEquals(6, specs.size)

        val density = service.resources.displayMetrics.density
        val minWidth = (InlineChipSpec.MIN_WIDTH_DP * density).toInt()
        val maxWidth = (InlineChipSpec.MAX_WIDTH_DP * density).toInt()
        val height = (InlineChipSpec.HEIGHT_DP * density).toInt()
        assertTrue(minWidth < maxWidth)

        for (spec in specs) {
            assertEquals(minWidth, spec.minSize.width)
            assertEquals(height, spec.minSize.height)
            assertEquals(maxWidth, spec.maxSize.width)
            assertEquals(height, spec.maxSize.height)
        }
    }

    // ---------------------------------------------------------------------
    // 7. Action and Enter handling (handleAction / handleEditorAction)
    // ---------------------------------------------------------------------

    @Test
    fun action_specificImeAction_callsPerformEditorAction() {
        val fake = FakeInputConnection()
        val info = textFieldInfo(caret = 0)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        val actions = listOf(
            EditorInfo.IME_ACTION_SEARCH,
            EditorInfo.IME_ACTION_GO,
            EditorInfo.IME_ACTION_SEND,
            EditorInfo.IME_ACTION_DONE,
            EditorInfo.IME_ACTION_NEXT
        )
        for (action in actions) {
            service.handleAction(action)
        }

        assertEquals(actions, fake.performedActions)
        assertTrue("No raw key events should be sent for handled actions", fake.sentKeyCodes.isEmpty())
    }

    @Test
    fun action_unspecifiedOrNone_sendsEnterKeyEvent() {
        val fake = FakeInputConnection()
        val info = textFieldInfo(caret = 0)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        service.handleAction(EditorInfo.IME_ACTION_UNSPECIFIED)
        assertEquals(
            listOf(KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_ENTER),
            fake.sentKeyCodes
        )
        assertTrue(fake.performedActions.isEmpty())

        service.handleAction(EditorInfo.IME_ACTION_NONE)
        assertEquals(
            listOf(
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_ENTER
            ),
            fake.sentKeyCodes
        )
        assertTrue(fake.performedActions.isEmpty())
    }

    @Test
    fun action_flushesTypedWordAndClearsSwipeState() {
        val fake = FakeInputConnection()
        val info = textFieldInfo(caret = 0)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        // Commit a swipe word, then type some letters into the typed word tracker.
        service.commitSwipeWord("hello")
        service.handleTextInput("c")
        service.handleTextInput("a")
        service.handleTextInput("t")
        assertEquals("hello cat", fake.text)

        // Triggering an action flushes the typed word and resets lastSwipeCommit.
        service.handleAction(EditorInfo.IME_ACTION_DONE)
        assertEquals(listOf(EditorInfo.IME_ACTION_DONE), fake.performedActions)

        // Because lastSwipeCommit was cleared, backspace is a single grapheme delete,
        // not a whole-word delete.
        service.handleDelete()
        assertEquals(listOf(1 to 0), fake.deletions)
        assertEquals("hello ca", fake.text)
    }

    @Test
    fun onStartInputView_derivesCurrentImeActionFromImeOptions() {
        val fake = FakeInputConnection()

        // Standard actions
        val searchInfo = EditorInfo().apply { imeOptions = EditorInfo.IME_ACTION_SEARCH }
        attachInput(fake, searchInfo)
        service.onStartInputView(searchInfo, false)
        assertEquals(EditorInfo.IME_ACTION_SEARCH, service.currentImeAction)

        val goInfo = EditorInfo().apply { imeOptions = EditorInfo.IME_ACTION_GO }
        attachInput(fake, goInfo)
        service.onStartInputView(goInfo, false)
        assertEquals(EditorInfo.IME_ACTION_GO, service.currentImeAction)

        // Multi-line editor flag suppresses action
        val multiLineInfo = EditorInfo().apply {
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_ENTER_ACTION
        }
        attachInput(fake, multiLineInfo)
        service.onStartInputView(multiLineInfo, false)
        assertEquals(EditorInfo.IME_ACTION_UNSPECIFIED, service.currentImeAction)

        // IME_ACTION_NONE resolves to UNSPECIFIED
        val noneInfo = EditorInfo().apply { imeOptions = EditorInfo.IME_ACTION_NONE }
        attachInput(fake, noneInfo)
        service.onStartInputView(noneInfo, false)
        assertEquals(EditorInfo.IME_ACTION_UNSPECIFIED, service.currentImeAction)

        // Null info defaults to UNSPECIFIED
        attachInput(fake, null)
        service.onStartInputView(null, false)
        assertEquals(EditorInfo.IME_ACTION_UNSPECIFIED, service.currentImeAction)
    }

    // ---------------------------------------------------------------------
    // 8. Swipe commit and follow-up typing flow
    // ---------------------------------------------------------------------

    @Test
    fun commitSwipeWord_withoutPrecedingTextOrAfterWordOpening_doesNotInsertSpace() {
        val fake = FakeInputConnection()
        val info = textFieldInfo(caret = 0)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        // 1. Empty field: no leading space needed
        service.commitSwipeWord("hello")
        assertEquals("hello", fake.text)
        assertEquals(listOf("hello"), fake.committedTexts)

        // 2. After opening bracket: no space
        fake.seed("(")
        service.commitSwipeWord("world")
        assertEquals("(world", fake.text)
        assertEquals(listOf("hello", "world"), fake.committedTexts)

        // 3. After trailing space: no extra space
        fake.seed("hi ")
        service.commitSwipeWord("there")
        assertEquals("hi there", fake.text)
        assertEquals(listOf("hello", "world", "there"), fake.committedTexts)
    }

    @Test
    fun commitSwipeWord_whenViewHidden_isDropped() {
        val fake = FakeInputConnection()
        val info = textFieldInfo(caret = 0)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        // Simulate keyboard window closing before late async decode finishes
        service.onFinishInputView(false)

        service.commitSwipeWord("ghost")
        assertTrue(fake.committedTexts.isEmpty())
        assertTrue(fake.text.isEmpty())
    }

    @Test
    fun handleTextInput_afterSwipeCommit_insertsSpaceBeforeLettersOnly() {
        val fake = FakeInputConnection()
        val info = textFieldInfo(caret = 0)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        // Swipe a word
        service.commitSwipeWord("hello")
        assertEquals("hello", fake.text)

        // Typing a letter after a swipe automatically inserts a separating space
        service.handleTextInput("w")
        assertEquals("hello w", fake.text)
        assertEquals(listOf("hello", " w"), fake.committedTexts)

        // Subsequent letters in the same word do not insert space
        service.handleTextInput("o")
        assertEquals("hello wo", fake.text)
        assertEquals(listOf("hello", " w", "o"), fake.committedTexts)

        // Swipe another word
        service.commitSwipeWord("there")
        assertEquals("hello wo there", fake.text)

        // Typing punctuation attaches directly to the swiped word without space
        service.handleTextInput(".")
        assertEquals("hello wo there.", fake.text)
        assertEquals(listOf("hello", " w", "o", " there", "."), fake.committedTexts)

        // Swipe a third word
        service.commitSwipeWord("friend")
        assertEquals("hello wo there. friend", fake.text)

        // Typing a space directly commits a single space without duplication
        service.handleTextInput(" ")
        assertEquals("hello wo there. friend ", fake.text)
    }

    @Test
    fun replaceSwipeWord_swapsCommittedWordAndUpdatesDeleteState() {
        val fake = FakeInputConnection()
        fake.seed("see ")
        val info = textFieldInfo(caret = 4)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        // Initial swipe commit
        service.commitSwipeWord("helo")
        assertEquals("see helo", fake.text)

        // User picks "hello" from the suggestion strip
        service.replaceSwipeWord("hello")
        assertEquals("see hello", fake.text)
        assertEquals(listOf(4 to 0), fake.deletions)

        // Backspace after replacement takes the full replaced word
        service.handleDelete()
        assertEquals("see ", fake.text)
        assertEquals(listOf(4 to 0, 5 to 0), fake.deletions)
    }

    @Test
    fun commitSuggestion_replacesCurrentWordWithWordAndTrailingSpace() {
        val fake = FakeInputConnection()
        fake.seed("see comp")
        val info = textFieldInfo(caret = 8)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        // The word at the caret is read back from the editor on start.
        assertEquals("comp", service.currentWord)
        assertEquals("see", service.previousWord)

        service.commitSuggestion("compose")
        assertEquals("see compose ", fake.text)
        assertEquals(listOf(4 to 0), fake.deletions)
        assertEquals(listOf("compose "), fake.committedTexts)
        assertEquals("", service.currentWord)
        assertEquals("compose", service.previousWord)
    }

    @Test
    fun commitSuggestion_withStalePrefix_isIgnored() {
        val fake = FakeInputConnection()
        fake.seed("see comp")
        val info = textFieldInfo(caret = 8)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        // The app rewrote the field without reporting a selection change.
        fake.seed("see other")
        service.commitSuggestion("compose")
        assertEquals("see other", fake.text)
        assertTrue(fake.deletions.isEmpty())
        assertTrue(fake.committedTexts.isEmpty())
    }

    @Test
    fun commitSuggestion_withoutCurrentWord_appendsPrediction() {
        val fake = FakeInputConnection()
        fake.seed("good ")
        val info = textFieldInfo(caret = 5)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        assertEquals("", service.currentWord)
        assertEquals("good", service.previousWord)

        service.commitSuggestion("morning")
        assertEquals("good morning ", fake.text)
        assertTrue(fake.deletions.isEmpty())
    }

    // T4: an e-mail address or a URL is not prose, so a picked word does not
    // get the space that would make "@" or "/" start a new token.
    @Test
    fun commitSuggestion_inAnEmailField_addsNoTrailingSpace() {
        val fake = FakeInputConnection()
        fake.seed("john.sm")
        val info = emailFieldInfo(caret = 7)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        assertEquals("sm", service.currentWord)

        service.commitSuggestion("small")

        assertEquals("john.small", fake.text)
        assertEquals(listOf("small"), fake.committedTexts)
        assertEquals(10, fake.caret)
    }

    // R1T-5: the picked word stays glued to the address, so it is no context
    // for a next word: a prediction would add the space T4 keeps out.
    @Test
    fun commitSuggestion_inAnEmailOrUrlField_leavesNoNextWordContext() {
        val fake = FakeInputConnection()
        fake.seed("john.sm")
        val email = emailFieldInfo(caret = 7)
        attachInput(fake, email)
        service.onStartInputView(email, false)
        service.commitSuggestion("small")
        assertEquals("john.small", fake.text)
        assertNull(service.previousWord)

        val url = FakeInputConnection()
        url.seed("example.co")
        val uri = uriFieldInfo(caret = 10)
        attachInput(url, uri)
        service.onStartInputView(uri, false)
        service.commitSuggestion("com")
        assertNull(service.previousWord)
    }

    @Test
    fun commitSuggestion_inAUrlField_addsNoTrailingSpace() {
        val fake = FakeInputConnection()
        fake.seed("example.co")
        val info = uriFieldInfo(caret = 10)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        assertEquals("co", service.currentWord)

        service.commitSuggestion("com")

        assertEquals("example.com", fake.text)
        assertEquals(listOf("com"), fake.committedTexts)
    }

    @Test
    fun typedWords_trackCurrentAndPreviousWord() {
        val fake = FakeInputConnection()
        val info = textFieldInfo(caret = 0)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        "hi".forEach { service.handleTextInput(it.toString()) }
        assertEquals("hi", service.currentWord)
        service.handleTextInput(" ")
        assertEquals("", service.currentWord)
        assertEquals("hi", service.previousWord)

        service.handleTextInput("y")
        service.handleDelete()
        assertEquals("", service.currentWord)
        assertEquals("hi", service.previousWord)

        // Punctuation ends the prediction context.
        service.handleTextInput(".")
        assertEquals(null, service.previousWord)
    }

    // NextWordPredictor is a process-wide singleton that also loads the
    // shipped table, so the tests below use made-up words that neither the
    // table nor any other test contains.

    @Test
    fun typedWordPairs_areLearnedAndPredicted() {
        val fake = FakeInputConnection()
        val info = textFieldInfo(caret = 0)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        // A pair only counts once seen twice (S4), so type it twice.
        repeat(2) {
            "glorpy snarfle ".forEach { service.handleTextInput(it.toString()) }
        }
        assertEquals(listOf("snarfle"), service.nextWordPredictor.predict("glorpy"))
    }

    @Test
    fun typedWordPairs_areNotLearnedInIncognitoFields() {
        val fake = FakeInputConnection()
        val info = textFieldInfo(caret = 0).apply {
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        attachInput(fake, info)
        service.onStartInputView(info, false)

        "zibbly plonk ".forEach { service.handleTextInput(it.toString()) }
        assertTrue(service.nextWordPredictor.predict("zibbly").isEmpty())
    }

    // T9: an address typed by hand is not vocabulary for other apps, so the
    // e-mail, URL and no-suggestion fields teach nothing.
    @Test
    fun typedWords_inAnEmailField_areNotLearned() {
        val fake = FakeInputConnection()
        val info = emailFieldInfo(caret = 0)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.swipeDictionary = SwipeDictionaryTest.createTestDictionary()

        // Twice: one sighting is below both the promotion and the pair
        // thresholds, so it would pass even where learning ran (R1T-3).
        repeat(2) { "quazzle frobnic ".forEach { service.handleTextInput(it.toString()) } }

        assertEquals(0, service.swipeDictionary.scoreOf("quazzle"))
        assertTrue(service.nextWordPredictor.predict("quazzle").isEmpty())
    }

    @Test
    fun typedWords_inAUrlField_areNotLearned() {
        val fake = FakeInputConnection()
        val info = uriFieldInfo(caret = 0)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.swipeDictionary = SwipeDictionaryTest.createTestDictionary()

        // Twice: one sighting is below both the promotion and the pair
        // thresholds, so it would pass even where learning ran (R1T-3).
        repeat(2) { "quibble flarnic ".forEach { service.handleTextInput(it.toString()) } }

        assertEquals(0, service.swipeDictionary.scoreOf("quibble"))
        assertTrue(service.nextWordPredictor.predict("quibble").isEmpty())
    }

    @Test
    fun typedWords_inAFieldWithNoSuggestions_areNotLearned() {
        val fake = FakeInputConnection()
        val info = textFieldInfo(caret = 0).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.swipeDictionary = SwipeDictionaryTest.createTestDictionary()

        // Twice: one sighting is below both the promotion and the pair
        // thresholds, so it would pass even where learning ran (R1T-3).
        repeat(2) { "snorkle blorptic ".forEach { service.handleTextInput(it.toString()) } }

        assertEquals(0, service.swipeDictionary.scoreOf("snorkle"))
        assertTrue(service.nextWordPredictor.predict("snorkle").isEmpty())
    }

    @Test
    fun backspace_afterSwipe_restoresPreviousWordAndForgetsPair() {
        val fake = FakeInputConnection()
        fake.seed("quazzle ")
        val info = textFieldInfo(caret = 8)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        // A pair only counts once seen twice (S4). Swipe once, then bump the
        // pair count directly so it passes the threshold.
        service.commitSwipeWord("mourning")
        service.nextWordPredictor.learn("quazzle", "mourning")
        assertEquals(listOf("mourning"), service.nextWordPredictor.predict("quazzle"))

        service.handleDelete()
        assertEquals("quazzle ", fake.text)
        assertEquals("quazzle", service.previousWord)
        assertTrue(service.nextWordPredictor.predict("quazzle").isEmpty())
    }

    // T1: a swiped word is committed without a trailing space, so the
    // prediction picked straight after it must bring its own.
    @Test
    fun commitSuggestion_afterASwipedWord_insertsTheMissingSpace() {
        val fake = FakeInputConnection()
        fake.seed("hi ")
        val info = textFieldInfo(caret = 3)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        service.commitSwipeWord("there")
        assertEquals("hi there", fake.text)
        assertEquals("there", service.previousWord)

        // The alternatives were cleared by a tap on the selected one, so the
        // strip shows predictions and the caret sits right after "there".
        service.commitSuggestion("is")

        assertEquals("hi there is ", fake.text)
        assertEquals(listOf("there", " is "), fake.committedTexts)
        assertEquals("is", service.previousWord)
    }

    // T1: taking back a swiped word leaves the caret inside the word before it,
    // so typing on continues that word instead of starting a new one.
    @Test
    fun backspace_afterSwipe_rereadsTheWordTheCaretLandsIn() {
        val fake = FakeInputConnection()
        fake.seed("hi ")
        val info = textFieldInfo(caret = 3)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        service.commitSwipeWord("there")
        service.commitSwipeWord("you")
        assertEquals("hi there you", fake.text)

        service.handleDelete()
        assertEquals("hi there", fake.text)
        assertEquals("there", service.currentWord)

        service.handleTextInput("s")
        assertEquals("theres", service.currentWord)
        service.handleTextInput(" ")
        // No (there, s) pair: "s" continued "there", it did not follow it.
        assertFalse(service.nextWordPredictor.predict("there").contains("s"))
    }

    // T7: a gesture with the caret just before a word keeps the two apart, the
    // way a picked suggestion already does.
    @Test
    fun commitSwipeWord_beforeAnExistingWord_insertsTheTrailingSpace() {
        val fake = FakeInputConnection()
        fake.seed("hello world")
        fake.caret = 6
        val info = textFieldInfo(caret = 6)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        service.commitSwipeWord("big")

        assertEquals("hello big world", fake.text)
        assertEquals(listOf("big "), fake.committedTexts)
        assertEquals(10, fake.caret)
    }

    // T7: the whole-word backspace must take back exactly what the gesture put
    // in, the trailing space included.
    @Test
    fun backspace_afterSwipeBeforeAWord_removesTheTrailingSpaceToo() {
        val fake = FakeInputConnection()
        fake.seed("hello world")
        fake.caret = 6
        val info = textFieldInfo(caret = 6)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.commitSwipeWord("big")

        service.handleDelete()

        assertEquals("hello world", fake.text)
        assertEquals(listOf(4 to 0), fake.deletions)
    }

    // T7: picking another alternative after such a swipe still swaps the word
    // and its trailing space, not just the letters.
    @Test
    fun replaceSwipeWord_beforeAWord_keepsTheTrailingSpace() {
        val fake = FakeInputConnection()
        fake.seed("hello world")
        fake.caret = 6
        val info = textFieldInfo(caret = 6)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.commitSwipeWord("big")

        service.replaceSwipeWord("huge")

        assertEquals("hello huge world", fake.text)
        assertEquals(listOf(4 to 0), fake.deletions)
        assertEquals(listOf("big ", "huge "), fake.committedTexts)
    }

    // R1T-4: the trailing space a gesture adds before a word is an automatic
    // space like the one after a picked word: closing punctuation goes onto
    // the swiped word and the space stays before the next one ("big. world",
    // not "big .world" or "big.world").
    @Test
    fun punctuationAfterSwipeBeforeAWord_takesBackTheTrailingSpace() {
        val fake = FakeInputConnection()
        fake.seed("hello world")
        fake.caret = 6
        val info = textFieldInfo(caret = 6)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.commitSwipeWord("big")

        service.handleTextInput(".")

        assertEquals("hello big. world", fake.text)
        assertEquals(listOf(1 to 0), fake.deletions)
        assertEquals(listOf("big ", ". "), fake.committedTexts)
        assertEquals(11, fake.caret)
    }

    // R1T-4: a Space tapped out of habit after such a swipe is already there,
    // so it is not typed a second time.
    @Test
    fun spaceAfterSwipeBeforeAWord_isNotDoubled() {
        val fake = FakeInputConnection()
        fake.seed("hello world")
        fake.caret = 6
        val info = textFieldInfo(caret = 6)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.commitSwipeWord("big")

        service.handleTextInput(" ")

        assertEquals("hello big world", fake.text)
        assertEquals(listOf("big "), fake.committedTexts)
        assertEquals(10, fake.caret)
        assertEquals("big", service.previousWord)
    }

    // R2T-2: the punctuation swap before a word leaves "big. |world". That
    // space is still the keyboard's, so the Space nearly everyone taps after
    // a full stop must not double it.
    @Test
    fun spaceAfterPunctuationAfterSwipeBeforeAWord_isNotDoubled() {
        val fake = FakeInputConnection()
        fake.seed("hello world")
        fake.caret = 6
        val info = textFieldInfo(caret = 6)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.commitSwipeWord("big")

        service.handleTextInput(".")
        service.handleTextInput(" ")

        assertEquals("hello big. world", fake.text)
        assertEquals(listOf("big ", ". "), fake.committedTexts)
        assertEquals(11, fake.caret)
    }

    // R2T-2: a second closing mark stacks on the first instead of landing
    // after the space ("big.! world", not "big. !world").
    @Test
    fun secondPunctuationAfterSwipeBeforeAWord_staysOnTheWord() {
        val fake = FakeInputConnection()
        fake.seed("hello world")
        fake.caret = 6
        val info = textFieldInfo(caret = 6)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.commitSwipeWord("big")

        service.handleTextInput(".")
        service.handleTextInput("!")

        assertEquals("hello big.! world", fake.text)
        assertEquals(12, fake.caret)
    }

    // R2T-2: a word picked before another word ends in the keyboard's own
    // space too, so a Space tapped next is absorbed as after a gesture.
    @Test
    fun spaceAfterSuggestionBeforeAWord_isNotDoubled() {
        val fake = FakeInputConnection()
        fake.seed("hello world")
        fake.caret = 6
        val info = textFieldInfo(caret = 6)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.commitSuggestion("big")
        assertEquals("hello big world", fake.text)

        service.handleTextInput(" ")

        assertEquals("hello big world", fake.text)
        assertEquals(listOf("big "), fake.committedTexts)
        assertEquals(10, fake.caret)
        assertEquals("big", service.previousWord)
    }

    // R2T-2: pick before a word, then ".", then Space.
    @Test
    fun spaceAfterPunctuationAfterSuggestionBeforeAWord_isNotDoubled() {
        val fake = FakeInputConnection()
        fake.seed("hello world")
        fake.caret = 6
        val info = textFieldInfo(caret = 6)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.commitSuggestion("big")

        service.handleTextInput(".")
        service.handleTextInput(" ")

        assertEquals("hello big. world", fake.text)
        assertEquals(listOf("big ", ". "), fake.committedTexts)
        assertEquals(11, fake.caret)
    }

    // R2T-2: the double-space full stop still works after the first Space
    // was absorbed: the second one turns the space into ". ".
    @Test
    fun doubleSpacePeriod_afterAnAbsorbedSpaceBeforeAWord_endsTheSentence() {
        val fake = FakeInputConnection()
        fake.seed("hello world")
        fake.caret = 6
        val info = textFieldInfo(caret = 6)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.commitSuggestion("big")
        service.handleTextInput(" ")

        service.handleDoubleSpacePeriod()

        assertEquals("hello big. world", fake.text)
        assertEquals(11, fake.caret)
    }

    // R2T-2: at the end of the text nothing follows the automatic space, and
    // a Space tapped after a picked word is typed as it always was.
    @Test
    fun spaceAfterSuggestionAtTheEnd_isTypedAsBefore() {
        val fake = FakeInputConnection()
        fake.seed("hel")
        val info = textFieldInfo(caret = 3)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.commitSuggestion("hello")

        service.handleTextInput(" ")

        assertEquals("hello  ", fake.text)
        assertEquals(listOf("hello ", " "), fake.committedTexts)
    }

    // R3T-3: a digit, "@", "#", a bracket or an emoji after the caret starts
    // a token just as a letter does. The space a picked word gets before it
    // is the keyboard's own, so a Space tapped next is absorbed.
    @Test
    fun spaceAfterSuggestionBeforeANumberOrAMention_isNotDoubled() {
        for ((start, caret, expected) in listOf(
            Triple("in 2024", 3, "in May 2024"),
            Triple("ping @bob", 5, "ping May @bob")
        )) {
            val fake = FakeInputConnection()
            fake.seed(start)
            fake.caret = caret
            val info = textFieldInfo(caret = caret)
            attachInput(fake, info)
            service.onStartInputView(info, false)
            service.commitSuggestion("May")
            assertEquals(expected, fake.text)

            service.handleTextInput(" ")

            assertEquals(expected, fake.text)
            assertEquals(caret + 4, fake.caret)
        }
    }

    // R3T-3: the punctuation swap keeps the space before a number.
    @Test
    fun punctuationAfterSuggestionBeforeANumber_keepsTheSpace() {
        val fake = FakeInputConnection()
        fake.seed("in 2024")
        fake.caret = 3
        val info = textFieldInfo(caret = 3)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.commitSuggestion("May")

        service.handleTextInput(".")

        assertEquals("in May. 2024", fake.text)
        assertEquals(8, fake.caret)
    }

    // R3T-3: a gesture before a number gets its trailing space, as a picked
    // word does (T7).
    @Test
    fun swipeBeforeANumber_isNotGluedToIt() {
        val fake = FakeInputConnection()
        fake.seed("in 2024")
        fake.caret = 3
        val info = textFieldInfo(caret = 3)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        service.commitSwipeWord("May")

        assertEquals("in May 2024", fake.text)
        assertEquals(7, fake.caret)
    }

    // R3T-3: closing punctuation after the caret starts no token, so a gesture
    // gets no trailing space and a Space tapped next is typed.
    @Test
    fun swipeBeforeAClosingBracket_addsNoTrailingSpace() {
        val fake = FakeInputConnection()
        fake.seed("(hello)")
        fake.caret = 6
        val info = textFieldInfo(caret = 6)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        service.commitSwipeWord("big")
        assertEquals("(hello big)", fake.text)
        service.handleTextInput(" ")

        assertEquals("(hello big )", fake.text)
        assertEquals(11, fake.caret)
    }

    // R1T-2: taking a swiped word back leaves the caret at the end of the word
    // before it. Swiping again must pair the new word with that word, not with
    // the one before it.
    @Test
    fun reswipe_afterTakingBackASwipedWord_learnsThePairWithTheWordBeforeIt() {
        val fake = FakeInputConnection()
        fake.seed("plinth ")
        val info = textFieldInfo(caret = 7)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        service.commitSwipeWord("vorpal")
        service.commitSwipeWord("yup")
        service.handleDelete()
        assertEquals("plinth vorpal", fake.text)

        // One sighting from before, so the re-swipe's pair is the second (S4).
        service.nextWordPredictor.learn("vorpal", "gimble")
        service.nextWordPredictor.learn("plinth", "gimble")
        service.commitSwipeWord("gimble")

        assertEquals("plinth vorpal gimble", fake.text)
        assertEquals(listOf("gimble"), service.nextWordPredictor.predict("vorpal"))
        assertFalse(service.nextWordPredictor.predict("plinth").contains("gimble"))
        assertEquals("gimble", service.previousWord)
        val commit = ReflectionHelpers.getField<Any>(service, "lastSwipeCommit")
        assertEquals("vorpal", ReflectionHelpers.getField<String>(commit, "previous"))
    }

    // R2T-5: an apostrophe right after a word closes it (a possessive or a
    // closing quote), so the next word gets its space. Only one with no word
    // before it opens a quotation and takes the word without one. After a
    // one-letter word it is an elision and takes the word too (R3T-1). A
    // straight double quote opens and closes by the same rule (R3T-2).
    @Test
    fun swipe_afterAnApostrophe_isSpacedOnlyWhenTheApostropheClosesAWord() {
        val cases = listOf(
            Triple("my dogs'", "bowl", "my dogs' bowl"),
            Triple("'hello'", "bowl", "'hello' bowl"),
            Triple("say '", "bowl", "say 'bowl"),
            Triple("'", "bowl", "'bowl"),
            Triple("my dogs’", "bowl", "my dogs’ bowl"),
            Triple("say ’", "bowl", "say ’bowl"),
            Triple("o'", "clock", "o'clock"),
            Triple("at o'", "clock", "at o'clock"),
            Triple("O'", "Brien", "O'Brien"),
            Triple("y’", "all", "y’all"),
            Triple("He said \"hi\"", "then", "He said \"hi\" then"),
            Triple("say \"", "hi", "say \"hi"),
            Triple("\"", "hi", "\"hi")
        )
        for ((start, word, expected) in cases) {
            val fake = FakeInputConnection()
            fake.seed(start)
            val info = textFieldInfo(caret = start.length)
            attachInput(fake, info)
            service.onStartInputView(info, false)

            service.commitSwipeWord(word)

            assertEquals(expected, fake.text)
        }
    }

    // R2T-5: dictation decides its leading space the same way.
    @Test
    fun commitDictation_afterAPossessive_addsTheSpace() {
        val fake = FakeInputConnection()
        fake.seed("my dogs'")
        val info = textFieldInfo(caret = 8)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        service.commitDictation("bowl")

        assertEquals("my dogs' bowl", fake.text)
    }

    // R3T-1, R3T-2: dictation after an elision is glued to it, and after a
    // closing straight double quote it is spaced.
    @Test
    fun commitDictation_afterAnElisionOrAClosingDoubleQuote_spacesByTheSameRule() {
        for ((start, expected) in listOf("o'" to "o'clock", "said \"hi\"" to "said \"hi\" clock")) {
            val fake = FakeInputConnection()
            fake.seed(start)
            val info = textFieldInfo(caret = start.length)
            attachInput(fake, info)
            service.onStartInputView(info, false)

            service.commitDictation("clock")

            assertEquals(expected, fake.text)
        }
    }

    // R2T-5: with the space now inserted, the word re-read before the caret
    // ("zorbs'") is what the swipe follows. The pair is stored under the
    // normalized word, never under the one with the apostrophe.
    @Test
    fun swipe_afterAPossessive_pairsWithTheNormalizedWord() {
        val fake = FakeInputConnection()
        fake.seed("my zorbs'")
        val info = textFieldInfo(caret = 9)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        assertEquals("zorbs'", service.currentWord)

        // One sighting from before, so the gesture's pair is the second (S4).
        service.nextWordPredictor.learn("zorbs", "bowlix")
        service.commitSwipeWord("bowlix")

        assertEquals("my zorbs' bowlix", fake.text)
        assertEquals(listOf("bowlix"), service.nextWordPredictor.predict("zorbs"))
        assertTrue(service.nextWordPredictor.predict("my").none { it == "bowlix" })
    }

    // R2T-4: taking back a swiped word re-reads the word before it, which is
    // not the user's typing. Deleting that word and typing another in its
    // place is, so the new word and its pair are learned.
    @Test
    fun wordRetypedAfterDeletingAReReadWord_isLearned() {
        val fake = FakeInputConnection()
        val info = textFieldInfo(caret = 0)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.swipeDictionary = SwipeDictionaryTest.loadedDictionary(tmp.root, "wombix\t100\n")

        service.commitSwipeWord("skorp")
        service.commitSwipeWord("trindle")
        service.commitSwipeWord("yup")
        service.handleDelete()
        assertEquals("trindle", service.currentWord)
        repeat("trindle".length) { service.handleDelete() }
        assertEquals("skorp ", fake.text)

        // One sighting from before, so the retyped pair is the second (S4).
        service.nextWordPredictor.learn("skorp", "wombix")
        "wombix ".forEach { service.handleTextInput(it.toString()) }

        assertEquals("skorp wombix ", fake.text)
        assertTrue(service.swipeDictionary.scoreOf("wombix") > 100)
        assertTrue(service.nextWordPredictor.predict("skorp").contains("wombix"))
    }

    // R3T-4: the usual correction is to backspace part of the word before and
    // retype the rest. Letters typed onto a re-read word make it the user's
    // own, so the corrected word and its pair are learned.
    @Test
    fun reReadWordPartlyDeletedAndRetyped_isLearned() {
        val fake = FakeInputConnection()
        val info = textFieldInfo(caret = 0)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.swipeDictionary = SwipeDictionaryTest.loadedDictionary(tmp.root, "their\t100\n")

        service.commitSwipeWord("hi")
        service.commitSwipeWord("there")
        service.commitSwipeWord("yup")
        service.handleDelete()
        assertEquals("there", service.currentWord)
        repeat(2) { service.handleDelete() }
        assertEquals("hi the", fake.text)

        // One sighting from before, so the corrected pair is the second (S4).
        service.nextWordPredictor.learn("hi", "their")
        "ir ".forEach { service.handleTextInput(it.toString()) }

        assertEquals("hi their ", fake.text)
        assertTrue(service.swipeDictionary.scoreOf("their") > 100)
        assertTrue(service.nextWordPredictor.predict("hi").contains("their"))
    }

    // R3T-4: with the caret moved to the end of an existing word, letters
    // typed there extend it, and the extended word is learned.
    @Test
    fun reReadWordExtendedAtTheCaret_isLearned() {
        val fake = FakeInputConnection()
        fake.seed("say hel")
        val info = textFieldInfo(caret = 7)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.swipeDictionary = SwipeDictionaryTest.loadedDictionary(tmp.root, "hello\t100\n")
        assertEquals("hel", service.currentWord)

        "lo ".forEach { service.handleTextInput(it.toString()) }

        assertEquals("say hello ", fake.text)
        assertTrue(service.swipeDictionary.scoreOf("hello") > 100)
    }

    // R3T-4: how a re-read word's first letter was cased is unknown, so its
    // leading capital is not learned as the word's display form.
    @Test
    fun reReadWordExtended_doesNotLearnItsLeadingCapital() {
        val fake = FakeInputConnection()
        fake.seed("Hi. Hel")
        val info = textFieldInfo(caret = 7)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.swipeDictionary = SwipeDictionaryTest.loadedDictionary(tmp.root, "hello\t100\n")

        "lo ".forEach { service.handleTextInput(it.toString()) }

        assertTrue(service.swipeDictionary.scoreOf("hello") > 100)
        assertEquals("hello", service.swipeDictionary.getDisplayForm("hello"))
    }

    // R2T-3: with the caret inside a word, the re-read text before it is a
    // fragment. A gesture there must not learn the fragment as a context, nor
    // fall back to the word before it.
    @Test
    fun swipe_withTheCaretInsideAWord_learnsNoPair() {
        val fake = FakeInputConnection()
        fake.seed("skreel plorgen")
        fake.caret = 11
        val info = textFieldInfo(caret = 11)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        assertEquals("plor", service.currentWord)

        // One sighting each from before, so a pair learned here would be the
        // second and show up in predictions (S4).
        service.nextWordPredictor.learn("plor", "wibbet")
        service.nextWordPredictor.learn("skreel", "wibbet")
        service.commitSwipeWord("wibbet")

        assertEquals("skreel plor wibbet gen", fake.text)
        assertTrue(service.nextWordPredictor.predict("plor").isEmpty())
        assertTrue(service.nextWordPredictor.predict("skreel").isEmpty())
        val commit = ReflectionHelpers.getField<Any>(service, "lastSwipeCommit")
        assertNull(ReflectionHelpers.getField<String>(commit, "previous"))
    }

    // R1T-1: edge quotes and apostrophes are not part of a word's casing.
    // Typed mid-sentence, where any casing counts as deliberate, they must
    // not become the way the bare word is shown everywhere.
    @Test
    fun typedWordWithEdgePunctuation_midSentence_doesNotBecomeTheDisplayForm() {
        val fake = FakeInputConnection()
        fake.seed("my ")
        val info = textFieldInfo(caret = 3)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.swipeDictionary = SwipeDictionaryTest.loadedDictionary(tmp.root, "dogs\t150\nhello\t140\n")

        "dogs' bowl said 'hello' to 'Vexlon' ".forEach { service.handleTextInput(it.toString()) }

        assertEquals("dogs", service.swipeDictionary.getDisplayForm("dogs"))
        assertEquals(listOf("dogs"), service.swipeDictionary.getCompletions("dog"))
        assertEquals("hello", service.swipeDictionary.getDisplayForm("hello"))
        assertEquals(listOf("hello"), service.swipeDictionary.getCompletions("hel"))
        // A deliberate capital still counts, without the quotes around it.
        assertEquals("Vexlon", service.swipeDictionary.getDisplayForm("vexlon"))
    }

    // R2T-1: at a sentence start, the capital in 'Hello' is sentence case. The
    // leading quote must not make it look like a capital inside the word.
    @Test
    fun quotedWordAtASentenceStart_doesNotBecomeTheDisplayForm() {
        for (start in listOf("", "Hi. ")) {
            val fake = FakeInputConnection()
            fake.seed(start)
            val info = textFieldInfo(caret = start.length)
            attachInput(fake, info)
            service.onStartInputView(info, false)
            service.swipeDictionary = SwipeDictionaryTest.loadedDictionary(
                tmp.newFolder(), "hello\t140\nsaid\t150\n"
            )

            "'Hello,' she said ".forEach { service.handleTextInput(it.toString()) }

            assertEquals("after \"$start\"", "hello", service.swipeDictionary.getDisplayForm("hello"))
            assertEquals(listOf("hello"), service.swipeDictionary.getCompletions("hel"))
        }
    }

    // R3T-5: a capital right after an opening quote begins quoted speech,
    // even where Android does not see a sentence start: after a comma, or
    // after a curly quote it does not skip.
    @Test
    fun capitalAfterAnOpeningQuote_doesNotBecomeTheDisplayForm() {
        for (typed in listOf("He said, \"Hello.\" ", "‘Hello,’ she said ", "He said, “Hello.” ")) {
            val fake = FakeInputConnection()
            val info = textFieldInfo(caret = 0)
            attachInput(fake, info)
            service.onStartInputView(info, false)
            service.swipeDictionary = SwipeDictionaryTest.loadedDictionary(
                tmp.newFolder(), "hello\t140\nsaid\t150\n"
            )

            typed.forEach { service.handleTextInput(it.toString()) }

            assertEquals("typed \"$typed\"", "hello", service.swipeDictionary.getDisplayForm("hello"))
        }
    }

    // R3T-5: a mid-sentence capital without a quote is still a deliberate name.
    @Test
    fun capitalMidSentenceWithoutAQuote_keepsItsCasing() {
        val fake = FakeInputConnection()
        val info = textFieldInfo(caret = 0)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.swipeDictionary = SwipeDictionaryTest.loadedDictionary(tmp.root, "met\t150\nthere\t150\n")

        repeat(2) { "I met Vexlon there ".forEach { service.handleTextInput(it.toString()) } }

        assertEquals("Vexlon", service.swipeDictionary.getDisplayForm("vexlon"))
    }

    // R2T-1: trimming the quotes must not hide a capital the user did type.
    @Test
    fun quotedWordWithInnerCapital_midSentence_keepsItsCasing() {
        val fake = FakeInputConnection()
        fake.seed("my ")
        val info = textFieldInfo(caret = 3)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.swipeDictionary = SwipeDictionaryTest.loadedDictionary(tmp.root, "trip\t150\n")

        "'McDonald' trip ".forEach { service.handleTextInput(it.toString()) }

        assertEquals("McDonald", service.swipeDictionary.getDisplayForm("mcdonald"))
    }

    @Test
    fun backspace_afterSwipe_whenTextChangedUnreported_deletesOneGraphemeOnly() {
        val fake = FakeInputConnection()
        fake.seed("hi")
        val info = textFieldInfo(caret = 2)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.commitSwipeWord("there")

        // The app rewrote the field without ever reporting a selection change
        // (Termux, some web views): the swiped word is no longer there.
        fake.seed("ok, sent")
        service.handleDelete()

        assertEquals("ok, sen", fake.text)
        assertEquals(listOf(1 to 0), fake.deletions)
    }

    @Test
    fun replaceSwipeWord_whenTextChangedUnreported_isIgnored() {
        val fake = FakeInputConnection()
        fake.seed("see ")
        val info = textFieldInfo(caret = 4)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.commitSwipeWord("helo")

        fake.seed("something else")
        service.replaceSwipeWord("hello")

        assertEquals("something else", fake.text)
        assertTrue(fake.deletions.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 9. Picking a suggestion inside a word (A4)
    // ---------------------------------------------------------------------

    @Test
    fun commitSuggestion_insideWord_replacesTheRestOfTheWordToo() {
        val fake = FakeInputConnection()
        fake.seed("helo world")
        fake.caret = 2 // "he|lo world"
        val info = textFieldInfo(caret = 2)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        assertEquals("he", service.currentWord)

        service.commitSuggestion("hello")

        // Both halves of the old word go in one batched edit, and no second
        // space is added: the space after "helo" is already there, and the
        // caret steps over it.
        assertEquals("hello world", fake.text)
        assertEquals(listOf(2 to 2), fake.deletions)
        assertEquals(listOf("hello"), fake.committedTexts)
        assertEquals(6, fake.caret)
        assertEquals(1, fake.batchBegins)
        assertEquals(1, fake.batchEnds)
        assertEquals("", service.currentWord)
        assertEquals("hello", service.previousWord)
    }

    // L-2: picking a completion must not delete digits or hyphens after the
    // caret unless they are part of the same word.
    @Test
    fun commitSuggestion_keepsDigitsAndHyphensAfterTheCaret() {
        val fake = FakeInputConnection()
        fake.seed("hello-2024")
        fake.caret = 2 // "he|llo-2024"
        val info = textFieldInfo(caret = 2)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        assertEquals("he", service.currentWord)

        service.commitSuggestion("hello")

        // Only the letters of the current word are replaced; "-2024" survives.
        assertEquals("hello -2024", fake.text)
        assertTrue(fake.text.contains("-2024"))
        assertEquals(listOf(2 to 3), fake.deletions)
    }

    @Test
    fun commitSuggestion_beforeClosingPunctuation_addsNoSpace() {
        val fake = FakeInputConnection()
        fake.seed("helo.")
        fake.caret = 4
        val info = textFieldInfo(caret = 4)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        service.commitSuggestion("hello")

        assertEquals("hello.", fake.text)
        assertEquals(listOf("hello"), fake.committedTexts)
        assertEquals(5, fake.caret)
    }

    // ---------------------------------------------------------------------
    // 10. The space after a picked suggestion is an automatic space (A5)
    // ---------------------------------------------------------------------

    @Test
    fun punctuationAfterSuggestion_takesBackTheAutomaticSpace() {
        val fake = FakeInputConnection()
        fake.seed("hel")
        val info = textFieldInfo(caret = 3)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        service.commitSuggestion("hello")
        assertEquals("hello ", fake.text)

        service.handleTextInput(".")

        assertEquals("hello.", fake.text)
        assertEquals(listOf(3 to 0, 1 to 0), fake.deletions)
        assertEquals(listOf("hello ", "."), fake.committedTexts)
        assertEquals(2, fake.batchBegins)
        assertEquals(2, fake.batchEnds)
    }

    // L-1: an opening quote after a picked word keeps the automatic space;
    // only genuine closing punctuation swaps it back.
    @Test
    fun quoteAfterSuggestion_keepsTheAutomaticSpace() {
        val fake = FakeInputConnection()
        fake.seed("hel")
        val info = textFieldInfo(caret = 3)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        service.commitSuggestion("hello")   // "hello "
        val deletionsBefore = fake.deletions.size
        service.handleTextInput("\"")       // opening quote: keep the space

        assertEquals("hello \"", fake.text)
        assertEquals(listOf("hello ", "\""), fake.committedTexts)
        // No extra deletion for the quote: the automatic space is kept.
        assertEquals(deletionsBefore, fake.deletions.size)
    }

    @Test
    fun quoteDirectlyAfterWord_appendsWithoutSpace() {
        val fake = FakeInputConnection()
        fake.seed("he said")
        val info = textFieldInfo(caret = 8)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        assertEquals("said", service.currentWord)

        service.handleTextInput("\"")

        assertEquals("he said\"", fake.text)
        assertEquals(listOf("\""), fake.committedTexts)
    }

    @Test
    fun spaceAfterSuggestion_isReplacedByTheSentenceBreak() {
        val fake = FakeInputConnection()
        fake.seed("hel")
        val info = textFieldInfo(caret = 3)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.commitSuggestion("hello")

        service.handleDoubleSpacePeriod()

        assertEquals("hello. ", fake.text)
        assertEquals(listOf(3 to 0, 1 to 0), fake.deletions)
        assertEquals(listOf("hello ", ". "), fake.committedTexts)
        assertEquals(2, fake.batchBegins)
        assertEquals(2, fake.batchEnds)
    }

    @Test
    fun sentenceBreak_withoutASpaceBeforeTheCaret_deletesNothing() {
        val fake = FakeInputConnection()
        fake.seed("hello")
        val info = textFieldInfo(caret = 5)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        service.handleDoubleSpacePeriod()

        assertEquals("hello. ", fake.text)
        assertTrue("No space to take back", fake.deletions.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 11. The space-bar trackpad re-reads the word (A8)
    // ---------------------------------------------------------------------

    @Test
    fun trackpadMove_rereadsTheWordWhereTheCaretLanded() {
        val fake = FakeInputConnection()
        fake.seed("helo")
        val info = textFieldInfo(caret = 4)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        assertEquals("helo", service.currentWord)

        service.moveCursor(-1)
        assertEquals(3, fake.caret)

        // The editor reports where the DPAD key left the caret a beat later.
        service.onUpdateSelection(4, 4, 3, 3, -1, -1)
        assertEquals("hel", service.currentWord)

        // Typing continues the word that is really at the caret, so the strip
        // offers completions of "hell", not of "l".
        service.handleTextInput("l")
        assertEquals("hell", service.currentWord)
    }

    @Test
    fun trackpadMove_isReportedAsACaretMove() {
        val fake = FakeInputConnection()
        fake.seed("helo")
        val info = textFieldInfo(caret = 4)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        service.moveCursor(-1)
        service.onUpdateSelection(4, 4, 3, 3, -1, -1)

        // The caret moved without any text being typed: the keyboard UI resets
        // what it remembers committing (swipe alternatives, last character) the
        // same way it does for a tap elsewhere in the field.
        assertEquals(1, service.externalCaretMoves)
    }

    // ---------------------------------------------------------------------
    // 12. Deliberate casing becomes a word's display form (A6)
    // ---------------------------------------------------------------------

    @Test
    fun typedName_midSentence_keepsItsDeliberateCasing() {
        val fake = FakeInputConnection()
        fake.seed("I met ")
        val info = textFieldInfo(caret = 6)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.swipeDictionary = SwipeDictionaryTest.createTestDictionary()

        // Shift is off mid-sentence, so every capital here is the user's own.
        "Vexlon".forEach { service.handleTextInput(it.toString()) }
        service.handleTextInput(" ")

        assertEquals("Vexlon", service.swipeDictionary.getDisplayForm("vexlon"))
    }

    @Test
    fun typedWord_withInnerCapitals_isDeliberateEvenAtASentenceStart() {
        val fake = FakeInputConnection()
        fake.capsMode = TextUtils.CAP_MODE_SENTENCES
        val info = textFieldInfo(caret = 0).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.swipeDictionary = SwipeDictionaryTest.createTestDictionary()

        // The leading capital is auto-shift's, but the one inside the word can
        // only be the user's.
        "QuorBex".forEach { service.handleTextInput(it.toString()) }
        service.handleTextInput(" ")

        assertEquals("QuorBex", service.swipeDictionary.getDisplayForm("quorbex"))
    }

    @Test
    fun typedWord_atSentenceStartUnderAutoShift_staysLowercase() {
        val fake = FakeInputConnection()
        fake.capsMode = TextUtils.CAP_MODE_SENTENCES
        val info = textFieldInfo(caret = 0).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.swipeDictionary = SwipeDictionaryTest.createTestDictionary()

        // The keyboard capitalised this itself, so it says nothing about the word.
        "Thorbly".forEach { service.handleTextInput(it.toString()) }
        service.handleTextInput(" ")

        assertEquals("thorbly", service.swipeDictionary.getDisplayForm("thorbly"))
    }

    @Test
    fun sentenceStartCapital_inAFieldWithoutCapsFlags_isNotLearned() {
        // No caps flags: the keyboard never auto-shifts here, so the user
        // pressed shift for "Thorbly" only because it starts the text (H-2).
        val fake = FakeInputConnection()
        val info = textFieldInfo(caret = 0)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.swipeDictionary = SwipeDictionaryTest.createTestDictionary()

        "Thorbly".forEach { service.handleTextInput(it.toString()) }
        service.handleTextInput(" ")

        assertEquals("thorbly", service.swipeDictionary.getDisplayForm("thorbly"))
    }

    @Test
    fun allCapsWord_isNotLearnedAsItsCasing() {
        // Caps lock or emphasis mid-sentence: "QUORBLE" must not make every
        // later "quorble" come out shouted (H-2).
        val fake = FakeInputConnection()
        fake.seed("I said ")
        val info = textFieldInfo(caret = 7)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.swipeDictionary = SwipeDictionaryTest.createTestDictionary()

        "QUORBLE".forEach { service.handleTextInput(it.toString()) }
        service.handleTextInput(" ")

        assertEquals("quorble", service.swipeDictionary.getDisplayForm("quorble"))
    }

    // S3: a word the user taught the dictionary is predicted in the casing
    // they taught, not in the lexicon's lower-case spelling.
    @Test
    fun nextWordSuggestions_showTheLearnedCasing() {
        val fake = FakeInputConnection()
        val info = textFieldInfo(caret = 0)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.swipeDictionary = SwipeDictionaryTest.createTestDictionary()

        repeat(2) { service.swipeDictionary.learn("Parth", deliberateCasing = true) }
        repeat(4) { service.nextWordPredictor.learn("hi", "parth") }

        assertTrue(service.nextWordSuggestions("hi").contains("Parth"))
    }

    // R1T-8: only one-letter followers ("I", "a") are exempt from the
    // known-word check. A longer word the dictionary cannot hold (accents,
    // digits) could never be forgotten from the strip, so it is not offered.
    @Test
    fun nextWordSuggestions_skipAFollowerTheDictionaryCannotHold() {
        val fake = FakeInputConnection()
        val info = textFieldInfo(caret = 0)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.swipeDictionary = SwipeDictionaryTest.createTestDictionary()

        repeat(2) { service.nextWordPredictor.learn("quexotl", "está") }
        repeat(2) { service.nextWordPredictor.learn("quexotl", "a") }

        val shown = service.nextWordSuggestions("quexotl")
        assertFalse(shown.toString(), shown.contains("está"))
        assertTrue(shown.toString(), shown.contains("a"))
    }

    @Test
    fun pickedSuggestion_doesNotChangeTheDisplayCasing() {
        val fake = FakeInputConnection()
        fake.seed("vex")
        val info = textFieldInfo(caret = 3)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.swipeDictionary = SwipeDictionaryTest.createTestDictionary()

        // The user chose a word, not a casing (A6).
        service.commitSuggestion("Vexlon")

        assertEquals("vexlon", service.swipeDictionary.getDisplayForm("vexlon"))
    }

    // ---------------------------------------------------------------------
    // 13. Dictation (D4)
    // ---------------------------------------------------------------------

    @Test
    fun commitDictation_midSentence_addsTheSpaceAndLowercasesTheFirstLetter() {
        val fake = FakeInputConnection()
        val info = textFieldInfo(caret = 0)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        "hello".forEach { service.handleTextInput(it.toString()) }

        service.commitDictation("How are you. ")

        assertEquals("hello how are you. ", fake.text)
        assertEquals(listOf("h", "e", "l", "l", "o", " how are you. "), fake.committedTexts)
    }

    @Test
    fun commitDictation_atSentenceStart_keepsWhispersCapital() {
        val fake = FakeInputConnection()
        val info = textFieldInfo(caret = 0)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        service.commitDictation("How are you. ")

        assertEquals("How are you. ", fake.text)
        assertEquals(listOf("How are you. "), fake.committedTexts)
    }

    @Test
    fun commitDictation_keepsThePronounI() {
        val fake = FakeInputConnection()
        val info = textFieldInfo(caret = 0)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        "hello".forEach { service.handleTextInput(it.toString()) }

        service.commitDictation("I'm here. ")

        assertEquals("hello I'm here. ", fake.text)
    }

    @Test
    fun commitDictation_afterAnOpeningBracket_addsNoSpace() {
        // "yes" is a common lexicon word (score 206), so mid-sentence dictation
        // still lowercases it even after an opening bracket takes no space.
        service.swipeDictionary = SwipeDictionaryTest.loadedDictionary(tmp.root, "yes\t206\n")
        val fake = FakeInputConnection()
        fake.seed("(")
        val info = textFieldInfo(caret = 1)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        service.commitDictation("Yes. ")

        assertEquals("(yes. ", fake.text)
    }

    // ---------------------------------------------------------------------
    // M-2: dictation keeps sentence-start capitals and names (D4)
    // ---------------------------------------------------------------------

    @Test
    fun commitDictation_atSentenceStart_keepsCapitalAfterPeriod() {
        // A field without caps flags still ends a sentence at ". ", so a
        // dictated sentence start keeps its capital instead of being lowercased.
        // "Done. " already ends in a space, so no extra space is inserted.
        val fake = FakeInputConnection()
        fake.seed("Done. ")
        val info = textFieldInfo(caret = 7)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        service.commitDictation("See you soon. ")

        assertEquals("Done. See you soon. ", fake.text)
        assertEquals(listOf("See you soon. "), fake.committedTexts)
    }

    @Test
    fun commitDictation_namedEntity_midSentence_keepsItsCapital() {
        // "Sarah" is a name (score 152, below the common-word cutoff), so it
        // is not lowercased mid-sentence even though it is not a sentence start.
        service.swipeDictionary = SwipeDictionaryTest.loadedDictionary(tmp.root, "sarah\t152\n")
        val fake = FakeInputConnection()
        fake.seed("I met ")
        val info = textFieldInfo(caret = 6)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        service.commitDictation("Sarah today. ")

        assertEquals("I met Sarah today. ", fake.text)
    }

    @Test
    fun commitDictation_commonWord_midSentence_isLowercased() {
        // "How" is a common lowercase word (score 210) with no display form,
        // so Whisper's capital is brought back down mid-sentence.
        service.swipeDictionary = SwipeDictionaryTest.loadedDictionary(tmp.root, "how\t210\n")
        val fake = FakeInputConnection()
        fake.seed("hello ")
        val info = textFieldInfo(caret = 6)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        service.commitDictation("How are you. ")

        assertEquals("hello how are you. ", fake.text)
    }

    // ---------------------------------------------------------------------
    // R2-M1: dictation keeps sentence-start capitals and names (D4)
    // ---------------------------------------------------------------------

    @Test
    fun commitDictation_atStartOfNewLine_keepsCapital() {
        // A newline is a sentence start, so "See" keeps its capital after
        // "Hello\n". No leading space is inserted because a newline opens a word.
        service.swipeDictionary = SwipeDictionaryTest.createTestDictionary()
        val fake = FakeInputConnection()
        fake.seed("Hello\n")
        val info = textFieldInfo(caret = 5)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        service.commitDictation("See you soon. ")

        assertEquals("Hello\nSee you soon. ", fake.text)
        assertEquals(listOf("See you soon. "), fake.committedTexts)
    }

    @Test
    fun commitDictatedCommonName_midSentence_keepsCapital() {
        // "John" is a name, not a function word: it keeps its capital mid
        // sentence whatever its lexicon score (R2-M1).
        service.swipeDictionary = SwipeDictionaryTest.createTestDictionary()
        val fake = FakeInputConnection()
        fake.seed("Tell ")
        val info = textFieldInfo(caret = 6)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        service.commitDictation("John said hi. ")

        assertEquals("Tell John said hi. ", fake.text)
    }

    @Test
    fun commitDictation_allCapsWord_midSentence_keepsItsCapitals() {
        // R3-L3: "US" mid-sentence must not become "uS".
        service.swipeDictionary = SwipeDictionaryTest.createTestDictionary()
        val fake = FakeInputConnection()
        fake.seed("the ")
        val info = textFieldInfo(caret = 4)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        service.commitDictation("US team won. ")

        assertEquals("the US team won. ", fake.text)
    }

    @Test
    fun commitDictation_functionWord_midSentence_isLowercased() {
        // "How" is a function word: Whisper's capital is brought back down.
        service.swipeDictionary = SwipeDictionaryTest.createTestDictionary()
        val fake = FakeInputConnection()
        fake.seed("hello ")
        val info = textFieldInfo(caret = 6)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        service.commitDictation("How are you. ")

        assertEquals("hello how are you. ", fake.text)
    }

    @Test
    fun commitDictation_learnedName_midSentence_keepsCapital() {
        // A name the user has boosted by learning still keeps its capital: names
        // are never function words, so learning never forces them lowercase.
        service.swipeDictionary = SwipeDictionaryTest.loadedDictionary(tmp.root, "vexlon\t100\n")
        repeat(2) { service.swipeDictionary.learn("vexlon") }
        val fake = FakeInputConnection()
        fake.seed("Tell ")
        val info = textFieldInfo(caret = 6)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        service.commitDictation("Vexlon is here. ")

        assertEquals("Tell Vexlon is here. ", fake.text)
    }

    // ---------------------------------------------------------------------
    // 14. Trim-memory hook (D3)
    // ---------------------------------------------------------------------

    @Test
    fun onTrimMemory_lowMemoryLevelsLeaveTheKeyboardUsable() {
        val fake = FakeInputConnection()
        val info = textFieldInfo(caret = 0)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        // The controller holds no model under JVM tests, but the path must run
        // (and free nothing) at every level the framework sends.
        service.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE)
        service.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        service.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE)

        service.handleTextInput("a")
        assertEquals("a", fake.text)
    }

    // ---------------------------------------------------------------------
    // 15. Forgetting a learned suggestion (B3)
    // ---------------------------------------------------------------------

    @Test
    fun forgettingALearnedSuggestion_dropsItFromTheStripAndIsAnnounced() {
        val fake = FakeInputConnection()
        val info = textFieldInfo(caret = 0)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.swipeDictionary = SwipeDictionaryTest.createTestDictionary()

        // A word the list has never heard of has to be seen twice before it can
        // be offered (B3), so type and finish it twice, letter by letter.
        repeat(2) {
            "teh".forEach { service.handleTextInput(it.toString()) }
            service.handleTextInput(" ")
        }
        assertTrue(service.swipeDictionary.getCompletions("teh").contains("teh"))

        service.forgetSuggestion("teh")
        awaitSuggestionsRevision(1)

        assertFalse(service.swipeDictionary.getCompletions("teh").contains("teh"))
        assertEquals("teh", service.undoForgetWord)
        // Announced exactly once per forget event (L-7).
        assertEquals(1, service.forgottenEvent)
    }

    // L-7: the forgotten announcement must not repeat after rotation or
    // recomposition, so re-forgetting a word that is already gone must not
    // bump the event counter again.
    @Test
    fun reForgettingAnAlreadyForgottenWord_doesNotReAnnounce() {
        val fake = FakeInputConnection()
        val info = textFieldInfo(caret = 0)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.swipeDictionary = SwipeDictionaryTest.createTestDictionary()
        // Learn "teh" so it can be forgotten.
        repeat(2) {
            "teh".forEach { service.handleTextInput(it.toString()) }
            service.handleTextInput(" ")
        }

        service.forgetSuggestion("teh")
        awaitSuggestionsRevision(1)
        assertEquals(1, service.forgottenEvent)

        // The word is gone now; forgetting it again changes nothing.
        service.forgetSuggestion("teh")
        val deadline = System.currentTimeMillis() + 250
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertEquals(1, service.forgottenEvent)
    }

    // M-5: forgetting a learned word offers an undo that re-learns it.
    @Test
    fun forgettingALearnedWord_offersUndo() {
        val fake = FakeInputConnection()
        val info = textFieldInfo(caret = 0)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.swipeDictionary = SwipeDictionaryTest.createTestDictionary()

        repeat(2) {
            "teh".forEach { service.handleTextInput(it.toString()) }
            service.handleTextInput(" ")
        }
        assertTrue(service.swipeDictionary.getCompletions("teh").contains("teh"))

        service.forgetSuggestion("teh")
        awaitSuggestionsRevision(1)

        // The word left the lexicon and an undo offer is pending.
        assertFalse(service.swipeDictionary.getCompletions("teh").contains("teh"))
        assertEquals("teh", service.undoForgetWord)

        service.undoForget()
        assertNull(service.undoForgetWord)
    }

    @Test
    fun undoForget_clearsTheUndoOfferAndRelearns() {
        val fake = FakeInputConnection()
        val info = textFieldInfo(caret = 0)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.swipeDictionary = SwipeDictionaryTest.createTestDictionary()

        repeat(2) {
            "teh".forEach { service.handleTextInput(it.toString()) }
            service.handleTextInput(" ")
        }
        assertTrue(service.swipeDictionary.getCompletions("teh").contains("teh"))

        service.forgetSuggestion("teh")
        awaitSuggestionsRevision(1)
        assertEquals("teh", service.undoForgetWord)

        service.undoForget()
        // The undo offer is consumed and, once the restore has run, the word is
        // offered again: one sighting would not put it back in the lexicon.
        assertNull(service.undoForgetWord)
        awaitSuggestionsRevision(2)
        assertTrue(service.swipeDictionary.getCompletions("teh").contains("teh"))
    }

    @Test
    fun textArrivingAfterTheKeyboardHid_isDropped() {
        // A tap parked behind a swipe decode can run after the view hid; the
        // field must not receive it (S-taps-after-hide).
        val fake = FakeInputConnection()
        fake.seed("hi")
        val info = textFieldInfo(caret = 2)
        attachInput(fake, info)
        service.onStartInputView(info, false)

        service.onFinishInputView(true)
        service.handleTextInput(",")
        assertEquals("hi", fake.text)
        service.handleDelete()
        assertEquals("hi", fake.text)
        service.commitOtpCode("123456")
        assertEquals("hi", fake.text)
        // A trackpad drag parked behind a decode sends no caret keys either.
        service.moveCursor(-3)
        assertTrue(fake.sentKeyCodes.isEmpty())
    }

    @Test
    fun undoAfterForget_restoresTheLearnedNameWithItsCapital() {
        // R2-M2: undo puts back what forget took, casing and boost included.
        val fake = FakeInputConnection()
        fake.seed("I met ")
        val info = textFieldInfo(caret = 6)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.swipeDictionary = SwipeDictionaryTest.createTestDictionary()
        repeat(3) {
            "Vexlon".forEach { service.handleTextInput(it.toString()) }
            service.handleTextInput(" ")
        }
        val scoreBefore = service.swipeDictionary.scoreOf("vexlon")

        service.forgetSuggestion("Vexlon")
        awaitSuggestionsRevision(1)
        assertEquals(0, service.swipeDictionary.scoreOf("vexlon"))

        service.undoForget()
        awaitSuggestionsRevision(2)
        assertEquals(scoreBefore, service.swipeDictionary.scoreOf("vexlon"))
        assertEquals("Vexlon", service.swipeDictionary.getDisplayForm("vexlon"))
    }

    // M-5: a shipped word is only de-boosted, so there is no undo offer.
    @Test
    fun forgettingAShippedWord_offersNoUndo() {
        val fake = FakeInputConnection()
        val info = textFieldInfo(caret = 0)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.swipeDictionary = SwipeDictionaryTest.loadedDictionary(tmp.root, "hello\t150\n")
        repeat(2) { service.swipeDictionary.learn("hello") }
        assertEquals(150 + 12, service.swipeDictionary.scoreOf("hello"))

        service.forgetSuggestion("hello")
        // Forgetting a shipped word still refreshes the strip, so this waits
        // for the forget to finish instead of sleeping.
        awaitSuggestionsRevision(1)

        // The shipped word stays in the lexicon and no undo is offered.
        assertTrue(service.swipeDictionary.getCompletions("hello").contains("hello"))
        assertNull(service.undoForgetWord)
        assertEquals(0, service.forgottenEvent)
    }

    @Test
    fun forgettingAWordThatWasNeverLearned_leavesEverythingAlone() {
        val fake = FakeInputConnection()
        val info = textFieldInfo(caret = 0)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.swipeDictionary = SwipeDictionaryTest.createTestDictionary()

        service.forgetSuggestion("teh")
        // Give the IO hop time to finish before asserting that it changed nothing.
        val deadline = System.currentTimeMillis() + 250
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }

        assertEquals(0, service.suggestionsRevision)
        assertEquals(0, service.forgottenEvent)
    }

    // S5: forgetting a learned word drops it as a next-word follower from every
    // context, and undo restores exactly what was removed (T10: no invented pairs).
    @Test
    fun forgettingALearnedWord_dropsItAsNextWordFollowerAndUndoRestores() {
        val fake = FakeInputConnection()
        val info = textFieldInfo(caret = 0)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.swipeDictionary = SwipeDictionaryTest.createTestDictionary()

        // Type "i teh" twice so "teh" is predicted after "i" and "teh" is
        // learned into the lexicon (two sightings promote it).
        repeat(2) {
            "i".forEach { service.handleTextInput(it.toString()) }
            service.handleTextInput(" ")
            "teh".forEach { service.handleTextInput(it.toString()) }
            service.handleTextInput(" ")
        }
        assertTrue(service.swipeDictionary.getCompletions("teh").contains("teh"))
        assertTrue("teh must be predicted after i", service.nextWordPredictor.predict("i").contains("teh"))

        service.forgetSuggestion("teh")
        awaitSuggestionsRevision(1)

        // "teh" left the lexicon, so it is dropped as a follower of "i".
        assertTrue("teh must no longer be predicted after i", !service.nextWordPredictor.predict("i").contains("teh"))
        assertEquals("teh", service.undoForgetWord)

        service.undoForget()
        assertNull(service.undoForgetWord)
        awaitSuggestionsRevision(2)
        // Undo restores exactly what was removed: "teh" is predicted after "i" again.
        assertTrue("teh must be predicted after i again", service.nextWordPredictor.predict("i").contains("teh"))
        assertTrue(service.swipeDictionary.getCompletions("teh").contains("teh"))
    }

    // T10: undoForget must not invent a pair. The word before a forget used to
    // be paired with the forgotten word on undo, whether or not that pair had
    // ever been typed. Made-up words: the predictor is a process-wide singleton.
    @Test
    fun undoForget_doesNotInventAPairThatNeverExisted() {
        val fake = FakeInputConnection()
        val info = textFieldInfo(caret = 0)
        attachInput(fake, info)
        service.onStartInputView(info, false)
        service.swipeDictionary = SwipeDictionaryTest.createTestDictionary()

        // "blent" is learned only after "vorp"; at the forget, the word before
        // the caret is "blent" itself, and blent → blent was never typed.
        repeat(2) { "vorp blent ".forEach { service.handleTextInput(it.toString()) } }
        assertEquals("blent", service.previousWord)
        assertEquals(listOf("blent"), service.nextWordPredictor.predict("vorp"))

        service.forgetSuggestion("blent")
        awaitSuggestionsRevision(1)
        service.undoForget()
        assertNull(service.undoForgetWord)
        awaitSuggestionsRevision(2)

        assertEquals(listOf("blent"), service.nextWordPredictor.predict("vorp"))
        // One real sighting of blent → blent: had undo invented one, this would
        // be the second and the pair would be offered.
        service.nextWordPredictor.learn("blent", "blent")
        assertFalse("blent" in service.nextWordPredictor.predict("blent"))
    }

    // ---------------------------------------------------------------------
    // 16. OTP clipboard read off the main thread
    // ---------------------------------------------------------------------

    @Test
    fun otpField_offersTheCopiedCodeFromTheBackgroundRead() {
        setClipboard("123456")
        val fake = FakeInputConnection()
        val info = otpFieldInfo()
        attachInput(fake, info)

        service.onStartInputView(info, false)

        // The read runs on IO, so the code arrives after the field opens. Not
        // asserted as null here: when the read finishes before the launching
        // coroutine suspends, withContext resumes it in place and the code is
        // already set, which is correct and made that assertion flaky on CI.
        awaitOtpCode("123456")
    }

    @Test
    fun leavingTheOtpFieldBeforeTheReadFinishes_dropsTheCode() {
        setClipboard("123456")
        val fake = FakeInputConnection()
        val otp = otpFieldInfo()
        attachInput(fake, otp)
        service.onStartInputView(otp, false)

        // The user moved on before the clipboard answered.
        val text = textFieldInfo(caret = 0)
        attachInput(fake, text)
        service.onStartInputView(text, false)
        pumpMainFor(250)

        assertNull(service.otpCode)
    }

    @Test
    fun textField_neverOffersACopiedCode() {
        setClipboard("123456")
        val fake = FakeInputConnection()
        val info = textFieldInfo(caret = 0)
        attachInput(fake, info)

        service.onStartInputView(info, false)
        pumpMainFor(250)

        assertNull(service.otpCode)
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------

    /**
     * Mirrors what `InputMethodService.doStartInput` does internally, which is
     * package-private and unreachable from a test package.
     */
    private fun setClipboard(text: String) {
        val manager = service.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        manager.setPrimaryClip(ClipData.newPlainText("code", text))
    }

    private fun otpFieldInfo(): EditorInfo = EditorInfo().apply {
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        privateImeOptions = "otp"
        initialSelStart = 0
        initialSelEnd = 0
    }

    /** The code read runs on IO and comes back on the main thread; pump until it lands. */
    private fun awaitOtpCode(expected: String) {
        val deadline = System.currentTimeMillis() + 2_000
        while (service.otpCode == null && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertEquals(expected, service.otpCode)
    }

    private fun pumpMainFor(millis: Long) {
        val deadline = System.currentTimeMillis() + millis
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    /**
     * Forgetting writes on IO and comes back on the main thread, and
     * Robolectric's main looper is paused, so pump it until the result lands.
     */
    private fun awaitSuggestionsRevision(expected: Int) {
        val deadline = System.currentTimeMillis() + 2_000
        while (service.suggestionsRevision < expected && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertEquals(expected, service.suggestionsRevision)
    }

    private fun attachInput(fake: FakeInputConnection, editorInfo: EditorInfo?) {
        ReflectionHelpers.setField(service, "mStartedInputConnection", fake)
        ReflectionHelpers.setField(service, "mInputEditorInfo", editorInfo)
    }

    private fun textFieldInfo(caret: Int): EditorInfo = EditorInfo().apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL
        initialSelStart = caret
        initialSelEnd = caret
    }

    private fun emailFieldInfo(caret: Int): EditorInfo = EditorInfo().apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        initialSelStart = caret
        initialSelEnd = caret
    }

    private fun uriFieldInfo(caret: Int): EditorInfo = EditorInfo().apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        initialSelStart = caret
        initialSelEnd = caret
    }

    private fun terminalFieldInfo(): EditorInfo = EditorInfo().apply {
        // Class bits are TYPE_NULL (a Termux-style shell): no text buffer.
        inputType = InputType.TYPE_NULL or InputType.TYPE_TEXT_VARIATION_NORMAL
    }

    /**
     * A small in-memory editor. The text buffer and caret behave like a real
     * [InputConnection] for the calls the service makes, and every edit is
     * recorded so tests can assert on what was actually sent.
     */
    private class FakeInputConnection : InputConnection {

        val buffer = StringBuilder()
        var caret = 0

        /** Caps mode the editor reports for the caret, as a real one would. */
        var capsMode = 0

        val committedTexts = mutableListOf<String>()
        val deletions = mutableListOf<Pair<Int, Int>>()
        val sentKeyCodes = mutableListOf<Int>()
        var batchBegins = 0
        var batchEnds = 0

        val text: String
            get() = buffer.toString()

        fun seed(text: String) {
            buffer.setLength(0)
            buffer.append(text)
            caret = buffer.length
        }

        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            val t = text?.toString() ?: ""
            committedTexts.add(t)
            buffer.replace(caret, caret, t)
            caret += t.length
            // As in a real editor: a position above 1 is relative to the end of
            // the committed text, so 2 steps the caret over the next character.
            if (newCursorPosition > 1) {
                caret = (caret + newCursorPosition - 1).coerceAtMost(buffer.length)
            }
            return true
        }

        override fun setSelection(start: Int, end: Int): Boolean {
            caret = start
            return true
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            deletions.add(beforeLength to afterLength)
            val from = (caret - beforeLength).coerceAtLeast(0)
            val to = (caret + afterLength).coerceAtMost(buffer.length)
            if (from < to) buffer.delete(from, to)
            caret = from
            return true
        }

        override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean = true

        override fun setComposingRegion(start: Int, end: Int): Boolean = true

        override fun getCursorCapsMode(reqModes: Int): Int = capsMode

        override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence? {
            if (caret <= 0) return ""
            return buffer.substring((caret - n).coerceAtLeast(0), caret)
        }

        override fun getTextAfterCursor(n: Int, flags: Int): CharSequence? =
            buffer.substring(caret, (caret + n).coerceAtMost(buffer.length))

        override fun getSelectedText(flags: Int): CharSequence? = null

        override fun sendKeyEvent(event: KeyEvent?): Boolean {
            if (event != null) {
                sentKeyCodes.add(event.keyCode)
                // A real editor applies DPAD asynchronously; moving on the down
                // event lets a test report the selection update that follows.
                if (event.action == KeyEvent.ACTION_DOWN) {
                    when (event.keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> if (caret > 0) caret--
                        KeyEvent.KEYCODE_DPAD_RIGHT -> if (caret < buffer.length) caret++
                    }
                }
            }
            return true
        }

        override fun beginBatchEdit(): Boolean {
            batchBegins++
            return true
        }

        override fun endBatchEdit(): Boolean {
            batchEnds++
            return true
        }

        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean = true

        override fun finishComposingText(): Boolean = true

        override fun commitCompletion(text: CompletionInfo): Boolean = true

        override fun commitCorrection(correctionInfo: CorrectionInfo): Boolean = true

        override fun commitContent(inputContentInfo: InputContentInfo, flags: Int, opts: Bundle?): Boolean = true

        override fun closeConnection() {}

        override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText? = null

        override fun getHandler(): Handler? = null

        val performedActions = mutableListOf<Int>()

        override fun performEditorAction(editorAction: Int): Boolean {
            performedActions.add(editorAction)
            return true
        }

        override fun performContextMenuAction(id: Int): Boolean = false

        override fun performPrivateCommand(action: String?, data: Bundle?): Boolean = false

        override fun reportFullscreenMode(enabled: Boolean): Boolean = true

        override fun requestCursorUpdates(cursorUpdateMode: Int): Boolean = false

        override fun clearMetaKeyStates(states: Int): Boolean = true
    }
}
