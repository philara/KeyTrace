package io.github.xxparthparekhxx.composekeyboard.input.voice

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import androidx.annotation.StringRes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import io.github.xxparthparekhxx.composekeyboard.R
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

sealed class WhisperModelState {
    data object Missing : WhisperModelState()
    data class Downloading(val fraction: Float) : WhisperModelState()
    data object Ready : WhisperModelState()

    /** [messageRes] is translated by the UI; never `Throwable.message`. */
    data class Failed(@StringRes val messageRes: Int) : WhisperModelState()
}

/**
 * A download failure that already knows which translated message to show.
 * Anything else is reported with [R.string.model_download_failed_generic]:
 * `Throwable.message` is untranslated and can carry cache paths, so it only
 * ever goes to logcat.
 */
internal class ModelStoreException(
    @StringRes val messageRes: Int,
    cause: Throwable? = null
) : Exception(cause)

/**
 * First-run downloader for ggml-tiny.en. The ~77 MB weights stay out of the
 * APK; once on disk they never leave the device.
 *
 * Integrity: the URL is pinned to an immutable Hugging Face commit (not the
 * mutable `main` branch), and every download is checked against the bundled
 * SHA-256 before it replaces any existing file. [isValid] stays a cheap size
 * check on the hot path, so the 77 MB hash is not recomputed on every
 * keyboard open.
 */
