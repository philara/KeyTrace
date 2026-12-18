package io.github.xxparthparekhxx.composekeyboard.data

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import io.github.xxparthparekhxx.composekeyboard.service.ComposeInputMethodService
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

/**
 * Captures must react to the clipboard content changing, not to the keyboard
 * simply regaining focus: re-seeing the same clip never refreshes its
 * timestamp, a deleted clip stays deleted while its content is still current,
 * and nothing is recorded while this keyboard is not the selected IME.
 *
 * Captures run on a background thread, so tests await the capture coroutine
 * through [captureAndAwait] instead of sleeping for "nothing happened".
 * The persisted [lastClipboardSeenAt][ClipboardHistoryManager.lastClipboardSeenAt]
 * mark is shared across manager instances, so every test that captures starts
 * from a fresh mark via [freshManager].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35]) // SDK 36+ needs Java 21; 35 is the newest this suite runs (see ComposeInputMethodServiceTest).
class ClipboardHistoryCaptureTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private val clipboard: ClipboardManager =
        context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    private val historyFile get() = File(context.filesDir, "clipboard_history.json")
    private val corruptFile get() = File(context.filesDir, "clipboard_history.json.corrupt")

    @Before
    fun resetState() {
        historyFile.delete()
        corruptFile.delete()
        selectOurIme()
    }

    /** A manager whose persisted seen-past mark is reset, as a fresh process. */
    private fun freshManager(): ClipboardHistoryManager {
        val manager = ClipboardHistoryManager(context)
        manager.lastClipboardSeenAt = 0L
        return manager
    }

    /**
     * Runs a capture and waits until no capture is in flight. Setting the clip
     * also starts one through the manager's clipboard listener; waiting on a
     * callback any capture could fire let that one release the wait before
     * this capture had recorded anything.
     */
    private fun captureAndAwait(manager: ClipboardHistoryManager) {
        manager.captureCurrentClip()
        val deadline = System.currentTimeMillis() + 5_000L
        while (manager.hasCapturesInFlight && System.currentTimeMillis() < deadline) {
            Thread.sleep(2)
        }
        assertFalse("capture coroutine did not complete", manager.hasCapturesInFlight)
    }

    @Test
    fun capture_skipsRecordingWhenAnotherKeyboardIsSelected() {
        putDefaultIme("com.example.otherkeyboard/.OtherImeService")
        setPrimaryText("hello")
        val manager = freshManager()
        captureAndAwait(manager)
        // With the IME gate nothing is recorded. Without it, "hello" would be
        // recorded and this assertion would fail — so the test really
        // exercises the gate instead of returning at once (L-9).
        assertTrue(manager.history.value.isEmpty())

        // Once this keyboard is selected again, the same clip is recorded.
        selectOurIme()
        captureAndAwait(manager)
        assertEquals("hello", manager.history.value.first().text)
    }

    @Test
    fun capture_recordsWhenThisKeyboardIsSelected() {
        setPrimaryText("hello")
        val manager = freshManager()
        captureAndAwait(manager)
        assertEquals("hello", manager.history.value.first().text)
    }

    @Test
    fun capture_reSeeingTheSameClip_neitherRefreshesTimestampNorMoves() {
        setPrimaryText("first")
        val manager = freshManager()
        captureAndAwait(manager)
        val captured = manager.history.value.first()

        // Re-focusing a field re-sees the same clip: its timestamp and place
        // are untouched (no new copy happened).
        captureAndAwait(manager)
        assertEquals(listOf(captured), manager.history.value)
    }

    @Test
    fun capture_deletedClip_staysGoneUntilTheClipboardChanges() {
        setPrimaryText("alpha")
        val manager = freshManager()
        captureAndAwait(manager)
        val captured = awaitHistory(manager) { history -> history.size == 1 }.first()
        manager.deleteClip(captured.id)
        awaitHistory(manager) { history -> history.isEmpty() }

        // A field regains focus while the very same clip is still current:
        // the deletion outlasts the clipboard content.
        captureAndAwait(manager)
        assertFalse(manager.history.value.any { it.text == "alpha" })

        // The clipboard content changes: the new clip is recorded, alpha stays gone.
        setPrimaryText("beta")
        captureAndAwait(manager)
        assertEquals("beta", manager.history.value.first().text)
        assertFalse(manager.history.value.any { it.text == "alpha" })
    }

    /**
     * API < 26 has no clip timestamps, so identity is the text digest: a clip
     * re-copied verbatim carries the same identity, and a deleted clip stays
     * gone even though the very same content is back on the clipboard.
     * Deletions are remembered in memory only, so on these older devices a
     * deleted clip can resurrect after a process restart.
     */
    @Test
    @Config(sdk = [24])
    fun capture_deletedClip_onDigestIdentities_staysGoneEvenWhenReSeen() {
        setPrimaryText("alpha")
        val manager = freshManager()
        captureAndAwait(manager)
        val captured = awaitHistory(manager) { history -> history.size == 1 }.first()
        manager.deleteClip(captured.id)
        awaitHistory(manager) { history -> history.isEmpty() }

        // The same text is copied again; the digest identity is unchanged.
        setPrimaryText("alpha")
        captureAndAwait(manager)
        assertTrue(manager.history.value.isEmpty())

        setPrimaryText("beta")
        captureAndAwait(manager)
        assertEquals("beta", manager.history.value.first().text)
    }

    @Test
    fun capture_clearedClips_stayGoneUntilTheClipboardChanges() {
        setPrimaryText("alpha")
        val manager = freshManager()
        captureAndAwait(manager)
        awaitHistory(manager) { history -> history.size == 1 }

        manager.clearAllUnpinned()
        awaitHistory(manager) { history -> history.isEmpty() }

        // The cleared clip is still on the clipboard and must not come back.
        captureAndAwait(manager)
        assertTrue(manager.history.value.isEmpty())
    }

    @Test
    fun capture_truncatesVeryLongClips() {
        val text = "x".repeat(ClipboardHistoryManager.MAX_CLIP_CHARS + 10)
        val manager = freshManager()
        manager.addClip(text)

        val history = awaitHistory(manager) { history -> history.size == 1 }
        assertEquals(ClipboardHistoryManager.MAX_CLIP_CHARS, history.first().text.length)
    }

    @Test
    fun loadHistory_skipsAMalformedEntry_keepsTheRest() {
        val now = System.currentTimeMillis()
        historyFile.writeText(
            """[
                {"id":"good1","text":"first","timestamp":$now,"isPinned":false},
                "not an object",
                {"id":"bad","timestamp":$now},
                {"id":"good2","text":"second","timestamp":$now,"isPinned":false}
            ]"""
        )
        val manager = ClipboardHistoryManager(context)

        val history = awaitHistory(manager) { history -> history.size == 2 }
        assertEquals(setOf("first", "second"), history.map { it.text }.toSet())
        // Only a wholly unreadable file is quarantined, not one with bad entries.
        assertFalse(historyFile.parentFile?.list()?.any { it.endsWith(".corrupt") } ?: false)
    }

    @Test
    fun loadHistory_renamesAnUnreadableFile_andStartsFresh() {
        val original = "definitely not json"
        historyFile.writeText(original)
        val manager = ClipboardHistoryManager(context)

        assertTrue(awaitCorruptFile())
        assertTrue(manager.history.value.isEmpty())
        assertFalse(historyFile.exists())
        assertEquals(original, corruptFile.readText())
    }

    /**
     * M-4: a clip the user deleted must not come back after the keyboard
     * process restarts, nor when deleted before the process's first capture.
     */
    @Test
    fun capture_afterProcessRestart_deletedClip_staysGone() {
        setPrimaryText("alpha")
        val manager1 = freshManager()
        captureAndAwait(manager1)
        val id = awaitHistory(manager1) { history -> history.size == 1 }.first().id

        // The user deletes the clip while it remains on the clipboard.
        manager1.deleteClip(id)
        awaitHistory(manager1) { history -> history.isEmpty() }
        // The in-memory history empties before the save reaches the file, and
        // the new process below reads the file: wait for the write as well, or
        // it can load the clip back from the old file.
        assertTrue("deletion never reached the history file", awaitFileWithout("alpha"))

        // Simulate a new process: a fresh manager reads the persisted
        // lastClipboardSeenAt, which was advanced to this clip's timestamp
        // when it was captured, so re-seeing the same clip is skipped.
        val manager2 = ClipboardHistoryManager(context)
        captureAndAwait(manager2)
        assertTrue(manager2.history.value.isEmpty())
    }

    @Test
    fun capture_afterProcessRestart_keepsAStoredClipsAge() {
        // A clip copied 50 minutes ago is still on the clipboard when the
        // keyboard process restarts. Its first sighting in the new process
        // must not restart its one-hour expiry.
        setPrimaryText("still on the clipboard")
        val manager1 = freshManager()
        captureAndAwait(manager1)
        val stored = awaitHistory(manager1) { history -> history.size == 1 }.single()
        // The persisted mark now holds this clip's own stamp.
        val mark = manager1.lastClipboardSeenAt

        // New process: a fresh manager reads the same persisted mark. The clip
        // is still on the clipboard with the same stamp, so equality skips it
        // and its stored age is untouched — no wall-clock mark compared with a
        // Robolectric uptime stamp.
        val manager2 = ClipboardHistoryManager(context)
        captureAndAwait(manager2)

        assertEquals(stored.timestamp, manager2.history.value.single().timestamp)
    }

    @Test
    fun capture_afterProcessRestart_newCopy_recorded() {
        // A genuine new copy after a restart (its timestamp is newer than the
        // persisted seen-past mark) is recorded as usual.
        val manager = freshManager()
        manager.lastClipboardSeenAt = 50L
        awaitHistory(manager) { history -> history.isEmpty() }

        setPrimaryText("beta")
        captureAndAwait(manager)
        assertEquals("beta", manager.history.value.first().text)
    }

    @Test
    fun capture_afterClockMovedBackwards_stillRecordsNewCopies() {
        // The wall clock ran ahead, so the persisted mark sits in the future,
        // and was then corrected backwards. A new copy's stamp is below the
        // old mark; with equality it is still recorded (the old <= check would
        // skip it until real time caught up to the mark).
        setPrimaryText("before the clock changed")
        val manager = freshManager()
        captureAndAwait(manager)
        manager.lastClipboardSeenAt = System.currentTimeMillis() + 60 * 60 * 1000L

        setPrimaryText("after the clock changed")
        captureAndAwait(manager)

        assertEquals("after the clock changed", manager.history.value.first().text)
    }

    @Test
    fun addClip_excludesSmsOtpMessagesAndBareCodes_keepsOrdinaryNumbersInText() {
        val manager = freshManager()
        manager.addClip("Your verification code is 123456")
        manager.addClip("123456")
        manager.addClip("Meet at 10, room 1234")

        val history = awaitHistory(manager) { history ->
            history.any { it.text == "Meet at 10, room 1234" }
        }
        assertEquals(listOf("Meet at 10, room 1234"), history.map { it.text })
    }

    @Test
    fun addClip_keepsOrdinaryClipsThatMentionCode() {
        val manager = freshManager()
        manager.addClip("Zip code 94110")
        manager.addClip("Error code 4031 on checkout")
        manager.addClip("Your verification code is 482913")

        val history = awaitHistory(manager) { history -> history.size == 2 }
        // Each addClip is its own coroutine, so the order is not guaranteed.
        assertEquals(
            setOf("Zip code 94110", "Error code 4031 on checkout"),
            history.map { it.text }.toSet()
        )
    }

    @Test
    fun capture_excludesSmsOtpMessages_keepsOrdinaryNumbersInText() {
        val manager = freshManager()
        setPrimaryText("Your verification code is 123456")
        captureAndAwait(manager)
        assertTrue(manager.history.value.isEmpty())

        setPrimaryText("Meet at 10, room 1234")
        captureAndAwait(manager)
        assertEquals(listOf("Meet at 10, room 1234"), manager.history.value.map { it.text })
    }

    private fun setPrimaryText(text: String) {
        clipboard.setPrimaryClip(ClipData.newPlainText("text", text))
        // The Robolectric clock (clip timestamps are uptime-based) does not
        // advance by itself; without a sleep consecutive clips can carry the
        // same timestamp and look identical to the identity check.
        SystemClock.sleep(15)
    }

    /**
     * Points the system's selected-IME setting at another keyboard (or ours).
     * Ours is derived the same way the manager derives it, because the
     * Robolectric application's package name is not the app's.
     */
    private fun putDefaultIme(component: String) {
        Settings.Secure.putString(
            context.contentResolver,
            Settings.Secure.DEFAULT_INPUT_METHOD,
            component
        )
    }

    private fun selectOurIme() =
        putDefaultIme(
            ComponentName(context, ComposeInputMethodService::class.java).flattenToShortString()
        )

    private fun awaitFileWithout(text: String): Boolean {
        val deadline = System.currentTimeMillis() + 5_000
        fun saved() = historyFile.exists() && !historyFile.readText().contains(text)
        while (!saved() && System.currentTimeMillis() < deadline) {
            Thread.sleep(5)
        }
        return saved()
    }

    private fun awaitCorruptFile(): Boolean {
        val deadline = System.currentTimeMillis() + 5_000
        while (!corruptFile.exists() && System.currentTimeMillis() < deadline) {
            Thread.sleep(5)
        }
        return corruptFile.exists()
    }
}
