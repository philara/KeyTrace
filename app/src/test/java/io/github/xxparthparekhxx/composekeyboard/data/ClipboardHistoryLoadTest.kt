package io.github.xxparthparekhxx.composekeyboard.data

import org.json.JSONArray
import org.json.JSONObject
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
 * The history loads on a background thread. A clip captured right after
 * construction must merge with the persisted history, never be saved over it
 * before the load has read it.
 */
@RunWith(RobolectricTestRunner::class)
class ClipboardHistoryLoadTest {

    @Before
    fun resetHistoryFile() {
        val context = RuntimeEnvironment.getApplication()
        File(context.filesDir, "clipboard_history.json").delete()
    }

    @Test
    fun clipAddedDuringLoad_keepsPersistedHistory() {
        val context = RuntimeEnvironment.getApplication()
        val file = File(context.filesDir, "clipboard_history.json")
        val persisted = JSONArray()
        for (i in 1..5) {
            persisted.put(
                JSONObject()
                    .put("id", "old$i")
                    .put("text", "old clip $i")
                    .put("timestamp", System.currentTimeMillis() - i * 1_000L)
                    .put("isPinned", false)
            )
        }
        file.writeText(persisted.toString())

        // Repeated because a lost race is timing-dependent.
        repeat(25) { round ->
            file.writeText(persisted.toString())
            val manager = ClipboardHistoryManager(context)
            manager.addClip("new clip $round")

            val history = awaitHistorySize(manager, expected = 6)
            assertEquals("new clip $round", history.first().text)
            assertEquals(
                (1..5).map { "old clip $it" }.toSet(),
                history.drop(1).map { it.text }.toSet()
            )
            // The in-memory list updates before the save lands. Wait for the
            // file too, or this round's write races the next round's reset.
            awaitFileContains(file, "new clip $round")
        }
    }

    @Test
    fun loadHistory_rewritesFileWithoutExpiredUnpinnedClips() {
        val context = RuntimeEnvironment.getApplication()
        val file = File(context.filesDir, "clipboard_history.json")
        val now = System.currentTimeMillis()
        val persisted = JSONArray()
            .put(
                JSONObject()
                    .put("id", "fresh1")
                    .put("text", "fresh clip")
                    .put("timestamp", now - 1_000L)
                    .put("isPinned", false)
            )
            .put(
                JSONObject()
                    .put("id", "expired1")
                    .put("text", "expired secret")
                    .put("timestamp", now - ClipboardHistoryManager.UNPINNED_TTL_MS - 60_000L)
                    .put("isPinned", false)
            )
        file.writeText(persisted.toString())

        val manager = ClipboardHistoryManager(context)
        val history = awaitHistory(manager) { it.size == 1 }
        assertEquals(listOf("fresh clip"), history.map { it.text })

        assertTrue(
            "expired clip must be removed from disk after load",
            awaitFileDoesNotContain(file, "expired secret")
        )
        assertTrue(file.readText().contains("fresh clip"))
    }

    @Test
    fun loadHistory_rewritesFileWhenOverflowIsTrimmed() {
        val context = RuntimeEnvironment.getApplication()
        val file = File(context.filesDir, "clipboard_history.json")
        val now = System.currentTimeMillis()
        val total = ClipboardHistoryManager.MAX_ITEMS + 5
        val persisted = JSONArray()
        for (i in 1..total) {
            persisted.put(
                JSONObject()
                    .put("id", "clip$i")
                    .put("text", "clip text $i")
                    .put("timestamp", now - (total - i) * 1_000L)
                    .put("isPinned", false)
            )
        }
        file.writeText(persisted.toString())

        val manager = ClipboardHistoryManager(context)
        val history = awaitHistory(manager) { it.size == ClipboardHistoryManager.MAX_ITEMS }
        assertEquals(ClipboardHistoryManager.MAX_ITEMS, history.size)

        assertTrue(
            "trimmed overflow clip must be removed from disk after load",
            awaitFileDoesNotContain(file, "\"clip1\"")
        )
        assertFalse(file.readText().contains("\"clip text 1\""))
    }

    private fun awaitFileContains(file: File, text: String) {
        val deadline = System.currentTimeMillis() + 5_000L
        while (!(file.exists() && file.readText().contains(text)) && System.currentTimeMillis() < deadline) {
            Thread.sleep(5)
        }
    }

    private fun awaitFileDoesNotContain(file: File, text: String, timeoutMs: Long = 1_500L): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (file.exists() && file.readText().contains(text) && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }
        return file.exists() && !file.readText().contains(text)
    }

    private fun awaitHistorySize(manager: ClipboardHistoryManager, expected: Int): List<ClipboardItem> =
        awaitHistory(manager) { history -> history.size >= expected }
}