class WhisperModelStore internal constructor(
    context: Context,
    private val openConnection: (String) -> HttpURLConnection,
    private val usableSpace: (File) -> Long
) {
    constructor(context: Context) : this(
        context,
        { url -> URL(url).openConnection() as HttpURLConnection },
        { dir -> freeSpace(dir) }
    )

    private val context = context.applicationContext

    private val mutex = Mutex()
    private val _state = MutableStateFlow(readState())
    val state: StateFlow<WhisperModelState> = _state.asStateFlow()

    /** Set while a download is in flight so [cancelDownload] can break it. */
    @Volatile
    private var activeConnection: HttpURLConnection? = null

    @Volatile
    private var downloadJob: Job? = null

    fun modelFile(): File = File(File(context.filesDir, MODELS_DIR), FILE_NAME)

    fun isReady(): Boolean = isValid(modelFile())

    /** True when the active network is metered (cellular, hotspot, …). */
    fun isActiveNetworkMetered(): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.isActiveNetworkMetered == true
        } catch (_: Exception) {
            false
        }
    }

    fun refresh() {
        // Don't stomp a live progress bar: readState() sweeps stale temps.
        if (_state.value is WhisperModelState.Downloading) return
        _state.value = readState()
    }

    suspend fun download() {
        mutex.withLock {
            val target = modelFile()
            if (isValid(target)) {
                _state.value = WhisperModelState.Ready
                return
            }
            val tmp = tmpFile()
            _state.value = WhisperModelState.Downloading(0f)
            downloadJob = coroutineContext[Job]
            try {
                withContext(Dispatchers.IO) {
                    target.parentFile?.mkdirs()
                    if (tmp.exists()) tmp.delete()
                    requireFreeSpace(target)

                    val connection = openConnection(DOWNLOAD_URL).apply {
                        instanceFollowRedirects = true
                        connectTimeout = 20_000
                        readTimeout = 60_000
                        setRequestProperty("User-Agent", USER_AGENT)
                    }
                    activeConnection = connection
                    try {
                        connection.connect()
                        val code = connection.responseCode
                        if (code !in 200..299) {
                            throw ModelStoreException(
                                R.string.model_download_http,
                                IOException("HTTP $code from $DOWNLOAD_URL")
                            )
                        }
                        val total = connection.contentLengthLong
                            .takeIf { it > 0 } ?: EXPECTED_BYTES
                        connection.inputStream.use { input ->
                            tmp.outputStream().use { output ->
                                val buf = ByteArray(DEFAULT_BUFFER)
                                var written = 0L
                                while (true) {
                                    coroutineContext.ensureActive()
                                    val n = input.read(buf)
                                    if (n <= 0) break
                                    output.write(buf, 0, n)
                                    written += n
                                    val fraction = (written.toFloat() / total.toFloat())
                                        .coerceIn(0f, 1f)
                                    _state.value = WhisperModelState.Downloading(fraction)
                                }
                            }
                        }
                        coroutineContext.ensureActive()
                        if (tmp.length() != EXPECTED_BYTES) {
                            throw ModelStoreException(R.string.model_download_incomplete)
                        }
                        if (!verifySha256(tmp)) {
                            throw ModelStoreException(R.string.model_integrity_failed)
                        }
                        if (target.exists()) target.delete()
                        if (!tmp.renameTo(target)) {
                            tmp.copyTo(target, overwrite = true)
                            tmp.delete()
                        }
                    } finally {
                        activeConnection = null
                        try {
                            connection.disconnect()
                        } catch (_: Exception) {
                        }
                    }
                }
                _state.value = WhisperModelState.Ready
            } catch (e: Exception) {
                // Every failure path drops the partial file. A half-written
                // 77 MB tmp would otherwise sit in files/ with no UI able to
                // remove it.
                deleteQuietly(tmp)
                if (e is kotlinx.coroutines.CancellationException) {
                    _state.value = readState()
                    throw e
                }
                Log.e(TAG, "Failed to download Whisper Tiny", e)
                _state.value = WhisperModelState.Failed(
                    (e as? ModelStoreException)?.messageRes
                        ?: R.string.model_download_failed_generic
                )
            } finally {
                downloadJob = null
            }
        }
    }

    /** Cancels an in-flight [download]; a no-op when nothing is downloading. */
    fun cancelDownload() {
        downloadJob?.cancel()
        try {
            activeConnection?.disconnect()
        } catch (_: Exception) {
        }
    }

    suspend fun delete() {
        cancelDownload()
        mutex.withLock {
            withContext(Dispatchers.IO) {
                val file = modelFile()
                if (file.exists()) file.delete()
                // A cancelled or killed download leaves the tmp behind.
                tmpFile().delete()
            }
            _state.value = WhisperModelState.Missing
        }
    }

    private fun tmpFile(): File = File(modelFile().parentFile, "$FILE_NAME.tmp")

    private fun readState(): WhisperModelState {
        // A process killed mid-download leaves a .tmp behind that no screen can
        // remove, so it is swept whenever the store is created or refreshed
        // (V2). Safe against a live download: refresh() returns early while
        // Downloading, construction precedes any download, and the failure
        // path in download() has already dropped its own partial file.
        deleteQuietly(tmpFile())
        return if (isValid(modelFile())) WhisperModelState.Ready else WhisperModelState.Missing
    }

    /**
     * Fails before a byte is fetched when the download could not possibly fit.
     * A disk that cannot report its free space is treated as "unknown", not
     * "full".
     */
    private fun requireFreeSpace(target: File) {
        val dir = target.parentFile ?: return
        val needed = EXPECTED_BYTES + DOWNLOAD_SPARE_BYTES
        if (usableSpace(dir) < needed) {
            throw ModelStoreException(R.string.model_no_space)
        }
    }

    private fun deleteQuietly(file: File) {
        try {
            file.delete()
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val TAG = "WhisperModel"
        const val FILE_NAME = "ggml-tiny.en.bin"
        const val MODELS_DIR = "models"

        /**
         * Pinned to an immutable commit, not the mutable `main` branch: this
         * URL can never silently start serving different bytes. To update the
         * model, pin a new commit here *and* refresh [EXPECTED_SHA256] /
         * [EXPECTED_BYTES] to match.
         */
        const val PINNED_REVISION = "5359861c739e955e79d9a303bcbc70fb988958b1"
        const val DOWNLOAD_URL =
            "https://huggingface.co/ggerganov/whisper.cpp/resolve/$PINNED_REVISION/ggml-tiny.en.bin"

        /** `sha256sum ggml-tiny.en.bin` at the pinned revision. */
        const val EXPECTED_SHA256 = "921e4cf8686fdd993dcd081a5da5b6c365bfde1162e72b08d75ac75289920b1f"

        /** Exact byte size at the pinned revision (77,704,715 bytes, ~77 MB). */
        const val EXPECTED_BYTES = 77_704_715L

        /** Room the copy plus its bookkeeping needs beyond the weights themselves. */
        private const val DOWNLOAD_SPARE_BYTES = 10L * 1024 * 1024
        private const val DEFAULT_BUFFER = 64 * 1024
        private const val USER_AGENT = "ComposeKeyboard/1.2"

        /**
         * Cheap hot-path check: exact size only. Full SHA-256 runs once per
         * download inside [download], not on every keyboard open.
         */
        internal fun isValid(file: File): Boolean =
            file.exists() && file.length() == EXPECTED_BYTES

        /**
         * Free space, or [Long.MAX_VALUE] when the filesystem cannot report it
         * and blocking the download would be worse than trying. StorageManager's
         * allocatable-bytes API would be more accurate but is API 26+.
         */
        @SuppressLint("UsableSpace")
        private fun freeSpace(dir: File): Long =
            dir.usableSpace.takeIf { it > 0 } ?: Long.MAX_VALUE

        internal fun sha256Of(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(DEFAULT_BUFFER)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    digest.update(buf, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        private fun verifySha256(file: File): Boolean {
            return try {
                sha256Of(file).equals(EXPECTED_SHA256, ignoreCase = true)
            } catch (e: Exception) {
                Log.e(TAG, "Hash verification failed", e)
                false
            }
        }

        @Volatile
        private var INSTANCE: WhisperModelStore? = null

        fun getInstance(context: Context): WhisperModelStore {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: WhisperModelStore(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}
