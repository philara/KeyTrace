package io.github.xxparthparekhxx.composekeyboard.data

import android.content.Context
import android.os.Build
import android.util.Log
import java.text.Normalizer

data class EmojiEntry(
    val emoji: String,
    val name: String,
    val group: String,
    /**
     * The emoji version parsed from `emoji-test.txt` (e.g. "E16.0" → "16.0"),
     * or empty when the source line carried no version. Used by [filterByDevice]
     * to drop glyphs newer than the running Android version can draw.
     */
    val version: String = ""
)

/**
 * Full Unicode emoji keyboard set, loaded from `emoji-test.txt` (UTS #51).
 *
 * Skin-tone variants are omitted so the grid stays one glyph per emoji; ZWJ
 * sequences, flags and professions are kept. Search matches Unicode names and
 * the colloquial aliases in [EmojiSuggestions], plus Spanish keywords shipped
 * in `emoji_keywords_es.txt`.
 */
object EmojiCatalog {

    data class Snapshot(
        val entries: List<EmojiEntry>,
        val categories: List<EmojiCategory>
    ) {
        /** Each entry's name split into words, parallel to [entries]; built on first search. */
        internal val nameWords: List<List<String>> by lazy {
            entries.map { entry -> entry.name.split(WORD_SPLIT).filter { it.isNotEmpty() } }
        }
    }

    @Volatile
    private var snapshot: Snapshot? = null

    /** Spanish keyword → emoji(s), loaded from `emoji_keywords_es.txt` on first search. */
    @Volatile
    private var spanishKeywords: Map<String, List<String>> = emptyMap()

    val empty: Snapshot = Snapshot(emptyList(), emptyList())

    fun peek(): Snapshot? = snapshot

    fun preload(context: Context) {
        get(context)
    }

    fun get(context: Context): Snapshot {
        snapshot?.let { return it }
        return synchronized(this) {
            snapshot ?: load(context.applicationContext).also { snapshot = it }
        }
    }

    /**
     * Returns the newest emoji version the device at [sdkInt] can draw, e.g.
     * "13.0" on API 30. Versions are the "E<number>" tail of each `emoji-test.txt`
     * comment line, and Android's emoji font ships a new version roughly every
     * release. Returns "16.0" (the newest in this asset) for unknown/future SDKs.
     */
    fun maxEmojiVersionForSdk(sdkInt: Int): String = EMOJI_VERSION_BY_SDK[sdkInt] ?: LATEST_VERSION

    /**
     * Drops entries whose version is newer than [sdkInt] can draw, and (where a
     * glyph can be checked off the main thread) entries whose glyph the device
     * lacks. Returns a new [Snapshot]; categories are rebuilt from the survivors.
     */
    fun filterByDevice(snapshot: Snapshot, sdkInt: Int): Snapshot {
        val maxVersion = maxEmojiVersionForSdk(sdkInt)
        val survivors = snapshot.entries.filter { entry ->
            entry.version.isEmpty() || versionCompare(entry.version, maxVersion) <= 0
        }
        return Snapshot(survivors, categoriesFrom(survivors))
    }

    /**
     * Initialises EmojiCompat from this context so newer emoji render where a
     * downloadable emoji font exists. emoji2 reaches us only through Compose,
     * not as a compile dependency, so its public `EmojiCompat.init(Context)` is
     * called reflectively and skipped when absent. Its own startup initialiser
     * waits for an Activity to resume, which never happens in the keyboard's
     * process, hence this explicit call. The version filter stays the
     * authoritative gate either way.
     */
    fun maybeInitEmojiCompat(context: Context) {
        try {
            Class.forName("androidx.emoji2.text.EmojiCompat", false, context.classLoader)
                .getMethod("init", Context::class.java)
                .invoke(null, context.applicationContext)
        } catch (e: ReflectiveOperationException) {
            Log.d(TAG, "EmojiCompat not initialised", e)
        } catch (e: RuntimeException) {
            Log.d(TAG, "EmojiCompat not initialised", e)
        }
    }

    /**
     * Ranked emoji search. Every query word must match the start of a word in
     * the emoji's name ("red hea" finds "red heart", "face" finds "grinning
     * face"), so typing narrows results instead of piling up substring noise.
     * Results are ordered by tier, then Unicode order within a tier:
     *
     * 0. hand-picked aliases for the exact query ("lol" → 😂)
     * 1. names equal to the query
     * 2. names starting with the query
     * 3. aliases starting with the query
     * 4. every query word prefixes a name word
     * 5. plain substring of the name (3+ chars, catches "fly" in "butterfly")
     *
     * Spanish keywords ([emoji_keywords_es.txt]) are matched alongside the
     * English names, so a Spanish speaker searching "corazón" finds ❤️.
     */
    fun search(snapshot: Snapshot, rawQuery: String, maxCount: Int = 120): List<String> {
        return search(snapshot, rawQuery, spanishKeywords, maxCount)
    }

