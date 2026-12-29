package org.philara.keytrace.input.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * D1: voice must be unavailable rather than fatal when the whisper native
 * library cannot load. The probe is the gate; it has to answer from an actual
 * load attempt, never from the ABI list.
 */
class SpeechLibraryProbeTest {

    @Test
    fun `probe reports available when the library loads`() {
        assertTrue(SpeechLibraryProbe { }.isAvailable())
    }

    @Test
    fun `probe reports unavailable when the library is missing`() {
        val probe = SpeechLibraryProbe { throw UnsatisfiedLinkError("no libwhisper in this process") }
        assertFalse(probe.isAvailable())
    }

    @Test
    fun `probe reports unavailable for any linkage error`() {
        val probe = SpeechLibraryProbe { throw NoClassDefFoundError("dev/ffmpegkit/whisper/Whisper") }
        assertFalse(probe.isAvailable())
    }

    @Test
    fun `probe loads the library at most once`() {
        val calls = AtomicInteger()
        val probe = SpeechLibraryProbe { calls.incrementAndGet() }
        repeat(5) { probe.isAvailable() }
        assertEquals(1, calls.get())
    }

    @Test
    fun `SpeechAbi answers false instead of throwing on a host without the library`() {
        // The JVM running the unit tests has no libwhisper.so, which is exactly
        // the case that used to crash: an Error escaping the voice panel.
        assertFalse(SpeechAbi.isSupported())
    }
}
