package io.github.xxparthparekhxx.composekeyboard.input.swipe

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * I1: [SwipeConstants] documents itself as the single place to tune the swipe
 * engine, but the beam, the neural decoder and the dictionary each carried a
 * private copy of the values. A tune of SwipeConstants then silently did
 * nothing. This scans those files so a future copy fails the build.
 */
class SwipeConstantsTest {

    private val consumers = listOf(
        "input/swipe/nn/SwipeBeam.kt",
        "input/swipe/nn/SwipeNeuralDecoder.kt",
        "data/SwipeDictionary.kt"
    )

    /** Values that must only ever be declared in SwipeConstants.kt. */
    private val tunedLiterals = listOf(
        "0.2582f", "0.9722f", "0.3499f", "0.0351f", "0.6065f", // gamma/beta/lambda
        "8192",  // MAX_FRONTIER
        "5000"   // MAX_LEARNED_WORDS
    )

    private fun source(relative: String): String {
        val candidates = listOf(
            File("src/main/java/io/github/xxparthparekhxx/composekeyboard/$relative"),
            File("app/src/main/java/io/github/xxparthparekhxx/composekeyboard/$relative"),
            File("../app/src/main/java/io/github/xxparthparekhxx/composekeyboard/$relative")
        )
        val file = candidates.firstOrNull { it.exists() }
        assertNotNull("$relative not found in $candidates", file)
        return file!!.readText()
    }

    @Test
    fun consumers_readTheirTuningFromSwipeConstants() {
        for (name in consumers) {
            val text = source(name)
            assertTrue("$name does not reference SwipeConstants", "SwipeConstants." in text)
            for (literal in tunedLiterals) {
                assertFalse(
                    "$name declares $literal instead of reading SwipeConstants",
                    literal in text
                )
            }
        }
    }

    @Test
    fun valuesAreUnchangedByTheMove() {
        // The values are the tuning from ml/tools/tune_scoring.py; moving them
        // must not move them.
        assertTrue(SwipeConstants.BEAM_WIDTH == 50)
        assertTrue(SwipeConstants.GAMMA_PRUNE == 0.2582f)
        assertTrue(SwipeConstants.BETA_PRUNE == 0.9722f)
        assertTrue(SwipeConstants.GAMMA_SCORE == 0.3499f)
        assertTrue(SwipeConstants.LAMBDA_FREQ == 0.0351f)
        assertTrue(SwipeConstants.BETA_LEN == 0.6065f)
        assertTrue(SwipeConstants.RESAMPLE_HZ == 60f)
        assertTrue(SwipeConstants.MAX_FRONTIER == 8192)
    }
}
