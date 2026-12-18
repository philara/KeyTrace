package io.github.xxparthparekhxx.composekeyboard.data

/** Shared polling helper for the clipboard history tests. */

/**
 * Waits up to [timeoutMs] for the manager's history to satisfy [predicate] and
 * returns the last observed list. Loads and captures run on background
 * threads, so tests must never assert synchronously.
 */
internal fun awaitHistory(
    manager: ClipboardHistoryManager,
    timeoutMs: Long = 5_000L,
    predicate: (List<ClipboardItem>) -> Boolean
): List<ClipboardItem> {
    val deadline = System.currentTimeMillis() + timeoutMs
    var current = manager.history.value
    while (!predicate(current) && System.currentTimeMillis() < deadline) {
        Thread.sleep(5)
        current = manager.history.value
    }
    return current
}
