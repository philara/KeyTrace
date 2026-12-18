package io.github.xxparthparekhxx.composekeyboard.input.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The slice of [VoiceRecorder] the controller drives. An interface so JVM tests
 * can hand the controller a recorder that succeeds, stays silent or dies on
 * demand instead of needing a microphone.
 */
internal interface RecorderSession {
    /** Records until [stop] or the 30 s cap; throws when the mic cannot be opened. */
    fun start()

    fun stop()

    fun writeWav(): File

    fun elapsedMs(): Long

    /** Long enough to be worth transcribing at all. */
    fun hasAudio(): Boolean

    /** Loud enough to be speech rather than room noise; see [MIN_SPEECH_RMS]. */
    fun hasSpeech(): Boolean
}

/**
 * If the loudest 100 ms of a clip stays below this RMS (about −55 dBFS on
 * 16-bit PCM), the clip is room noise, not speech. Whisper invents a sentence
 * over silence, so typos become real words in the user's field.
 *
 * Measured on the loudest window, not the whole clip: a clip is mostly the
 * pauses around a few words, and averaging over them pulled ordinary speech
 * at typing distance (~70 dB SPL, ~250 RMS while talking) under the old
 * whole-clip bar of 300. A quiet room sits near 10 RMS.
 */
internal const val MIN_SPEECH_RMS: Double = 60.0

/** RMS of samples [from] until [to] of 16-bit PCM, in sample units. */
internal fun voiceRms(samples: ShortArray, from: Int, to: Int): Double {
    val end = min(to, samples.size)
    if (end <= from) return 0.0
    var sum = 0.0
    for (i in from until end) {
        val s = samples[i].toDouble()
        sum += s * s
    }
    return sqrt(sum / (end - from))
}

/** The RMS of the loudest [window]-sample stretch of the first [count] samples. */
internal fun loudestWindowRms(samples: ShortArray, count: Int, window: Int): Double {
    val n = min(count, samples.size)
    var loudest = 0.0
    var from = 0
    while (from < n) {
        loudest = maxOf(loudest, voiceRms(samples, from, min(from + window, n)))
        from += window
    }
    return loudest
}

/** How many of the [window]-sample windows over the first [count] samples reach [threshold] RMS. */
internal fun windowsAboveRms(samples: ShortArray, count: Int, window: Int, threshold: Double): Int {
    val n = min(count, samples.size)
    var above = 0
    var from = 0
    while (from < n) {
        if (voiceRms(samples, from, min(from + window, n)) >= threshold) above++
        from += window
    }
    return above
}

internal class VoiceRecorder(private val cacheDir: File) : RecorderSession {

    private val recording = AtomicBoolean(false)
    private val samples = ShortArray(WavPcm.SAMPLE_RATE * MAX_SECONDS)

    @Volatile
    private var sampleCount: Int = 0

    @SuppressLint("MissingPermission")
    override fun start() {
        if (!recording.compareAndSet(false, true)) return
        sampleCount = 0
        val minBuf = AudioRecord.getMinBufferSize(
            WavPcm.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufferSize = max(minBuf, WavPcm.SAMPLE_RATE)
        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                WavPcm.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize
            )
        } catch (e: Exception) {
            recording.set(false)
            Log.e(TAG, "Could not open microphone", e)
            throw e
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            recording.set(false)
            throw IllegalStateException("Microphone is not available")
        }

        val chunk = ShortArray(bufferSize / 2)
        recorder.startRecording()
        try {
            while (recording.get() && sampleCount < samples.size) {
                val n = recorder.read(chunk, 0, min(chunk.size, samples.size - sampleCount))
                if (n > 0) {
                    System.arraycopy(chunk, 0, samples, sampleCount, n)
                    sampleCount += n
                } else if (n < 0) {
                    break
                }
            }
        } finally {
            try {
                recorder.stop()
            } catch (_: Exception) { }
            recorder.release()
            recording.set(false)
        }
    }

    override fun stop() {
        recording.set(false)
    }

    override fun writeWav(): File {
        // Every recording gets its own file: a transcription's cleanup deletes
        // the clip it was given, never the one a later dictation wrote (V1).
        sweepStaleRecordings()
        val file = File.createTempFile(FILE_PREFIX, FILE_SUFFIX, cacheDir)
        WavPcm.writeMono16(file, samples.copyOf(sampleCount))
        return file
    }

    /**
     * Drops recordings left behind by a killed process. Only clips older than
     * [STALE_RECORDING_MS] go: one a transcription is still reading is seconds
     * old, and deleting that is exactly what the per-recording names prevent.
     */
    private fun sweepStaleRecordings() {
        val cutoff = System.currentTimeMillis() - STALE_RECORDING_MS
        cacheDir.listFiles { file ->
            file.name.startsWith(FILE_PREFIX) &&
                file.name.endsWith(FILE_SUFFIX) &&
                file.lastModified() < cutoff
        }?.forEach { it.delete() }
    }

    override fun elapsedMs(): Long = sampleCount * 1000L / WavPcm.SAMPLE_RATE

    override fun hasAudio(): Boolean = sampleCount > WavPcm.SAMPLE_RATE / 5

    override fun hasSpeech(): Boolean {
        // A single 100 ms knock or the stop tap must not count as speech: at
        // least 3 windows (300 ms) must clear the threshold. The threshold is
        // fixed, not relative to the clip, so continuous speech with no pause
        // in it still counts (R2-L7).
        return windowsAboveRms(samples, sampleCount, SPEECH_WINDOW, MIN_SPEECH_RMS) >= SPEECH_WINDOWS_REQUIRED
    }

    /** Test seam: inject PCM samples so [hasSpeech] can be driven directly. */
    internal fun injectSamples(pcm: ShortArray) {
        require(pcm.size <= samples.size) { "sample buffer too large for the recorder" }
        System.arraycopy(pcm, 0, samples, 0, pcm.size)
        sampleCount = pcm.size
    }

    companion object {
        private const val TAG = "VoiceRecorder"

        /** 100 ms: a syllable, so one spoken word lights up at least one window. */
        private const val SPEECH_WINDOW = WavPcm.SAMPLE_RATE / 10
        /** A knock or stop tap is a single window; real speech sustains several. */
        private const val SPEECH_WINDOWS_REQUIRED = 3
        const val MAX_SECONDS: Int = 30

        /** Every recording is written to its own voice-*.wav in the cache dir. */
        private const val FILE_PREFIX = "voice-"
        private const val FILE_SUFFIX = ".wav"

        /**
         * Age at which a recording counts as a killed process's leftover. A clip
         * being transcribed right now is seconds old, so it is never swept.
         */
        private const val STALE_RECORDING_MS = 60L * 60 * 1000
    }
}