    /** Pure, testable search: matches English names plus the given [spanishKeywords]. */
    internal fun search(
        snapshot: Snapshot,
        rawQuery: String,
        spanishKeywords: Map<String, List<String>>,
        maxCount: Int
    ): List<String> {
        // Ignore accents so "corazon" finds what "corazón" finds, for the query
        // and the keyword keys alike (L-10).
        val query = normalizeText(rawQuery.trim())
        if (query.isEmpty()) return emptyList()
        val queryWords = query.split(WORD_SPLIT).filter { it.isNotEmpty() }
        if (queryWords.isEmpty()) return emptyList()

        val normalizedKw = normalizeSpanishKeys(spanishKeywords)
        val spanishExact = if (normalizedKw.isEmpty()) emptyList() else normalizedKw[query].orEmpty()
        val spanishPrefix = if (normalizedKw.isEmpty()) emptyList() else prefixSpanish(normalizedKw, query)

        val tiers = Array(TIER_COUNT) { ArrayList<String>() }
        tiers[0].addAll(EmojiSuggestions.exactAliases(query))
        tiers[0].addAll(spanishExact)
        tiers[3].addAll(EmojiSuggestions.prefixAliases(query))
        tiers[3].addAll(spanishPrefix)

        val index = snapshot.nameWords
        for (i in snapshot.entries.indices) {
            val entry = snapshot.entries[i]
            val name = entry.name
            if (name.isEmpty()) continue
            val tier = when {
                name == query -> 1
                name.startsWith(query) -> 2
                queryWords.all { q -> index[i].any { it.startsWith(q) } } -> 4
                query.length >= 3 && name.contains(query) -> 5
                else -> continue
            }
            tiers[tier].add(entry.emoji)
        }

        val results = LinkedHashSet<String>()
        for (tier in tiers) {
            for (emoji in tier) {
                if (results.size >= maxCount) return results.toList()
                results.add(emoji)
            }
        }
        return results.toList()
    }

    private fun prefixSpanish(kw: Map<String, List<String>>, query: String): List<String> {
        val results = LinkedHashSet<String>()
        for ((key, emojis) in kw) {
            if (key.startsWith(query)) results.addAll(emojis)
        }
        return results.toList()
    }

    /** Strips accents and other combining marks (NFD) and lower-cases. */
    private fun normalizeText(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD).filter { c ->
            val t = Character.getType(c)
            t != Character.COMBINING_SPACING_MARK.toInt()
                && t != Character.NON_SPACING_MARK.toInt()
                && t != Character.ENCLOSING_MARK.toInt()
        }.lowercase()

    /** Keys the Spanish keywords by their accent-stripped form for accent-insensitive lookup. */
    private fun normalizeSpanishKeys(kw: Map<String, List<String>>): Map<String, List<String>> {
        if (kw.isEmpty()) return emptyMap()
        return buildMap {
            for ((key, emojis) in kw) {
                getOrPut(normalizeText(key)) { ArrayList<String>() }.addAll(emojis)
            }
        }.toMap()
    }

    internal fun parse(text: String): List<EmojiEntry> {
        val out = ArrayList<EmojiEntry>(2000)
        var group = ""
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.startsWith("# group:")) {
                group = line.removePrefix("# group:").trim()
                continue
            }
            if (line.isEmpty() || line.startsWith("#")) continue
            if (group == "Component") continue
            if (!line.contains("; fully-qualified")) continue

            val semi = line.indexOf(';')
            val hash = line.indexOf('#')
            if (semi < 0 || hash < 0 || hash < semi) continue

            val cps = parseCodePoints(line.substring(0, semi)) ?: continue
            if (cps.any { it in SKIN_TONE_START..SKIN_TONE_END }) continue

