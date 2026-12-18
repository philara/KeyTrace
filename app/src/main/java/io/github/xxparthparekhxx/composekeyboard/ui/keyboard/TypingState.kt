package io.github.xxparthparekhxx.composekeyboard.ui.keyboard

import android.os.SystemClock
import android.view.inputmethod.EditorInfo
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.xxparthparekhxx.composekeyboard.data.Capitalization
import io.github.xxparthparekhxx.composekeyboard.data.FieldInputKind
import io.github.xxparthparekhxx.composekeyboard.data.GraphemeClusters
import io.github.xxparthparekhxx.composekeyboard.data.KeyType
import io.github.xxparthparekhxx.composekeyboard.data.KeyboardMode

/** What a key press asks the editor to do. Implemented by the service. */
interface TypingActions {
    fun commitText(text: String)
    fun deleteBackward()
    fun performAction(actionId: Int)
    fun switchIme()
    fun commitSwipeWord(word: String)
    fun replaceSwipeWord(word: String)

    /** Commits a suggestion-strip word in place of the word being typed (if any). */
    fun pickSuggestion(word: String)

    /**
     * Replaces the space before the caret with ". " (double-space period), as
     * one batched edit so the delete and the commit cannot be split (A9).
     */
    fun doubleSpacePeriod()
}

/**
 * The keyboard's typing state machine: layout mode, shift and caps lock,
 * double-space to period, sentence auto-caps, swipe alternatives and the
 * emoji search query.
 *
 * Plain Kotlin over snapshot state, so it is unit-tested without Compose UI;
 * the composable only renders it. The word being typed is *not* tracked
 * here: the service owns it (it sees every edit, including ones that do not
 * come from keys) and passes it in to [suggestions].
 */
