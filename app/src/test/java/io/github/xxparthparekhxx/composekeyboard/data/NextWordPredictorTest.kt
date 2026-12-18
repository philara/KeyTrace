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

// Robolectric for android.util.Log, which the broken-table path logs through.
@RunWith(RobolectricTestRunner::class)
class NextWordPredictorTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun predictor(file: File = File(tmp.root, "pairs.txt")) =
        NextWordPredictor(file).also { it.load() }

    @Test
    fun predict_ranksFollowersByHowOftenTheyFollowed() {
        val p = predictor()
        repeat(3) { p.learn("good", "morning") }
        repeat(2) { p.learn("good", "night") }
        repeat(2) { p.learn("good", "luck") }

        assertEquals(listOf("morning", "luck", "night"), p.predict("good"))
        assertEquals(listOf("morning"), p.predict("good", maxCount = 1))
    }

    @Test
    fun predict_isCaseInsensitiveAndUnknownWordsPredictNothing() {
        val p = predictor()
        repeat(2) { p.learn("I", "am") }
        assertEquals(listOf("am"), p.predict("i"))
        assertEquals(listOf("am"), p.predict("I"))
        assertTrue(p.predict("unknown").isEmpty())
    }

    @Test
    fun learn_ignoresNonWords() {
        val p = predictor()
        p.learn("hello", "123")
        p.learn("😀", "hello")
        p.learn("hello", "")
        assertTrue(p.predict("hello").isEmpty())
        assertTrue(p.predict("😀").isEmpty())
    }

    @Test
    fun unlearn_takesBackOneSighting() {
        val p = predictor()
        repeat(3) { p.learn("see", "you") }
        p.unlearn("see", "you")
        assertEquals(listOf("you"), p.predict("see"))
        p.unlearn("see", "you")
        assertTrue(p.predict("see").isEmpty())
    }

    @Test
    fun followersPerWord_areCappedKeepingTheStrongestAndTheNewest() {
        val p = predictor()
        repeat(NextWordPredictor.MAX_FOLLOWERS) { i ->
            repeat(2) { p.learn("the", "word" + ('a' + i)) }
        }
        repeat(2) { p.learn("the", "newcomer") }

        val all = p.predict("the", maxCount = 100)
        assertEquals(NextWordPredictor.MAX_FOLLOWERS, all.size)
        assertTrue("newest pair must survive the cap", "newcomer" in all)
    }

    @Test
    fun persist_roundTripsThroughTheFile() {
        val file = File(tmp.root, "pairs.txt")
        val first = predictor(file)
        repeat(2) { first.learn("thank", "you") }
        repeat(2) { first.learn("thank", "goodness") }
        first.persist()

        val second = predictor(file)
        // Same score; alphabetical tie-break puts "goodness" first.
        assertEquals(listOf("goodness", "you"), second.predict("thank"))
    }

    @Test
    fun persist_neverWritesBeforeTheFileWasLoaded() {
        val file = File(tmp.root, "pairs.txt")
        file.writeText("keep\tme\t5\n")
        val p = NextWordPredictor(file)
        repeat(2) { p.learn("new", "pair") }
        p.persist()
        assertEquals("keep\tme\t5\n", file.readText())

        p.load()
        assertEquals(listOf("me"), p.predict("keep"))
        assertEquals(listOf("pair"), p.predict("new"))
    }

    @Test
    fun normalize_acceptsOneLetterWordsAndRejectsSymbols() {
        assertEquals("i", NextWordPredictor.normalize("I"))
        assertEquals("don't", NextWordPredictor.normalize("Don't"))
        assertNull(NextWordPredictor.normalize("42"))
        assertNull(NextWordPredictor.normalize("a.b"))
        assertNull(NextWordPredictor.normalize(""))
    }

    // --- S2: edge apostrophes and hyphens are stripped ---

    @Test
    fun normalize_stripsLeadingAndTrailingApostrophes() {
        assertEquals("yes", NextWordPredictor.normalize("'yes'"))
        assertEquals("yes", NextWordPredictor.normalize("'yes"))
        assertEquals("yes", NextWordPredictor.normalize("yes'"))
        assertEquals("cause", NextWordPredictor.normalize("'cause"))
    }

    @Test
    fun normalize_stripsLeadingAndTrailingHyphens() {
        assertEquals("yes", NextWordPredictor.normalize("-yes-"))
        assertEquals("yes", NextWordPredictor.normalize("-yes"))
    }

    @Test
    fun normalize_keepsInnerApostrophesAndHyphens() {
        assertEquals("don't", NextWordPredictor.normalize("don't"))
        assertEquals("we're", NextWordPredictor.normalize("we're"))
        assertEquals("well-known", NextWordPredictor.normalize("well-known"))
    }

    @Test
    fun normalize_onlyEdgeApostrophesOrHyphens_returnsNull() {
        assertNull(NextWordPredictor.normalize("''"))
        assertNull(NextWordPredictor.normalize("'"))
        assertNull(NextWordPredictor.normalize("-"))
        assertNull(NextWordPredictor.normalize("--"))
    }

    // --- S4: a learned pair only counts once seen twice ---

    @Test
    fun singleSighting_isStoredButNotPredicted() {
        val p = predictor()
        p.learn("i", "thikn")
        assertTrue("one sighting must not appear in predictions", p.predict("i").isEmpty())
        // But it is stored: a second sighting makes it count.
        p.learn("i", "thikn")
        assertFalse("two sightings must appear in predictions", p.predict("i").isEmpty())
    }

    @Test
    fun twoSightings_ofKnownFollower_appearInPredictions() {
        val p = predictor()
        repeat(2) { p.learn("i", "hello") }
        assertEquals(listOf("hello"), p.predict("i", isKnownWord = { it == "hello" }))
    }

    @Test
    fun followerNotInLexicon_isNotPredictedEvenAfterTwoSightings() {
        val p = predictor()
        repeat(2) { p.learn("i", "thikn") }
        assertTrue(
            "unknown follower must not appear in predictions",
            p.predict("i", isKnownWord = { it == "hello" }).isEmpty()
        )
    }

    // --- S7: overlapping saves ---

    @Test
    fun overlappingSaves_neverLeaveAnOlderSnapshotOnDiskMarkedSaved() {
        val file = File(tmp.root, "pairs.txt")
        val p = predictor(file)
        p.learn("older", "save")
        val parked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val first = AtomicBoolean(true)
        p.afterPersistSnapshot = {
            if (first.getAndSet(false)) {
                parked.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
        }
        // The older save takes its snapshot, then stalls before writing.
        val older = Thread { p.persist() }.apply { start() }
        assertTrue(parked.await(5, TimeUnit.SECONDS))
        p.learn("newer", "save")
        val newerDone = CountDownLatch(1)
        val newer = Thread { p.persist(); newerDone.countDown() }.apply { start() }
        // Without the fix the newer save finishes here, and the older one then
        // overwrites it; with it, the newer save waits for the older one.
        newerDone.await(1, TimeUnit.SECONDS)
        release.countDown()
        older.join(5_000)
        newer.join(5_000)
        p.persist()

        assertTrue("newer\tsave\t1" in file.readLines())
    }

    // --- S5: forgetting a word drops it as a follower everywhere ---

    @Test
    fun forgetWord_dropsItAsFollowerFromEveryContextAndRemovesItsOwnRow() {
        val p = predictor()
        repeat(2) { p.learn("the", "cat") }
        repeat(2) { p.learn("a", "cat") }
        repeat(2) { p.learn("cat", "sat") }

        assertEquals(listOf("cat"), p.predict("the"))
        assertEquals(listOf("cat"), p.predict("a"))
        assertEquals(listOf("sat"), p.predict("cat"))

        val forgotten = p.forgetWord("cat")
        assertNotNull(forgotten)

        assertTrue("cat must no longer follow anything", p.predict("the").isEmpty())
        assertTrue("cat must no longer follow anything", p.predict("a").isEmpty())
        assertTrue("cat's own row must be gone", p.predict("cat").isEmpty())
    }

    @Test
    fun forgetWord_returnsNothingForNeverLearnedWord() {
        val p = predictor()
        assertNull(p.forgetWord("never"))
    }

    @Test
    fun restorePairs_putsBackExactlyWhatWasRemoved() {
        val p = predictor()
        repeat(2) { p.learn("the", "cat") }
        repeat(2) { p.learn("cat", "sat") }

        val forgotten = p.forgetWord("cat")
        assertNotNull(forgotten)
        assertTrue(p.predict("the").isEmpty())
        assertTrue(p.predict("cat").isEmpty())

        p.restorePairs(forgotten!!)
        assertEquals(listOf("cat"), p.predict("the"))
        assertEquals(listOf("sat"), p.predict("cat"))
    }

    // --- shipped table ------------------------------------------------------

    private val seedText = """
        # comment lines are skipped
        good	morning,120	luck,90	night,60
        new	York,89	year,11
        and	I,15	the,54
    """.trimIndent()

    private fun seeded(file: File = File(tmp.root, "pairs.txt")) =
        NextWordPredictor(file, openSeed = { seedText.byteInputStream() }).also { it.load() }

    @Test
    fun seed_predictsOutOfTheBoxInItsOwnOrderAndCasing() {
        val p = seeded()
        assertEquals(listOf("morning", "luck", "night"), p.predict("good"))
        assertEquals(listOf("York", "year"), p.predict("New"))
        assertEquals(listOf("the", "I"), p.predict("and"))
    }

    @Test
    fun learnedPairs_outrankTheSeedAndMergeWithIt() {
        val p = seeded()
        repeat(2) { p.learn("good", "night") }
        assertEquals(listOf("night", "morning", "luck"), p.predict("good"))

        repeat(2) { p.learn("good", "game") }
        assertEquals("game", p.predict("good", maxCount = 5)[1])
    }

    @Test
    fun learnedWords_takeTheSeedsCasing() {
        val p = seeded()
        p.learn("i", "think")
        repeat(2) { p.learn("so", "i") }
        assertEquals(listOf("I"), p.predict("so"))
    }

    @Test
    fun persist_writesOnlyLearnedPairsNotTheSeed() {
        val file = File(tmp.root, "pairs.txt")
        val p = seeded(file)
        p.learn("good", "game")
        p.persist()
        assertEquals("good\tgame\t1\n", file.readText())
    }

    @Test
    fun brokenSeed_onlyCostsTheHeadStart() {
        val p = NextWordPredictor(File(tmp.root, "pairs.txt"), openSeed = { error("no asset") })
        p.load()
        repeat(2) { p.learn("good", "game") }
        assertEquals(listOf("game"), p.predict("good"))
    }

    @Test
    fun shippedTable_parsesAndCoversCommonWords() {
        val asset = listOf(
            File("src/main/assets/next_words.txt"),
            File("app/src/main/assets/next_words.txt"),
            File("../app/src/main/assets/next_words.txt")
        ).firstOrNull { it.exists() }
        assertTrue("next_words.txt not found", asset != null)
        val p = NextWordPredictor(File(tmp.root, "pairs.txt"), openSeed = { asset!!.inputStream() })
        p.load()
        for (word in listOf("the", "i", "thank", "how", "want", "good")) {
            assertTrue("no prediction after \"$word\"", p.predict(word).isNotEmpty())
        }
        assertEquals("you", p.predict("thank").first())
    }
}
