package io.github.xxparthparekhxx.composekeyboard.data

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClipboardHistoryPinLimitTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private val historyFile get() = File(context.filesDir, "clipboard_history.json")

    @Before
    fun resetHistoryFile() {
        historyFile.delete()
    }

    @Test
    fun togglePin_refuses21stPin_preservesOriginalPinsAcrossPrune() {
        val now = System.currentTimeMillis()
        val expiredTimestamp = now - ClipboardHistoryManager.UNPINNED_TTL_MS - 60_000L
        val persisted = JSONArray()
        val originalPinIds = (1..ClipboardHistoryManager.MAX_PINNED).map { "pin$it" }

        for (i in 1..ClipboardHistoryManager.MAX_PINNED) {
            persisted.put(
                JSONObject()
                    .put("id", "pin$i")
                    .put("text", "pinned clip $i")
                    .put("timestamp", expiredTimestamp - i * 1_000L)
                    .put("isPinned", true)
            )
        }
        persisted.put(
            JSONObject()
                .put("id", "clip21")
                .put("text", "unpinned clip 21")
                .put("timestamp", now)
                .put("isPinned", false)
        )
        historyFile.writeText(persisted.toString())

        val manager = ClipboardHistoryManager(context)
        awaitHistory(manager) { it.size == ClipboardHistoryManager.MAX_PINNED + 1 }

        val refusalReceived = CompletableDeferred<Unit>()
        runBlocking {
            val collector = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                manager.pinLimitReached.collect {
                    refusalReceived.complete(Unit)
                }
            }
            manager.togglePin("clip21")
            withTimeout(2_000L) { refusalReceived.await() }
            collector.cancel()
        }
        manager.pruneExpired()
        Thread.sleep(250)

        val history = manager.history.value
        assertEquals(ClipboardHistoryManager.MAX_PINNED + 1, history.size)
        assertEquals(ClipboardHistoryManager.MAX_PINNED, history.count { it.isPinned })
        for (pinId in originalPinIds) {
            val item = history.firstOrNull { it.id == pinId }
            assertTrue("original pin $pinId should still be present", item != null)
            assertTrue("original pin $pinId should still be pinned", item?.isPinned == true)
        }
        val clip21 = history.first { it.id == "clip21" }
        assertFalse("21st clip must stay unpinned", clip21.isPinned)
    }
}