@Stable
class TypingState(
    initialMode: KeyboardMode,
    private val actions: TypingActions,
    private val clock: () -> Long = { SystemClock.uptimeMillis() },
    /** Shift state the caret wants when this session starts (seeded from the editor's caps mode). */
    initialCursorWantsShift: Boolean = false,
    /** Preferred display casing for offered words ("i'm" -> "I'm", learned names as typed). */
    val displayForm: (String) -> String = { it }
) {
    var mode by mutableStateOf(initialMode)
        private set

    /** Kept current by the composable; read when a key is handled. */
    var autoCapitalization: Boolean = true

    /** Whether the focused field's input type allows auto-caps (A9 gate). */
    var fieldAllowsCaps: Boolean = true

    /**
     * The field asks for every letter in capitals (TYPE_TEXT_FLAG_CAP_CHARACTERS).
     * Its caret caps mode never changes, so the caret report that turns shift
     * back on after each letter never comes; shift has to stay on instead (A3).
     */
    var fieldCapsCharacters: Boolean = false
    var cursorWantsShift: Boolean = initialCursorWantsShift
    var imeAction: Int = EditorInfo.IME_ACTION_UNSPECIFIED

    /** Ranked words from the last gesture, while the strip offers swapping them. */
    var swipeAlternatives by mutableStateOf(emptyList<String>())
        private set

    /** Which of [swipeAlternatives] is in the text; -1 when none. */
    var selectedSuggestion by mutableIntStateOf(-1)
        private set

    var emojiSearching by mutableStateOf(false)
    var emojiSearchQuery by mutableStateOf("")

    /** Clipboard search: the key rows below the panel edit [clipboardSearchQuery] (E1). */
    var clipboardSearching by mutableStateOf(false)
        private set
    var clipboardSearchQuery by mutableStateOf("")
        private set

    /** Enter in emoji search: the composable inserts the top result. */
    var onEmojiSearchSubmit: () -> Unit = {}

    private var lastShiftTapTime = 0L
    private var lastSpaceTapTime = 0L

    /**
     * Field kind of the focused field: the sentence shortcuts only apply to
     * prose, never to password, PIN, phone, terminal, e-mail or URL fields (A9).
     */
    private var fieldKind: FieldInputKind = FieldInputKind.TEXT

    /**
     * The double-space period needs a field that takes prose. Password, PIN,
     * phone, terminal, e-mail and URL fields are other kinds, so they never get
     * a period they did not ask for (A9). A plain text field without caps flags
     * still gets it, as on other keyboards.
     */
    private val allowsDoubleSpacePeriod: Boolean
        get() = fieldKind == FieldInputKind.TEXT

    /** Capitalising after a full stop also needs a field that allows auto-caps. */
    private val allowsSentenceCaps: Boolean
        get() = fieldAllowsCaps && allowsDoubleSpacePeriod

    /** Last character this keyboard committed, for the double-space period shortcut. */
    private var lastCommitted = ' '
    private var lastNonSpaceChar = ' '

    val isAlphaMode: Boolean
        get() = mode == KeyboardMode.LOWERCASE ||
            mode == KeyboardMode.UPPERCASE ||
            mode == KeyboardMode.CAPS_LOCKED

    private fun lettersMode(): KeyboardMode = Capitalization.lettersMode(cursorWantsShift)

    /**
     * What the suggestion strip shows: the last gesture's alternatives; else
     * completions of [currentWord]; else, between words, predictions of the
     * word that follows [previousWord].
     */
    fun suggestions(
        currentWord: String,
        previousWord: String?,
        allowsSuggestions: Boolean,
        completions: (prefix: String) -> List<String>,
        predictions: (previous: String) -> List<String>
    ): List<String> {
        if (swipeAlternatives.isNotEmpty()) return swipeAlternatives
        if (!allowsSuggestions || !isAlphaMode) return emptyList()
        if (currentWord.isNotEmpty()) {
            // Shift pressed mid-word asks for the completion in capitals.
            val prefix = if (mode == KeyboardMode.LOWERCASE) currentWord else currentWord.uppercase()
            return completions(prefix)
        }
        if (previousWord != null) {
            return predictions(previousWord).map { applyShift(it, mode) }
        }
        return emptyList()
    }

    /** A new field, or this field's layout changed. */
    fun onFieldStart(kind: FieldInputKind) {
        fieldKind = kind
        mode = if (kind.opensAsNumpad) {
            KeyboardMode.NUMPAD
        } else {
            Capitalization.applyCursorShift(mode, cursorWantsShift)
        }
    }

    /**
     * Auto-capitalization follows the editor caret, not a one-shot "this
     * field wants capitals" flag. Re-evaluating on every change is what keeps
     * shift correct after dismiss, backspace, and tapping into the middle of
     * a sentence. Caps-lock and symbol/emoji layouts are left alone.
     */
    fun onCursorWantsShift(wantsShift: Boolean) {
        cursorWantsShift = wantsShift
        mode = Capitalization.applyCursorShift(mode, wantsShift)
    }

    /**
     * The caret moved without us (tap elsewhere, app rewrote the field): the
     * last gesture's word may no longer be at the caret, and the last
     * committed character is no longer what precedes it.
     */
    fun onExternalCaretMove() {
        clearSwipeAlternatives()
        lastCommitted = ' '
        lastSpaceTapTime = 0L
    }

    fun clearSwipeAlternatives() {
        swipeAlternatives = emptyList()
        selectedSuggestion = -1
    }

    /** Opens [panel], or goes back to letters if it is already open. */
    fun togglePanel(panel: KeyboardMode) {
        if (mode == panel) {
            if (panel == KeyboardMode.EMOJI) closeEmojiSearch()
            closeClipboardSearch()
            mode = lettersMode()
        } else {
            if (panel != KeyboardMode.CLIPBOARD) closeClipboardSearch()
            mode = panel
        }
    }

    fun showLetters() {
        closeEmojiSearch()
        closeClipboardSearch()
        mode = lettersMode()
    }

    fun closeEmojiSearch() {
        emojiSearching = false
        emojiSearchQuery = ""
    }

    /**
     * The clipboard search box can be tapped, but nothing inside the IME
     * window takes text input, so the rows beneath the panel type the query
     * instead (E1).
     */
    fun startClipboardSearch() {
        if (mode != KeyboardMode.CLIPBOARD) return
        clipboardSearching = true
    }

    fun closeClipboardSearch() {
        clipboardSearching = false
        clipboardSearchQuery = ""
    }

    /** The panel's clear button; typed keys go through [onKey]. */
    fun clearClipboardSearchQuery() {
        clipboardSearchQuery = ""
    }

    fun onSwipeResult(words: List<String>) {
        if (words.isEmpty()) return
        // Preferred display casing first ("i'm" -> "I'm"), then shift for the
        // live mode, so a mid-sentence swipe of "im" commits "I'm" (A6).
        val cased = words.map { displayForm(it) }.map { applyShift(it, mode) }
        swipeAlternatives = cased
        selectedSuggestion = 0
        actions.commitSwipeWord(cased.first())
        lastCommitted = 'a'
        lastNonSpaceChar = 'a'
        lastSpaceTapTime = 0L
        lastShiftTapTime = 0L
        if (mode == KeyboardMode.UPPERCASE) mode = KeyboardMode.LOWERCASE
    }

    /** A tap on the strip's [index]th entry of [shown] (as returned by [suggestions]). */
    fun onSuggestionTapped(index: Int, shown: List<String>, atMillis: Long = clock()) {
        val word = shown.getOrNull(index) ?: return
        // A pick ends the Shift double tap, whichever kind of word it is (T5).
        lastShiftTapTime = 0L
        if (swipeAlternatives.isNotEmpty()) {
            if (index == selectedSuggestion) {
                clearSwipeAlternatives()
            } else {
                selectedSuggestion = index
                actions.replaceSwipeWord(word)
            }
            return
        }
        actions.pickSuggestion(word)
        // The pick ends with a space, like a typed word followed by space.
        lastNonSpaceChar = word.lastOrNull() ?: lastNonSpaceChar
        lastCommitted = ' '
        // The pick committed a space, so a space tapped right after it is the
        // second tap of the double-space period (A5). Only right after: the
        // usual timing window still applies, timed from the tap itself so a
        // pick parked behind a decode keeps its real gap (R3-L4).
        lastSpaceTapTime = atMillis
        if (mode == KeyboardMode.UPPERCASE) mode = KeyboardMode.LOWERCASE
    }

    fun onLongPress(type: KeyType) {
        if (type is KeyType.Character && type.popup.isNotEmpty()) {
            onPopup(type.popup.first())
        }
    }

    /**
     * Commits arbitrary text (an emoji, a clipboard clip, an OTP code) that was
     * picked behind a gesture. Runs through [actions.commitText] and updates the
     * last-committed tracking so a following space tap isn't mistaken for a
     * double-space period.
     */
    fun onTextInput(text: String) {
        actions.commitText(text)
        lastCommitted = text.lastOrNull() ?: lastCommitted
        lastNonSpaceChar = lastCommitted
        lastSpaceTapTime = 0L
        lastShiftTapTime = 0L
        clearSwipeAlternatives()
    }

    /**
     * Commits the letter a gesture began on, standing in for the tap the swipe
     * machinery swallowed when recognition took the touch over (A12).
     * [letterIndex] is 0..25 for a..z, as
     * [io.github.xxparthparekhxx.composekeyboard.input.swipe.SwipeKeyGeometry.letterAt]
     * reports it; anything else was not a letter key and is ignored.
     */
    fun onShortGestureLetter(letterIndex: Int) {
        if (letterIndex !in 0 until LETTER_COUNT) return
        onKey(KeyType.Character(('a' + letterIndex).toString()))
    }

    fun onPopup(alt: String) {
        if (mode == KeyboardMode.EMOJI && emojiSearching) {
            emojiSearchQuery += alt
            return
        }
        if (mode == KeyboardMode.CLIPBOARD && clipboardSearching) {
            clipboardSearchQuery += alt
            return
        }
        val char = alternateCase(alt, mode)
        actions.commitText(char)
        lastCommitted = char.firstOrNull() ?: lastCommitted
        lastNonSpaceChar = lastCommitted
        lastSpaceTapTime = 0L
        lastShiftTapTime = 0L
        clearSwipeAlternatives()
        // A pick types a letter, so it releases one-shot shift exactly as a
        // letter tap does (T2).
        releaseOneShotShift()
    }

    /**
     * Single entry point for every key on every row. [atMillis] is when the
     * tap was made, not when it is processed, so two taps parked behind a slow
     * decode keep their real gap for double-tap timing (S-double-shift).
     */
    fun onKey(type: KeyType, atMillis: Long = clock()) {
        if (mode == KeyboardMode.EMOJI && emojiSearching) {
            onEmojiSearchKey(type)
            return
        }
        if (mode == KeyboardMode.CLIPBOARD && clipboardSearching) {
            onClipboardSearchKey(type)
            return
        }
        // Only two Shift taps in a row are a double tap: any other key ends the
        // pair, so Shift, O, Shift is two one-shot shifts (T5).
        if (type !is KeyType.Shift) lastShiftTapTime = 0L
        when (type) {
            is KeyType.Shift -> onShift(atMillis)
            is KeyType.Character -> onCharacter(type)
            is KeyType.Backspace -> {
                actions.deleteBackward()
                lastSpaceTapTime = 0L
                clearSwipeAlternatives()
            }
            is KeyType.Space -> onSpace(atMillis)
            is KeyType.Enter -> {
                actions.performAction(imeAction)
                clearSwipeAlternatives()
                lastSpaceTapTime = 0L
                lastCommitted = '\n'
                lastNonSpaceChar = '\n'
            }
            is KeyType.SymbolToggle -> switchLayout(KeyboardMode.SYMBOLS)
            is KeyType.SymbolMoreToggle -> switchLayout(KeyboardMode.SYMBOLS_MORE)
            is KeyType.AlphabetToggle -> switchLayout(lettersMode())
            is KeyType.NumpadToggle -> switchLayout(KeyboardMode.NUMPAD)
            is KeyType.EmojiToggle -> switchLayout(KeyboardMode.EMOJI)
            is KeyType.LanguageSwitch -> actions.switchIme()
        }
    }

    private fun onEmojiSearchKey(type: KeyType) {
        when (type) {
            is KeyType.Character -> emojiSearchQuery += type.primary
            is KeyType.Space -> emojiSearchQuery += " "
            is KeyType.Backspace -> {
                val drop = GraphemeClusters.utf16LengthOfLastCluster(emojiSearchQuery)
                if (drop > 0) emojiSearchQuery = emojiSearchQuery.dropLast(drop)
            }
            is KeyType.Enter -> onEmojiSearchSubmit()
            is KeyType.EmojiToggle -> closeEmojiSearch()
            is KeyType.AlphabetToggle -> showLetters()
            else -> Unit
        }
    }

    private fun onClipboardSearchKey(type: KeyType) {
        when (type) {
            is KeyType.Character -> clipboardSearchQuery += type.primary
            is KeyType.Space -> clipboardSearchQuery += " "
            is KeyType.Backspace -> {
                val drop = GraphemeClusters.utf16LengthOfLastCluster(clipboardSearchQuery)
                if (drop > 0) clipboardSearchQuery = clipboardSearchQuery.dropLast(drop)
            }
            is KeyType.Enter -> closeClipboardSearch()
            is KeyType.EmojiToggle -> switchLayout(KeyboardMode.EMOJI)
            is KeyType.AlphabetToggle -> showLetters()
            else -> Unit
        }
    }

    private fun onShift(atMillis: Long) {
        // 0 means no Shift tap yet, so the first tap after boot is never the
        // second of a pair.
        mode = if (lastShiftTapTime != 0L && atMillis - lastShiftTapTime < DOUBLE_TAP_MS) {
            // Double tap = Caps Lock
            if (mode == KeyboardMode.CAPS_LOCKED) KeyboardMode.LOWERCASE else KeyboardMode.CAPS_LOCKED
        } else {
            if (mode == KeyboardMode.LOWERCASE) KeyboardMode.UPPERCASE else KeyboardMode.LOWERCASE
        }
        lastShiftTapTime = atMillis
    }

    private fun onCharacter(type: KeyType.Character) {
        val char = when (mode) {
            KeyboardMode.UPPERCASE, KeyboardMode.CAPS_LOCKED -> type.primary.uppercase()
            else -> type.primary
        }
        actions.commitText(char)
        lastCommitted = char[0]
        lastNonSpaceChar = char[0]
        lastSpaceTapTime = 0L
        clearSwipeAlternatives()
        releaseOneShotShift()
    }

    /**
     * One-shot shift drops after a letter, and the editor's next caret report
     * decides whether the next letter is shifted. cursorWantsShift still holds
     * the value from before this letter, so it can't decide that here: a fast
     * second letter would come out capitalised too. Only an all-caps field
     * keeps shift on (A3). Caps lock is left alone.
     */
    private fun releaseOneShotShift() {
        if (mode == KeyboardMode.UPPERCASE && !(fieldCapsCharacters && autoCapitalization)) {
            mode = KeyboardMode.LOWERCASE
        }
    }

    private fun onSpace(now: Long) {
        val doubleTap = now - lastSpaceTapTime < DOUBLE_TAP_MS && lastCommitted == ' ' &&
            takesFullStop(lastNonSpaceChar)
        if (doubleTap && allowsDoubleSpacePeriod) {
            // One action, so the service takes the space back and types ". "
            // as a single batched edit (A9).
            actions.doubleSpacePeriod()
            lastCommitted = '.'
            lastNonSpaceChar = '.'
            // The new sentence starts capital, but caps lock stays locked (T3).
            if (allowsSentenceCaps && autoCapitalization && mode == KeyboardMode.LOWERCASE) {
                mode = KeyboardMode.UPPERCASE
            }
            lastSpaceTapTime = 0L
        } else {
            actions.commitText(" ")
            // A space after . ! ? ends the sentence; the next word starts
            // with a capital, where the field allows one (A9). Caps lock is a
            // deliberate lock and survives it (T3).
            if (allowsSentenceCaps && autoCapitalization && mode == KeyboardMode.LOWERCASE &&
                lastCommitted in ".!?"
            ) {
                mode = KeyboardMode.UPPERCASE
            }
            lastCommitted = ' '
            lastSpaceTapTime = now
        }
        clearSwipeAlternatives()
    }

    /**
     * Whether a full stop belongs after [char]. The double-space shortcut ends a
     * sentence, so it needs a word, a number or a closing bracket or quote to
     * end. After a comma, colon or opening bracket the second space is just a
     * space: "foo," followed by two spaces stays "foo, ", not "foo,. " (T6).
     */
    private fun takesFullStop(char: Char): Boolean =
        char.isLetterOrDigit() || char in ")]}\"'”’»"

    private fun switchLayout(target: KeyboardMode) {
        if (target != KeyboardMode.CLIPBOARD) closeClipboardSearch()
        mode = target
        clearSwipeAlternatives()
        lastSpaceTapTime = 0L
    }

    companion object {
        /** Two taps of shift or space closer than this count as a double tap. */
        const val DOUBLE_TAP_MS = 350L

        /** Letters a..z, the index space of the swipe key geometry. */
        private const val LETTER_COUNT = 26

        /**
         * The case an alternate is typed in. The long-press picker shows the
         * alternates through this and [onPopup] commits them through it, so the
         * label and the character always agree (T2). An alternate whose capital
         * is not a single character ("ß" -> "SS") stays as it is: a pick types
         * one character, and two would end the word being typed (R1T-6).
         */
        fun alternateCase(alt: String, mode: KeyboardMode): String = when (mode) {
            KeyboardMode.UPPERCASE, KeyboardMode.CAPS_LOCKED ->
                alt.uppercase().takeIf { it.length == alt.length } ?: alt
            else -> alt
        }

        /** Applies the live shift state to a word the keyboard is about to offer or commit. */
        fun applyShift(word: String, mode: KeyboardMode): String = when (mode) {
            KeyboardMode.CAPS_LOCKED -> word.uppercase()
            KeyboardMode.UPPERCASE -> word.replaceFirstChar { it.uppercase() }
            else -> word
        }
    }
}
