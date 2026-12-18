package io.github.xxparthparekhxx.composekeyboard.input.swipe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pin-pointing the sample rule: stationary samples are noise mid-gesture,
 * but the lift-off is the one stationary sample that carries real signal —
 * it is the only record of a pause on the final key (B6).
 */
class SwipeTraceTest {

    @Test
    fun add_dropsStationaryDuplicateSample() {
        val trace = SwipeTrace()
        assertTrue(trace.add(10f, 10f, 0))
        assertTrue(trace.add(12f, 10f, 10))
        // A stationary sample mid-gesture says nothing new about the shape...
        assertFalse(trace.add(12f, 10f, 30))
        assertEquals(2, trace.size)
        assertEquals(2f, trace.length, 0.001f)
    }

    @Test
    fun addLiftoff_keepsFinalStationarySampleWithItsTimestamp() {
        val trace = SwipeTrace()
        assertTrue(trace.add(10f, 10f, 0))
        assertTrue(trace.add(12f, 10f, 10))

        // Lift after a pause on the last key: the lift-off sample is the
        // dwell's end, so the timestamp it carries must survive...
        assertTrue(trace.addLiftoff(12f, 10f, 110))
        assertEquals(3, trace.size)
        assertEquals(110L, trace.timeAt(trace.size - 1))
        assertEquals(12f, trace.x(trace.size - 1), 0.001f)
        // A point on top of the previous one adds no path length.
        assertEquals(2f, trace.length, 0.001f)
    }

    @Test
    fun addLiftoff_pastPreviousSample_addsItsLength() {
        val trace = SwipeTrace()
        assertTrue(trace.add(10f, 10f, 0))
        assertTrue(trace.add(12f, 10f, 10))

        assertTrue(trace.addLiftoff(16f, 14f, 20))
        assertEquals(3, trace.size)
        assertEquals(7.656854f, trace.length, 0.001f)
    }

    @Test
    fun sample_resamplesAcrossLiftoffPoint() {
        val trace = SwipeTrace()
        assertTrue(trace.add(0f, 0f, 0))
        assertTrue(trace.add(40f, 0f, 20))

        // A trailing stationary sample must not confuse the resampler.
        assertTrue(trace.addLiftoff(40f, 0f, 100))
        val sampled = trace.sample(16)
        assertEquals(16, sampled!!.size)
        assertEquals(40f, trace.length, 0.001f)
    }
}
