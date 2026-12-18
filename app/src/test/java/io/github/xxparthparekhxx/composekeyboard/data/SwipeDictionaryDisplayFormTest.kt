package io.github.xxparthparekhxx.composekeyboard.data

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * A6: the lexicon is all lowercase, so "I'm" and a learned name came out as
 * "i'm" and "london" mid-sentence. The dictionary keeps a display form per
 * word — built in for "I" and its contractions, learned from how the user
 * typed everything else — and the strip and swipe output show that.
 */
@RunWith(RobolectricTestRunner::class)
class SwipeDictionaryDisplayFormTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val lexicon = "i\t200\ni'm\t190\ni'll\t180\ni'd\t170\ni've\t160\nlondon\t150\n"

    private fun dictionary(filesDir: File = tmp.root, text: String = lexicon) =
        SwipeDictionaryTest.loadedDictionary(filesDir, text)

    @Test
    fun builtInForms_capitaliseIAndItsContractions() {
        val dict = dictionary()
        assertEquals("I", dict.getDisplayForm("i"))
        assertEquals("I'm", dict.getDisplayForm("i'm"))
        assertEquals("I'll", dict.getDisplayForm("i'll"))
        assertEquals("I'd", dict.getDisplayForm("i'd"))
        assertEquals("I've", dict.getDisplayForm("i've"))
    }

    @Test
    fun completions_showTheBuiltInCasing() {
        assertEquals("I'm", dictionary().getCompletions("i'm").first())
    }

    @Test
    fun learnedCasing_survivesAReload() {
        val first = dictionary()
        repeat(2) { first.learn("London", deliberateCasing = true) }
        first.persistLearnedWords()

        val reloaded = dictionary()
        assertEquals("London", reloaded.getDisplayForm("london"))
        assertEquals("London", reloaded.getCompletions("lon").first())
    }

    @Test
    fun sentenceStartCapital_isNotLearnedAsTheWordsCasing() {
        // "The" typed at the start of a sentence is capitalised by the
        // keyboard, not by the user; learning it would make every later "the"
        // come out as "The".
        val dict = dictionary(text = lexicon + "the\t240\n")
        repeat(3) { dict.learn("The") }

        assertEquals("the", dict.getDisplayForm("the"))
    }

    @Test
    fun deliberateLowercase_dropsALearnedCasing() {
        val dict = dictionary()
        dict.learn("London", deliberateCasing = true)
        dict.learn("london", deliberateCasing = true)

        assertEquals("london", dict.getDisplayForm("london"))
    }

    @Test
    fun oldTwoColumnUserFile_stillLoadsItsBoosts() {
        File(tmp.root, "swipe_user_words.txt").writeText("london\t18\n")

        val dict = dictionary()
        assertEquals("london", dict.getDisplayForm("london"))
        val (words, scores) = dict.allWords()
        assertEquals(150 + 18, scores[words.indexOf("london")])
    }

    @Test
    fun shiftStillWinsOverTheDisplayForm() {
        val dict = dictionary()
        assertEquals("London", dict.getCompletions("Lon").first())
        assertEquals("LONDON", dict.getCompletions("LON").first())
    }
}
