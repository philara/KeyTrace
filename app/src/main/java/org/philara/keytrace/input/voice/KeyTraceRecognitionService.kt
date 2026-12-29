package org.philara.keytrace.input.voice

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat

/**
 * KeyTrace as the system voice input: any app that asks Android for speech
 * recognition gets the same on-device Parakeet the keyboard mic uses, with
 * audio never leaving the phone and no network permission to leave through.
 *
 * The service itself is headless; recording happens in the visible
 * [DictationActivity], because the microphone rules require a foreground
 * surface. This service only checks the preconditions, launches the panel,
 * and translates between Android's RecognitionService protocol and
 * [ActiveDictation].
 */
class KeyTraceRecognitionService : RecognitionService() {

    override fun onStartListening(recognizerIntent: Intent, callback: Callback) {
        if (ActiveDictation.isActive()) {
            callback.error(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
            return
        }
        if (!hasMicPermission()) {
            callback.error(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)
            return
        }
        if (!SpeechModelStore.getInstance(this).isReady()) {
            // No imported model: better than crashing, but the user has to
            // open KeyTrace once and import it.
            callback.error(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED)
            return
        }
        if (!ActiveDictation.begin(callback)) {
            callback.error(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
            return
        }
        callback.readyForSpeech(Bundle())
        callback.beginningOfSpeech()
        startActivity(
            Intent(this, DictationActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    override fun onStopListening(callback: Callback) {
        ActiveDictation.stopListening()
    }

    override fun onCancel(callback: Callback) {
        ActiveDictation.stopListening()
        ActiveDictation.finish(DictationEvent.Cancelled)
    }

    override fun onDestroy() {
        ActiveDictation.stopListening()
        ActiveDictation.finish(DictationEvent.Cancelled)
        super.onDestroy()
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
}
