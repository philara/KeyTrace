package io.github.xxparthparekhxx.composekeyboard.data

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class RecentEmojiManagerDeviceFilterTest {

    @Test
    @Config(sdk = [24])
    fun defaultRecents_api24_excludesUnsupportedEmojis() {
        val recents = RecentEmojiManager
            .getInstance(ApplicationProvider.getApplicationContext())
            .recentEmojis
            .value

        assertTrue(recents.isNotEmpty())
        for (unsupported in listOf("🥰", "🥺", "🥳", "🤩")) {
            assertFalse("API 24 defaults must not include $unsupported", unsupported in recents)
        }
        assertTrue("😂" in recents)
        assertTrue("🤣" in recents)
    }

    @Test
    @Config(sdk = [26])
    fun defaultRecents_api26_excludesEmoji11Only() {
        val recents = RecentEmojiManager
            .getInstance(ApplicationProvider.getApplicationContext())
            .recentEmojis
            .value

        for (unsupported in listOf("🥰", "🥺", "🥳")) {
            assertFalse("API 26 defaults must not include $unsupported", unsupported in recents)
        }
        assertTrue("🤩" in recents)
    }

    @Test
    @Config(sdk = [34])
    fun defaultRecents_api34_keepsAllDefaultsUnchanged() {
        val recents = RecentEmojiManager
            .getInstance(ApplicationProvider.getApplicationContext())
            .recentEmojis
            .value

        assertEquals(RecentEmojiManager.DEFAULT_RECENTS, recents)
    }
}
