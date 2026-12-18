package io.github.xxparthparekhxx.composekeyboard.input.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import java.io.File
import java.nio.file.Files

/**
 * D5: the recorder has to tell speech from room noise, otherwise Whisper
 * invents a sentence over silence and types it. H-1: it must not reject
 * ordinary speech because the clip around it is quiet.
 */
class VoiceRecorderTest {

    private val window = WavPcm.SAMPLE_RATE / 10

    /** A tone whose RMS is [rms], standing in for voiced speech. */
    private fun tone(samples: Int, rms: Double): ShortArray {
        val amplitude = rms * Math.sqrt(2.0)
        return ShortArray(samples) { i -> (amplitude * sin(2 * PI * i / 40.0)).toInt().toShort() }
    }

    @Test
    fun `digital silence has no energy`() {
        assertEquals(0.0, loudestWindowRms(ShortArray(1_600), 1_600, window), 0.001)
    }

    @Test
    fun `room noise stays under the speech threshold`() {
        val noise = ShortArray(3 * WavPcm.SAMPLE_RATE) { 10 }
        assertTrue(loudestWindowRms(noise, noise.size, window) < MIN_SPEECH_RMS)
    }

    @Test
    fun `speech at typing distance followed by a pause clears the threshold`() {
        // 1.5 s at ~70 dB SPL (about 250 RMS) then 1.5 s of a quiet room. The
        // whole-clip average is about 177, which the old bar of 300 rejected.
        val speech = tone(WavPcm.SAMPLE_RATE * 3 / 2, 250.0)
        val clip = speech + ShortArray(WavPcm.SAMPLE_RATE * 3 / 2) { 10 }
        assertTrue(loudestWindowRms(clip, clip.size, window) >= MIN_SPEECH_RMS)
    }

    @Test
    fun `energy is measured only over the recorded samples`() {
        val samples = ShortArray(1_600)
        samples[1_500] = 30_000
        assertEquals(0.0, loudestWindowRms(samples, 1_000, window), 0.001)
        assertTrue(loudestWindowRms(samples, 1_600, window) > MIN_SPEECH_RMS)
    }

    @Test
    fun `the threshold sits between a quiet room and quiet speech`() {
        assertFalse(MIN_SPEECH_RMS <= 10.0)
        assertTrue(MIN_SPEECH_RMS < 250.0)
    }

    @Test
    fun `a single 100 ms spike in silence is not speech`() {
        // One 100 ms knock at 200 RMS in an otherwise quiet room: the median
        // window RMS stays at the room noise, so the threshold is 60 and only
        // one window clears it — fewer than the required 3.
        val recorder = VoiceRecorder(File(System.getProperty("java.io.tmpdir")))
        val samples = ShortArray(WavPcm.SAMPLE_RATE) { 10 }
        val spike = tone(WavPcm.SAMPLE_RATE / 10, 200.0)
        System.arraycopy(spike, 0, samples, 0, spike.size)
        recorder.injectSamples(samples)
        assertFalse(recorder.hasSpeech())
    }

    @Test
    fun `400 ms of speech is detected as speech`() {
        // 400 ms of 250 RMS speech in a quiet room: four windows clear the
        // 60 RMS threshold, meeting the required 3.
        val recorder = VoiceRecorder(File(System.getProperty("java.io.tmpdir")))
        val samples = ShortArray(WavPcm.SAMPLE_RATE) { 10 }
        val speech = tone(WavPcm.SAMPLE_RATE * 4 / 10, 250.0)
        System.arraycopy(speech, 0, samples, 0, speech.size)
        recorder.injectSamples(samples)
        assertTrue(recorder.hasSpeech())
    }

    @Test
    fun `continuous speech with no pause in it is speech`() {
        // R2-L7: a gate relative to the clip's own median rejects someone who
        // talks for the whole clip; a fixed bar does not.
        val recorder = VoiceRecorder(File(System.getProperty("java.io.tmpdir")))
        recorder.injectSamples(tone(3 * WavPcm.SAMPLE_RATE, 250.0))
        assertTrue(recorder.hasSpeech())
    }

    // --- V1: every recording gets its own file ------------------------------

    @Test
    fun `each recording is written to its own file`() {
        val dir = Files.createTempDirectory("voice-recorder").toFile()
        try {
            val recorder = VoiceRecorder(dir)
            recorder.injectSamples(tone(WavPcm.SAMPLE_RATE / 10, 250.0))

            val first = recorder.writeWav()
            val second = recorder.writeWav()

            // Turning a transcription's cleanup loose must never be able to
            // remove the clip a later dictation is about to read (V1).
            assertNotEquals("two recordings must not share a path", first, second)
            assertTrue(first.exists() && second.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a leftover clip from a killed process is swept but a live one is kept`() {
        val dir = Files.createTempDirectory("voice-recorder").toFile()
        try {
            val stale = File(dir, "voice-killed.wav").apply {
                writeBytes(ByteArray(44))
                setLastModified(System.currentTimeMillis() - 2 * 60 * 60 * 1000L)
            }
            // A clip another dictation is transcribing right now: fresh, and
            // deleting it would be the very bug this naming scheme prevents.
            val live = File(dir, "voice-live.wav").apply { writeBytes(ByteArray(44)) }
            val unrelated = File(dir, "clipboard.json").apply { writeBytes(ByteArray(2)) }

            VoiceRecorder(dir).apply {
                injectSamples(tone(WavPcm.SAMPLE_RATE / 10, 250.0))
                writeWav()
            }

            assertFalse("a killed process's clip must not pile up", stale.exists())
            assertTrue("a clip being transcribed must survive", live.exists())
            assertTrue("only voice recordings are swept", unrelated.exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
