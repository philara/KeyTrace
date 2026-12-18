package io.github.xxparthparekhxx.composekeyboard.data

import org.junit.Assert.assertTrue
import org.junit.Test

class EmojiCatalogSpanishTest {

    @Test
    fun spanishKeywordSearch_returnsMappedEmojis() {
        val snapshot = EmojiCatalog.Snapshot(
            entries = listOf(
                EmojiEntry("❤️", "heavy black heart", "Symbols", "1.0"),
                EmojiEntry("🐱", "cat face", "Smileys & Emotion", "1.0"),
                EmojiEntry("😀", "grinning face", "Smileys & Emotion", "1.0")
            ),
            categories = emptyList()
        )
        val keywords = mapOf(
            "corazón" to listOf("❤️"),
            "amor" to listOf("❤️", "😍"),
            "gato" to listOf("🐱"),
            "perro" to listOf("🐶")
        )

        assertTrue(EmojiCatalog.search(snapshot, "corazón", keywords, 120).contains("❤️"))
        assertTrue(EmojiCatalog.search(snapshot, "gato", keywords, 120).contains("🐱"))
        // English still works alongside Spanish.
        assertTrue(EmojiCatalog.search(snapshot, "heart", keywords, 120).contains("❤️"))
    }

    @Test
    fun spanishKeywordPrefixMatch() {
        val snapshot = EmojiCatalog.Snapshot(
            entries = listOf(EmojiEntry("🐶", "dog face", "Smileys & Emotion", "1.0")),
            categories = emptyList()
        )
        val keywords = mapOf("perro" to listOf("🐶"), "perrito" to listOf("🐶"))
        // "perr" is a prefix of both "perro" and "perrito".
        assertTrue(EmojiCatalog.search(snapshot, "perr", keywords, 120).contains("🐶"))
    }

    @Test
    fun spanishAsset_containsRequiredKeywords() {
        val asset = java.io.File("src/main/assets/emoji_keywords_es.txt")
        assertTrue("Spanish keyword asset should be shipped", asset.exists())
        val lines = asset.readLines().filter { it.isNotEmpty() && !it.startsWith("#") }
        val keywords = lines.map { it.split("\t", limit = 2)[0] }.toSet()
        // The lead requires corazón → ❤️ and gato → 🐱 to be searchable.
        assertTrue("corazón keyword missing", keywords.contains("corazón"))
        assertTrue("gato keyword missing", keywords.contains("gato"))
        // At least the 150 most-used emoji coverage requested by the lead.
        assertTrue("expected at least 150 Spanish keywords, got ${keywords.size}", keywords.size >= 150)
        // Every keyword maps to an emoji that exists in the shipped catalog.
        val catalog = EmojiCatalog.parse(java.io.File("src/main/assets/emoji-test.txt").readText())
        val emojiSet = catalog.map { it.emoji }.toSet()
        val mappedEmojis = lines.map { it.split("\t", limit = 2)[1] }.toSet()
        assertTrue("every mapped emoji must exist in emoji-test.txt", mappedEmojis.all { it in emojiSet })
    }

    @Test
    fun spanishKeywordSearch_ignoresAccents() {
        val snapshot = EmojiCatalog.Snapshot(
            entries = listOf(EmojiEntry("❤️", "heavy black heart", "Symbols", "1.0")),
            categories = emptyList()
        )
        val keywords = mapOf("corazón" to listOf("❤️"))
        // Typing without the accent must find the same emoji.
        assertTrue(EmojiCatalog.search(snapshot, "corazon", keywords, 120).contains("❤️"))
        assertTrue(EmojiCatalog.search(snapshot, "corazón", keywords, 120).contains("❤️"))
    }

    @Test
    fun spanishGuayChipFindsAnEmoji() {
        val snapshot = EmojiCatalog.Snapshot(
            entries = listOf(EmojiEntry("😎", "smiling face with sunglasses", "Smileys & Emotion", "1.0")),
            categories = emptyList()
        )
        val keywords = mapOf("guay" to listOf("😎"))
        assertTrue(EmojiCatalog.search(snapshot, "guay", keywords, 120).contains("😎"))
    }
}
