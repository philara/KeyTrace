package io.github.xxparthparekhxx.composekeyboard.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ClipboardHistoryManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun trim_respectsMaxItems() {
        val items = (1..60).map { i ->
            ClipboardItem(id = "id$i", text = "text$i", timestamp = i.toLong())
        }

        val trimmed = ClipboardHistoryManager.trimItems(items)

        assertEquals(ClipboardHistoryManager.MAX_ITEMS, trimmed.size)
        // Newest items survive; oldest are dropped.
        assertEquals("text60", trimmed[0].text)
        assertEquals("text11", trimmed.last().text)
    }

    @Test
    fun trim_underLimit_keepsEverything() {
        val items = (1..10).map { i ->
            ClipboardItem(id = "id$i", text = "text$i", timestamp = i.toLong())
        }

        val trimmed = ClipboardHistoryManager.trimItems(items)

        assertEquals(10, trimmed.size)
    }

    @Test
    fun trim_respectsPinnedLimit() {
        val items = mutableListOf<ClipboardItem>()
        // 25 pinned items (MAX_PINNED = 20)
        for (i in 1..25) {
            items.add(
                ClipboardItem(
                    id = "pin$i", text = "pin$i",
                    timestamp = i.toLong(), isPinned = true
                )
            )
        }
        // 30 unpinned items, newer than the pins
        for (i in 1..30) {
            items.add(
                ClipboardItem(id = "unpin$i", text = "unpin$i", timestamp = (i + 100).toLong())
            )
        }

        val trimmed = ClipboardHistoryManager.trimItems(items)

        assertTrue(trimmed.count { it.isPinned } <= ClipboardHistoryManager.MAX_PINNED)
        assertTrue(trimmed.size <= ClipboardHistoryManager.MAX_ITEMS)
    }

    @Test
    fun trim_demotesOldestExcessPins() {
        val items = (1..25).map { i ->
            ClipboardItem(
                id = "pin$i", text = "pin$i",
                timestamp = i.toLong(), isPinned = true
            )
        }

        val trimmed = ClipboardHistoryManager.trimItems(items)

        // The 5 oldest pins are demoted but not deleted.
        val demoted = trimmed.filter { it.id in (1..5).map { n -> "pin$n" } }
        assertEquals(5, demoted.size)
        assertTrue(demoted.all { !it.isPinned })
        // The newest 20 stay pinned.
        assertEquals(20, trimmed.count { it.isPinned })
    }

    @Test
    fun trim_pinnedItemsAreNeverDropped() {
        val items = mutableListOf<ClipboardItem>()
        for (i in 1..20) {
            items.add(
                ClipboardItem(
                    id = "pin$i", text = "pin$i",
                    timestamp = i.toLong(), isPinned = true
                )
            )
        }
        // 40 newer unpinned items would push the pins out if they weren't protected
        for (i in 1..40) {
            items.add(
                ClipboardItem(id = "unpin$i", text = "unpin$i", timestamp = (i + 100).toLong())
            )
        }

        val trimmed = ClipboardHistoryManager.trimItems(items)

        assertEquals(ClipboardHistoryManager.MAX_ITEMS, trimmed.size)
        assertEquals(20, trimmed.count { it.isPinned })
    }

    @Test
    fun trim_emptyList_returnsEmpty() {
        val trimmed = ClipboardHistoryManager.trimItems(emptyList())

        assertTrue(trimmed.isEmpty())
    }

    @Test
    fun writeAtomically_writesContentAndLeavesNoTmp() {
        val tempDir = tempFolder.newFolder("clipboard_test")
        val target = java.io.File(tempDir, "history.json")
        ClipboardHistoryManager.writeAtomically(target, "{\"test\": 1}")
        assertTrue(target.exists())
        assertEquals("{\"test\": 1}", target.readText())
        val tmp = java.io.File(tempDir, "history.json.tmp")
        assertFalse(tmp.exists())
    }

    @Test
    fun dropExpired_forgetsOldUnpinnedClipsOnly() {
        val now = 10 * ClipboardHistoryManager.UNPINNED_TTL_MS
        val hourAgo = now - ClipboardHistoryManager.UNPINNED_TTL_MS
        val items = listOf(
            ClipboardItem(id = "fresh", text = "fresh", timestamp = now - 1),
            ClipboardItem(id = "edge", text = "edge", timestamp = hourAgo),
            ClipboardItem(id = "stale", text = "stale", timestamp = hourAgo - 1),
            ClipboardItem(id = "pinned", text = "pinned", timestamp = 0, isPinned = true),
            ClipboardItem(id = "future", text = "future", timestamp = now + 5_000)
        )
        val kept = ClipboardHistoryManager.dropExpired(items, now).map { it.id }
        org.junit.Assert.assertEquals(listOf("fresh", "edge", "pinned", "future"), kept)
    }

    /**
     * Keyboard hides trigger saves from several places at once; two writers
     * hitting the same target must leave one complete value behind, and never
     * leave a temp file (or delete another writer's temp file) behind.
     */
    @Test
    fun writeAtomically_survivesConcurrentWriters_toTheSameTarget() {
        val tempDir = tempFolder.newFolder("clipboard_conc")
        val target = java.io.File(tempDir, "history.json")
        val payloads = ('A'..'H').map { char -> char.toString().repeat(50_000) }
        val start = java.util.concurrent.CountDownLatch(1)
        val threads = payloads.map { payload ->
            Thread {
                start.await()
                repeat(25) { ClipboardHistoryManager.writeAtomically(target, payload) }
            }.apply { start() }
        }
        start.countDown()
        threads.forEach { it.join() }

        val content = target.readText()
        assertTrue(
            "target must hold one complete written value, actual length ${content.length}",
            payloads.contains(content)
        )
        val leftovers = tempDir.walkTopDown()
            .filter { file -> file.isFile && file.name.endsWith(".tmp") }
            .toList()
        assertTrue("no temp files may remain: $leftovers", leftovers.isEmpty())
    }
}
