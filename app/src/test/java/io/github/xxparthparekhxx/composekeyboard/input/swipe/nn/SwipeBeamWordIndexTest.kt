package io.github.xxparthparekhxx.composekeyboard.input.swipe.nn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B5: [SwipeBeam.bumpScore] runs on the main thread for almost every typed
 * word, and it used to build the word → index map on first use — a 150k-entry
 * HashMap inside the IME's input handling. The map now comes out of [SwipeBeam.build],
 * which already runs off the main thread.
 */
class SwipeBeamWordIndexTest {

    @Test
    fun wordIndex_isBuiltWithTheTrieNotOnFirstBump() {
        val beam = SwipeBeam.build(listOf("hello", "help", "world"), intArrayOf(100, 90, 80))

        val field = SwipeBeam::class.java.getDeclaredField("wordIndex")
        field.isAccessible = true
        // Built eagerly with the trie. The old field was a kotlin.Lazy here, so
        // the first bumpScore paid for a 150k-entry HashMap on the main thread.
        val index = field.get(beam) as? Map<*, *>
            ?: error("wordIndex must be a map built in build(), not a lazy one")

        assertEquals(3, index.size)
        assertEquals(setOf("hello", "help", "world"), index.keys)
    }

    @Test
    fun bumpScore_stillFindsWordsAfterAnEagerBuild() {
        val beam = SwipeBeam.build(listOf("hello", "help"), intArrayOf(100, 90))
        assertTrue(beam.bumpScore("help", 200))
        assertTrue(!beam.bumpScore("absent", 200))
    }
}
