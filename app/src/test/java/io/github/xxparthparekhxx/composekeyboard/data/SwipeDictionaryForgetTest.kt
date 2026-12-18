package io.github.xxparthparekhxx.composekeyboard.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * B3: every hand-typed typo was learned, and nothing could take one back.
 *
 * A word learn() promotes must score the same in the running dictionary as it
 * does after the next start (it used to drop from USER_BASE_SCORE + boost to
 * USER_BASE_SCORE), and forget() must be able to take the word back out of the
 * lexicon, the decoder's buckets, the learned-word file and the trie.
 */
@RunWith(RobolectricTestRunner::class)
class SwipeDictionaryForgetTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val lexicon = "hello\t150\nhelp\t140\nhelmet\t130\n"

    private fun dictionary(text: String = lexicon) =
        SwipeDictionaryTest.loadedDictionary(tmp.root, text)

    private fun SwipeDictionary.scoreOf(word: String): Int {
        val (words, scores) = allWords()
        val index = words.indexOf(word)
        assertTrue("$word is not in the lexicon", index >= 0)
        return scores[index]
    }

    @Test
    fun promotedWord_keepsItsScoreAcrossAReload() {
        val first = dictionary()
        repeat(3) { first.learn("quizzify") }
        val liveScore = first.scoreOf("quizzify")
        first.persistLearnedWords()

        val reloaded = dictionary()
        assertEquals(liveScore, reloaded.scoreOf("quizzify"))
    }

    @Test
    fun forget_removesAPromotedWordAndAsksForARebuild() {
        val dict = dictionary()
        repeat(3) { dict.learn("quizzify") }
        assertTrue("quizzify" in dict.allWords().first)
        val revision = dict.lexiconVersion

        assertNotNull(dict.forget("quizzify"))

        assertTrue("quizzify" !in dict.allWords().first)
        assertTrue("quizzify" !in dict.getCompletions("qui"))
        assertTrue(
            "forget must move lexiconVersion so the neural trie rebuilds",
            dict.lexiconVersion > revision
        )
    }

    @Test
    fun forget_removesTheBoostFromAShippedWordButKeepsTheWord() {
        val dict = dictionary()
        val baseScore = dict.scoreOf("hello")
        repeat(2) { dict.learn("hello") }
        assertEquals(baseScore + 12, dict.scoreOf("hello"))

        assertNotNull(dict.forget("hello"))

        assertEquals(baseScore, dict.scoreOf("hello"))
        assertTrue("a shipped word stays in the lexicon", "hello" in dict.allWords().first)
        assertEquals("learning again starts over", baseScore + 6, dict.learn("hello"))
    }

    @Test
    fun forget_nothingLearnedChangesNothing() {
        val dict = dictionary()
        assertNull(dict.forget("hello"))
        assertEquals(150, dict.scoreOf("hello"))
    }

    @Test
    fun forgottenWord_staysForgottenAfterAReload() {
        val first = dictionary()
        repeat(3) { first.learn("quizzify") }
        first.persistLearnedWords()
        assertTrue("quizzify" in dictionary().allWords().first)

        assertNotNull(dictionary().forget("quizzify"))

        assertTrue("quizzify" !in dictionary().allWords().first)
    }

    @Test
    fun forgottenWord_losesItsLearnedCasing() {
        val dict = dictionary()
        repeat(2) { dict.learn("Helpful", deliberateCasing = true) }
        assertEquals("Helpful", dict.getDisplayForm("helpful"))

        assertNotNull(dict.forget("helpful"))

        assertEquals("helpful", dict.getDisplayForm("helpful"))
    }

    @Test
    fun restore_bringsBackAPromotedWordWithItsScoreAndCasing() {
        // Undo after a long-press forget: the word, its learned boost and its
        // learned capital all come back as they were (R2-M2).
        val dict = dictionary()
        repeat(4) { dict.learn("Quizzify", deliberateCasing = true) }
        val scoreBefore = dict.scoreOf("quizzify")

        val forgotten = dict.forget("Quizzify")
        assertNotNull(forgotten)
        assertTrue(forgotten!!.leftLexicon)
        assertTrue("quizzify" !in dict.allWords().first)

        dict.restore(forgotten)

        assertEquals(scoreBefore, dict.scoreOf("quizzify"))
        assertEquals("Quizzify", dict.getDisplayForm("quizzify"))
        assertTrue("quizzify" in dict.getCompletions("qui").map { it.lowercase() })
    }

    @Test
    fun forgettingAShippedWord_saysItStaysAndRestoreReturnsTheBoost() {
        val dict = dictionary()
        repeat(2) { dict.learn("hello") }
        val boosted = dict.scoreOf("hello")

        val forgotten = dict.forget("Hello")
        assertNotNull(forgotten)
        assertFalse("a shipped word never leaves the lexicon", forgotten!!.leftLexicon)

        dict.restore(forgotten)
        assertEquals(boosted, dict.scoreOf("hello"))
    }

    @Test
    fun casingOfAWordNoLongerLearned_isNotKeptOnDisk() {
        // R2-L3: a casing whose word is no longer learned (forgotten or evicted
        // earlier) must not survive the next save, or "Paris" keeps its capital
        // forever.
        File(tmp.root, "swipe_user_casing.txt").writeText("paris\tParis\n")
        val dict = dictionary()
        dict.learn("hello")
        dict.persistLearnedWords()

        assertEquals("paris", dictionary().getDisplayForm("paris"))
    }

    // --- S6: eviction must leave the lexicon consistent ---

    @Test
    fun evictedPromotedWord_leavesTheLexiconAsAReloadWould() {
        // An overlay of two: learning a third word evicts the two weakest,
        // both of them promoted into the lexicon.
        val dict = SwipeDictionaryTest.loadedDictionary(tmp.root, lexicon, maxLearnedWords = 2)
        repeat(2) { dict.learn("quizzify") }
        repeat(3) { dict.learn("zorblat") }
        assertTrue("quizzify" in dict.allWords().first)
        assertTrue(dict.isForgettable("quizzify"))
        val revision = dict.lexiconVersion

        dict.learn("flimbo")

        for (word in listOf("quizzify", "zorblat")) {
            assertTrue("$word must leave the lexicon", word !in dict.allWords().first)
            assertTrue("$word must leave its bucket", word !in dict.getCompletions(word.take(3)))
            assertFalse("$word is no longer learned", dict.isForgettable(word))
        }
        assertTrue("eviction must move lexiconVersion", dict.lexiconVersion > revision)

        dict.persistLearnedWords()
        assertEquals(dict.allWords().first.toSet(), dictionary().allWords().first.toSet())
    }

    // --- S7: overlapping saves ---

    @Test
    fun overlappingSaves_neverLeaveAnOlderSnapshotOnDiskMarkedSaved() {
        val dict = dictionary()
        dict.learn("older")
        val parked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val first = AtomicBoolean(true)
        dict.afterPersistSnapshot = {
            if (first.getAndSet(false)) {
                parked.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
        }
        // The older save takes its snapshot, then stalls before writing.
        val older = Thread { dict.persistLearnedWords() }.apply { start() }
        assertTrue(parked.await(5, TimeUnit.SECONDS))
        dict.learn("newer")
        val newerDone = CountDownLatch(1)
        val newer = Thread { dict.persistLearnedWords(); newerDone.countDown() }.apply { start() }
        // Without the fix the newer save finishes here, and the older one then
        // overwrites it; with it, the newer save waits for the older one.
        newerDone.await(1, TimeUnit.SECONDS)
        release.countDown()
        older.join(5_000)
        newer.join(5_000)
        dict.persistLearnedWords()

        val saved = File(tmp.root, "swipe_user_words.txt").readLines().map { it.substringBefore('\t') }
        assertTrue("newer" in saved)
    }
}
