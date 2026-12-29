package org.philara.keytrace.data

import android.content.Context
import android.util.Log
import org.philara.keytrace.input.swipe.SwipeConstants
import java.io.File
import java.io.InputStream

/**
 * Word list backing the swipe decoder.
 *
 * Entries are bucketed by their first letter because the decoder always knows
 * (within a few candidates) which key a gesture started on, so a bucket lookup
 * throws away ~95% of the dictionary before any geometry is touched.
 *
 * Words the user actually types are learned into a small overlay list that is
 * persisted separately from the shipped asset.
 */
class SwipeDictionary internal constructor(
    private val appContext: Context,
    /** Opens a bundled asset; replaced in tests, which have no AssetManager. */
    private val openAsset: (String) -> InputStream = { appContext.assets.open(it) },
    /** Cap on the learned-word overlay; lowered in tests to exercise eviction. */
    private val maxLearnedWords: Int = SwipeConstants.MAX_LEARNED_WORDS
) {

    /** One dictionary word plus the letter keys a gesture would have to cross. */
    class Entry(
        val word: String,
        /** Indices 0..25; apostrophes and other non-letters are skipped. */
        val keys: ByteArray,
        /** 1..255, roughly `log2(corpus count) * 10`. */
        @Volatile var score: Int
    )

    @Volatile
    var isLoaded: Boolean = false
        private set

    /**
     * Replaced wholesale on every mutation so the decoder thread always walks a
     * list nobody is appending to. Learning is rare; decoding is not.
     */
    @Volatile
    private var buckets: Array<List<Entry>> = Array(ALPHABET) { emptyList() }

    private val byWord = HashMap<String, Entry>(48_000)

    /** Words the user taught us, with the boost applied on top of the base score. */
    private val userBoosts = HashMap<String, Int>()

    /**
     * Learned words [learn] promoted into [byWord] itself, so [forget] knows
     * which lexicographic entries it may remove again. Guarded by [lock].
     */
    private val promotedWords = HashSet<String>()

    /** Lowercase word → preferred display casing ("i" → "I", "i'm" → "I'm", a
     * learned name as the user first typed it). Guarded by [lock]. */
    private val displayForms = HashMap(BUILT_IN_DISPLAY_FORMS)

    private val lock = Any()

    /**
     * Serializes whole saves, snapshot through write, so an older snapshot can
     * never be written after a newer one (S7). Separate from [lock] so the
     * main thread's [learn] and the decoder never wait on the disk.
     */
    private val saveLock = Any()

    /** Test hook: runs inside [persistLearnedWords] between the snapshot and the write. */
    internal var afterPersistSnapshot: (() -> Unit)? = null

    private var userVersion = 0
    private var savedVersion = 0
    private var casingVersion = 0
    private var savedCasingVersion = 0

    /**
     * Bumped only when [byWord] gains an entry — the one change that alters what
     * [allWords] returns in substance, and so the only one worth rebuilding the
     * neural decoder's trie for.
     *
     * Deliberately not moved by a score-only boost. A boost shifts a word's
     * ranking term by `LEARN_STEP * LAMBDA_FREQ` ~= 0.2 against a frequency
     * term spanning ~0..9, which is not worth rebuilding the whole trie for.
     * Those bumps ride along on the next word that does move this counter.
     */
    private var lexiconRevision = 0

    /** See [lexiconRevision]. Reflects lexicon membership, not learned weight. */
    val lexiconVersion: Int
        get() = synchronized(lock) { lexiconRevision }

    fun bucket(firstLetter: Int): List<Entry> {
        val b = buckets
        return if (firstLetter in b.indices) b[firstLetter] else emptyList()
    }

    /** Blocking; call from a background dispatcher. Safe to call more than once. */
    fun load() {
        if (isLoaded) return
        val staging = Array(ALPHABET) { ArrayList<Entry>(2048) }
        val stagingByWord = HashMap<String, Entry>(48_000)
        val blocked = readBlockedWords()
        var loadFailed = false
        try {
            openAsset(ASSET_NAME).bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (line.isEmpty() || line[0] == '#') continue
                    val tab = line.indexOf('\t')
                    if (tab <= 0) continue
                    val word = line.substring(0, tab)
                    // A blocked word is never offered on the keyboard's own
                    // initiative (B2). If the user typed it, readUserWords
                    // below adds it back below.
                    if (word in blocked) continue
                    val score = line.substring(tab + 1).trim().toIntOrNull() ?: continue
                    addStaging(staging, stagingByWord, word, score)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read $ASSET_NAME", e)
            loadFailed = true
        }

        if (loadFailed) return

        val loadedUserWords = readUserWords()
        val loadedCasing = readUserCasing()
        val loadedDisplayForms = HashMap<String, String>()
        val loadedPromoted = HashSet<String>()
        // Legacy three-column learned-words file: migrate any display casing it
        // recorded (this build may have written it). The dedicated casing file
        // below takes precedence.
        for ((word, learned) in loadedUserWords) {
            val boost = learned.boost
            learned.display?.let { loadedDisplayForms[word] = it }
            val existing = stagingByWord[word]
            if (existing != null) {
                existing.score = (existing.score + boost).coerceAtMost(MAX_SCORE)
            } else if (boost >= NEW_WORD_THRESHOLD) {
                addStaging(staging, stagingByWord, word, (USER_BASE_SCORE + boost).coerceAtMost(MAX_SCORE))
                loadedPromoted.add(word)
            }
        }
        // The dedicated casing file wins over any legacy third-column casing.
        loadedCasing.forEach { (word, form) -> loadedDisplayForms[word] = form }

        for (i in staging.indices) {
            staging[i].sortByDescending { it.score }
        }

        synchronized(lock) {
            if (isLoaded) return
            byWord.clear()
            byWord.putAll(stagingByWord)
            userBoosts.clear()
            for ((word, learned) in loadedUserWords) userBoosts[word] = learned.boost
            promotedWords.clear()
            promotedWords.addAll(loadedPromoted)
            displayForms.putAll(loadedDisplayForms)
            buckets = Array(ALPHABET) { staging[it] }
            isLoaded = true
            Log.i(TAG, "Loaded ${byWord.size} words (${userBoosts.size} learned)")
        }
    }

    /**
     * Records that the user really did mean this word — either they typed it out
     * by hand or picked it out of the suggestion strip over the decoder's own
     * first choice. Cheap enough to call on the main thread.
     *
     * Returns the word's new score when it was already part of the lexicon (so
     * a caller can push that bump into the neural decoder's beam immediately,
     * via [org.philara.keytrace.input.swipe.nn.SwipeNeuralDecoder.bumpScore],
     * instead of waiting for the next full trie rebuild), or null when the word
     * is brand new to the lexicon (or not yet promoted into it) — that case is
     * only reflected once [lexiconVersion] moves and the trie is rebuilt.
     *
     * [deliberateCasing] says the casing of [rawWord] is the user's own and not
     * the keyboard's auto-shift: a capital at the start of a sentence says
     * nothing about the word, so only deliberate casing becomes (or clears)
     * the word's display form.
     */
    fun learn(rawWord: String, deliberateCasing: Boolean = false): Int? {
        val word = normalize(rawWord) ?: return null
        // The casing the user typed: the lexicon has no capitals, so this is
        // the only record that a name is a name (A6). Taken from the same
        // stripped word as the key, so dogs' or 'hello' never becomes how
        // dogs or hello is shown (R1T-1).
        val shown = trimWordEdges(rawWord.trim())
        synchronized(lock) {
            if (!isLoaded) return null
            val previousBoost = userBoosts[word] ?: 0
            val boost = (previousBoost + LEARN_STEP).coerceAtMost(MAX_BOOST)
            userBoosts[word] = boost
            if (deliberateCasing) {
                val previous = displayForms[word]
                when {
                    shown != word -> if (previous != shown) { displayForms[word] = shown; casingVersion++ }
                    word !in BUILT_IN_DISPLAY_FORMS -> if (previous != null) { displayForms.remove(word); casingVersion++ }
                }
            }
            evictLearnedIfNeeded(keep = word)
            userVersion++

            val existing = byWord[word]
            if (existing != null) {
                // Apply only the boost actually recorded, so the live score
                // matches what load() rebuilds (base + boost, boost <= MAX_BOOST)
                // instead of creeping up without bound during a session.
                val delta = boost - previousBoost
                if (delta == 0) return existing.score
                existing.score = (existing.score + delta).coerceAtMost(MAX_SCORE)
                val first = keySequenceOf(word)?.get(0)?.toInt()
                if (first != null && first in buckets.indices) {
                    val next = buckets.copyOf()
                    next[first] = reinsertByScore(buckets[first], existing)
                    buckets = next
                }
                return existing.score
            }
            // A word the shipped list has never heard of is as likely to be a
            // typo as a real one, so it has to be seen more than once before it
            // can win a gesture. Picking it out of the suggestion strip is not
            // affected — those words are already in the dictionary.
            if (boost < NEW_WORD_THRESHOLD) return null

            val keys = keySequenceOf(word) ?: return null
            val first = keys[0].toInt()
            // Same score load() gives a promoted word, so nothing changes under
            // the user the next time the app starts (B3).
            val entry = Entry(word, keys, (USER_BASE_SCORE + boost).coerceAtMost(MAX_SCORE))
            byWord[word] = entry
            promotedWords.add(word)
            lexiconRevision++
            // Copy-on-write: only the one bucket is rebuilt, and the new array is
            // published atomically so an in-flight decode never sees a torn list.
            val next = buckets.copyOf()
            next[first] = reinsertByScore(buckets[first], entry)
            buckets = next
            return null
        }
    }

    /**
     * What [forget] took back, so [restore] can put exactly that back (undo).
     * [leftLexicon] is true when the word itself left the dictionary (a word
     * [learn] had promoted), false when only a shipped word's boost went.
     */
    class Forgotten internal constructor(
        val word: String,
        val leftLexicon: Boolean,
        internal val boost: Int,
        internal val displayForm: String?
    )

    /**
     * True when the user taught this word into the lexicon, so long-pressing it
     * in the strip can take it back out. A shipped word is not forgettable from
     * the strip: there, forgetting would only drop its boost with nothing to
     * show for it, so a long press picks it instead.
     */
    fun isForgettable(rawWord: String): Boolean {
        val word = normalize(rawWord) ?: return false
        return synchronized(lock) { word in promotedWords }
    }

    /**
     * Takes back a word the user learned: drops its boost, and for a word
     * [learn] promoted into the lexicon, the word itself — so the strip, the
     * decoder's buckets and the next trie rebuild all stop offering it. The
     * learned display casing goes with it.
     *
     * A word from the shipped list keeps its base score; it was always part of
     * the dictionary. [lexiconVersion] moves only when membership changes,
     * which is what makes the neural decoder rebuild its trie.
     *
     * Blocking: the learned-word file is written before this returns, so a
     * deliberate removal cannot be lost in a later crash. Call from a
     * background dispatcher.
     *
     * @return what was taken back, or null when the word had not been learned.
     */
    fun forget(rawWord: String): Forgotten? {
        val word = normalize(rawWord) ?: return null
        val forgotten: Forgotten
        synchronized(lock) {
            if (!isLoaded) return null
            val boost = userBoosts.remove(word) ?: return null
            userVersion++

            var leftLexicon = false
            val existing = byWord[word]
            if (existing != null) {
                if (word in promotedWords) {
                    dropPromoted(listOf(word))
                    leftLexicon = true
                } else {
                    // A shipped word: the boost sat on top of its own score.
                    val first = existing.keys[0].toInt()
                    existing.score = (existing.score - boost).coerceAtLeast(1)
                    val next = buckets.copyOf()
                    next[first] = reinsertByScore(buckets[first], existing)
                    buckets = next
                }
            }

            val builtIn = BUILT_IN_DISPLAY_FORMS[word]
            val previous = displayForms[word]
            if (builtIn != null) {
                if (previous != builtIn) { displayForms[word] = builtIn; casingVersion++ }
            } else if (previous != null) {
                displayForms.remove(word)
                casingVersion++
            }
            forgotten = Forgotten(word, leftLexicon, boost, previous?.takeIf { it != builtIn })
        }
        persistLearnedWords()
        return forgotten
    }

    /**
     * Undoes a [forget]: the boost, the word's place in the lexicon and its
     * learned casing come back exactly as they were. Blocking, like [forget].
     */
    fun restore(forgotten: Forgotten) {
        val word = forgotten.word
        synchronized(lock) {
            if (!isLoaded) return
            userBoosts[word] = forgotten.boost
            userVersion++
            val keys = keySequenceOf(word) ?: return
            val first = keys[0].toInt()
            val existing = byWord[word]
            val entry = if (existing != null) {
                existing.score = (existing.score + forgotten.boost).coerceAtMost(MAX_SCORE)
                existing
            } else if (forgotten.leftLexicon) {
                Entry(word, keys, (USER_BASE_SCORE + forgotten.boost).coerceAtMost(MAX_SCORE)).also {
                    byWord[word] = it
                    promotedWords.add(word)
                    lexiconRevision++
                }
            } else {
                null
            }
            if (entry != null) {
                val next = buckets.copyOf()
                next[first] = reinsertByScore(buckets[first], entry)
                buckets = next
            }
            forgotten.displayForm?.let {
                displayForms[word] = it
                casingVersion++
            }
        }
        persistLearnedWords()
    }

    /**
     * Returns top word autocompletions for the given typed prefix, ordered by word frequency.
     * Fast (<0.1ms) and allocation-minimal.
     */
    fun getCompletions(rawPrefix: String, maxCount: Int = 4): List<String> {
        if (!isLoaded || rawPrefix.isEmpty()) return emptyList()
        val prefix = rawPrefix.lowercase()
        val firstChar = prefix[0]
        if (firstChar !in 'a'..'z') return emptyList()
        val firstLetter = firstChar - 'a'
        val bucket = bucket(firstLetter)

        // byWord is mutated under the lock; take a consistent snapshot rather
        // than risking an unsynchronized read during a rehash.
        val exactWord: String?
        synchronized(lock) {
            exactWord = byWord[prefix]?.word
        }
        val results = ArrayList<String>(maxCount)
        if (exactWord != null) {
            results.add(displayCased(exactWord, rawPrefix))
        }

        for (entry in bucket) {
            if (results.size >= maxCount) break
            if (entry.word.startsWith(prefix) && entry.word != prefix) {
                results.add(displayCased(entry.word, rawPrefix))
            }
        }
        return results
    }

    /**
     * Near-match corrections for a word the dictionary does not know: the
     * closest candidates by Damerau-Levenshtein distance (substitution,
     * insertion, deletion, adjacent transposition), in word-frequency order
     * — the bucket is score-sorted, so the scan stops at [maxCount] matches.
     *
     * Called only when [getCompletions] found nothing, so the strip keeps its
     * prefix-driven behaviour wherever the prefix is plausible. An exact
     * dictionary word gets no corrections, and prefixes under four letters
     * are too short to judge.
     */
    fun getCorrections(rawPrefix: String, maxCount: Int = 3): List<String> {
        if (!isLoaded) return emptyList()
        val prefix = rawPrefix.lowercase()
        if (prefix.length < 4 || prefix[0] !in 'a'..'z') return emptyList()
        // An exact word needs no correction; its completions fill the strip.
        if (scoreOf(prefix) > 0) return emptyList()
        val maxDistance = if (prefix.length >= 7) 2 else 1
        val bucket = bucket(prefix[0] - 'a')
        val results = ArrayList<String>(maxCount)
        for (entry in bucket) {
            if (results.size >= maxCount) break
            val candidate = entry.word
            if (candidate.length < prefix.length - maxDistance ||
                candidate.length > prefix.length + maxDistance
            ) {
                continue
            }
            if (damerauWithin(candidate, prefix, maxDistance)) {
                results.add(displayCased(candidate, rawPrefix))
            }
        }
        return results
    }

    /**
     * True when [candidate] and [typed] sit within [maxDistance] edits.
     * Two-row optimal-string-alignment DP with an early abandon: a row whose
     * minimum already exceeds the bound can only grow, so scanning a whole
     * letter bucket stays cheap.
     */
    private fun damerauWithin(candidate: String, typed: String, maxDistance: Int): Boolean {
        val m = candidate.length
        val n = typed.length
        var prevPrev = IntArray(n + 1)
        var prev = IntArray(n + 1) { it }
        var current = IntArray(n + 1)
        for (i in 1..m) {
            current[0] = i
            var rowMin = i
            val ci = candidate[i - 1]
            for (j in 1..n) {
                val cost = if (ci == typed[j - 1]) 0 else 1
                var v = minOf(prev[j] + 1, current[j - 1] + 1, prev[j - 1] + cost)
                if (i > 1 && j > 1 && ci == typed[j - 2] && candidate[i - 2] == typed[j - 1]) {
                    v = minOf(v, prevPrev[j - 2] + 1)
                }
                current[j] = v
                if (v < rowMin) rowMin = v
            }
            if (rowMin > maxDistance) return false
            val recycle = prevPrev
            prevPrev = prev
            prev = current
            current = recycle
        }
        return prev[n] <= maxDistance
    }

    /**
     * The word's preferred display casing ("i'm" -> "I'm", learned names as the
     * user typed them), honoring the shift state implied by [rawPrefix]: an
     * all-uppercase prefix uppercases the word, a capitalised prefix
     * capitalises its first letter.
     */
    private fun displayCased(word: String, rawPrefix: String): String {
        val shown = getDisplayForm(word)
        return when {
            rawPrefix.length > 1 && rawPrefix.all { it.isUpperCase() } -> shown.uppercase()
            rawPrefix.first().isUpperCase() -> shown.replaceFirstChar { it.uppercase() }
            else -> shown
        }
    }

    /** Preferred display casing for a word ("i" -> "I", "i'm" -> "I'm"). */
    fun getDisplayForm(word: String): String {
        return synchronized(lock) { displayForms[word] ?: word }
    }

    /**
     * The current score of [word] (shipped score plus any learned boost), or
     * zero when it is not in the dictionary (scores are 1..255, so zero means
     * absent). Read-only and safe to call from any thread.
     */
    fun scoreOf(word: String): Int {
        return synchronized(lock) { byWord[word]?.score ?: 0 }
    }

    /**
     * Every word and its score, for building the neural decoder's lexicon trie.
     * Snapshotted under the lock so a concurrent [learn] cannot tear the list.
     */
    fun allWords(): Pair<List<String>, IntArray> {
        synchronized(lock) {
            val words = ArrayList<String>(byWord.size)
            val scores = IntArray(byWord.size)
            var i = 0
            for (entry in byWord.values) {
                words.add(entry.word)
                scores[i++] = entry.score
            }
            return words to scores
        }
    }

    /** Blocking; call from a background dispatcher. No-op when nothing changed. */
    fun persistLearnedWords(): Unit = synchronized(saveLock) {
        val snapshot: Map<String, Int>
        val snapshotVersion: Int
        val displays: Map<String, String>
        val displaysVersion: Int
        synchronized(lock) {
            if (userVersion == savedVersion && casingVersion == savedCasingVersion) return
            snapshotVersion = userVersion
            displaysVersion = casingVersion
            snapshot = HashMap(userBoosts)
            displays = HashMap(displayForms)
        }
        afterPersistSnapshot?.invoke()
        try {
            // The learned-words file stays in the old two-column format
            // (word<TAB>boost) so an older build that reads it never chokes on
            // a third column. Display forms live in a separate file.
            val wordsText = buildString {
                for ((word, boost) in snapshot) {
                    append(word).append('\t').append(boost).append('\n')
                }
            }
            ClipboardHistoryManager.writeAtomically(File(appContext.filesDir, USER_FILE), wordsText)
            val casingText = buildString {
                // Only persist display forms the user actually chose that differ
                // from the built-in defaults (i→I, i'm→I'm, …), which are always
                // present in code and never need to be written to disk.
                for ((word, form) in displays) {
                    // A casing is kept only while its word is learned, so a
                    // forgotten or evicted word cannot leave its capital behind.
                    if (word !in snapshot) continue
                    val builtIn = BUILT_IN_DISPLAY_FORMS[word]
                    if (builtIn == null || builtIn != form) {
                        append(word).append('\t').append(form).append('\n')
                    }
                }
            }
            ClipboardHistoryManager.writeAtomically(File(appContext.filesDir, CASING_FILE), casingText)
            synchronized(lock) {
                savedVersion = maxOf(savedVersion, snapshotVersion)
                savedCasingVersion = maxOf(savedCasingVersion, displaysVersion)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to persist learned words", e)
        }
    }

    /**
     * Keeps the learned-word overlay from growing without bound over the
     * lifetime of a device: once past [maxLearnedWords], the weakest-boosted
     * words (least-seen, oldest signal) are forgotten first. An evicted word
     * that [learn] had promoted leaves the lexicon with its boost, exactly as
     * it would be missing after the next [load] (S6).
     * Caller must hold [lock]. [keep] is the word currently being learned.
     */
    private fun evictLearnedIfNeeded(keep: String) {
        if (userBoosts.size <= maxLearnedWords) return
        // Evict down to a low-water mark so the O(n log n) sort runs once per
        // few hundred new words rather than on every learn() at the cap, and
        // never evict the word being learned: at a single sighting it is always
        // the weakest, so it would otherwise be dropped instantly and no new
        // word could ever be learned once the overlay was full.
        val excess = userBoosts.size - maxLearnedWords * 9 / 10
        val evicted = userBoosts.entries.asSequence()
            .filter { it.key != keep }
            .sortedBy { it.value }
            .take(excess)
            .map { it.key }
            .toList()
        evicted.forEach {
            userBoosts.remove(it)
            // A learned casing goes with the word it was learned for.
            if (it !in BUILT_IN_DISPLAY_FORMS && displayForms.remove(it) != null) casingVersion++
        }
        dropPromoted(evicted.filter { it in promotedWords })
    }

    /**
     * Takes words [learn] promoted back out of the lexicon: [byWord], their
     * buckets (copy-on-write, each touched bucket rebuilt once) and
     * [promotedWords], and moves [lexiconVersion] so the trie rebuilds.
     * Caller must hold [lock].
     */
    private fun dropPromoted(words: List<String>) {
        val gone = HashSet<Entry>()
        for (word in words) {
            if (!promotedWords.remove(word)) continue
            byWord.remove(word)?.let { gone.add(it) }
        }
        if (gone.isEmpty()) return
        val next = buckets.copyOf()
        for (first in gone.mapTo(HashSet()) { it.keys[0].toInt() }) {
            next[first] = buckets[first].filter { it !in gone }
        }
        buckets = next
        lexiconRevision++
    }

    /** A learned word from [USER_FILE]: its accumulated boost, and the casing
     * the user typed when that was not lowercase. */
    private class LearnedWord(val boost: Int, val display: String?)

    private fun readUserWords(): Map<String, LearnedWord> {
        val file = File(appContext.filesDir, USER_FILE)
        if (!file.exists()) return emptyMap()
        val loaded = HashMap<String, LearnedWord>()
        try {
            file.forEachLine { line ->
                // word<TAB>boost, or word<TAB>boost<TAB>display form. The third
                // column is optional, so files written by older versions load
                // unchanged (A6).
                val parts = line.split('\t')
                if (parts.size < 2) return@forEachLine
                val stored = parts[0]
                val boost = parts[1].trim().toIntOrNull()?.coerceIn(0, MAX_BOOST) ?: return@forEachLine
                // Builds before S2 learned debris like dogs' or 'hello under its
                // own key, which forget() can no longer reach (it normalizes).
                // Fold it into the bare word, keeping the larger boost; a casing
                // recorded under such a key is debris too (R1T-7).
                val word = normalize(stored) ?: return@forEachLine
                val display = parts.getOrNull(2)?.trim()
                    ?.takeIf { it.isNotEmpty() && it != word && stored == word }
                val existing = loaded[word]
                loaded[word] = LearnedWord(maxOf(boost, existing?.boost ?: 0), display ?: existing?.display)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read learned words", e)
        }
        return loaded
    }

    /** User-chosen display casing from the dedicated casing file (word<TAB>form). */
    private fun readUserCasing(): Map<String, String> {
        val file = File(appContext.filesDir, CASING_FILE)
        if (!file.exists()) return emptyMap()
        val loaded = HashMap<String, String>()
        try {
            file.forEachLine { line ->
                val tab = line.indexOf('\t')
                if (tab <= 0) return@forEachLine
                val word = line.substring(0, tab)
                val form = line.substring(tab + 1).trim()
                if (word.isNotEmpty() && form.isNotEmpty() && form != word) loaded[word] = form
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read user casing", e)
        }
        return loaded
    }

    /**
     * The words the decoder must not offer unless the user typed them (B2).
     * A missing or unreadable list only costs the filter, so it is logged and
     * treated as empty rather than failing the load.
     */
    private fun readBlockedWords(): Set<String> {
        return try {
            val words = HashSet<String>()
            openAsset(BLOCKLIST_ASSET).bufferedReader().useLines { lines ->
                for (line in lines) {
                    val word = line.trim()
                    if (word.isEmpty() || word[0] == '#') continue
                    words.add(word.lowercase())
                }
            }
            words
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read $BLOCKLIST_ASSET", e)
            emptySet()
        }
    }

    /**
     * Puts [entry] into [current] in descending-score order without sorting the
     * whole bucket. Called from [learn] on the main thread; a full sort of a
     * several-thousand-word letter bucket would jank the IME.
     */
    private fun reinsertByScore(current: List<Entry>, entry: Entry): List<Entry> {
        val out = ArrayList<Entry>(current.size + 1)
        var inserted = false
        for (existing in current) {
            if (existing === entry) continue
            if (!inserted && entry.score >= existing.score) {
                out.add(entry)
                inserted = true
            }
            out.add(existing)
        }
        if (!inserted) out.add(entry)
        return out
    }

    private fun addStaging(
        staging: Array<ArrayList<Entry>>,
        stagingByWord: HashMap<String, Entry>,
        word: String,
        score: Int
    ) {
        if (stagingByWord.containsKey(word)) return
        val keys = keySequenceOf(word) ?: return
        val entry = Entry(word, keys, score.coerceIn(1, MAX_SCORE))
        stagingByWord[word] = entry
        staging[keys[0].toInt()].add(entry)
    }

    companion object {
        private const val TAG = "SwipeDictionary"
        private const val ASSET_NAME = "swipe_words.txt"
        private const val BLOCKLIST_ASSET = "blocked_words.txt"
        private const val USER_FILE = "swipe_user_words.txt"
        private const val CASING_FILE = "swipe_user_casing.txt"

        const val ALPHABET = 26

        /** Longest word the decoder will consider; guards pathological input. */
        const val MAX_WORD_LENGTH = 22

        private const val MAX_SCORE = SwipeConstants.MAX_SCORE
        private const val USER_BASE_SCORE = SwipeConstants.USER_BASE_SCORE
        private const val LEARN_STEP = SwipeConstants.LEARN_STEP
        private const val MAX_BOOST = SwipeConstants.MAX_BOOST

        /** Sightings needed before an unknown word becomes gesture-reachable. */
        private const val NEW_WORD_THRESHOLD = SwipeConstants.NEW_WORD_THRESHOLD

        /**
         * Words whose usual casing is not their lowercase form. The lexicon
         * carries no capitals, so without these the strip and the swipe output
         * would show "i'm" and "i'd" mid-sentence (A6).
         */
        private val BUILT_IN_DISPLAY_FORMS = mapOf(
            "i" to "I",
            "i'm" to "I'm",
            "i'll" to "I'll",
            "i'd" to "I'd",
            "i've" to "I've"
        )

        @Volatile
        private var instance: SwipeDictionary? = null

        fun getInstance(context: Context): SwipeDictionary {
            return instance ?: synchronized(this) {
                instance ?: SwipeDictionary(context.applicationContext).also { instance = it }
            }
        }

        /** Lower-cases and strips anything the keyboard cannot produce by gesture. */
        fun normalize(raw: String): String? {
            // Strip leading and trailing apostrophes and hyphens: typed debris
            // like 'yes' or dogs' must not become their own junk spellings (S2).
            // Inner apostrophes and hyphens (don't, well-known) are kept.
            val word = trimWordEdges(raw.trim().lowercase())
            if (word.length < 2 || word.length > MAX_WORD_LENGTH) return null
            var letters = 0
            for (c in word) {
                when {
                    c in 'a'..'z' -> letters++
                    c == '\'' || c == '-' -> Unit
                    else -> return null
                }
            }
            return if (letters >= 2) word else null
        }

        /** [word] without its leading and trailing apostrophes and hyphens. */
        internal fun trimWordEdges(word: String): String =
            word.trim { it == '\'' || it == '-' }

        /** Letter-key indices for a word, ignoring apostrophes and hyphens. */
        fun keySequenceOf(word: String): ByteArray? {
            var n = 0
            for (c in word) if (c in 'a'..'z') n++
            if (n < 1 || n > MAX_WORD_LENGTH) return null
            val keys = ByteArray(n)
            var i = 0
            for (c in word) if (c in 'a'..'z') keys[i++] = (c - 'a').toByte()
            return keys
        }
    }
}
