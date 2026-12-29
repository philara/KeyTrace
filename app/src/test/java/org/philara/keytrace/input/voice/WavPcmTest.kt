package org.philara.keytrace.input.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.io.path.createTempDirectory

class WavPcmTest {

    @Test
    fun writeMono16_writesRiffHeaderAndSampleCount() {
        val dir = createTempDirectory("wav-pcm").toFile()
        val file = File(dir, "clip.wav")
        val samples = shortArrayOf(0, 1, -1, 32767, -32768)
        WavPcm.writeMono16(file, samples, sampleRate = 16_000)

        val bytes = file.readBytes()
        assertEquals(44 + samples.size * 2, bytes.size)
        assertEquals("RIFF", bytes.decodeToString(0, 4))
        assertEquals("WAVE", bytes.decodeToString(8, 12))
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        buffer.position(22)
        assertEquals(1, buffer.short.toInt())
        assertEquals(16_000, buffer.int)
        buffer.position(40)
        assertEquals(samples.size * 2, buffer.int)
    }

}
