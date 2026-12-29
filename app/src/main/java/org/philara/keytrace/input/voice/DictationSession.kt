package org.philara.keytrace.input.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** One recorded dictation clip, written as a 16 kHz mono WAV in the cache dir. */
internal data class DictationClip(val wav: File, val durationMs: Long)

/** How a dictation session ended. */
internal sealed class DictationOutcome {
    /** Speech was recorded; the WAV holds the whole clip. */
    data class Clip(val clip: DictationClip) : DictationOutcome()

    /** Nobody said anything before the leading-silence cap. */
    data object NoSpeech : DictationOutcome()

    /** The microphone could not be opened. */
    data object MicUnavailable : DictationOutcome()
}

/**
 * One clip for the system recognition service: records 16 kHz mono and stops
 * by itself once the speaker pauses, so apps get text with no stop button.
 *
 * The speech test is the same fixed threshold the keyboard recorder uses
 * ([MIN_SPEECH_RMS]): a few loud chunks mean real speech; then ~1.2 s of
 * trailing quiet ends the clip. A leading-silence cap bounds sessions where
 * nobody ever talks, and [stop] lets the service or the user end the clip
 * early — whatever was said so far is still transcribed.
 */
internal class DictationSession(private val cacheDir: File) {

    private val recording = AtomicBoolean(false)
    private val samples = ShortArray(WavPcm.SAMPLE_RATE * MAX_SECONDS)

    @Volatile
    private var sampleCount: Int = 0

    /** Ends the clip at the next read, like a pause would. */
    fun stop() {
        recording.set(false)
    }

    /** Milliseconds of audio captured so far, for the panel's timer. */
    fun elapsedMs(): Long = sampleCount * 1000L / WavPcm.SAMPLE_RATE

    /** Blocks until speech ends, the cap hits, or [stop] is called. */
    @SuppressLint("MissingPermission")
    fun record(): DictationOutcome {
        if (!recording.compareAndSet(false, true)) return DictationOutcome.NoSpeech
        sampleCount = 0
        val minBuf = AudioRecord.getMinBufferSize(
            WavPcm.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufferSize = maxOf(minBuf, WavPcm.SAMPLE_RATE)
        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                WavPcm.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize
            )
        } catch (_: Exception) {
            recording.set(false)
            return DictationOutcome.MicUnavailable
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            recording.set(false)
            return DictationOutcome.MicUnavailable
        }

        var loudChunks = 0
        var trailingQuietMs = 0L
        var leadingSilenceMs = 0L
        try {
            recorder.startRecording()
            val chunk = ShortArray(bufferSize / 2)
            while (recording.get() && sampleCount < samples.size) {
                val n = recorder.read(chunk, 0, minOf(chunk.size, samples.size - sampleCount))
                if (n <= 0) break
                System.arraycopy(chunk, 0, samples, sampleCount, n)
                sampleCount += n
                val loud = voiceRms(samples, sampleCount - n, sampleCount) >= MIN_SPEECH_RMS
                if (loud) {
                    loudChunks++
                    trailingQuietMs = 0
                    leadingSilenceMs = 0
                } else {
                    if (loudChunks == 0) leadingSilenceMs += chunkMs(n)
                    trailingQuietMs += chunkMs(n)
                }
                if (loudChunks >= SPEECH_CHUNKS_REQUIRED &&
                    trailingQuietMs >= TRAILING_QUIET_LIMIT_MS
                ) {
                    break
                }
                if (leadingSilenceMs >= LEADING_SILENCE_LIMIT_MS) {
                    break
                }
            }
        } finally {
            try {
                recorder.stop()
            } catch (_: Exception) {
            }
            recorder.release()
            recording.set(false)
        }

        if (loudChunks >= SPEECH_CHUNKS_REQUIRED) {
            val wav = File.createTempFile("voice-", ".wav", cacheDir)
            WavPcm.writeMono16(wav, samples.copyOf(sampleCount))
            return DictationOutcome.Clip(
                DictationClip(wav, sampleCount * 1000L / WavPcm.SAMPLE_RATE)
            )
        }
        return DictationOutcome.NoSpeech
    }

    private fun chunkMs(samplesInChunk: Int) = samplesInChunk * 1000L / WavPcm.SAMPLE_RATE

    private companion object {
        const val MAX_SECONDS = 30

        /** ~190 ms of loud chunks: a real spoken word, not a tap or knock. */
        const val SPEECH_CHUNKS_REQUIRED = 3

        /** Silence that ends the clip once the user has spoken. */
        const val TRAILING_QUIET_LIMIT_MS = 1200L

        /** Nobody talked: give up instead of filling the whole buffer. */
        const val LEADING_SILENCE_LIMIT_MS = 10_000L
    }
}
