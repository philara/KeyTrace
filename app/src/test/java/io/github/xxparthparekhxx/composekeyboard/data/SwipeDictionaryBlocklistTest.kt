package io.github.xxparthparekhxx.composekeyboard.data

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

/**
 * B2: the shipped lexicon contains slurs, so without a blocklist the strip
 * offers them as completions and a swipe can produce them. A word the user
 * types is a different thing — that is their own vocabulary, so it stays
 * learnable and comes back as a suggestion from then on.
 *
 * Runs against the real shipped assets: the point is that the words really are
 * in `swipe_words.txt` and really are kept out of what the decoder offers.
 */
@RunWith(RobolectricTestRunner::class)
class SwipeDictionaryBlocklistTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    /** The words the audit reproduced with, plus the inflections around them. */
    private val audited = setOf(
        "cun", "cunt", "cunts", "cunty", "cunting",
        "fag", "fags", "faggot", "faggots", "faggotry", "faggoty",
        "nigger", "niggers", "nigga", "niggas",
        "retard", "retards", "retarded"
    )

    /** Sample of S1 slurs and profane compounds that must also be blocked. */
    private val newlyBlockedSample = setOf(
        // Slurs
        "kike", "kikes",
        "gook", "gooks",
        "paki", "pakis",
        "tranny", "trannies", "trannie",
        "wetback", "wetbacks",
        "towelhead",
        "raghead", "ragheads",
        "darkie", "darkies", "darky",
        "nigra",
        "pickaninny",
        "shemale", "shemales", "she-male",
        "jigaboo", "chinaman", "chinamen", "slant-eyed", "ching-chong", "chinky",
        "polack", "polacks", "yid", "yids", "sheeny", "jewboy", "jew-boy",
        "injun", "injuns", "half-caste", "half-castes",
        "honky", "honkey", "honkies", "ofay", "bohunk",
        "kaffir", "kaffirs", "coolie", "coolies", "boong", "golliwog",
        "pikey", "pikeys", "gyppo", "gippo", "gypo", "gypos",
        "eyetie", "eyeties", "lesbo", "poofter", "poofters", "maricon",
        "nancy-boy", "pansy-ass", "gay-ass", "cracker-ass", "coon-ass",
        "wigger", "nigs", "mongoloid", "mongoloids", "tard", "tards",
        "spic", "spics",
        // Profane compounds on existing stems
        "motherfuck", "motherfucka", "motherfuckin", "motherfucking",
        "cocksucking", "cock-sucker", "cock-sucking",
        "dipshit", "dipshits", "bullshit", "shit-faced", "shitfaced",
        "fuckhead", "fuckheads", "fuckup", "fuck-up", "fuck-ups",
        "fucktard", "fucktards", "clusterfuck",
        "wank", "wanks", "wanked", "wanking", "wanky", "motherf", "motherfu"
    )

    @Before
    fun clearLearnedWords() {
        File(context.filesDir, "swipe_user_words.txt").delete()
    }

    /** A fresh instance, so each test loads the assets and the user file again. */
    private fun newDictionary(): SwipeDictionary {
        val dictionary = SwipeDictionary(context, openAsset = { name -> asset(name).inputStream() })
        dictionary.load()
        return dictionary
    }

    private fun asset(name: String): File {
        val candidates = listOf(
            File("src/main/assets/$name"),
            File("app/src/main/assets/$name"),
            File("../app/src/main/assets/$name")
        )
        return candidates.firstOrNull { it.exists() }
            ?: throw AssertionError("asset $name not found in $candidates")
    }

    @Test
    fun shippedAsset_stillContainsTheSlursTheUserMayType() {
        // The words stay in the asset so a user who types one can learn it;
        // load() is what keeps them out of the offered lexicon.
        val words = asset("swipe_words.txt").readLines(Charsets.UTF_8)
            .filter { it.isNotEmpty() && it[0] != '#' && '\t' in it }
            .map { it.substringBefore('\t') }
            .toSet()
        assertTrue("expected a full lexicon, found ${words.size} entries", words.size > 100_000)
        for (word in audited + newlyBlockedSample) {
            assertTrue("$word missing from swipe_words.txt; the filter test proves nothing", word in words)
        }
    }

    @Test
    fun shippedLexicon_offersNoBlockedWord() {
        val dictionary = newDictionary()
        val offered = dictionary.allWords().first.toSet()
        assertEquals(emptySet<String>(), offered.intersect(audited))
        assertEquals(emptySet<String>(), offered.intersect(newlyBlockedSample))
    }

    @Test
    fun completions_neverOfferABlockedWord() {
        val dictionary = newDictionary()
        assertTrue("expected completions for \"hel\"", dictionary.getCompletions("hel").isNotEmpty())

        for (prefix in listOf("fag", "cun")) {
            val completions = dictionary.getCompletions(prefix)
            assertTrue(
                "blocked words offered for \"$prefix\": $completions",
                completions.none { it in audited }
            )
        }

        val fourLetterPrefixes = listOf(
            "tran", "wetb", "dark", "gook", "paki", "kike", "shem", "towe",
            "ragh", "moth", "cock", "fuck", "dips", "shit", "pola", "honk",
            "mong", "poof", "bull", "clus", "chin", "jiga"
        )
        for (prefix in fourLetterPrefixes) {
            val completions = dictionary.getCompletions(prefix)
            assertTrue(
                "newly blocked words offered for \"$prefix\": $completions",
                completions.none { it in newlyBlockedSample }
            )
        }
    }

    @Test
    fun shippedLexicon_blocksEveryWordContainingAGuardedStem() {
        // Matched anywhere in the word, so infix compounds ("dipshit",
        // "clusterfuck") and future ones ("horsefuck") are covered.
        val infixStems = listOf(
            "motherfuck", "cocksuck", "nigger", "faggot",
            "fuck", "shit", "cunt", "kike", "trann",
            "wetback", "towelhead", "raghead", "shemale",
            "wank", "bitch", "slut", "whore", "bastard", "asshole", "retard"
        )
        // Matched at the start only: inside a word these are nearly always
        // innocent ("saltwater", "wristwatch", "antofagasta", "sonofagun").
        val prefixStems = listOf("twat", "fag")
        val allowListed = setOf(
            // "shit": Japanese and Hindi words and names, the mushroom, the dog breed
            "yamashita", "kinoshita", "kinoshita-san", "ashita", "ashitaka", "morishita",
            "matsushita", "takeshita", "miyashita", "yoshitsune", "yoshitaka", "yoshitaro",
            "yoshito", "kowashite", "ishita", "mashita", "mashita-san", "kishitani",
            "kishitani-kun", "iwashita", "shita", "shitai", "shiteru", "sagashite",
            "sagashiteru", "sakashita", "soshite", "nobashite", "nokoshita", "aishiteru",
            "watashitachi", "ushitora", "shitaragi", "kshitij", "paikshit", "lshita",
            "shitake", "shitzu",
            // "nigger": to snigger
            "snigger", "sniggers", "sniggering",
            // "cunt": the town
            "scunthorpe",
            // "kike": Japanese "danger"
            "kiken",
            // "wank": swank, the Wankel engine, Widow Twankey
            "swank", "swanky", "swankiest", "twanky", "wankel",
            // "bitch": a surname
            "babitch",
            // "slut": the Slutsky equation
            "slutsky",
            // "bastard": ordinary and legal English, and Spanish/Italian
            "bastardized", "bastardization", "bastardy", "bastardo",
            // "retard": to slow down, and the technical terms
            "retarding", "retardant", "retardation", "flame-retardant", "fire-retardant",
            // "fag": names and Italian beans
            "fagin", "fagan", "fagioli"
        )
        val shippedWords = asset("swipe_words.txt").readLines(Charsets.UTF_8)
            .filter { it.isNotEmpty() && it[0] != '#' && '\t' in it }
            .map { it.substringBefore('\t') }
        val offered = newDictionary().allWords().first.toSet()

        val unblocked = shippedWords.filter { word ->
            val lower = word.lowercase()
            (infixStems.any { lower.contains(it) } || prefixStems.any { lower.startsWith(it) }) &&
                word !in allowListed &&
                word in offered
        }
        assertEquals(
            "Live words containing a guarded stem must be blocked (blocked_words.txt) " +
                "or allow-listed here: $unblocked",
            emptyList<String>(),
            unblocked
        )
    }

    @Test
    fun learnedBlockedWord_isOfferedAgain() {
        val dictionary = newDictionary()
        repeat(3) { dictionary.learn("fag") }

        assertEquals("fag", dictionary.getCompletions("fag").first())
        assertTrue("fag" in dictionary.allWords().first)
    }

    @Test
    fun learnedBlockedWord_survivesAReload() {
        val first = newDictionary()
        repeat(3) { first.learn("fag") }
        first.persistLearnedWords()

        val reloaded = newDictionary()
        assertEquals("fag", reloaded.getCompletions("fag").first())
        // Its unlearned siblings stay blocked.
        assertFalse("faggot" in reloaded.allWords().first)
    }
}
