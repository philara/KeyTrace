package org.philara.keytrace.service

import android.app.PendingIntent
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.inputmethodservice.InputMethodService
import android.media.AudioManager
import android.text.InputType
import android.text.TextUtils
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Size
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InlineSuggestion
import android.view.inputmethod.InlineSuggestionsRequest
import android.view.inputmethod.InlineSuggestionsResponse
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.inline.InlinePresentationSpec
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import org.philara.keytrace.R
import org.philara.keytrace.MainActivity
import org.philara.keytrace.data.Capitalization
import org.philara.keytrace.data.ClipboardHistoryManager
import org.philara.keytrace.data.FieldInputKind
import org.philara.keytrace.data.GraphemeClusters
import org.philara.keytrace.data.EmojiCatalog
import org.philara.keytrace.data.OtpCodes
import org.philara.keytrace.data.SelectionTracker
import org.philara.keytrace.data.KeyboardPreferences
import org.philara.keytrace.data.NextWordPredictor
import org.philara.keytrace.data.SwipeDictionary
import org.philara.keytrace.data.WordContext
import org.philara.keytrace.input.swipe.SwipeConstants
import org.philara.keytrace.input.swipe.nn.SwipeNeuralDecoder
import org.philara.keytrace.input.voice.VoiceInputController
import org.philara.keytrace.data.InlineChipSpec
import org.philara.keytrace.ui.keyboard.KeyboardScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ComposeInputMethodService : InputMethodService(),
    LifecycleOwner,
    ViewModelStoreOwner,
    SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val store = ViewModelStore()
    private val savedStateRegistryController = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val viewModelStore: ViewModelStore get() = store
    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateRegistryController.savedStateRegistry

    private lateinit var preferences: KeyboardPreferences
    private lateinit var clipboardHistoryManager: ClipboardHistoryManager
    internal lateinit var swipeDictionary: SwipeDictionary
    internal lateinit var nextWordPredictor: NextWordPredictor

    /**
     * The neural swipe decoder, once its weights and lexicon trie are built.
     *
     * Exposed as a flow because loading is asynchronous and the keyboard may
     * well be on screen before it finishes. Until then [SwipeController] decodes
     * with the geometric fallback, so early gestures still produce words.
     */
    private val neuralDecoder = MutableStateFlow<SwipeNeuralDecoder?>(null)
    private var audioManager: AudioManager? = null
    internal var currentImeAction by mutableIntStateOf(EditorInfo.IME_ACTION_UNSPECIFIED)
        private set

    /**
     * Bumped for every input session so the keyboard UI can reset per-field
     * state (suggestions, typed prefix) even when the values themselves are
     * unchanged. Auto-shift is not keyed off this — it comes from the caret.
     */
    private var inputSession by mutableIntStateOf(0)

    /** Whether the focused field's input type is allowed to auto-shift. */
    private var fieldAllowsCaps by mutableStateOf(false)

    /** The focused field wants every letter capitalised (TYPE_TEXT_FLAG_CAP_CHARACTERS). */
    private var fieldCapsCharacters by mutableStateOf(false)

    /**
     * Whether the caret is currently at a position that should auto-shift
     * (sentence start, word start, or characters mode). Derived from the
     * editor's text, so it survives dismiss and caret moves.
     */
    private var cursorWantsShift by mutableStateOf(false)

    /** Layout the focused field asked for (text, email, phone, number, …). */
    private var fieldInputKind by mutableStateOf(FieldInputKind.TEXT)
    private var fieldAllowsSuggestions by mutableStateOf(true)
    private var isOtpField by mutableStateOf(false)
    private var isIncognito by mutableStateOf(false)
    internal var otpCode by mutableStateOf<String?>(null)
    private var inlineSuggestions by mutableStateOf<List<InlineSuggestion>>(emptyList())
    private var showLanguageSwitch by mutableStateOf(false)

    /**
     * Bumped whenever the caret moves for a reason other than our own edits.
     * The UI keys its typed prefix and suggestions off it: a completion picked
     * after the caret moved would otherwise delete text at the new position.
     */
    internal var externalCaretMoves by mutableIntStateOf(0)
    private var inputViewVisible = false

    /**
     * Bumped every time the input view is hidden (onFinishInputView /
     * onWindowHidden). The UI keys swipeController.reset() off it, so any taps
     * parked behind a pending decode are dropped instead of running after the
     * keyboard has closed (S-taps-after-hide).
     */
    internal var hiddenSession by mutableIntStateOf(0)
        private set

    /**
     * Bumped when a suggestion is taken back, so the strip recomputes its
     * completions instead of keeping the list it built for the same prefix.
     */
    internal var suggestionsRevision by mutableIntStateOf(0)
        private set

    /**
     * Forget events that really removed a word, each announced once. The
     * service announces through the view itself rather than leaving it to a
     * composition, which a rotation recreates and replays (L-7, R2-L8).
     */
    internal var forgottenEvent = 0
        private set

    /**
     * The word most recently removed from the lexicon by a long-press forget,
     * offered for undo for [UNDO_WINDOW_MS]. Null when there is nothing to
     * undo (M-5).
     */
    internal var undoForgetWord by mutableStateOf<String?>(null)
        private set

    /** Exactly what the forget behind [undoForgetWord] took back, for [undoForget]. */
    private var undoSnapshot: SwipeDictionary.Forgotten? = null

    /** The word that preceded [undoForgetWord], to restore its pair on undo. */
    private var undoPrevious: String? = null

    /** What [nextWordPredictor.forgetWord] removed, so [undoForget] can put it back. */
    private var undoPredictorSnapshot: NextWordPredictor.ForgottenPairs? = null

    private var undoExpiryJob: Job? = null

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var dictionarySaveJob: Job? = null

    /**
     * The Compose view currently in the input window. Kept so a configuration
     * change can dispose the composition it is about to replace (H1).
     */
    private var keyboardView: ComposeView? = null

    /**
     * The word the last gesture put in, while it is still the text at the
     * caret, and the word before it (so taking the word back restores the
     * prediction context and the learned pair).
     */
    private data class SwipeCommit(
        val word: String,
        /** Whether a space was inserted in front of it, to keep it off the previous word. */
        val precededBySpace: Boolean,
        /** Whether a space was inserted after it, to keep the next word apart. */
        val followedBySpace: Boolean,
        val previous: String?
    ) {
        /** Exactly what the gesture put in the editor, spaces included. */
        val text: String
            get() = (if (precededBySpace) " " else "") + word + if (followedBySpace) " " else ""
    }

    private var lastSwipeCommit: SwipeCommit? = null

    /**
     * True while the caret sits right after the space this keyboard added when
     * a suggestion was picked. Closing punctuation typed next takes that space
     * back, the way it does after a swiped word (A5).
     */
    private var autoSpaceAtCaret = false

    /**
     * Selection updates still expected from space-bar trackpad key events.
     * DPAD moves are applied by the editor asynchronously, so the caret can
     * only be re-read once the update that carries them arrives (A8). Any
     * edit of our own clears it: an editor that merges the updates would
     * otherwise leave a count behind that turns typing echoes into caret moves.
     */
    private var cursorStepsPending = 0

    /**
     * Predicts where our own edits leave the caret, so `onUpdateSelection`
     * can tell their echoes from the user moving it — which invalidates the
     * gesture state at the cursor. See [SelectionTracker].
     */
    private val selection = SelectionTracker()

    /**
     * The word at the caret: letters (and apostrophes) since the last word
     * boundary. The single source of truth for the word being typed — the UI
     * completes it, [commitSuggestion] replaces it, and a word finished by
     * hand is offered to the dictionary.
     */
    internal var currentWord by mutableStateOf("")
        private set

    /**
     * False when [currentWord] was read back from the editor rather than
     * tapped here, e.g. after the user moved the caret into a word. Only words
     * typed in full on this keyboard are learned.
     */
    private var currentWordTypedHere = true

    /**
     * Whether the caret wanted shift when [currentWord] got its first letter.
     * A capital the keyboard's auto-shift supplied says nothing about the word
     * itself, so only the other capitals are treated as deliberate (A6).
     */
    private var currentWordOpenedUnderShift = false

    /**
     * Whether [currentWord] began a sentence, judged from the text before it.
     * A capital there is ordinary sentence case, whatever the field's caps
     * flags or the auto-caps setting, so it is not the word's own casing (A6).
     */
    private var currentWordAtSentenceStart = false

    /**
     * The finished word before the caret, for next-word prediction. Null at
     * the start of a field or sentence and after punctuation.
     */
    internal var previousWord by mutableStateOf<String?>(null)
        private set

    override fun onCreate() {
        super.onCreate()
        savedStateRegistryController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        preferences = KeyboardPreferences.getInstance(this)
        clipboardHistoryManager = ClipboardHistoryManager.getInstance(this)
        swipeDictionary = SwipeDictionary.getInstance(this)
        nextWordPredictor = NextWordPredictor.getInstance(this)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager

        // ~150k words off the main thread; gestures simply decode to nothing
        // until it lands, which takes a fraction of the time it takes the user
        // to focus a field and start swiping.
        serviceScope.launch {
            withContext(Dispatchers.IO) {
                swipeDictionary.load()
                nextWordPredictor.load()
                EmojiCatalog.preload(this@ComposeInputMethodService)
            }
            // The trie is built from the dictionary, so this has to follow it.
            neuralDecoder.value = withContext(Dispatchers.IO) {
                SwipeNeuralDecoder.load(this@ComposeInputMethodService, swipeDictionary)
            }
        }
    }

    override fun onCreateInputView(): View {
        // The framework calls this again on every configuration change while
        // the keyboard is open (rotation, dark mode, font size). The strategy
        // below only frees a composition when the service itself is destroyed,
        // so the previous view's has to be disposed here (H1).
        keyboardView?.disposeComposition()

        val composeView = ComposeView(this)
        keyboardView = composeView

        window?.window?.decorView?.let { decorView ->
            decorView.setViewTreeLifecycleOwner(this)
            decorView.setViewTreeViewModelStoreOwner(this)
            decorView.setViewTreeSavedStateRegistryOwner(this)
        }

        composeView.setViewTreeLifecycleOwner(this)
        composeView.setViewTreeViewModelStoreOwner(this)
        composeView.setViewTreeSavedStateRegistryOwner(this)

        composeView.setViewCompositionStrategy(
            ViewCompositionStrategy.DisposeOnLifecycleDestroyed(lifecycle)
        )

        composeView.setContent {
            val settings by preferences.settings.collectAsState()
            val neural by neuralDecoder.collectAsState()

            KeyboardScreen(
                settings = settings,
                clipboardManager = clipboardHistoryManager,
                swipeDictionary = swipeDictionary,
                neuralDecoder = neural,
                imeAction = currentImeAction,
                inputSession = inputSession,
                hiddenSession = hiddenSession,
                externalCaretMoves = externalCaretMoves,
                cursorWantsShift = cursorWantsShift,
                fieldInputKind = fieldInputKind,
                fieldAllowsSuggestions = fieldAllowsSuggestions,
                fieldAllowsCaps = fieldAllowsCaps,
                fieldCapsCharacters = fieldCapsCharacters,
                isOtpField = isOtpField,
                isIncognito = isIncognito,
                otpCode = otpCode,
                inlineSuggestions = inlineSuggestions,
                showLanguageSwitch = showLanguageSwitch,
                onTextInput = { text ->
                    playKeySound(AudioManager.FX_KEYPRESS_STANDARD)
                    handleTextInput(text)
                },
                onDelete = {
                    playKeySound(AudioManager.FX_KEYPRESS_DELETE)
                    handleDelete()
                },
                onAction = { actionId ->
                    playKeySound(AudioManager.FX_KEYPRESS_RETURN)
                    handleAction(actionId)
                },
                onMoveCursor = { offset ->
                    moveCursor(offset)
                },
                onSwipeWord = { word ->
                    playKeySound(AudioManager.FX_KEYPRESS_SPACEBAR)
                    commitSwipeWord(word)
                },
                onSwipeWordReplaced = { word ->
                    replaceSwipeWord(word)
                },
                currentWord = currentWord,
                previousWord = previousWord,
                predictNextWords = { previous ->
                    nextWordSuggestions(previous)
                },
                suggestionRevision = suggestionsRevision,
                undoForgetWord = undoForgetWord,
                onUndoForget = { undoForget() },
                onSuggestionPicked = { word ->
                    playKeySound(AudioManager.FX_KEYPRESS_SPACEBAR)
                    commitSuggestion(word)
                },
                onSuggestionForgotten = { word ->
                    forgetSuggestion(word)
                },
                onDoubleSpacePeriod = {
                    playKeySound(AudioManager.FX_KEYPRESS_SPACEBAR)
                    handleDoubleSpacePeriod()
                },
                onDictationCommitted = { text ->
                    commitDictation(text)
                },
                onThemeChanged = { theme ->
                    preferences.setTheme(theme)
                },
                onHapticToggled = { enabled ->
                    preferences.setHapticFeedback(enabled)
                },
                onSoundToggled = { enabled ->
                    preferences.setSoundFeedback(enabled)
                },
                onNumberRowToggled = { enabled ->
                    preferences.setShowNumberRow(enabled)
                },
                onAutoCapsToggled = { enabled ->
                    preferences.setAutoCapitalization(enabled)
                    refreshCursorCaps()
                },
                onSwipeTypingToggled = { enabled ->
                    preferences.setSwipeTypingEnabled(enabled)
                },
                onAutoCorrectToggled = { enabled ->
                    preferences.setAutoCorrect(enabled)
                },
                onHeightMultiplierChanged = { multiplier ->
                    preferences.setHeightMultiplier(multiplier)
                },
                onFontScaleChanged = { scale ->
                    preferences.setFontScale(scale)
                },
                onEmojiScaleChanged = { scale ->
                    preferences.setEmojiScale(scale)
                },
                onOpenFullSettings = {
                    launchSettingsActivity()
                },
                onRequestMicPermission = {
                    launchSettingsActivity(requestMic = true)
                },
                onOtpSelected = { code ->
                    playKeySound(AudioManager.FX_KEYPRESS_STANDARD)
                    commitOtpCode(code)
                },
                onSwitchIme = { switchIme() }
            )
        }

        return composeView
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        enterInputViewLifecycle()

        resetInputState()
        dismissUndo()
        selection.reset(info?.initialSelStart ?: -1, info?.initialSelEnd ?: -1)

        clipboardHistoryManager.captureCurrentClip()

        info?.let {
            val action = it.imeOptions and EditorInfo.IME_MASK_ACTION
            // Multi-line EditTexts get IME_ACTION_DONE/NEXT *plus* this flag,
            // meaning "Enter inserts a newline". Honouring the action there
            // would make newlines impossible to type in notes, chats, etc.
            val noEnterAction = it.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0
            currentImeAction = if (!noEnterAction && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
                action
            } else {
                EditorInfo.IME_ACTION_UNSPECIFIED
            }
            isOtpField = OtpCodes.isOtpField(it)
            isIncognito = it.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0
            fieldAllowsCaps = Capitalization.fieldAllowsAutoCaps(it)
            fieldCapsCharacters = fieldAllowsCaps &&
                it.inputType and InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS != 0
            fieldInputKind = FieldInputKind.from(it.inputType, isOtp = isOtpField)
            fieldAllowsSuggestions = FieldInputKind.allowsWordSuggestions(it.inputType, fieldInputKind)
            // The clipboard may be held by another app, so it is read off the
            // main thread below; until then there is no code to offer.
            otpCode = null
        } ?: run {
            fieldAllowsCaps = false
            fieldCapsCharacters = false
            fieldInputKind = FieldInputKind.TEXT
            fieldAllowsSuggestions = true
            isOtpField = false
            isIncognito = false
            otpCode = null
        }
        showLanguageSwitch = if (Build.VERSION.SDK_INT >= 28) {
            shouldOfferSwitchingToNextInputMethod()
        } else {
            true
        }
        if (!restarting) {
            inlineSuggestions = emptyList()
        }
        syncWordFromEditor()
        refreshCursorCaps()
        inputSession++
        requestOtpCodeFromClipboard(inputSession)
    }

    /**
     * Reads the clipboard for a code to offer above an OTP field. The read can
     * block behind another app's clipboard service, so it runs on IO; the
     * result is dropped unless the same field is still open, since the user
     * may have moved on while it was in flight.
     */
    private fun requestOtpCodeFromClipboard(session: Int) {
        if (!isOtpField) return
        serviceScope.launch {
            val code = withContext(Dispatchers.IO) {
                OtpCodes.fromClipboardText(clipboardHistoryManager.peekPlainText())
            }
            if (session == inputSession && isOtpField && inputViewVisible) {
                otpCode = code
            }
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        VoiceInputController.getInstance(this).cancelRecording()
        finishCurrentWord()
        resetInputState()
        saveLearnedWordsNow()
        leaveInputViewLifecycle()
        hiddenSession++
    }

    override fun onWindowHidden() {
        super.onWindowHidden()
        VoiceInputController.getInstance(this).cancelRecording()
        finishCurrentWord()
        resetInputState()
        saveLearnedWordsNow()
        leaveInputViewLifecycle()
        hiddenSession++
    }

    /**
     * Never use fullscreen extract mode. A Compose IME has no extract view, so
     * in landscape the system would otherwise replace the keyboard with a
     * blank fullscreen editor — a well-known breakage. Rendering the keyboard
     * itself in the (shorter) landscape window is always the better trade.
     */
    override fun onEvaluateFullscreenMode(): Boolean = false

    @androidx.annotation.RequiresApi(30)
    override fun onCreateInlineSuggestionsRequest(uiExtras: Bundle): InlineSuggestionsRequest? {
        // Spec sizes are in pixels and InlineSuggestion.inflate() rejects any
        // size outside them, so they must match the chip's dp height here.
        //
        // No custom style: forwarding `uiExtras` here pins the chip to a style
        // version the autofill renderer must know, and on devices where the
        // renderer (Google ExtServices) lags the framework it fails with
        // "Cannot find a style with the same version as the slice" and the
        // chip never renders. Omitting setStyle falls back to the platform's
        // default inline chip style, which is what standard OTP chips use.
        val density = resources.displayMetrics.density
        val chipHeight = (InlineChipSpec.HEIGHT_DP * density).toInt()
        val spec = InlinePresentationSpec.Builder(
            Size((InlineChipSpec.MIN_WIDTH_DP * density).toInt(), chipHeight),
            Size((InlineChipSpec.MAX_WIDTH_DP * density).toInt(), chipHeight)
        )
            .build()
        return InlineSuggestionsRequest.Builder(listOf(spec, spec, spec, spec, spec, spec))
            .setMaxSuggestionCount(6)
            .build()
    }

    @androidx.annotation.RequiresApi(30)
    override fun onInlineSuggestionsResponse(response: InlineSuggestionsResponse): Boolean {
        inlineSuggestions = response.inlineSuggestions
        return true
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int
    ) {
        super.onUpdateSelection(
            oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd
        )
        // Caps follows the caret, including after our own commits and after
        // the user taps into the middle of a sentence.
        refreshCursorCaps()
        val ours = selection.onUpdate(oldSelStart, oldSelEnd, newSelStart, newSelEnd)
        if (cursorStepsPending > 0) {
            // A trackpad move: the key events we sent are applied asynchronously,
            // and their echo is indistinguishable from the user moving the caret.
            // The word state was reset before the move, so re-read it where the
            // editor says the caret is now (A8). The UI is told the caret moved,
            // because what it remembers committing is no longer at the cursor.
            cursorStepsPending--
            syncWordFromEditor()
            externalCaretMoves++
            return
        }
        if (ours) return
        // The caret moved on its own — the user tapped elsewhere, or the app
        // rewrote the field. Whatever the last gesture put in is no longer
        // guaranteed to be sitting at the cursor, so neither whole-word
        // backspace nor suggestion swapping can be trusted any more.
        resetInputState()
        syncWordFromEditor()
        externalCaretMoves++
    }

    override fun onDestroy() {
        super.onDestroy()
        dictionarySaveJob?.cancel()
        VoiceInputController.getInstance(this).release()
        // Detached on purpose: the service scope is about to be cancelled and
        // this last write must still land.
        CoroutineScope(Dispatchers.IO).launch {
            swipeDictionary.persistLearnedWords()
            nextWordPredictor.persist()
        }
        serviceScope.cancel()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        store.clear()
    }

    /**
     * Hands the dictation model's ~77 MB back when the system is short of
     * memory. RUNNING_LOW rather than UI_HIDDEN on purpose: the keyboard window
     * is usually still visible when the service is trimmed, and waiting for
     * UI_HIDDEN would mean the weights only go once the user has already left —
     * which is when the system is most likely to be trimming everyone (D3).
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            VoiceInputController.getInstance(this).trimMemory()
        }
    }

    // --- Swipe typing -------------------------------------------------------

    /**
     * Commits a decoded word, inserting the separating space itself when the
     * caret is sitting right after other text, or right before a word that
     * follows it. Which spaces were added is remembered, so backspacing the
     * word takes them with it.
     */
    internal fun commitSwipeWord(word: String) {
        // Decoding finishes a beat after lift-off; if the keyboard went away
        // in between, the word belongs to a field that no longer has focus.
        if (!inputViewVisible) return
        val ic = currentInputConnection ?: return
        // The pronoun again: a lone typed "i" before a gesture reads "I ...",
        // so it is capitalized before the gesture's separating space goes in.
        if (currentWord == "i" && currentWordTypedHere &&
            shouldLearnFromField(currentInputEditorInfo) && textBeforeCaretIs(ic, "i")
        ) {
            ic.beginBatchEdit()
            ic.deleteSurroundingText(1, 0)
            ic.commitText("I", 1)
            ic.endBatchEdit()
            selection.onDeleteBefore(1)
            selection.onCommitText(1)
        }
        // A word read back from the editor that the caret sits at the end of
        // (after a swiped word was taken back, or a caret move) is the word
        // this one follows (R1T-2).
        val rereadWord = currentWord.takeUnless { currentWordTypedHere }
        // Letters tapped before the gesture are abandoned, not learned.
        currentWord = ""
        currentWordTypedHere = true
        currentWordOpenedUnderShift = false
        currentWordAtSentenceStart = false
        autoSpaceAtCaret = false
        cursorStepsPending = 0

        val before = ic.getTextBeforeCursor(OPENS_A_WORD_LOOKBACK, 0)
        val needsSpace = !before.isNullOrEmpty() && !opensAWord(before)
        // A word (or number, mention, emoji) already after the caret must not
        // be glued on ("hello |world" + "big"), so the word commits with a
        // space of its own (T7, R3T-3).
        val next = readTextAfterCaret(ic, 1).firstOrNull()
        val needsTrailingSpace = startsAToken(next)
        val committed = (if (needsSpace) " " else "") + word + if (needsTrailingSpace) " " else ""

        ic.beginBatchEdit()
        ic.commitText(committed, 1)
        ic.endBatchEdit()
        selection.onCommitText(committed.length)
        // The space before a following word is this keyboard's own, like the
        // one after a picked word: closing punctuation takes it back, and a
        // Space tapped next does not double it (R1T-4).
        autoSpaceAtCaret = needsTrailingSpace

        // With the caret inside a word ("say hel|lo") the re-read word is only
        // a fragment, and neither it nor the word before it is what this one
        // follows, so no pair is learned (R2T-3).
        val previous = when {
            next != null && WordContext.isWordChar(next) && !rereadWord.isNullOrEmpty() -> null
            needsSpace && !rereadWord.isNullOrEmpty() -> rereadWord
            else -> previousWord
        }
        lastSwipeCommit = SwipeCommit(word, needsSpace, needsTrailingSpace, previous)
        learnPair(previous, word)
        previousWord = word
    }

    /** Swaps the word the last gesture committed for one the user picked instead. */
    internal fun replaceSwipeWord(word: String) {
        val ic = currentInputConnection ?: return
        val swiped = lastSwipeCommit ?: return
        if (!textBeforeCaretIs(ic, swiped.text)) {
            Log.w(TAG, "Swiped word is no longer before the caret; ignoring replacement")
            lastSwipeCommit = null
            return
        }

        // The replacement keeps the spaces the gesture added, so the next word
        // is neither glued to it nor separated from it by a second space.
        val replacement = swiped.copy(word = word).text
        ic.beginBatchEdit()
        ic.deleteSurroundingText(swiped.text.length, 0)
        ic.commitText(replacement, 1)
        ic.endBatchEdit()
        selection.onDeleteBefore(swiped.text.length)
        selection.onCommitText(replacement.length)

        lastSwipeCommit = swiped.copy(word = word)
        unlearnPair(swiped.previous, swiped.word)
        learnPair(swiped.previous, word)
        previousWord = word

        // The user overruled the decoder, which is the strongest signal we get
        // about what they meant. Weight it straight away if the field allows learning.
        if (shouldLearnFromField(currentInputEditorInfo)) {
            learnWord(word)
        }
    }

    /**
     * Commits a word tapped on the suggestion strip in place of [currentWord]
     * (empty for a next-word prediction), followed by a space.
     */
    internal fun commitSuggestion(word: String) {
        // Only the visible keyboard edits; a tap parked behind a decode
        // must not land after it was hidden (S-taps-after-hide).
        if (!inputViewVisible) return
        dismissUndo()
        val ic = currentInputConnection ?: return
        val prefix = currentWord
        lastSwipeCommit = null
        autoSpaceAtCaret = false
        cursorStepsPending = 0

        // Only replace the prefix if it really is what sits before the caret.
        if (prefix.isNotEmpty() && !textBeforeCaretIs(ic, prefix, ignoreCase = true)) {
            Log.w(TAG, "Stale completion prefix; ignoring suggestion tap")
            syncWordFromEditor()
            return
        }

        // The caret can sit inside a word ("he|lo"), and the rest of it is what
        // the suggestion replaces. Read what follows before touching the text.
        val after = readTextAfterCaret(ic, WORD_CONTEXT_CHARS)
        val afterWord = if (prefix.isEmpty()) 0 else wordCharactersIn(after)
        val next = after.getOrNull(afterWord)

        // A next-word prediction follows a swiped word, which is committed
        // without a trailing space: without this it would be glued to it
        // ("hi there" + "is") (T1).
        val needsLeadingSpace = prefix.isEmpty() && followsAWord(ic)

        // A space is only this keyboard's to add when nothing at all follows,
        // and never in an e-mail or URL field, where the next key is "@" or
        // "." rather than a new word (T4).
        val needsSpace = fieldTakesTrailingSpace() && (next == null || startsAToken(next))
        val text = (if (needsLeadingSpace) " " else "") + word + if (needsSpace) " " else ""
        // With a space already in the text, step over it: the word is finished,
        // so the next key starts the next word rather than extending this one.
        val caretStep = if (!needsSpace && next != null && next.isWhitespace()) 1 else 0

        ic.beginBatchEdit()
        if (prefix.isNotEmpty() || afterWord > 0) {
            ic.deleteSurroundingText(prefix.length, afterWord)
        }
        ic.commitText(text, 1 + caretStep)
        ic.endBatchEdit()
        selection.onDeleteBefore(prefix.length)
        // Deleting after the caret leaves it where it was, so only the commit
        // (and the step over the space already there) moves it.
        selection.onCommitText(text.length + caretStep)

        autoSpaceAtCaret = needsSpace
        if (shouldLearnFromField(currentInputEditorInfo)) {
            learnWord(word)
        }
        learnPair(previousWord, word)
        currentWord = ""
        currentWordTypedHere = true
        currentWordOpenedUnderShift = false
        // In an e-mail or URL field the word stays glued to the address, so it
        // is no context for a next word: a prediction tapped there would bring
        // the space T4 keeps out (R1T-5).
        previousWord = if (fieldTakesTrailingSpace()) word else null
    }

    /**
     * Takes [word] back out of what this keyboard learned from the user (B3).
     * Only a word the user taught can be taken back; the strip only
     * long-presses those (see [SwipeDictionary.isForgettable]).
     *
     * When the word left the lexicon (a word [learnWord] had promoted), every
     * learned next-word pair it is part of goes too (S5), it is announced, and
     * the strip offers an undo for [UNDO_WINDOW_MS] that puts back exactly
     * what was removed. A shipped word only loses its boost and stays offered,
     * so there is nothing to announce or undo (M-5, R2-M2).
     *
     * [SwipeDictionary.forget] writes the learned-word file before it returns,
     * so it runs on IO; [persistLearned] then rebuilds the decoder's trie.
     */
    internal fun forgetSuggestion(word: String) {
        val previous = previousWord
        cancelUndo()
        serviceScope.launch {
            var forgottenPairs: NextWordPredictor.ForgottenPairs? = null
            val forgotten = withContext(Dispatchers.IO) {
                swipeDictionary.forget(word)?.also {
                    // A word that left the lexicon must stop being predicted
                    // from any context, not only after [previous] (S5). What
                    // went is kept so undo restores exactly that (T10).
                    if (it.leftLexicon) forgottenPairs = nextWordPredictor.forgetWord(it.word)
                }
            } ?: return@launch
            // Saves the change and rebuilds the trie, so the word stops coming
            // out of gestures too, not only out of the strip.
            persistLearned()
            suggestionsRevision++
            if (!forgotten.leftLexicon) return@launch
            undoForgetWord = word
            undoSnapshot = forgotten
            undoPrevious = previous
            undoPredictorSnapshot = forgottenPairs
            forgottenEvent++
            keyboardView?.let { view ->
                if (preferences.settings.value.hapticFeedback) {
                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                }
                view.announceForAccessibility(getString(R.string.suggestion_forgotten, word))
            }
            scheduleUndoExpiry()
        }
    }

    /** Puts back exactly what the last forget took and clears the offer (M-5, R2-M2). */
    internal fun undoForget() {
        val snapshot = undoSnapshot ?: return
        val predictorSnapshot = undoPredictorSnapshot
        cancelUndo()
        serviceScope.launch {
            withContext(Dispatchers.IO) {
                swipeDictionary.restore(snapshot)
                // T10: restore only what the forget removed, never invent a pair.
                predictorSnapshot?.let { nextWordPredictor.restorePairs(it) }
            }
            persistLearned()
            suggestionsRevision++
        }
    }

    private fun cancelUndo() {
        undoExpiryJob?.cancel()
        undoExpiryJob = null
        undoForgetWord = null
        undoSnapshot = null
        undoPrevious = null
        undoPredictorSnapshot = null
    }

    /** Typing on, or moving to another field, ends the undo offer. */
    private fun dismissUndo() {
        if (undoForgetWord != null) cancelUndo()
    }

    private fun scheduleUndoExpiry() {
        undoExpiryJob?.cancel()
        undoExpiryJob = serviceScope.launch {
            delay(UNDO_WINDOW_MS)
            undoForgetWord = null
            undoSnapshot = null
            undoPrevious = null
        }
    }

    internal fun handleTextInput(text: String) {
        // Only the visible keyboard edits; a tap parked behind a decode
        // must not land after it was hidden (S-taps-after-hide).
        if (!inputViewVisible) return
        dismissUndo()
        autoCorrectRevert = null
        val ic = currentInputConnection ?: return
        val wasSwipe = lastSwipeCommit != null
        lastSwipeCommit = null
        val wasAutoSpace = autoSpaceAtCaret
        autoSpaceAtCaret = false
        cursorStepsPending = 0
        val isPunctuation = text.length == 1 && text[0] in ".,!?:;)]}\"'-"
        val isSpace = text == " "
        val restoreBoundary = restoreWordBoundary
        restoreWordBoundary = false

        // Closing punctuation goes onto the word, not onto the space this
        // keyboard added after it: "hello ." becomes "hello." (A5). Quotes are
        // ambiguous — they may open a quotation — so they keep the space (L-1).
        if (wasAutoSpace && text.length == 1 && isClosingPunctuation(text[0]) && textBeforeCaretIs(ic, " ")) {
            // Before a following word the space stays between the two:
            // "big |world" + "." is "big. |world", not "big.world" (R1T-4).
            val replacement = if (tokenFollowsCaret(ic)) "$text " else text
            ic.beginBatchEdit()
            ic.deleteSurroundingText(1, 0)
            ic.commitText(replacement, 1)
            ic.endBatchEdit()
            selection.onDeleteBefore(1)
            selection.onCommitText(replacement.length)
            // That space is still this keyboard's own, so a Space tapped next
            // is absorbed rather than doubled (R2T-2).
            autoSpaceAtCaret = replacement != text
            trackInput(text)
            return
        }

        // A Space tapped out of habit where this keyboard already put one
        // before the next word (after a gesture, a picked word or the
        // punctuation swap above): the space is there, so nothing is typed
        // (R1T-4, R2T-2). At the end of the text the Space is typed as before.
        if (wasAutoSpace && isSpace && textBeforeCaretIs(ic, " ") && tokenFollowsCaret(ic)) {
            trackInput(text)
            return
        }

        if (wasSwipe && !isPunctuation && !isSpace) {
            val before = ic.getTextBeforeCursor(OPENS_A_WORD_LOOKBACK, 0)
            val needsSpace = !before.isNullOrEmpty() && !opensAWord(before)
            if (needsSpace) {
                ic.beginBatchEdit()
                ic.commitText(" $text", 1)
                ic.endBatchEdit()
                selection.onCommitText(text.length + 1)
                trackInput(text)
                return
            }
        }

        if (restoreBoundary && !isPunctuation && !isSpace) {
            val before = ic.getTextBeforeCursor(OPENS_A_WORD_LOOKBACK, 0)
            if (!before.isNullOrEmpty() && !opensAWord(before)) {
                ic.beginBatchEdit()
                ic.commitText(" $text", 1)
                ic.endBatchEdit()
                selection.onCommitText(text.length + 1)
                trackInput(text)
                return
            }
        }

        ic.commitText(text, 1)
        selection.onCommitText(text.length)
        trackInput(text)
    }

    internal fun handleAction(actionId: Int) {
        // Only the visible keyboard edits; a tap parked behind a decode
        // must not land after it was hidden (S-taps-after-hide).
        if (!inputViewVisible) return
        dismissUndo()
        restoreWordBoundary = false
        finishCurrentWord()
        previousWord = null
        lastSwipeCommit = null
        autoSpaceAtCaret = false
        cursorStepsPending = 0
        handleEditorAction(actionId)
    }

    /**
     * A whole swiped word was just deleted back across its separating space:
     * the next typed text starts a fresh word (leading space) instead of
     * gluing onto the word before the caret. One-shot; consumed by the next
     * text commit and cleared by any other edit.
     */
    private var restoreWordBoundary = false

    /**
     * Set when autocorrect replaced a typed word: what the user typed and the
     * fix that took its place. The first backspace afterwards restores the
     * typed word, so a correction is never a one-way door.
     */
    private var autoCorrectRevert: Pair<String, String>? = null

    internal fun handleDelete() {
        // Only the visible keyboard edits; a tap parked behind a decode
        // must not land after it was hidden (S-taps-after-hide).
        if (!inputViewVisible) return
        dismissUndo()
        restoreWordBoundary = false
        val ic = currentInputConnection ?: return
        // The first backspace after an autocorrect swap restores what was
        // typed, exactly as it was.
        val revert = autoCorrectRevert
        if (revert != null) {
            autoCorrectRevert = null
            val (typed, fix) = revert
            if (textBeforeCaretIs(ic, "$fix ")) {
                ic.beginBatchEdit()
                ic.deleteSurroundingText(fix.length + 1, 0)
                ic.commitText("$typed ", 1)
                ic.endBatchEdit()
                selection.onDeleteBefore(fix.length + 1)
                selection.onCommitText(typed.length + 1)
                currentWord = typed
                currentWordTypedHere = true
                return
            }
        }
        val swipe = lastSwipeCommit
        lastSwipeCommit = null
        autoSpaceAtCaret = false
        cursorStepsPending = 0
        if (swipe != null) {
            // The first backspace after a gesture takes the whole word, along
            // with the spaces that were inserted to separate it. Checked first:
            // editors that never report selection changes give no other sign
            // that the caret has moved since the commit, and deleting blind
            // would take out whatever text sits there now.
            val committed = swipe.text
            if (textBeforeCaretIs(ic, committed)) {
                ic.deleteSurroundingText(committed.length, 0)
                selection.onDeleteBefore(committed.length)
                // Taken straight back, so the decoder got it wrong: forget
                // the pair and predict from the word before it again.
                unlearnPair(swipe.previous, swipe.word)
                // The caret is back at the end of the word before the swiped
                // one. The deleted word separated two words, and deleting a
                // whole swiped word means re-entering it, so the next typed
                // text starts a fresh word instead of gluing on (T1 revisit).
                if (committed.startsWith(" ")) restoreWordBoundary = true
                syncWordFromEditor()
                return
            }
            Log.w(TAG, "Swiped word is no longer before the caret; deleting one character")
        }

        try {
            val selectedText = ic.getSelectedText(0)
            if (!selectedText.isNullOrEmpty()) {
                ic.commitText("", 1)
                selection.onCommitText(0)
                syncWordFromEditor()
                return
            }
            deleteLastGrapheme(ic)
        } catch (e: Exception) {
            Log.w(TAG, "Delete failed in the editor; falling back to KEYCODE_DEL", e)
            sendKeyEdit(KeyEvent.KEYCODE_DEL)
        }
        if (currentWord.isNotEmpty()) {
            currentWord = currentWord.dropLast(1)
            if (currentWord.isEmpty()) {
                currentWordOpenedUnderShift = false
                // A word re-read from the editor and deleted to nothing: what
                // is typed in its place is the user's own, and is learned (R2T-4).
                currentWordTypedHere = true
            }
        } else {
            // Deleted back across a word boundary: the caret is now at the
            // end of an older word, which our own edits no longer describe.
            syncWordFromEditor()
        }
    }

    /**
     * Deletes one user-visible character before the caret. Emoji (surrogate
     * pairs, ZWJ sequences, flags, skin tones) are a single cluster, so a
     * one-unit [android.view.inputmethod.InputConnection.deleteSurroundingText]
     * would split them.
     *
     * Never asks the editor to delete "1 code point" when the caret is at the
     * start: Compose [androidx.compose.foundation.text.BasicTextField] throws
     * `start cannot be negative` and takes down the host (this app, in the
     * companion playground).
     *
     */
    private fun deleteLastGrapheme(ic: InputConnection) {
        // Terminals (Termux and friends) have no text buffer to inspect, so
        // the text before the caret always looks empty. They only understand
        // key events.
        val info = currentInputEditorInfo
        if (info != null && FieldInputKind.isRawKeyEditor(info.inputType)) {
            sendKeyEdit(KeyEvent.KEYCODE_DEL)
            return
        }
        val before = ic.getTextBeforeCursor(GRAPHEME_LOOKBACK, 0)
        val units = GraphemeClusters.utf16LengthOfLastCluster(before ?: "")
        if (units > 0) {
            ic.deleteSurroundingText(units, 0)
            selection.onDeleteBefore(units)
            return
        }
        // Unknown surrounding text (some editors return null), or nothing
        // before the caret. KEYCODE_DEL is a no-op on an empty field instead
        // of crashing Compose, and some apps react to it there (split OTP
        // boxes moving back, recipient chips being removed).
        sendKeyEdit(KeyEvent.KEYCODE_DEL)
    }

    /**
     * Sends a key the editor interprets itself. Where the caret lands is up
     * to the editor (Enter may run an action, DPAD may stop at a line end),
     * so the next selection update is adopted as ours.
     */
    private fun sendKeyEdit(keyCode: Int) {
        selection.invalidate()
        sendDownUpKeyEvents(keyCode)
    }

    /**
     * True when [expected] is exactly the text before the caret. Editors that
     * cannot say (raw-key terminals, or a null from getTextBeforeCursor) are
     * trusted, since the alternative is never deleting anything there.
     */
    private fun textBeforeCaretIs(
        ic: InputConnection,
        expected: String,
        ignoreCase: Boolean = false
    ): Boolean {
        if (FieldInputKind.isRawKeyEditor(currentInputEditorInfo?.inputType ?: 0)) return true
        val before = ic.getTextBeforeCursor(expected.length, 0) ?: return true
        return before.toString().equals(expected, ignoreCase)
    }

    /**
     * True when the text [before] the caret ends in a character a new word can
     * follow without a space of its own (or is empty). An apostrophe or a
     * straight double quote opens a quotation only where no word comes right
     * before it: "say '|" does, but "my dogs'|", "'hello'|" and "\"hi\"|" end
     * in a closing one (R2T-5, R3T-2). After a one-letter word an apostrophe
     * is an elision ("o'|clock", "O'|Brien"), so it takes the word too (R3T-1).
     * [before] needs its last [OPENS_A_WORD_LOOKBACK] characters for that.
     */
    private fun opensAWord(before: CharSequence): Boolean {
        val c = before.lastOrNull() ?: return true
        if (c == '\'' || c == '’' || c == '"') {
            val prior = before.getOrNull(before.length - 2)
            if (prior == null || !WordContext.isWordChar(prior)) return true
            if (c == '"') return false
            val stemStart = before.getOrNull(before.length - 3)
            return stemStart == null || !WordContext.isWordChar(stemStart)
        }
        return c.isWhitespace() || c in "([{<“‘–—-/@#*"
    }

    /**
     * True when the character before the caret is part of a word, so whatever
     * this keyboard commits next needs a space in front of it. Unknown text
     * (terminals, null) counts as no word: there is nothing to separate from.
     */
    private fun followsAWord(ic: InputConnection): Boolean {
        val before = try {
            ic.getTextBeforeCursor(1, 0)
        } catch (e: Exception) {
            Log.w(TAG, "Could not read text before the caret", e)
            null
        }
        return !before.isNullOrEmpty() && WordContext.isWordChar(before[0])
    }

    /**
     * True for characters that close a word: punctuation and quotes, which sit
     * tight against the word before them.
     */
    private fun closesAWord(c: Char): Boolean = c in ".,!?:;)]}\"'"

    /**
     * True when [c] starts something the word before it must be kept apart
     * from: a word, a number, a mention, a bracket or an emoji. Whitespace and
     * closing punctuation do not (R3T-3).
     */
    private fun startsAToken(c: Char?): Boolean = c != null && !c.isWhitespace() && !closesAWord(c)

    /**
     * True when a token starts right after the caret, so the automatic space
     * before it stays and a Space tapped there is not typed again (R3T-3).
     */
    private fun tokenFollowsCaret(ic: InputConnection): Boolean =
        startsAToken(readTextAfterCaret(ic, 1).firstOrNull())

    /**
     * Whether this field takes the space a picked word is followed by. An
     * e-mail address or a URL is typed as one token, so there the space would
     * only be something the next key has to survive (T4).
     */
    private fun fieldTakesTrailingSpace(): Boolean =
        fieldInputKind != FieldInputKind.EMAIL && fieldInputKind != FieldInputKind.URI

    /**
     * Genuine closing punctuation that swaps back the automatic space. Quotes
     * are excluded — a quote may be opening one, so it must keep the space
     * that separates it from the picked word (L-1).
     */
    private fun isClosingPunctuation(c: Char): Boolean = c in ".,!?:;)]},"

    /** The editor's text after the caret, or empty when it cannot say. */
    private fun readTextAfterCaret(ic: InputConnection, maxChars: Int): CharSequence {
        return try {
            ic.getTextAfterCursor(maxChars, 0) ?: ""
        } catch (e: Exception) {
            // Terminals expose no text; the caller treats it as the end of the word.
            Log.w(TAG, "Could not read text after the caret", e)
            ""
        }
    }

    /**
     * How many characters at the start of [text] belong to the word at the
     * caret, using exactly the [WordContext.isWordChar] definition. Digits and
     * hyphens after the caret are not part of the word being replaced, so a
     * completion must not delete them (L-2).
     */
    private fun wordCharactersIn(text: CharSequence): Int {
        var count = 0
        while (count < text.length) {
            val c = text[count]
            if (!WordContext.isWordChar(c)) break
            count++
        }
        return count
    }

    /**
     * Whisper's capital first letter only makes sense at a sentence start; mid
     * sentence it comes back down, except for "I" and its contractions, which
     * are capitalised wherever they sit, and except for names ("John", "Sarah")
     * and learned names, which keep their capital. Mid-sentence, only a closed
     * class of function words is lowercased (R2-M1).
     */
    private fun dictationCase(text: String, atSentenceStart: Boolean): String {
        if (atSentenceStart) return text
        val first = text.firstOrNull() ?: return text
        if (!first.isUpperCase()) return text
        val firstWord = text.takeWhile { it.isLetter() || it == '\'' }
        if (firstWord.equals("I", ignoreCase = true) || firstWord.startsWith("I'", ignoreCase = true)) {
            return text
        }
        // An all-caps word ("US", "IT", "NASA") is spelled that way on purpose.
        if (firstWord.length > 1 && firstWord.all { !it.isLetter() || it.isUpperCase() }) return text
        // Only lowercase a closed class of function words mid-sentence, so a
        // dictated name keeps its capital even if it is also a common word.
        if (firstWord.lowercase() in FUNCTION_WORDS) {
            return first.lowercaseChar() + text.substring(1)
        }
        return text
    }


    /**
     * Updates the word tracking for committed [text]: letters extend
     * [currentWord], a space finishes it and makes it the prediction context,
     * anything else (punctuation, emoji, pasted or dictated text) finishes it
     * and ends the context.
     */
    private fun trackInput(text: String) {
        if (text.length == 1 && WordContext.isWordChar(text[0])) {
            // The caret's caps mode at the first letter is the only record of
            // whether a leading capital was the user's or auto-shift's (A6).
            if (currentWord.isEmpty()) {
                currentWordOpenedUnderShift = cursorWantsShift
                currentWordAtSentenceStart = letterStartedASentence()
            } else if (!currentWordTypedHere) {
                // A letter typed onto a word re-read from the editor: the user
                // is correcting or extending it, so it is theirs and is learned
                // (R3T-4). How its first letter was cased is unknown, so its
                // leading capital counts as sentence case, not as a name.
                currentWordTypedHere = true
                currentWordOpenedUnderShift = false
                currentWordAtSentenceStart = true
            }
            currentWord += text
            return
        }
        // The standalone English pronoun: "i" finalized by a space is
        // capitalized in the editor, and finishCurrentWord below learns the
        // display form "I". Only in fields where the keyboard also learns,
        // so passwords and incognito fields keep the user's exact text.
        if (text == " " && currentWord == "i" && shouldLearnFromField(currentInputEditorInfo)) {
            val ic = currentInputConnection
            if (ic != null && textBeforeCaretIs(ic, "i ")) {
                ic.beginBatchEdit()
                ic.deleteSurroundingText(2, 0)
                ic.commitText("I ", 1)
                ic.endBatchEdit()
                selection.onDeleteBefore(2)
                selection.onCommitText(2)
                currentWord = "I"
            }
        }
        // Autocorrect (settings toggle, default off): an unknown word
        // finalized by a space is swapped for the dictionary's closest match.
        // The first backspace afterwards restores what was typed.
        if (text == " " && autoCorrectRevert == null && this::preferences.isInitialized &&
            preferences.settings.value.autoCorrect && currentWordTypedHere
        ) {
            val ic = currentInputConnection
            val typed = currentWord
            if (ic != null && typed.length >= 4 && typed.first() in 'a'..'z' &&
                shouldLearnFromField(currentInputEditorInfo) &&
                SwipeDictionary.getInstance(this).scoreOf(typed.lowercase()) == 0 &&
                textBeforeCaretIs(ic, "$typed ")
            ) {
                val fix = SwipeDictionary.getInstance(this)
                    .getCorrections(typed, maxCount = 1)
                    .firstOrNull()
                if (fix != null && fix.lowercase() != typed.lowercase()) {
                    ic.beginBatchEdit()
                    ic.deleteSurroundingText(typed.length + 1, 0)
                    ic.commitText("$fix ", 1)
                    ic.endBatchEdit()
                    selection.onDeleteBefore(typed.length + 1)
                    selection.onCommitText(fix.length + 1)
                    autoCorrectRevert = typed to fix
                    currentWord = fix
                }
            }
        }
        val finished = finishCurrentWord()
        previousWord = if (text == " ") finished ?: previousWord else null
    }

    /**
     * Ends [currentWord] and returns it (null if there was none). A word typed
     * by hand is offered to the dictionary, and the pair it forms with
     * [previousWord] to the predictor. Words the user types by hand are
     * exactly the ones the shipped list is missing — names, slang, jargon —
     * so learning them is what makes gestures work on their own vocabulary.
     */
    private fun finishCurrentWord(): String? {
        val word = currentWord
        val typedHere = currentWordTypedHere
        val openedUnderShift = currentWordOpenedUnderShift
        val atSentenceStart = currentWordAtSentenceStart
        currentWord = ""
        currentWordTypedHere = true
        currentWordOpenedUnderShift = false
        currentWordAtSentenceStart = false
        if (word.isEmpty()) return null
        if (typedHere) {
            if (shouldLearnFromField(currentInputEditorInfo) && SwipeDictionary.normalize(word) != null) {
                learnWord(word, deliberateCasing = isDeliberateCasing(word, openedUnderShift, atSentenceStart))
            }
            learnPair(previousWord, word)
        }
        return word
    }

    /**
     * True when the word's capitals are the user's own and worth remembering
     * as its display form (A6):
     * - an all-caps word is not: that is caps lock or emphasis ("NO"), and it
     *   would make every later "no" come out shouted;
     * - a capital after the first letter is ("iPhone", "McDonald");
     * - a leading capital is only when the word began mid-sentence with shift
     *   off ("London" in "I live in London"). A sentence-start capital is
     *   ordinary sentence case, even where the field has no caps flags.
     *
     * Edge quotes and apostrophes are not part of the word: in "'Hello'" the
     * capital is still the first letter's (R2T-1).
     */
    private fun isDeliberateCasing(word: String, openedUnderShift: Boolean, atSentenceStart: Boolean): Boolean {
        val bare = SwipeDictionary.trimWordEdges(word)
        val letters = bare.filter { it.isLetter() }
        if (letters.length > 1 && letters.all { it.isUpperCase() }) return false
        if (bare.drop(1).any { it.isUpperCase() }) return true
        return !openedUnderShift && !atSentenceStart
    }

    /**
     * True when [before] ends at a sentence start, so a dictated capital there
     * begins a new sentence and keeps its case. Uses Android's own sentence
     * rules: ". ! ?", a newline, closing quotes or brackets, and an empty field
     * all count (the trailing space lets Android recognise a trailing
     * terminator).
     */
    private fun textStartsASentence(before: CharSequence): Boolean {
        return TextUtils.getCapsMode(before.toString() + " ", before.length + 1, TextUtils.CAP_MODE_SENTENCES) != 0
    }

    /**
     * Whether the letter just committed began a sentence, by Android's own
     * sentence rules applied to the text before it. Fields this keyboard does
     * not learn from are never read; there, and when the editor cannot say,
     * the answer is "yes", which only ever keeps a casing from being learned.
     *
     * A letter right after an opening quote that follows a space (or nothing)
     * begins quoted speech, which Android does not count after a comma
     * ('He said, "Hello') or after a curly quote it does not skip (R3T-5).
     */
    private fun letterStartedASentence(): Boolean {
        if (!shouldLearnFromField(currentInputEditorInfo)) return true
        val before = try {
            currentInputConnection?.getTextBeforeCursor(SENTENCE_LOOKBACK, 0)
        } catch (e: Exception) {
            Log.w(TAG, "Could not read text before the caret", e)
            null
        } ?: return true
        if (before.isEmpty()) return true
        // The letter itself is already in the editor.
        val upToLetter = before.subSequence(0, before.length - 1)
        if (TextUtils.getCapsMode(upToLetter, upToLetter.length, TextUtils.CAP_MODE_SENTENCES) != 0) return true
        // A straight ' is a word character, so it is the word's first
        // character rather than something before it; it is never seen here.
        val quote = upToLetter.lastOrNull() ?: return false
        if (quote !in "\"‘“«") return false
        val beforeQuote = upToLetter.getOrNull(upToLetter.length - 2)
        return beforeQuote == null || beforeQuote.isWhitespace()
    }

    /**
     * The next words after [previous] for the strip, in the casing the
     * dictionary has learned for them: "Parth" and "iPhone" are names the user
     * taught, and the lexicon only knows their lower-case spelling (S3).
     */
    internal fun nextWordSuggestions(previous: String): List<String> {
        // Learned pairs count only toward real words (S4). One-letter words
        // ("I", "a") are too short for the dictionary, so they are not its to
        // judge. A longer word it cannot hold (accents, digits) is not offered:
        // it could never be forgotten from the strip (R1T-8).
        return nextWordPredictor.predict(previous, maxCount = NEXT_WORD_SUGGESTIONS) { follower ->
            follower.length == 1 || swipeDictionary.scoreOf(follower) > 0
        }.map { swipeDictionary.getDisplayForm(it) }
    }

    /** Records [previous] → [word] for next-word prediction, if the field allows learning. */
    private fun learnPair(previous: String?, word: String) {
        if (previous == null || !shouldLearnFromField(currentInputEditorInfo)) return
        nextWordPredictor.learn(previous, word)
        scheduleLearnedWordSave()
    }

    private fun unlearnPair(previous: String?, word: String) {
        if (previous == null || !shouldLearnFromField(currentInputEditorInfo)) return
        nextWordPredictor.unlearn(previous, word)
        scheduleLearnedWordSave()
    }

    /**
     * Offers a word to the dictionary and pushes an in-lexicon score bump
     * straight into the live beam.
     *
     * [deliberateCasing] is forwarded to [SwipeDictionary.learn]: a capital the
     * user asked for becomes the word's display form, a capital the auto-shift
     * supplied does not. Words picked or replaced from the strip are never
     * deliberate — the user chose a word, not a casing (A6).
     *
     * [SwipeDictionary.learn] returns the word's new score when it was already
     * part of the lexicon; forwarding that to
     * [SwipeNeuralDecoder.bumpScore] is an O(1) map write on the calling
     * thread, so a reused word wins its ranking boost immediately instead of
     * waiting for the next genuinely-new word to trigger a full trie
     * rebuild. A null return means the word is new (or not yet promoted) and
     * only the debounced [updateBeam] path can reflect it.
     */
    private fun learnWord(rawWord: String, deliberateCasing: Boolean = false) {
        val newScore = swipeDictionary.learn(rawWord, deliberateCasing)
        if (newScore != null) {
            val normalized = SwipeDictionary.normalize(rawWord)
            if (normalized != null) {
                neuralDecoder.value?.bumpScore(normalized, newScore)
            }
        }
        scheduleLearnedWordSave()
    }

    private fun scheduleLearnedWordSave() {
        dictionarySaveJob?.cancel()
        dictionarySaveJob = serviceScope.launch {
            delay(SAVE_DEBOUNCE_MS)
            persistLearned()
        }
    }

    private fun saveLearnedWordsNow() {
        dictionarySaveJob?.cancel()
        dictionarySaveJob = null
        serviceScope.launch { persistLearned() }
    }

    private suspend fun persistLearned() {
        withContext(Dispatchers.IO) {
            swipeDictionary.persistLearnedWords()
            nextWordPredictor.persist()
            neuralDecoder.value?.updateBeam(swipeDictionary)
        }
    }

    private fun resetInputState() {
        lastSwipeCommit = null
        autoSpaceAtCaret = false
        cursorStepsPending = 0
        currentWord = ""
        currentWordTypedHere = true
        currentWordOpenedUnderShift = false
        previousWord = null
    }

    /**
     * Re-reads the word at the caret, and the one before it, from the editor:
     * for when our own edits no longer describe the text there (a new field,
     * the caret moved, a delete back across a word boundary).
     */
    private fun syncWordFromEditor() {
        currentWord = ""
        currentWordTypedHere = true
        currentWordOpenedUnderShift = false
        previousWord = null
        // Nothing reads them in fields without suggestions, which include
        // passwords and terminals; don't read those fields' text at all.
        if (!fieldAllowsSuggestions) return
        val ic = currentInputConnection ?: return
        val before = try {
            ic.getTextBeforeCursor(WORD_CONTEXT_CHARS, 0)
        } catch (e: Exception) {
            Log.w(TAG, "Could not read text before the caret", e)
            null
        } ?: return
        val context = WordContext.parse(before, truncated = before.length >= WORD_CONTEXT_CHARS)
        currentWord = context.current
        currentWordTypedHere = context.current.isEmpty()
        previousWord = context.previous
    }

    // --- Editing helpers ----------------------------------------------------

    internal fun handleEditorAction(actionId: Int) {
        val ic = currentInputConnection ?: return
        if (actionId != EditorInfo.IME_ACTION_UNSPECIFIED && actionId != EditorInfo.IME_ACTION_NONE) {
            ic.performEditorAction(actionId)
        } else {
            sendKeyEdit(KeyEvent.KEYCODE_ENTER)
        }
    }

    /** Pastes the offered one-time code, behind the same hidden-view guard as typing. */
    internal fun commitOtpCode(code: String) {
        if (!inputViewVisible) return
        val ic = currentInputConnection ?: return
        ic.commitText(code, 1)
        selection.onCommitText(code.length)
        otpCode = null
        inlineSuggestions = emptyList()
    }

    /**
     * Space-bar trackpad: moves the caret by one character per step. The DPAD
     * key events land asynchronously and the editor reports them as a selection
     * update, so the word at the caret is re-read there (see
     * [onUpdateSelection]) rather than here, before the text has moved.
     */
    internal fun moveCursor(offset: Int) {
        if (offset == 0) return
        // A trackpad drag parked behind a decode must not move the caret of a
        // field the keyboard was hidden from (S-taps-after-hide, R2-L5).
        if (!inputViewVisible) return
        dismissUndo()
        val ic = currentInputConnection ?: return
        resetInputState()
        cursorStepsPending = if (offset > 0) offset else -offset
        if (offset > 0) {
            for (i in 0 until offset) {
                sendKeyEdit(KeyEvent.KEYCODE_DPAD_RIGHT)
            }
        } else {
            for (i in 0 until -offset) {
                sendKeyEdit(KeyEvent.KEYCODE_DPAD_LEFT)
            }
        }
    }

    /**
     * Double-space period: takes back the space before the caret and types
     * ". " in its place, in one batch so an editor never sees the intermediate
     * text. The space is only taken back when it is really there — the editor
     * may have rewritten the text since it was committed (A9).
     */
    internal fun handleDoubleSpacePeriod() {
        // Only the visible keyboard edits; a tap parked behind a decode
        // must not land after it was hidden (S-taps-after-hide).
        if (!inputViewVisible) return
        dismissUndo()
        val ic = currentInputConnection ?: return
        lastSwipeCommit = null
        autoSpaceAtCaret = false
        cursorStepsPending = 0
        val hasSpace = textBeforeCaretIs(ic, " ")

        ic.beginBatchEdit()
        if (hasSpace) {
            ic.deleteSurroundingText(1, 0)
        }
        ic.commitText(". ", 1)
        ic.endBatchEdit()
        if (hasSpace) {
            selection.onDeleteBefore(1)
        }
        selection.onCommitText(2)

        finishCurrentWord()
        previousWord = null
    }

    /**
     * Commits dictated text. The controller adds a trailing space but knows
     * nothing about the field, so the two things that depend on the text
     * before the caret are done here: the space that keeps the dictation off
     * the previous word, and Whisper's capital first letter, which reads as a
     * new sentence when it is typed mid-sentence (D4).
     */
    internal fun commitDictation(text: String) {
        if (text.isEmpty()) return
        val ic = currentInputConnection ?: return
        lastSwipeCommit = null
        autoSpaceAtCaret = false
        cursorStepsPending = 0

        val before = try {
            ic.getTextBeforeCursor(SENTENCE_LOOKBACK, 0)
        } catch (e: Exception) {
            Log.w(TAG, "Could not read text before the caret", e)
            null
        }
        val needsSpace = !before.isNullOrEmpty() && !opensAWord(before)
        // Decide sentence start from the text before the caret, not from
        // cursorWantsShift: a field without caps flags (or auto-caps off) still
        // has sentence starts after ". ! ?", and a dictated capital there is
        // ordinary sentence case (M-2).
        val atSentenceStart = before.isNullOrEmpty() || textStartsASentence(before)
        val committed = (if (needsSpace) " " else "") + dictationCase(text, atSentenceStart)

        ic.beginBatchEdit()
        ic.commitText(committed, 1)
        ic.endBatchEdit()
        selection.onCommitText(committed.length)
        trackInput(committed)
    }

    private fun launchSettingsActivity(requestMic: Boolean = false) {
        requestHideSelf(0)
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if (requestMic) {
                putExtra(MainActivity.EXTRA_REQUEST_MIC, true)
            }
        }
        try {
            val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            PendingIntent.getActivity(this, if (requestMic) 1 else 0, intent, flags).send()
        } catch (e: Exception) {
            Log.w(TAG, "PendingIntent launch failed; falling back to startActivity", e)
            try {
                startActivity(intent)
            } catch (e2: Exception) {
                Log.e(TAG, "Could not launch settings activity", e2)
            }
        }
    }

    private fun playKeySound(effectType: Int) {
        if (preferences.settings.value.soundFeedback) {
            audioManager?.playSoundEffect(effectType, 1.0f)
        }
    }

    /**
     * True when the focused field allows personalized dictionary learning.
     * Returns false for the kinds [FieldInputKind.allowsLearning] rules out
     * (passwords, PINs, terminals, e-mail addresses and URLs), for fields that
     * asked for no suggestions at all (their text is not the user's own copy
     * to learn from, T9), for fields requesting
     * [EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING], or when [info] is null.
     */
    private fun shouldLearnFromField(info: EditorInfo?): Boolean {
        if (info == null) return false
        if (info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0) {
            return false
        }
        if (info.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0) {
            return false
        }
        // Classified without the OTP override, which would hide a
        // number-password variation behind OTP.
        return FieldInputKind.from(info.inputType).allowsLearning
    }

    private fun enterInputViewLifecycle() {
        if (inputViewVisible) return
        if (lifecycleRegistry.currentState < Lifecycle.State.STARTED) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        }
        if (lifecycleRegistry.currentState < Lifecycle.State.RESUMED) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        inputViewVisible = true
    }

    private fun leaveInputViewLifecycle() {
        if (!inputViewVisible) return
        if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        }
        if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        }
        inputViewVisible = false
    }

    private fun switchIme() {
        if (Build.VERSION.SDK_INT >= 28) {
            switchToNextInputMethod(false)
            return
        }
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        val token = window?.window?.attributes?.token
        if (imm != null && token != null) {
            @Suppress("DEPRECATION")
            imm.switchToNextInputMethod(token, false)
        }
    }

    /**
     * Re-reads auto-shift from the editor's caret. [android.view.inputmethod.InputConnection.getCursorCapsMode]
     * looks at the actual surrounding text, so a dismissed-and-reshown keyboard
     * mid-sentence stays lowercase, and a caret after ". " comes back in shift.
     */
    private fun refreshCursorCaps() {
        val info = currentInputEditorInfo
        val capsMode = try {
            val ic = currentInputConnection
            when {
                info == null -> 0
                ic != null -> ic.getCursorCapsMode(info.inputType)
                else -> info.initialCapsMode
            }
        } catch (_: Exception) {
            info?.initialCapsMode ?: 0
        }
        cursorWantsShift = Capitalization.wantsShift(
            autoCapsEnabled = preferences.settings.value.autoCapitalization,
            fieldAllowsCaps = fieldAllowsCaps,
            cursorCapsMode = capsMode
        )
    }

    private companion object {
        private const val TAG = "ComposeKeyboard"
        const val SAVE_DEBOUNCE_MS = SwipeConstants.SAVE_DEBOUNCE_MS
        /** How long an undo offer for a forgotten word stays on the strip. */
        private const val UNDO_WINDOW_MS = 4000L
        /** Long enough for family ZWJ sequences and subdivision-flag tags. */
        private const val GRAPHEME_LOOKBACK = 64
        /** Enough text before the caret to hold the current and the previous word. */
        private const val WORD_CONTEXT_CHARS = 64
        /** Enough text before a word to find the end of the previous sentence. */
        private const val SENTENCE_LOOKBACK = 32
        /** Enough text before the caret to tell an elision from a closing apostrophe. */
        private const val OPENS_A_WORD_LOOKBACK = 3

        /**
         * Closed class of English function words whose casing dictation may override
         * mid-sentence: articles, pronouns other than "I", prepositions,
         * conjunctions, auxiliary and modal verbs, and common adverbs. Names are
         * never in this list, so a dictated "John", "David" or "Sarah" keeps its
         * capital whatever its lexicon score (R2-M1). About 150 words.
         */
        private val FUNCTION_WORDS = setOf(
            // articles
            "a", "an", "the",
            // pronouns (except "I")
            "me", "you", "he", "she", "it", "we", "they", "him", "her", "us", "them",
            "my", "your", "his", "its", "our", "their", "mine", "yours", "hers", "ours", "theirs",
            // prepositions
            "in", "on", "at", "to", "for", "of", "with", "by", "from", "as", "into",
            "through", "during", "before", "after", "above", "below", "between",
            "under", "over", "near", "upon", "against", "among", "across", "behind",
            "beyond", "except", "per", "via", "within", "without",
            // conjunctions
            "and", "but", "or", "nor", "yet", "so", "for", "because", "although",
            "though", "since", "unless", "until", "while", "whereas", "either",
            "neither", "whether",
            // auxiliaries and modals
            "am", "is", "are", "was", "were", "be", "been", "being", "have", "has",
            "had", "having", "do", "does", "did", "doing", "would", "shall",
            "should", "can", "could", "might", "must", "ought", "need", "dare",
            // common adverbs
            "not", "very", "too", "quite", "rather", "just", "also", "only", "even",
            "still", "then", "now", "today", "here", "there", "when", "where", "why",
            "how", "yes", "once", "always", "never", "often", "sometimes", "usually",
            "already", "again", "soon", "well", "much", "down", "up", "out", "off",
            "back", "away", "together", "alone"
        )
        private const val NEXT_WORD_SUGGESTIONS = 3
    }
}
