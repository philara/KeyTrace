package io.github.xxparthparekhxx.composekeyboard.data

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.edit
import io.github.xxparthparekhxx.composekeyboard.service.ComposeInputMethodService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class ClipboardItem(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val timestamp: Long = System.currentTimeMillis(),
    val isPinned: Boolean = false
)

class ClipboardHistoryManager(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val historyFile = File(context.filesDir, "clipboard_history.json")

    private val _history = MutableStateFlow<List<ClipboardItem>>(emptyList())
    val history: StateFlow<List<ClipboardItem>> = _history.asStateFlow()

    private val _pinLimitReached = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val pinLimitReached: SharedFlow<Unit> = _pinLimitReached.asSharedFlow()

    private val clipboardManager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager

    // The system's setting names the IME as a flattened component; keeping the
    // component here lets every capture check it without wiring from callers.
    private val imeComponent = ComponentName(context, ComposeInputMethodService::class.java)

    /**
     * In-memory clipboard identities. The plaintext of a deleted clip must
     * never outlive its deletion, so deletions are remembered by identity
     * alone and a fresh process forgets them with the history they describe.
     * Only used on API < 26, where the system sets no clip timestamp (see
     * [recordClipLocked]): deleted clips can resurrect after a restart on
     * those older devices because we persist nothing that could bind a
     * deletion to a clipboard sighting.
     */
    private var lastSeenClipIdentity: String? = null
    private val forgottenClipIdentities = LinkedHashSet<String>()
    private val identityByItemId = HashMap<String, String>()

    /**
     * The timestamp of the last clip this keyboard saw, persisted so a deleted
     * clip stays deleted across a process restart. Only one number is kept: no
     * clip plaintext and no digest of it is ever persisted here.
     *
     * On API >= 26 the primary clip carries a wall-clock timestamp
     * ([ClipDescription.getTimestamp]). A clip whose timestamp equals this
     * mark is the same clip looking back at us — copied again but unchanged —
     * so it is skipped. Any other stamp is a genuine re-copy, even after the
     * wall clock moved backwards, because equality does not depend on the
     * clock's direction. The mark advances to every stamp we record.
     *
     * On API < 26 there is no clip timestamp, so this mark cannot protect
     * against resurrection after a restart; the in-memory identities above
     * apply within a process only.
     *
     * The mark survives a reboot: the system clipboard is empty after one, so
     * nothing stamped before it can come back, and a fresh clip carries a new
     * stamp. The boot-count guard is therefore unnecessary.
     */
    private val prefs by lazy { context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE) }

    internal var lastClipboardSeenAt: Long
        get() = prefs.getLong(KEY_LAST_CLIPBOARD_SEEN_AT, 0L)
        set(value) = prefs.edit {
            putLong(KEY_LAST_CLIPBOARD_SEEN_AT, value)
        }

    /**
     * Captures started and not yet finished, whether they end up recording the
     * clip or skipping it. Lets tests wait for every capture to settle —
     * including the one the clipboard listener starts on its own — instead of
     * sleeping for "nothing happened".
     */
    private val capturesInFlight = AtomicInteger(0)

    internal val hasCapturesInFlight: Boolean get() = capturesInFlight.get() > 0

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        captureCurrentClip()
    }

    /**
     * Serializes every read-modify-write of the history and every disk write,
     * so concurrent copies/pins/deletes can never lose updates and saves can
     * never interleave. [loadHistory] runs under it too, and takes it
     * synchronously in `init`, so no mutation can land before the persisted
     * state has been restored.
     */
    private val mutex = Mutex()

    init {
        // Locked here, on the constructing thread, rather than inside the
        // launched load. Otherwise a clip captured right after construction
        // could reach the lock first on another IO thread, save a one-item
        // history over the file, and the load would then read that back.
        // Mutex is fair, so every later mutation queues behind the load.
        check(mutex.tryLock()) { "fresh mutex must be free" }
        loadHistory()
        // Crash or power loss can leave orphaned temp files holding clipboard
        // plaintext; sweep them on startup. Also purge an aged corrupt file so
        // deleted clips cannot outlive deletion on disk (L-5).
        sweepStrayFiles()
        try {
            clipboardManager?.addPrimaryClipChangedListener(clipListener)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to register clipboard listener", e)
        }
    }

    /**
     * Deletes orphaned temp files older than a minute under filesDir/tmp/ — a
     * crash mid atomic-write can leave them holding clipboard plaintext — and
     * purges a quarantined corrupt history once it is older than 24 hours so
     * deleted clips cannot outlive deletion on disk. A recent corrupt file is
     * kept because it can help diagnose save failures.
     */
    private fun sweepStrayFiles() {
        scope.launch {
            try {
                val tmpDir = File(context.filesDir, "tmp")
                val tmpCutoff = System.currentTimeMillis() - 60_000L // one minute
                tmpDir.listFiles()?.forEach { file ->
                    if (file.isFile && file.lastModified() < tmpCutoff) {
                        file.delete()
                    }
                }
                val corrupt = File(context.filesDir, "clipboard_history.json.corrupt")
                val corruptCutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
                if (corrupt.exists() && corrupt.lastModified() < corruptCutoff) {
                    corrupt.delete()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to sweep stray clipboard temp files", e)
            }
        }
    }

    /**
     * Records the current primary clip, but only when it is new: an immutable
     * identity of the clip decides whether we have seen it before. Re-focusing
     * a field re-sees the same clip and never refreshes its timestamp or moves
     * it, and a clip the user deleted stays deleted while the clipboard
     * content is unchanged.
     */
    fun captureCurrentClip() {
        pruneExpired()
        // Copies made while another keyboard is active are not ours to log.
        // Kept on the calling thread: reading the selected IME is main-thread
        // sensitive under Robolectric, and it ran there before the coroutine
        // was introduced.
        if (!isSelectedInputMethod()) return
        capturesInFlight.incrementAndGet()
        scope.launch {
            try {
                // coerceToText is slow on large or formatted clips, so read the
                // clipboard off the listener's (main) thread.
                val read = readPrimaryClip() ?: return@launch
                mutex.withLock {
                    recordClipLocked(read)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to capture clipboard contents", e)
            } finally {
                capturesInFlight.decrementAndGet()
            }
        }
    }

    /** What the primary clip currently holds: its identity plus readable text. */
    private data class PrimaryClipRead(val identity: String, val text: String?, val clipTimestamp: Long)

    /**
     * The identity is the system-set clip timestamp when available (copying
     * again advances it, so a genuine re-copy counts as a change), otherwise a
     * digest of the text. Sensitive clips are tracked but their text is never
     * read; unreadable ones produce null and nothing is stored.
     */
    private fun readPrimaryClip(): PrimaryClipRead? {
        val cm = clipboardManager ?: return null
        val desc = cm.primaryClipDescription ?: return null
        // text/* rather than text/plain: browsers copy as text/html only,
        // and the text is coerced before it is ever stored.
        if (!cm.hasPrimaryClip() || !desc.hasMimeType("text/*")) return null
        val timestamp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) desc.timestamp else 0L
        val sensitive = isSensitiveClip(desc)
        if (sensitive) {
            // Never read or store sensitive text. The timestamp (when present)
            // still advances the seen-past mark so the clip isn't re-staged.
            return if (timestamp > 0L) PrimaryClipRead("ts:$timestamp", null, timestamp) else null
        }
        val text = readClipText(cm) ?: return null
        return PrimaryClipRead(
            identity = if (timestamp > 0L) "ts:$timestamp" else clipIdentity(text),
            text = text,
            clipTimestamp = timestamp
        )
    }

    private fun readClipText(cm: ClipboardManager): String? {
        val clip = cm.primaryClip ?: return null
        if (clip.itemCount <= 0) return null
        return clip.getItemAt(0)?.coerceToText(context)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** Content identity for clips that carry no system timestamp (API < 26). */
    private fun clipIdentity(text: String): String =
        "digest:" + MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /** True while this keyboard is the system's selected input method. */
    private fun isSelectedInputMethod(): Boolean {
        val selected = try {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read the selected input method", e)
            null
        } ?: return false
        // The setting is stored in one of the two flattened component forms.
        return selected == imeComponent.flattenToString() ||
            selected == imeComponent.flattenToShortString()
    }

    /** Caller must hold [mutex]. Applies one captured clip if it is new. */
    private fun recordClipLocked(read: PrimaryClipRead) {
        val timestamp = read.clipTimestamp
        var keepStoredAge = false
        if (timestamp > 0L) {
            // API >= 26: trust the system-set wall-clock timestamp. Only the
            // current primary clip can ever be re-seen, and every setPrimaryClip
            // stamps a new time, so a clip whose stamp equals the last-seen
            // mark is the same clip looking back at us — skip it. Any other
            // stamp is a genuine re-copy, even after the clock moved backwards.
            if (timestamp == lastClipboardSeenAt) return
            lastClipboardSeenAt = timestamp
        } else {
            // API < 26 (or a runtime that reports no timestamp): fall back to
            // digest identity. On the first sighting in a process, a clip
            // already in the history keeps its stored age; deletions are
            // remembered in memory only, so a deleted clip can resurrect after
            // a restart on these older devices.
            val firstSighting = lastSeenClipIdentity == null
            keepStoredAge = firstSighting
            val changed = read.identity != lastSeenClipIdentity
            lastSeenClipIdentity = read.identity
            if (!changed) return
            if (forgottenClipIdentities.contains(read.identity)) return
        }
        val text = read.text ?: return
        addClipLocked(text, read.identity, keepStoredAge = keepStoredAge)
    }

    /**
     * Caller must hold [mutex]. With [keepStoredAge], a clip already in the
     * history keeps its timestamp and place, so its one-hour expiry is not
     * restarted by merely seeing it again. Item timestamps use the wall clock
     * so they stay comparable with [dropExpired]'s `now`; on real devices the
     * clip's copy time and the wall clock are effectively the same moment.
     *
     * Clips recognized as one-time codes by [OtpCodes.isOtpClip] — bare
     * codes, and messages that carry a code next to a one-time-code phrase
     * or the word "code" — are never stored in history. The system clipboard still
     * holds them for pasting, and the empty-state text says so.
     */
    private fun addClipLocked(text: String, identity: String? = null, keepStoredAge: Boolean = false) {
        if (text.isBlank()) return
        if (OtpCodes.isOtpClip(text)) return
        // Clips have no size limit otherwise; a password manager payload could
        // be hundreds of KB rewritten on every change.
        val stored = text.take(MAX_CLIP_CHARS)
        val current = _history.value.toMutableList()
        // Check if already present
        val existingIndex = current.indexOfFirst { it.text == stored }
        if (keepStoredAge && existingIndex >= 0) {
            if (identity != null) identityByItemId[current[existingIndex].id] = identity
            return
        }
        val now = System.currentTimeMillis()
        val item =
            if (existingIndex >= 0) {
                val existing = current.removeAt(existingIndex)
                // Move to top and refresh timestamp.
                existing.copy(timestamp = now)
            } else {
                // Add new item
                ClipboardItem(text = stored, timestamp = now)
            }
        current.add(0, item)
        if (identity != null) {
            identityByItemId[item.id] = identity
        }
        _history.value = trim(current)
        saveHistoryLocked(_history.value)
    }

    fun addClip(text: String) {
        scope.launch {
            mutex.withLock {
                addClipLocked(text)
            }
        }
    }

    /**
     * Current plain-text clip, or null. Does not persist anything — used to
     * offer an OTP chip without writing the code into clipboard history.
     */
    fun peekPlainText(): String? {
        return try {
            val cm = clipboardManager ?: return null
            val desc = cm.primaryClipDescription ?: return null
            if (isSensitiveClip(desc)) return null
            if (!cm.hasPrimaryClip() || !desc.hasMimeType("text/*")) return null
            readClipText(cm)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read clipboard contents", e)
            null
        }
    }

    /**
     * Forgets unpinned clips older than [UNPINNED_TTL_MS]. Called whenever the
     * keyboard opens, so a copied password or address does not sit in history
     * (and on disk) indefinitely just because its app did not mark it sensitive.
     */
    fun pruneExpired() {
        scope.launch {
            mutex.withLock {
                val current = _history.value
                val kept = dropExpired(current, System.currentTimeMillis())
                if (kept.size != current.size) {
                    _history.value = kept
                    saveHistoryLocked(kept)
                }
            }
        }
    }

    fun togglePin(id: String) {
        scope.launch {
            mutex.withLock {
                val current = _history.value
                val target = current.firstOrNull { it.id == id } ?: return@withLock
                if (!target.isPinned && current.count { it.isPinned } >= MAX_PINNED) {
                    _pinLimitReached.tryEmit(Unit)
                    return@withLock
                }
                val updated = current.map {
                    if (it.id == id) it.copy(isPinned = !it.isPinned) else it
                }
                _history.value = trim(updated)
                saveHistoryLocked(_history.value)
            }
        }
    }

    fun deleteClip(id: String) {
        scope.launch {
            mutex.withLock {
                // So a later capture of the same clipboard content cannot
                // restore what the user just deleted — not even after the
                // keyboard process restarts. lastClipboardSeenAt holds this
                // clip's timestamp from when it was captured, so re-seeing the
                // same clip (same stamp) is skipped.
                forgetItemIdentity(id)
                val updated = _history.value.filter { it.id != id }
                _history.value = updated
                saveHistoryLocked(updated)
            }
        }
    }

    /** Forgets the clip identity bound to an item, so captures skip it again. */
    private fun forgetItemIdentity(id: String) {
        val identity = identityByItemId.remove(id) ?: return
        forgottenClipIdentities.add(identity)
        // Bound the set: identities only matter while their clip is on the
        // clipboard, so the oldest can go once the list overflows.
        if (forgottenClipIdentities.size > MAX_FORGOTTEN_IDENTITIES) {
            forgottenClipIdentities.remove(forgottenClipIdentities.first())
        }
    }

    fun clearAllUnpinned() {
        scope.launch {
            mutex.withLock {
                val toForget = _history.value.filter { !it.isPinned }
                toForget.forEach { forgetItemIdentity(it.id) }
                val updated = _history.value.filter { it.isPinned }
                _history.value = updated
                saveHistoryLocked(updated)
            }
        }
    }

    fun copyToSystemClipboard(text: String) {
        try {
            val clip = ClipData.newPlainText("text", text)
            clipboardManager?.setPrimaryClip(clip)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to copy to system clipboard", e)
        }
    }

    /**
     * Caps the list: at most [MAX_PINNED] pinned entries survive (oldest excess
     * pins are demoted rather than deleted), and the total never exceeds
     * [MAX_ITEMS], keeping the newest entries.
     */
    private fun trim(items: List<ClipboardItem>): List<ClipboardItem> =
        trimItems(dropExpired(items, System.currentTimeMillis()))

    /** Restores the history from disk. Caller must hold [mutex]; this releases it. */
    private fun loadHistory() {
        scope.launch {
            try {
                if (!historyFile.exists()) {
                    _history.value = emptyList()
                    return@launch
                }
                try {
                    val jsonArr = JSONArray(historyFile.readText())
                    val items = mutableListOf<ClipboardItem>()
                    var malformed = 0
                    for (i in 0 until jsonArr.length()) {
                        // One bad entry must not wipe the whole history — the
                        // rest still holds pinned clips the user asked to keep.
                        val item = try {
                            val obj = jsonArr.getJSONObject(i)
                            ClipboardItem(
                                id = obj.optString("id", UUID.randomUUID().toString())
                                    .ifEmpty { UUID.randomUUID().toString() },
                                text = obj.getString("text"),
                                timestamp = obj.optLong("timestamp", System.currentTimeMillis()),
                                isPinned = obj.optBoolean("isPinned", false)
                            )
                        } catch (e: Exception) {
                            malformed++
                            continue
                        }
                        items.add(item)
                    }
                    if (malformed > 0) {
                        Log.w(TAG, "Skipped $malformed malformed clipboard history entries")
                    }
                    val trimmed = trim(items).sortedByDescending { it.timestamp }
                    _history.value = trimmed
                    // Rewrite the file when load drops expired/overflow/malformed entries
                    // so deleted plaintext does not linger on disk until the next edit.
                    if (trimmed.size != items.size || malformed > 0 ||
                        trimmed.count { it.isPinned } != items.count { it.isPinned }
                    ) {
                        saveHistoryLocked(trimmed)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to read clipboard history; starting fresh", e)
                    quarantineCorruptHistory()
                    _history.value = emptyList()
                }
            } finally {
                mutex.unlock()
            }
        }
    }

    /**
     * Moves a wholly unreadable history file aside (overwriting an older
     * quarantined copy) before starting fresh, so the broken bytes stay
     * available for diagnosis instead of being overwritten in place.
     */
    private fun quarantineCorruptHistory() {
        try {
            val backup = File(historyFile.parentFile, historyFile.name + ".corrupt")
            backup.delete()
            historyFile.renameTo(backup)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to quarantine the corrupt clipboard history", e)
        }
    }

    /** Caller must hold [mutex]. Writes atomically via temp file + rename. */
    private fun saveHistoryLocked(items: List<ClipboardItem>) {
        try {
            // Drop identity bindings for items trimming removed from history.
            val ids = items.mapTo(HashSet(items.size)) { it.id }
            identityByItemId.keys.retainAll(ids)
            val jsonArr = JSONArray()
            items.forEach { item ->
                val obj = JSONObject().apply {
                    put("id", item.id)
                    put("text", item.text)
                    put("timestamp", item.timestamp)
                    put("isPinned", item.isPinned)
                }
                jsonArr.put(obj)
            }
            writeAtomically(historyFile, jsonArr.toString())
        } catch (e: Exception) {
            Log.e(TAG, "Failed to persist clipboard history", e)
        }
    }

    companion object {
        private const val TAG = "ClipboardHistory"

        /** SharedPreferences file holding [lastClipboardSeenAt]. */
        private const val PREFS_FILE = "clipboard_history"
        /** Key for the timestamp of the last clip this keyboard saw. */
        private const val KEY_LAST_CLIPBOARD_SEEN_AT = "lastClipboardSeenAt"

        const val MAX_ITEMS = 50
        const val MAX_PINNED = 20

        /**
         * Every change rewrites the whole JSON file and coerceToText
         * materializes the full clip; clips past roughly a page of text are
         * truncated rather than ballooning the history file.
         */
        const val MAX_CLIP_CHARS = 50_000

        /** Unpinned clips are kept for an hour, as in Gboard. Pins never expire. */
        const val UNPINNED_TTL_MS: Long = 60 * 60 * 1000L

        /** Delayed deletions to remember (in memory) before dropping the oldest. */
        private const val MAX_FORGOTTEN_IDENTITIES = 32

        /**
         * Drops unpinned items copied more than [UNPINNED_TTL_MS] before [now].
         * A timestamp in the future (clock moved back) counts as fresh rather
         * than making the item immortal or deleting it early.
         */
        internal fun dropExpired(items: List<ClipboardItem>, now: Long): List<ClipboardItem> =
            items.filter { it.isPinned || now - it.timestamp <= UNPINNED_TTL_MS || it.timestamp > now }

        /**
         * Pure trimming logic, split out of [trim] so it can be unit tested
         * without an Android Context.
         *
         * Two passes: the first counts surviving pins so their slots are
         * reserved before unpinned entries are admitted — otherwise newer
         * unpinned items could crowd the list past [MAX_ITEMS] and evict
         * pins that arrive later in the sort order.
         */
        internal fun trimItems(items: List<ClipboardItem>): List<ClipboardItem> {
            val sorted = items.sortedByDescending { it.timestamp }

            var reservedPins = 0
            for (item in sorted) {
                if (item.isPinned && reservedPins < MAX_PINNED) reservedPins++
            }

            val kept = ArrayList<ClipboardItem>(MAX_ITEMS)
            var pinned = 0
            for (item in sorted) {
                if (kept.size >= MAX_ITEMS) break
                if (item.isPinned && pinned < MAX_PINNED) {
                    pinned++
                    kept.add(item)
                } else if (kept.size < MAX_ITEMS - reservedPins + pinned) {
                    kept.add(if (item.isPinned) item.copy(isPinned = false) else item)
                }
            }
            return kept
        }

        /**
         * Crash-safe write: serialize to a unique sibling temp file first,
         * fsync, then swap it in with an atomic rename so a power loss can
         * never leave a truncated or half-written target behind.
         *
         * Two writers can start saving the same file at once when the keyboard
         * hides (the service flushes from both onFinishInputView and
         * onWindowHidden), so writes are serialized on a lock keyed by the
         * canonical path, and the temp name is unique per write — a shared
         * fixed temp name could never survive one writer's cleanup deleting
         * another writer's temp file mid-flight.
         */
        fun writeAtomically(target: File, text: String) {
            val lock = writeLocks.computeIfAbsent(target.canonicalPath) { Any() }
            synchronized(lock) {
                // Own subdirectory of the target's directory: the exclusion
                // rules cannot express "any *.tmp with a random middle name",
                // so every temp lives under one excluded directory.
                val tmpDir = File(target.parentFile, "tmp")
                tmpDir.mkdirs()
                val tmp = File.createTempFile(target.name, ".tmp", tmpDir)
                try {
                    FileOutputStream(tmp).use { out ->
                        out.write(text.toByteArray(Charsets.UTF_8))
                        out.fd.sync()
                    }
                    if (!tmp.renameTo(target)) {
                        // tmp/ sits in the target's own directory, so the swap
                        // is a same-filesystem rename; it fails only on exotic
                        // filesystems — fall back to a plain copy rather than
                        // losing the data.
                        target.writeText(text)
                        tmp.delete()
                    }
                } finally {
                    // Only our own temp file; another writer's is none of our business.
                    tmp.delete()
                }
            }
        }

        /** Per-target write locks for [writeAtomically], keyed by canonical path. */
        private val writeLocks = ConcurrentHashMap<String, Any>()

        fun isSensitiveClip(description: ClipDescription): Boolean {
            val extras = description.extras ?: return false
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false)
            } else {
                extras.getBoolean("android.content.extra.IS_SENSITIVE", false)
            }
        }

        @Volatile
        private var INSTANCE: ClipboardHistoryManager? = null

        fun getInstance(context: Context): ClipboardHistoryManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: ClipboardHistoryManager(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}
