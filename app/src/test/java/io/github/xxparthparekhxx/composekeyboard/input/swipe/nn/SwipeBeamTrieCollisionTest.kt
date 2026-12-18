package io.github.xxparthparekhxx.composekeyboard.input.swipe.nn

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileInputStream

/**
 * B1: the trie must keep every spelling at a terminal node so common words
 * like "were", "well", "its", "email" are not shadowed by their apostrophe /
 * hyphen twins ("we're", "we'll", "it's", "e-mail").
 *
 * Loads the shipped swipe_words.txt (the same asset the decoder decodes against)
 * so the test stays honest if the asset changes. Does not touch the model
 * weights or the reference fixture.
 */
class SwipeBeamTrieCollisionTest {

    private fun loadShippedWords(): Pair<List<String>, IntArray> {
        val candidates: List<File> = listOf(
            File("src/main/assets/swipe_words.txt"),
            File("app/src/main/assets/swipe_words.txt"),
            File("../app/src/main/assets/swipe_words.txt")
        )
        val file = candidates.firstOrNull { it.exists() }
        assertNotNull("swipe_words.txt not found in $candidates", file)
        val words = mutableListOf<String>()
        val scores = mutableListOf<Int>()
        FileInputStream(file!!).buffered().use { input ->
            input.reader().useLines { lines ->
                for (line in lines) {
                    if (line.isEmpty() || line[0] == '#') continue
                    val tab = line.indexOf('\t')
                    if (tab <= 0) continue
                    words.add(line.substring(0, tab))
                    scores.add(line.substring(tab + 1).trim().toIntOrNull() ?: continue)
                }
            }
        }
        return words to scores.toIntArray()
    }

    @Test
    fun shippedTrie_reachesBothSpellingsOfEachCollisionPair() {
        val (words, scores) = loadShippedWords()
        assertTrue("words loaded", words.isNotEmpty())

        val beam = SwipeBeam.build(words, scores)

        // Both members of each apostrophe/hyphen collision pair must be present
        // in the trie and reachable by search (not shadowed by one another).
        val pairs = listOf(
            "were" to "we're",
            "well" to "we'll",
            "its" to "it's",
            "email" to "e-mail",
            "hell" to "he'll",
            "shell" to "she'll",
            "lets" to "let's"
        )
        for ((plain, contracted) in pairs) {
            assertTrue("missing plain spelling $plain", plain in words)
            assertTrue("missing contracted spelling $contracted", contracted in words)
        }

        // Emissions for w-e-r-e (apostrophes are skipped in the key path) must
        // surface both "were" and "we're" among the results.
        assertBothReachable(beam, "were", "we're")
        assertBothReachable(beam, "its", "it's")
        assertBothReachable(beam, "well", "we'll")
        assertBothReachable(beam, "email", "e-mail")
    }

    @Test
    fun lexiconWithMoreSpellingsThanNodes_keepsEverySpelling() {
        // Four spellings share one two-letter path, so the trie has fewer
        // nodes (root, a, b) than words. The spelling chain must still cover
        // every word index.
        val words = listOf("ab", "a'b", "a-b", "ab'")
        val beam = SwipeBeam.build(words, intArrayOf(100, 90, 80, 70))

        val found = reachable(beam, "ab")
        assertTrue("every spelling of a-b reachable; found $found", found.containsAll(words))
    }

    /**
     * Emits the letter path of [a] (apostrophes/hyphens skipped) then blank, and
     * checks both [a] and [b] surface among the beam results.
     */
    private fun assertBothReachable(beam: SwipeBeam, a: String, b: String) {
        val found = reachable(beam, a)
        assertTrue("$a and $b both reachable from their shared path; found $found", a in found && b in found)
    }

    /** Emits the letter path of [path] then blanks, and returns every word the beam offers. */
    private fun reachable(beam: SwipeBeam, path: String): Set<String> {
        val letters = path.filter { it in 'a'..'z' }.map { it - 'a' }
        val emissions = FloatArray(SwipeNet.T_OUT * (SwipeNet.ALPHABET + 1)) { -10f }
        for (t in letters.indices) {
            val base = t * (SwipeNet.ALPHABET + 1)
            emissions[base + letters[t]] = 0f
        }
        // Blank out the remaining timesteps so the path ends cleanly.
        for (t in letters.size until SwipeNet.T_OUT) {
            val base = t * (SwipeNet.ALPHABET + 1)
            emissions[base + 26] = 0f
        }

        val out = arrayOfNulls<String>(8)
        val outScore = FloatArray(8)
        val count = beam.search(emissions, beamWidth = 50, out = out, outScore = outScore)

        return out.take(count).filterNotNull().toSet()
    }
}
