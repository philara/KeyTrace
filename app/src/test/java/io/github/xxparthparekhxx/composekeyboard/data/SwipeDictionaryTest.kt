package io.github.xxparthparekhxx.composekeyboard.data

import io.github.xxparthparekhxx.composekeyboard.input.swipe.SwipeConstants
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class SwipeDictionaryTest {

    @Test
    fun normalize_validWord_returnsLowercase() {
        val result = SwipeDictionary.normalize("Hello")
        assertEquals("hello", result)
    }

    @Test
    fun normalize_withApostrophe_keepsApostrophe() {
        val result = SwipeDictionary.normalize("don't")
        assertEquals("don't", result)
    }

    @Test
    fun normalize_withHyphen_keepsHyphen() {
        val result = SwipeDictionary.normalize("well-known")
        assertEquals("well-known", result)
    }

    @Test
    fun normalize_tooShort_returnsNull() {
        val result = SwipeDictionary.normalize("a")
        assertNull(result)
    }

    @Test
    fun normalize_tooLong_returnsNull() {
        val longWord = "a".repeat(SwipeDictionary.MAX_WORD_LENGTH + 1)
        val result = SwipeDictionary.normalize(longWord)
        assertNull(result)
    }

    @Test
    fun normalize_withNumbers_returnsNull() {
        val result = SwipeDictionary.normalize("hello123")
        assertNull(result)
    }

    @Test
    fun normalize_onlyApostrophes_returnsNull() {
        val result = SwipeDictionary.normalize("''")
        assertNull(result)
    }

    // --- S2: edge apostrophes and hyphens are stripped before validation ---

    @Test
    fun normalize_stripsLeadingAndTrailingApostrophes() {
        assertEquals("yes", SwipeDictionary.normalize("'yes'"))
        assertEquals("yes", SwipeDictionary.normalize("'yes"))
        assertEquals("yes", SwipeDictionary.normalize("yes'"))
        assertEquals("cause", SwipeDictionary.normalize("'cause"))
    }

    @Test
    fun normalize_stripsLeadingAndTrailingHyphens() {
        assertEquals("yes", SwipeDictionary.normalize("-yes-"))
        assertEquals("yes", SwipeDictionary.normalize("-yes"))
    }

    @Test
    fun normalize_keepsInnerApostrophesAndHyphens() {
        assertEquals("don't", SwipeDictionary.normalize("don't"))
        assertEquals("we're", SwipeDictionary.normalize("we're"))
        assertEquals("well-known", SwipeDictionary.normalize("well-known"))
    }

    @Test
    fun normalize_onlyEdgeApostrophesOrHyphens_returnsNull() {
        assertNull(SwipeDictionary.normalize("''"))
        assertNull(SwipeDictionary.normalize("'"))
        assertNull(SwipeDictionary.normalize("-"))
        assertNull(SwipeDictionary.normalize("--"))
    }

    @Test
    fun normalize_quotedWord_learnsTheBareWord() {
        val dict = createTestDictionary()
        repeat(2) { dict.learn("'yes'") }
        // Two sightings promote it (boost 12 == NEW_WORD_THRESHOLD), so it is in
        // the lexicon under the bare spelling.
        assertEquals(120 + 12, dict.scoreOf("yes"))
        assertEquals(0, dict.scoreOf("'yes'"))
    }

    @Test
    fun learningAPossessive_boostsTheBareWord() {
        val dict = loadedDictionary(newTempDir(), "dogs\t150\n")
        assertEquals(156, dict.learn("dogs'"))
        assertEquals(0, dict.scoreOf("dogs'"))
    }

    // R1T-7: builds before S2 learned debris like dogs' and 'hello under their
    // own keys. Loaded as they are, those entries could never be forgotten
    // (forget and isForgettable normalize their argument), so the load folds
    // each into its bare word, keeping the larger boost.
    @Test
    fun load_foldsLegacyEdgePunctuationIntoTheBareWord() {
        val dir = newTempDir()
        File(dir, userWordsFileName()).writeText(
            "dogs'\t18\ndogs\t6\n'hello\t12\n'hello'\t6\na'\t12\n"
        )
        val dict = loadedDictionary(dir, "dogs\t150\n")

        // The larger boost wins: 150 + 18.
        assertEquals(168, dict.scoreOf("dogs"))
        assertEquals(0, dict.scoreOf("dogs'"))
        val words = dict.allWords().first
        assertFalse("legacy spellings must not reach the trie: $words", words.any { it.startsWith("'") || it.endsWith("'") })
        // 'hello (12) promoted as hello, so the strip can take it back.
        assertEquals(120 + 12, dict.scoreOf("hello"))
        assertTrue(dict.isForgettable("'hello"))
        assertNotNull(dict.forget("'hello"))
        assertEquals(0, dict.scoreOf("hello"))
    }

    @Test
    fun keySequenceOf_validWord_returnsIndices() {
        val result = SwipeDictionary.keySequenceOf("cat")
        assertNotNull(result)
        assertEquals(3, result?.size)
        assertEquals('c' - 'a', result?.get(0)?.toInt())
        assertEquals('a' - 'a', result?.get(1)?.toInt())
        assertEquals('t' - 'a', result?.get(2)?.toInt())
    }

    @Test
    fun keySequenceOf_skipsApostrophe() {
        val result = SwipeDictionary.keySequenceOf("don't")
        assertNotNull(result)
        assertEquals(4, result?.size) // d, o, n, t
        assertEquals('d' - 'a', result?.get(0)?.toInt())
        assertEquals('o' - 'a', result?.get(1)?.toInt())
        assertEquals('n' - 'a', result?.get(2)?.toInt())
        assertEquals('t' - 'a', result?.get(3)?.toInt())
    }

    @Test
    fun keySequenceOf_skipsHyphen() {
        val result = SwipeDictionary.keySequenceOf("well-known")
        assertNotNull(result)
        // w, e, l, l, k, n, o, w, n = 9 letters
        assertEquals(9, result?.size)
    }

    @Test
    fun keySequenceOf_empty_returnsNull() {
        val result = SwipeDictionary.keySequenceOf("")
        assertNull(result)
    }

    @Test
    fun keySequenceOf_tooLong_returnsNull() {
        val longWord = "a".repeat(SwipeDictionary.MAX_WORD_LENGTH + 1)
        val result = SwipeDictionary.keySequenceOf(longWord)
        assertNull(result)
    }

    @Test
    fun getCompletions_returnsMatchingWordsAndHandlesCasing() {
        val dict = createTestDictionary()
        // Learn words 3 times so they pass NEW_WORD_THRESHOLD (12)
        repeat(3) {
            dict.learn("help")
            dict.learn("hello")
            dict.learn("hero")
            dict.learn("world")
        }

        val completions = dict.getCompletions("he")
        assertTrue(completions.contains("help"))
        assertTrue(completions.contains("hello"))
        assertTrue(completions.contains("hero"))
        assertFalse(completions.contains("world"))

        // Exact match comes first
        val exactMatchCompletions = dict.getCompletions("help")
        assertEquals("help", exactMatchCompletions.first())

        // Capitalized prefix
        val capCompletions = dict.getCompletions("He")
        assertTrue(capCompletions.contains("Help"))
        assertTrue(capCompletions.contains("Hello"))

        // Uppercase prefix
        val upperCompletions = dict.getCompletions("HE")
        assertTrue(upperCompletions.contains("HELP"))
        assertTrue(upperCompletions.contains("HELLO"))
    }

    @Test
    fun getCompletions_emptyWhenUnloadedOrInvalid() {
        val dict = createTestDictionary()
        // Unloaded dictionary returns empty
        val isLoadedField = SwipeDictionary::class.java.getDeclaredField("isLoaded")
        isLoadedField.isAccessible = true
        isLoadedField.set(dict, false)

        assertTrue(dict.getCompletions("he").isEmpty())
        assertTrue(dict.getCompletions("").isEmpty())
        assertTrue(dict.getCompletions("123").isEmpty())
    }

    // --- L-6: display forms live in a separate file, main file stays two-column ---

    @Test
    fun persistLearnedWords_keepsMainFileTwoColumnAndWritesCasingFile() {
        val dir = File(System.getProperty("java.io.tmpdir"), "swipedict-l6-${System.nanoTime()}")
        assertTrue(dir.mkdirs())
        try {
            val dict = createTestDictionary(dir)
            dict.learn("Hello", deliberateCasing = true)
            dict.persistLearnedWords()

            val userFile = userWordsFileName()
            val casingFile = userCasingFileName()
            val words = File(dir, userFile).readLines()
            // Downgrade-safe: the main file never grows a third column.
            assertTrue("main file must stay two-column, got $words", words.all { it.split('\t').size == 2 })
            assertEquals(1, words.size)
            // The casing the user typed is stored beside it, word<TAB>form.
            val casing = File(dir, casingFile).readLines()
            assertEquals(listOf("hello\tHello"), casing)
        } finally {
            deleteRecursively(dir)
        }
    }

    @Test
    fun readUserWords_migratesThirdColumnDisplayForm() {
        val dir = File(System.getProperty("java.io.tmpdir"), "swipedict-l6-migration-${System.nanoTime()}")
        assertTrue(dir.mkdirs())
        try {
            // An older build of this same version line wrote word<TAB>boost<TAB>form.
            File(dir, userWordsFileName()).writeText("heythere\t5\tHeyThere\n")
            val dict = loadedDictionary(dir, "heythere\t10\n")
            assertEquals("HeyThere", dict.getDisplayForm("heythere"))
        } finally {
            deleteRecursively(dir)
        }
    }

    private fun userWordsFileName(): String {
        val field = SwipeDictionary::class.java.getDeclaredField("USER_FILE")
        field.isAccessible = true
        return field.get(null) as String
    }

    private fun userCasingFileName(): String {
        val field = SwipeDictionary::class.java.getDeclaredField("CASING_FILE")
        field.isAccessible = true
        return field.get(null) as String
    }

    private class DummyContext(private val dir: File) : android.content.ContextWrapper(null) {
        override fun getApplicationContext(): android.content.Context = this
        override fun getFilesDir(): File = dir
    }

    companion object {
        /**
         * Temp directories created by [createTestDictionary]'s default, deleted
         * when the JVM exits so a full test run leaves nothing behind in
         * java.io.tmpdir itself.
         */
        private val tempDirs = java.util.concurrent.ConcurrentLinkedDeque<File>()

        init {
            Runtime.getRuntime().addShutdownHook(
                Thread(Runnable { tempDirs.forEach { deleteRecursively(it) } }).also { it.name = "swipedict-temp-cleanup" }
            )
        }

        /**
         * A dictionary that behaves as loaded but has no lexicon behind it, for
         * the learning paths. [filesDir] receives the learned-word file.
         *
         * The default [filesDir] is a per-test temporary directory under
         * java.io.tmpdir that is deleted when the JVM exits, so a full test
         * run leaves no `swipedict-*` entries in tmp itself.
         */
        fun createTestDictionary(
            filesDir: File = newTempDir()
        ): SwipeDictionary {
            val dict = SwipeDictionary(
                DummyContext(filesDir),
                openAsset = { name -> throw java.io.FileNotFoundException(name) }
            )

            val isLoadedField = SwipeDictionary::class.java.getDeclaredField("isLoaded")
            isLoadedField.isAccessible = true
            isLoadedField.set(dict, true)

            return dict
        }

        private fun newTempDir(): File {
            val dir = File(
                System.getProperty("java.io.tmpdir") ?: "/tmp",
                "swipedict-${System.nanoTime()}-${kotlin.random.Random.nextInt()}"
            )
            dir.mkdirs()
            tempDirs.add(dir)
            return dir
        }

        private fun deleteRecursively(dir: File) {
            dir.listFiles()?.forEach { file ->
                if (file.isDirectory) deleteRecursively(file) else file.delete()
            }
            dir.delete()
        }

        /** A dictionary loaded from [lexicon] and [blocklist] asset text. */
        fun loadedDictionary(
            filesDir: File,
            lexicon: String,
            blocklist: String = "",
            maxLearnedWords: Int = SwipeConstants.MAX_LEARNED_WORDS
        ): SwipeDictionary {
            val dict = SwipeDictionary(
                DummyContext(filesDir),
                openAsset = { name ->
                    when (name) {
                        "swipe_words.txt" -> lexicon.byteInputStream()
                        "blocked_words.txt" -> blocklist.byteInputStream()
                        else -> throw java.io.FileNotFoundException(name)
                    }
                },
                maxLearnedWords = maxLearnedWords
            )
            dict.load()
            return dict
        }
    }
}