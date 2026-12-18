package io.github.xxparthparekhxx.composekeyboard.input.voice

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The native library behind a [GuardedModel] cannot be loaded or used.
 *
 * Loading a missing JNI library throws an [Error] ([LinkageError]), not an
 * [Exception]. Wrapping it here means ordinary callers can show "voice isn't
 * available on this device" instead of letting the error escape into whatever
 * coroutine happened to be running.
 */
internal class NativeLibraryException(cause: LinkageError) :
    Exception("Whisper native library unavailable", cause)

/**
 * A lazily loaded native resource whose every use, load and free is
 * serialized.
 *
 * Native inference cannot be interrupted: cancelling a coroutine only takes
 * effect once the blocking call returns. Holding the lock across [use] means
 * [release] waits for work in flight instead of freeing memory the native code
 * is still reading, and concurrent first uses load the resource exactly once.
 */
internal class GuardedModel<M : Any>(
    private val load: suspend () -> M,
    private val free: (M) -> Unit
) {
    private val mutex = Mutex()

    /** Guarded by [mutex]. */
    private var model: M? = null

    /** Runs [block] against the model, loading it first if needed. */
    suspend fun <R> use(block: suspend (M) -> R): R = mutex.withLock {
        val loaded = model ?: loadOnce()
        try {
            block(loaded)
        } catch (e: LinkageError) {
            throw NativeLibraryException(e)
        }
    }

    /** Frees the model once nothing is using it. A later [use] reloads it. */
    suspend fun release() {
        mutex.withLock {
            val loaded = model ?: return
            model = null
            free(loaded)
        }
    }

    /**
     * A failed load leaves [model] null, so the next [use] retries instead of
     * being wedged by one bad attempt.
     */
    private suspend fun loadOnce(): M = try {
        load().also { model = it }
    } catch (e: LinkageError) {
        throw NativeLibraryException(e)
    }
}
