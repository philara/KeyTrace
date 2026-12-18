package io.github.xxparthparekhxx.composekeyboard.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * B4: the shipped lexicon must not carry tokenizer debris. Entries like "'re",
 * "you-" and "i-i" are not words, and some of them are exactly what the decoder
 * outputs for a letter path ("just-" for a swipe over j-u-s-t).
 *
 * The shipped asset is filtered by the same rule as
 * `ml/tools/build_lexicon.py:usable`, so a future rebuild cannot reintroduce
 * them either; this test is what keeps the two in step.
 */
class SwipeLexiconAssetTest {

    private val asset: File by lazy {
        val candidates = listOf(
            File("src/main/assets/swipe_words.txt"),
            File("app/src/main/assets/swipe_words.txt"),
            File("../app/src/main/assets/swipe_words.txt")
        )
        candidates.firstOrNull { it.exists() }
            ?: error("swipe_words.txt not found in $candidates")
    }

    /** Entries in file order, header excluded. */
    private fun entries(): List<String> {
        val lines = asset.readLines(Charsets.UTF_8)
        return lines.drop(1).filter { it.isNotEmpty() && it[0] != '#' }.map { it.substringBefore('\t') }
    }

    @Test
    fun shippedLexicon_hasNoSeparatorDebrisOrStutters() {
        val words = entries()
        assertTrue("expected a full lexicon, found ${words.size} entries", words.size > 100_000)

        val leadingOrTrailing = words.filter { it.first() == '\'' || it.first() == '-' || it.last() == '\'' || it.last() == '-' }
        assertEquals("entries that start or end with ' or -: $leadingOrTrailing", emptyList<String>(), leadingOrTrailing)

        // "i-i", "a-a-a", "l--l": one letter repeated behind hyphens.
        val stutter = Regex("""^([a-z])(-+\1)+$""")
        val stutters = words.filter { stutter.matches(it) }
        assertEquals("stutter entries: $stutters", emptyList<String>(), stutters)
    }

    @Test
    fun shippedLexicon_keepsLegitimateHyphenatedWords() {
        // The debris rule must not eat compounds that merely start with a
        // single letter ("d-day") or end in a letter ("x-ray").
        val words = entries().toSet()
        for (word in listOf("d-day", "r-rated", "s-shaped", "x-ray", "t-shirt", "e-mail", "o'clock", "y'all")) {
            assertTrue("$word was filtered out", word in words)
        }
    }

    @Test
    fun shippedLexicon_headerCountMatchesEntries() {
        val header = asset.readLines(Charsets.UTF_8).first()
        val declared = Regex("""(\d+) words""").find(header)?.groupValues?.get(1)?.toInt()
        assertNotNull("header has no word count: $header", declared)
        assertEquals(declared, entries().size)
    }
}
