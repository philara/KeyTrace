package io.github.xxparthparekhxx.composekeyboard.input.voice

import android.content.Context
import dev.ffmpegkit.whisper.Whisper
import dev.ffmpegkit.whisper.WhisperConfig

/** What the controller needs from the speech engine; faked in JVM tests. */
internal interface VoiceEngine {
    /** Transcribes a 16 kHz mono WAV; returns the raw Whisper text. */
    suspend fun transcribe(audioPath: String): String

    /** Frees the loaded model once nothing is transcribing. */
    suspend fun release()
}

/**
 * Isolated so ART never resolves the whisper JNI class unless this file's
 * methods actually run — [WhisperAbi.isSupported] must be true first.
 *
 * The model lives in a [GuardedModel]: [release] waits for a transcription
 * that is already inside native code instead of freeing the model underneath
 * it, and two first transcriptions cannot load the ~77 MB model twice.
 */
internal class WhisperCppEngine(context: Context, modelPath: String) : VoiceEngine {

    private val model = GuardedModel(
        load = { Whisper.loadModel(context, modelPath) },
        free = { Whisper.releaseModel(it) }
    )

    override suspend fun transcribe(audioPath: String): String = model.use { loaded ->
        Whisper.transcribe(loaded, audioPath, WhisperConfig(language = "en")).text.trim()
    }

    override suspend fun release() = model.release()
}
