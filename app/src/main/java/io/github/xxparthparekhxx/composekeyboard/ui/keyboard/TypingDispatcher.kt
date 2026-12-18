package io.github.xxparthparekhxx.composekeyboard.ui.keyboard

import android.os.SystemClock
import androidx.compose.runtime.Stable
import io.github.xxparthparekhxx.composekeyboard.data.KeyType
import io.github.xxparthparekhxx.composekeyboard.input.swipe.SwipeController

/**
 * Sends everything the user taps to [typing] in the order they made it,
 * relative to gestures.
 *
 * A gesture's word arrives a decode late (~75 ms on a mid-range phone, longer on
 * low-end ones), while a tap after it arrives at once. Committing the tap
 * straight away put it before the word it followed — a swipe of "there"
 * followed by a comma gave "Hi, there" instead of "Hi there," (A7). Queueing
 * every tap behind the pending decode through
 * [SwipeController.runAfterPendingDecodes] keeps the text in the order it was
 * typed; with nothing pending the action runs immediately, so ordinary typing
 * costs nothing extra.
 *
 * The tap time is captured when the key is touched, not when a queued decode
 * finally runs the action, so two Shift taps spaced by the user's real gap are
 * not mistaken for a caps-lock double tap (S-double-shift). [clock] is
 * injectable so tests can drive it without the Android SystemClock stub.
 */
@Stable
internal class TypingDispatcher(
    private val controller: SwipeController,
    private val typing: TypingState,
    private val clock: () -> Long = { SystemClock.uptimeMillis() }
) {

    fun onKeyPress(type: KeyType) {
        val atMillis = clock()
        controller.runAfterPendingDecodes { typing.onKey(type, atMillis) }
    }

    fun onKeyLongPress(type: KeyType) = controller.runAfterPendingDecodes { typing.onLongPress(type) }

    fun onPopupSelected(alternate: String) = controller.runAfterPendingDecodes { typing.onPopup(alternate) }

    fun onSuggestionSelected(index: Int, shown: List<String>) {
        val atMillis = clock()
        controller.runAfterPendingDecodes { typing.onSuggestionTapped(index, shown, atMillis) }
    }

    /** Commits picked text (emoji, clipboard clip, OTP code) behind any pending decode (L-8). */
    fun onTextInput(text: String) = controller.runAfterPendingDecodes { typing.onTextInput(text) }
}