            val comment = line.substring(hash + 1).trim()
            val name = NAME_REGEX.find(comment)?.groupValues?.get(1)?.lowercase() ?: continue
            val version = VERSION_REGEX.find(comment)?.groupValues?.get(1) ?: ""
            val emoji = String(cps.toIntArray(), 0, cps.size)
            out.add(EmojiEntry(emoji, name, group.ifEmpty { "Symbols" }, version))
        }
        return out
    }

    internal fun categoriesFrom(entries: List<EmojiEntry>): List<EmojiCategory> {
        val grouped = LinkedHashMap<String, MutableList<String>>()
        for (entry in entries) {
            grouped.getOrPut(entry.group) { ArrayList() }.add(entry.emoji)
        }
        return grouped.map { (name, emojis) ->
            EmojiCategory(
                name = name,
                icon = GROUP_ICONS[name] ?: emojis.firstOrNull() ?: "😀",
                emojis = emojis
            )
        }
    }

    private fun load(context: Context): Snapshot {
        return try {
            val text = context.assets.open(ASSET_NAME).bufferedReader().use { it.readText() }
            val entries = parse(text)
            maybeInitEmojiCompat(context)
            loadSpanishKeywords(context.applicationContext)
            if (entries.isEmpty()) fallbackSnapshot() else buildSnapshot(entries, Build.VERSION.SDK_INT)
        } catch (e: Exception) {
            Log.w(TAG, "Could not load $ASSET_NAME; using built-in emoji set", e)
            fallbackSnapshot()
        }
    }

    /** Loads the Spanish keyword asset (best effort; missing asset ⇒ empty map). */
    private fun loadSpanishKeywords(context: Context) {
        try {
            val text = context.assets.open(SPANISH_KEYWORDS_ASSET).bufferedReader().use { it.readText() }
            val map = buildMap {
                for (raw in text.lineSequence()) {
                    val line = raw.trim()
                    if (line.isEmpty() || line.startsWith("#")) continue
                    val parts = line.split("\t", limit = 2)
                    if (parts.size != 2) continue
                    val key = parts[0].lowercase()
                    val emoji = parts[1]
                    getOrPut(key) { ArrayList<String>() }.add(emoji)
                }
            }
            spanishKeywords = map.toMap()
        } catch (e: Exception) {
            Log.d(TAG, "Spanish emoji keywords not available", e)
        }
    }

    /** The catalog this device can draw: [entries] minus emoji newer than its font (G5). */
    internal fun buildSnapshot(entries: List<EmojiEntry>, sdkInt: Int): Snapshot =
        filterByDevice(Snapshot(entries, categoriesFrom(entries)), sdkInt)

    private fun fallbackSnapshot(): Snapshot {
        val entries = EmojiData.categories.flatMap { cat ->
            cat.emojis.map { EmojiEntry(it, "", cat.name) }
        }
        return Snapshot(entries, EmojiData.categories)
    }

    private fun parseCodePoints(hexField: String): List<Int>? {
        val parts = hexField.trim().split(Regex("\\s+"))
        if (parts.isEmpty() || parts[0].isEmpty()) return null
        val cps = ArrayList<Int>(parts.size)
        for (part in parts) {
            val cp = part.toIntOrNull(16) ?: return null
            cps.add(cp)
        }
        return cps
    }

    /** Compares two "major.minor" emoji versions; negative if a < b. */
    internal fun versionCompare(a: String, b: String): Int {
        val pa = a.split(".").map { it.toIntOrNull() ?: 0 }
        val pb = b.split(".").map { it.toIntOrNull() ?: 0 }
        val n = maxOf(pa.size, pb.size)
        for (i in 0 until n) {
            val va = if (i < pa.size) pa[i] else 0
            val vb = if (i < pb.size) pb[i] else 0
            if (va != vb) return va - vb
        }
        return 0
    }

    private const val ASSET_NAME = "emoji-test.txt"
    private const val SPANISH_KEYWORDS_ASSET = "emoji_keywords_es.txt"
    private const val TAG = "EmojiCatalog"
    private const val SKIN_TONE_START = 0x1F3FB
    private const val SKIN_TONE_END = 0x1F3FF
    private const val TIER_COUNT = 6
    private val WORD_SPLIT = Regex("[^\\p{L}\\p{N}]+")
    private val NAME_REGEX = Regex("""E[0-9.]+ (.+)$""")
    /** Captures the emoji version ("16.0") from "E16.0 grinning face". */
    private val VERSION_REGEX = Regex("""E([0-9.]+)""")
    private const val LATEST_VERSION = "16.0"

    /**
     * Newest emoji version each Android release's system font draws: 7.0 →
     * Emoji 3.0, 8.x → 5.0, 9 → 11.0, 10 → 12.0, 11 → 13.0, 12/12L → 13.1,
     * 13 → 14.0, 14 → 15.0, 15 → 15.1, 16 → 16.0. 7.1 is kept at 3.0 to stay
     * safe: a missing emoji costs less than a blank box.
     */
    private val EMOJI_VERSION_BY_SDK: Map<Int, String> = mapOf(
        24 to "3.0",
        25 to "3.0",
        26 to "5.0",
        27 to "5.0",
        28 to "11.0",
        29 to "12.0",
        30 to "13.0",
        31 to "13.1",
        32 to "13.1",
        33 to "14.0",
        34 to "15.0",
        35 to "15.1",
        36 to "16.0"
    )

    private val GROUP_ICONS = mapOf(
        "Smileys & Emotion" to "😀",
        "People & Body" to "👋",
        "Animals & Nature" to "🐶",
        "Food & Drink" to "🍕",
        "Travel & Places" to "✈️",
        "Activities" to "⚽",
        "Objects" to "💡",
        "Symbols" to "❤️",
        "Flags" to "🏳️"
    )
}
