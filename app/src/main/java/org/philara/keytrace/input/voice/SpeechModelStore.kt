package org.philara.keytrace.input.voice

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.annotation.StringRes
import org.philara.keytrace.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.util.zip.ZipInputStream
import kotlin.coroutines.coroutineContext
import kotlin.math.max

sealed class SpeechModelState {
    data object Missing : SpeechModelState()
    data class Importing(val fraction: Float) : SpeechModelState()
    data object Ready : SpeechModelState()

    /** [messageRes] is translated by the UI; never `Throwable.message`. */
    data class Failed(@StringRes val messageRes: Int) : SpeechModelState()
}

/** An import failure that already knows which translated message to show. */
internal class ModelStoreException(
    @StringRes val messageRes: Int,
    cause: Throwable? = null
) : Exception(cause)

/**
 * Offline importer for a sherpa-onnx transducer model (NVIDIA Parakeet or
 * compatible). KeyTrace holds no INTERNET permission, so the weights are
 * never downloaded by the app: the user picks the four model files with the
 * system file picker and this store copies them into app storage under
 * canonical names. Any Parakeet variant imports the same way; the engine
 * only ever sees the four canonical files.
 */
class SpeechModelStore internal constructor(
    context: Context,
    private val usableSpace: (File) -> Long
) {
    constructor(context: Context) : this(
        context,
        { dir -> dir.usableSpace.takeIf { it > 0 } ?: Long.MAX_VALUE }
    )

    private val context = context.applicationContext

    private val mutex = Mutex()
    private val _state = MutableStateFlow(readState())
    val state: StateFlow<SpeechModelState> = _state.asStateFlow()

    @Volatile
    private var importJob: Job? = null

    fun modelDir(): File = File(File(context.filesDir, MODELS_DIR), MODEL_DIR_NAME)

    fun isReady(): Boolean = isValid(modelDir())

    fun refresh() {
        // Don't stomp a live progress bar: readState() sweeps stale staging.
        if (_state.value is SpeechModelState.Importing) return
        _state.value = readState()
    }

    /** Copies the four model files the user picked into app storage. */
    suspend fun importModel(uris: List<Uri>) {
        // A single .zip (another keyboard's model archive): extract the four
        // model files from it instead of asking for loose files.
        if (uris.size == 1 && displayName(uris[0]).lowercase().endsWith(".zip")) {
            importZip(uris[0])
            return
        }
        mutex.withLock {
            val staging = stagingDir()
            _state.value = SpeechModelState.Importing(0f)
            importJob = coroutineContext[Job]
            try {
                withContext(Dispatchers.IO) {
                    staging.deleteRecursively()
                    staging.mkdirs()
                    val byRole = mapRoles(uris)
                    val sizes = byRole.mapValues { querySize(it.value) }
                    val total = sizes.values.sum()
                    requireFreeSpace(staging, total)
                    var written = 0L
                    for ((name, uri) in byRole) {
                        coroutineContext.ensureActive()
                        val expected = sizes[name] ?: -1L
                        val target = File(staging, name)
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            target.outputStream().use { output ->
                                val buf = ByteArray(COPY_BUFFER)
                                var fileWritten = 0L
                                while (true) {
                                    coroutineContext.ensureActive()
                                    val n = input.read(buf)
                                    if (n <= 0) break
                                    output.write(buf, 0, n)
                                    fileWritten += n
                                    written += n
                                    val fraction = written.toFloat() / max(total, 1L).toFloat()
                                    _state.value = SpeechModelState.Importing(fraction.coerceIn(0f, 1f))
                                }
                                if (expected > 0 && fileWritten != expected) {
                                    throw ModelStoreException(R.string.model_import_incomplete)
                                }
                                if (fileWritten == 0L) {
                                    throw ModelStoreException(R.string.model_import_incomplete)
                                }
                            }
                        } ?: throw ModelStoreException(R.string.model_import_failed)
                    }
                    // Swap the finished staging directory into place in one step.
                    modelDir().deleteRecursively()
                    if (!staging.renameTo(modelDir())) {
                        throw ModelStoreException(R.string.model_import_failed)
                    }
                }
                _state.value = SpeechModelState.Ready
            } catch (e: CancellationException) {
                staging.deleteRecursively()
                _state.value = readState()
                throw e
            } catch (e: Exception) {
                staging.deleteRecursively()
                Log.e(TAG, "Model import failed", e)
                _state.value = SpeechModelState.Failed(
                    (e as? ModelStoreException)?.messageRes
                        ?: R.string.model_import_failed
                )
            } finally {
                importJob = null
            }
        }
    }

    /** Cancels an in-flight [importModel]; a no-op otherwise. */
    fun cancelImport() {
        importJob?.cancel()
    }

    suspend fun delete() {
        cancelImport()
        mutex.withLock {
            withContext(Dispatchers.IO) { modelDir().deleteRecursively() }
            _state.value = SpeechModelState.Missing
        }
    }

    /**
     * Imports a model archive the user picked: entries are matched by name
     * (encoder, decoder, joiner, tokens — or a renamed "vocab" file), so the
     * archive's internal folder layout does not matter. The four matched
     * entries are extracted into staging and swapped in like a direct import.
     */
    private suspend fun importZip(zipUri: Uri) {
        mutex.withLock {
            val staging = stagingDir()
            _state.value = SpeechModelState.Importing(0f)
            importJob = coroutineContext[Job]
            try {
                withContext(Dispatchers.IO) {
                    staging.deleteRecursively()
                    staging.mkdirs()
                    val found = HashSet<String>()
                    context.contentResolver.openInputStream(zipUri)?.use { raw ->
                        ZipInputStream(BufferedInputStream(raw)).use { zip ->
                            while (true) {
                                val entry = zip.nextEntry ?: break
                                if (entry.isDirectory) continue
                                val name = entry.name.substringAfterLast('/').lowercase()
                                val role = when {
                                    name.contains("encoder") -> ENCODER_FILE
                                    name.contains("decoder") -> DECODER_FILE
                                    name.contains("joiner") -> JOINER_FILE
                                    name.contains("tokens") ||
                                        name.contains("vocab") -> TOKENS_FILE
                                    else -> null
                                }
                                if (role != null && role !in found) {
                                    File(staging, role).outputStream().use { out ->
                                        zip.copyTo(out)
                                    }
                                    found.add(role)
                                    _state.value =
                                        SpeechModelState.Importing(found.size / 4f)
                                }
                            }
                        }
                    } ?: throw ModelStoreException(R.string.model_import_failed)
                    val missing = listOf(ENCODER_FILE, DECODER_FILE, JOINER_FILE, TOKENS_FILE)
                        .filter { it !in found }
                    if (missing.isNotEmpty()) {
                        throw ModelStoreException(R.string.model_import_missing)
                    }
                    modelDir().deleteRecursively()
                    if (!staging.renameTo(modelDir())) {
                        throw ModelStoreException(R.string.model_import_failed)
                    }
                }
                _state.value = SpeechModelState.Ready
            } catch (e: CancellationException) {
                staging.deleteRecursively()
                _state.value = readState()
                throw e
            } catch (e: Exception) {
                staging.deleteRecursively()
                Log.e(TAG, "Model archive import failed", e)
                _state.value = SpeechModelState.Failed(
                    (e as? ModelStoreException)?.messageRes
                        ?: R.string.model_import_failed
                )
            } finally {
                importJob = null
            }
        }
    }

    private fun stagingDir(): File = File(modelDir().parentFile, STAGING_DIR_NAME)

    private fun readState(): SpeechModelState {
        stagingDir().deleteRecursively()
        return if (isValid(modelDir())) SpeechModelState.Ready else SpeechModelState.Missing
    }

    /**
     * Maps each picked file to its role by name: "encoder*.onnx",
     * "decoder*.onnx", "joiner*.onnx", "tokens.txt". Any Parakeet variant
     * (int8, fp16, 0.6b, 110m, …) matches, and every role must be present.
     */
    private fun mapRoles(uris: List<Uri>): Map<String, Uri> {
        val byRole = HashMap<String, Uri>()
        for (uri in uris) {
            val name = displayName(uri).lowercase()
            val role = when {
                name.contains("encoder") -> ENCODER_FILE
                name.contains("decoder") -> DECODER_FILE
                name.contains("joiner") -> JOINER_FILE
                name.contains("tokens") -> TOKENS_FILE
                else -> null
            } ?: throw ModelStoreException(R.string.model_import_missing)
            if (byRole.putIfAbsent(role, uri) != null) {
                throw ModelStoreException(R.string.model_import_missing)
            }
        }
        val missing = listOf(ENCODER_FILE, DECODER_FILE, JOINER_FILE, TOKENS_FILE)
            .filter { it !in byRole }
        if (missing.isNotEmpty()) {
            throw ModelStoreException(R.string.model_import_missing)
        }
        return byRole
    }

    private fun displayName(uri: Uri): String {
        return try {
            context.contentResolver.query(
                uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            } ?: uri.lastPathSegment ?: ""
        } catch (_: Exception) {
            uri.lastPathSegment ?: ""
        }
    }

    private fun querySize(uri: Uri): Long {
        return try {
            context.contentResolver.query(
                uri, arrayOf(OpenableColumns.SIZE), null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else -1L
            } ?: -1L
        } catch (_: Exception) {
            -1L
        }
    }

    /**
     * Fails before a byte is copied when the model could not possibly fit.
     * A disk that cannot report its free space is treated as "unknown",
     * not "full".
     */
    private fun requireFreeSpace(dir: File, total: Long) {
        val needed = (if (total > 0) total else ASSUMED_MODEL_BYTES) + IMPORT_SPARE_BYTES
        if (usableSpace(dir) < needed) {
            throw ModelStoreException(R.string.model_no_space)
        }
    }

    companion object {
        private const val TAG = "SpeechModel"

        const val MODELS_DIR = "models"
        const val MODEL_DIR_NAME = "parakeet"
        private const val STAGING_DIR_NAME = "parakeet-staging"

        /** Canonical names the engine loads; whatever was picked maps onto these. */
        const val ENCODER_FILE = "encoder.onnx"
        const val DECODER_FILE = "decoder.onnx"
        const val JOINER_FILE = "joiner.onnx"
        const val TOKENS_FILE = "tokens.txt"

        /** Used for the free-space check when a picker reports no sizes. */
        private const val ASSUMED_MODEL_BYTES = 700L * 1024 * 1024
        private const val IMPORT_SPARE_BYTES = 50L * 1024 * 1024
        private const val COPY_BUFFER = 64 * 1024

        internal fun isValid(dir: File): Boolean =
            listOf(ENCODER_FILE, DECODER_FILE, JOINER_FILE, TOKENS_FILE)
                .all { file -> File(dir, file).length() > 0 }

        @Volatile
        private var INSTANCE: SpeechModelStore? = null

        fun getInstance(context: Context): SpeechModelStore {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: SpeechModelStore(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}
