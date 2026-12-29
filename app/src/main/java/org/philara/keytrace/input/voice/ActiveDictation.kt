package org.philara.keytrace.input.voice

import android.os.Bundle
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/**
 * How a system dictation ended. The panel computes it and hands it to the
 * service through [ActiveDictation]; the service maps it onto the
 * RecognitionService callback protocol.
 */
internal sealed class DictationEvent {
    data class Done(val text: String) : DictationEvent()
    data object NoSpeech : DictationEvent()
    data object Failed : DictationEvent()
    data object Cancelled : DictationEvent()
}

/**
 * The bridge between the headless, bound recognition service and the visible
 * dictation panel that owns the microphone. One dictation at a time; a
 * request that arrives while one is running gets ERROR_RECOGNIZER_BUSY.
 *
 * The flow: the service installs the system callbacks, the panel registers
 * itself, records and transcribes, then reports one [DictationEvent] via
 * [finish]. Everything is volatile-state and idempotent, so a panel that
 * dies mid-recording cannot wedge the next request.
 */
internal object ActiveDictation {

    @Volatile
    private var listener: RecognitionService.Callback? = null

    @Volatile
    private var stopper: (() -> Unit)? = null

    /** True while a dictation is in flight. */
    fun isActive(): Boolean = listener != null

    /** Claims the slot for a new dictation; false if one is already running. */
    fun begin(callback: RecognitionService.Callback): Boolean {
        if (listener != null) return false
        listener = callback
        stopper = null
        return true
    }

    /** The panel registers how to end the clip; used by onStopListening. */
    fun setStopper(stop: () -> Unit) {
        stopper = stop
    }

    /** The system client asked for results now: end the clip early. */
    fun stopListening() {
        stopper?.invoke()
    }

    /** The panel's verdict, delivered to the system client exactly once. */
    fun finish(event: DictationEvent) {
        val callback = listener ?: return
        listener = null
        stopper = null
        when (event) {
            is DictationEvent.Done -> {
                callback.endOfSpeech()
                val bundle = Bundle()
                bundle.putStringArrayList(
                    SpeechRecognizer.RESULTS_RECOGNITION,
                    arrayListOf(event.text)
                )
                callback.results(bundle)
            }
            DictationEvent.NoSpeech ->
                callback.error(SpeechRecognizer.ERROR_NO_MATCH)
            DictationEvent.Failed ->
                callback.error(SpeechRecognizer.ERROR_AUDIO)
            DictationEvent.Cancelled ->
                callback.error(SpeechRecognizer.ERROR_CLIENT)
        }
    }
}
