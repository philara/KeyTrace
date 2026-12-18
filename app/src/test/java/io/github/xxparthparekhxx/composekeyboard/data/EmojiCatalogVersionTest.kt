package io.github.xxparthparekhxx.composekeyboard.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmojiCatalogVersionTest {

    @Test
    fun versionCompare_ordersMajorMinor() {
        assertEquals(0, EmojiCatalog.versionCompare("3.0", "3.0"))
        assertTrue(EmojiCatalog.versionCompare("13.0", "13.1") < 0)
        assertTrue(EmojiCatalog.versionCompare("13.1", "13.0") > 0)
        assertTrue(EmojiCatalog.versionCompare("14.0", "13.1") > 0)
        assertTrue(EmojiCatalog.versionCompare("16.0", "15.1") > 0)
        assertTrue(EmojiCatalog.versionCompare("1.0", "3.0") < 0)
    }

    @Test
    fun maxEmojiVersionForSdk_knownLevels() {
        assertEquals("3.0", EmojiCatalog.maxEmojiVersionForSdk(24))
        assertEquals("11.0", EmojiCatalog.maxEmojiVersionForSdk(28))
        assertEquals("13.0", EmojiCatalog.maxEmojiVersionForSdk(30))
        assertEquals("16.0", EmojiCatalog.maxEmojiVersionForSdk(36))
        // Unknown / future SDK falls back to the newest in the asset.
        assertEquals("16.0", EmojiCatalog.maxEmojiVersionForSdk(99))
    }

    @Test
    fun filterByDevice_dropsEntriesNewerThanDevice() {
        val entries = listOf(
            EmojiEntry("😀", "grinning face", "Smileys & Emotion", "1.0"),
            EmojiEntry("🤣", "rolling on the floor laughing", "Smileys & Emotion", "3.0"),
            EmojiEntry("🫠", "melting face", "Smileys & Emotion", "14.0")
        )
        val snapshot = EmojiCatalog.Snapshot(entries, EmojiCatalog.categoriesFrom(entries))

        // API 30 supports up to Emoji 13.0: melting face (14.0) is dropped.
        val api30 = EmojiCatalog.filterByDevice(snapshot, 30)
        assertEquals(listOf("😀", "🤣"), api30.entries.map { it.emoji })
        assertFalse(api30.entries.any { it.emoji == "🫠" })

        // API 34 supports up to Emoji 15.0: everything here survives.
        val api34 = EmojiCatalog.filterByDevice(snapshot, 34)
        assertEquals(listOf("😀", "🤣", "🫠"), api34.entries.map { it.emoji })
    }

    @Test
    fun loadedCatalog_isFilteredForTheDevice() {
        val entries = listOf(
            EmojiEntry("😀", "grinning face", "Smileys & Emotion", "1.0"),
            EmojiEntry("🫠", "melting face", "Smileys & Emotion", "14.0")
        )
        // What load() builds on an Android 11 device: no melting face.
        assertEquals(listOf("😀"), EmojiCatalog.buildSnapshot(entries, 30).entries.map { it.emoji })
    }

    @Test
    fun filterByDevice_rebuildsCategoriesFromSurvivors() {
        val entries = listOf(
            EmojiEntry("😀", "grinning face", "Smileys & Emotion", "1.0"),
            EmojiEntry("🐱", "cat face", "Animals & Nature", "1.0")
        )
        val snapshot = EmojiCatalog.Snapshot(entries, EmojiCatalog.categoriesFrom(entries))
        val filtered = EmojiCatalog.filterByDevice(snapshot, 24)
        assertEquals(listOf("Smileys & Emotion", "Animals & Nature"), filtered.categories.map { it.name })
    }

    @Test
    fun emptyVersion_keptByFilter() {
        // Entries with no version (fallback catalog) are never dropped.
        val entries = listOf(EmojiEntry("😀", "grinning face", "Smileys & Emotion", ""))
        val snapshot = EmojiCatalog.Snapshot(entries, EmojiCatalog.categoriesFrom(entries))
        assertEquals(1, EmojiCatalog.filterByDevice(snapshot, 24).entries.size)
    }
}
