package io.github.xxparthparekhxx.composekeyboard.input.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import io.github.xxparthparekhxx.composekeyboard.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

sealed class VoiceUiState {
    data object UnsupportedDevice : VoiceUiState()
    data object NeedPermission : VoiceUiState()
    data object NeedModel : VoiceUiState()
    data class Downloading(val fraction: Float) : VoiceUiState()
    data object Idle : VoiceUiState()
    data class Recording(val elapsedMs: Long) : VoiceUiState()
    data object Transcribing : VoiceUiState()

    /** [messageRes] is translated by the UI; never `Throwable.message`. */
    data class Failed(@StringRes val messageRes: Int) : VoiceUiState()
}

/**
 * How long the loaded model may sit unused before its ~77 MB are handed back.
 * Two minutes covers a pause mid-sentence; after that the weights reload in
 * about a second.
 */
internal const val MODEL_IDLE_RELEASE_MS: Long = 2 * 60 * 1000L

/**
 * The controller's threading, in one place so JVM tests can drive every state
 * change from the test thread instead of a looper.
 */
internal class VoiceThreads(
    val main: CoroutineDispatcher = Dispatchers.Main.immediate,
    val io: CoroutineDispatcher = Dispatchers.IO,
    val inference: CoroutineDispatcher = Dispatchers.Default
)

/** Everything the controller takes from the platform; faked in JVM tests. */
internal class VoiceDeps(
    val store: WhisperModelStore,
    val engine: VoiceEngine,
    val newRecorder: () -> RecorderSession,
    val audioFocus: AudioFocus,
    val threads: VoiceThreads = VoiceThreads(),
    val idleReleaseMs: Long = MODEL_IDLE_RELEASE_MS,
    val isSupported: () -> Boolean = { WhisperAbi.isSupported() }
) {
    companion object {
        fun forContext(context: Context): VoiceDeps {
            val store = WhisperModelStore.getInstance(context)
            return VoiceDeps(
                store = store,
                engine = WhisperCppEngine(context, store.modelFile().absolutePath),
                newRecorder = { VoiceRecorder(context.cacheDir) },
                audioFocus = VoiceAudioFocus(context)
            )
        }
    }
}

class VoiceInputController internal constructor(
    private val appContext: Context,
    private val deps: VoiceDeps
) {

    constructor(context: Context) : this(
        context.applicationContext,
        VoiceDeps.forContext(context.applicationContext)
    )

    private val scope = CoroutineScope(SupervisorJob() + deps.threads.main)

    private val _state = MutableStateFlow<VoiceUiState>(VoiceUiState.Idle)
    val state: StateFlow<VoiceUiState> = _state.asStateFlow()

    private var recorder: RecorderSession? = null
    private var recordJob: Job? = null
    private var tickJob: Job? = null
    private var transcribeJob: Job? = null
    private var idleReleaseJob: Job? = null

    /**
     * Cached result of the native-library probe: null until the first probe runs
     * on Dispatchers.IO (triggered by refresh() or startRecording()), then true or
     * false forever after. cancelRecording() and trimMemory() never probe.
     * Until the probe runs the controller is neutral: Idle, not yet claiming the
     * device supports voice.
     */
    private var supported: Boolean? = null
    private var probeJob: Job? = null

    /** Commit lambda waiting for a pending probe to finish before recording starts. */
    private var pendingOnText: ((String) -> Unit)? = null

    /**
     * Set once the user (or the 30 s cap) asked the recorder to stop. A
     * [RecorderSession.start] that returns without this means the microphone
     * stopped delivering audio, which no state change would otherwise report.
     */
    private var stopRequested = false

    /**
     * The commit lambda of the input view that started the recording. Cleared
     * with the session: this controller outlives the keyboard service, and a
     * retained lambda would keep the destroyed service alive.
     */
    private var onText: ((String) -> Unit)? = null

    init {
        // Deleting or replacing the model file must also drop the loaded copy;
        // otherwise the weights outlive their file for the whole process.
        scope.launch {
            deps.store.state.collect { model ->
                if (model !is WhisperModelState.Ready) releaseModel()
            }
        }
    }

    fun refresh() {
        val current = _state.value
        if (current is VoiceUiState.Recording ||
            current is VoiceUiState.Transcribing ||
            current is VoiceUiState.Downloading
        ) {
            return
        }
        val known = supported
        if (known == null) {
            // Neutral until the probe runs off the main thread.
            startProbe()
        } else {
            _state.value = stateFromSupported(known)
        }
    }

    /**
     * Runs the native-library probe once on Dispatchers.IO and caches the result.
     * Safe to call repeatedly; only the first call actually probes.
     */
    private fun startProbe() {
        if (probeJob?.isActive == true) return
        probeJob = scope.launch(deps.threads.io) {
            val s = deps.isSupported()
            supported = s
            withContext(deps.threads.main) {
                probeJob = null
                _state.value = stateFromSupported(s)
                // A recording that was requested while probing can now start.
                pendingOnText?.let { onText ->
                    pendingOnText = null
                    if (s) startRecordingNow(onText) else _state.value = VoiceUiState.UnsupportedDevice
                }
            }
        }
    }

    private fun stateFromSupported(s: Boolean): VoiceUiState =
        when {
            !s -> VoiceUiState.UnsupportedDevice
            !hasMicPermission() -> VoiceUiState.NeedPermission
            !deps.store.isReady() -> VoiceUiState.NeedModel
            else -> VoiceUiState.Idle
        }

    fun downloadModel() {
        if (!deps.isSupported()) {
            _state.value = VoiceUiState.UnsupportedDevice
            return
        }
        scope.launch {
            _state.value = VoiceUiState.Downloading(0f)
            val collectJob = launch {
                deps.store.state.collect { modelState ->
                    if (modelState is WhisperModelState.Downloading) {
                        _state.value = VoiceUiState.Downloading(modelState.fraction)
                    }
                }
            }
            try {
                deps.store.download()
                _state.value = if (deps.store.isReady()) {
                    VoiceUiState.Idle
                } else {
                    val failed = deps.store.state.value as? WhisperModelState.Failed
                    VoiceUiState.Failed(failed?.messageRes ?: R.string.voice_download_failed)
                }
            } catch (e: CancellationException) {
                // User cancelled: back to the pre-download prompt, whatever
                // stateFromSupported says for the current supported/mic/model
                // situation — never a bare Idle record button while the model
                // is still missing (R2-L6).
                _state.value = stateFromSupported(deps.isSupported())
                throw e
            } finally {
                collectJob.cancel()
            }
        }
    }

    /** Cancels an in-flight model download; a no-op otherwise. */
    fun cancelModelDownload() {
        deps.store.cancelDownload()
    }

    /** True when a download now would go over a metered connection. */
    fun isMeteredDownload(): Boolean = deps.store.isActiveNetworkMetered()

    fun startRecording(onText: (String) -> Unit) {
        if (recordJob?.isActive == true) return
        val known = supported
        if (known == null) {
            // Probe first, off the main thread; once we know we're supported,
            // startRecordingNow is invoked from the probe's completion. Until then
            // the controller stays neutral (Idle) and never touches the native lib
            // on the main thread.
            pendingOnText = onText
            startProbe()
            return
        }
        if (!known) {
            _state.value = VoiceUiState.UnsupportedDevice
            return
        }
        startRecordingNow(onText)
    }

    private fun startRecordingNow(onText: (String) -> Unit) {
        if (!hasMicPermission()) {
            _state.value = VoiceUiState.NeedPermission
            return
        }
        if (!deps.store.isReady()) {
            _state.value = VoiceUiState.NeedModel
            return
        }
        if (recordJob?.isActive == true) return

        this.onText = onText
        cancelIdleRelease()
        val rec = deps.newRecorder()
        recorder = rec
        stopRequested = false
        deps.audioFocus.acquire()
        _state.value = VoiceUiState.Recording(0L)
        recordJob = scope.launch(deps.threads.io) {
            try {
                rec.start()
                // start() returns when we stop it or when the 30 s buffer is
                // full. Any other return is a dead microphone, and the panel
                // must not sit on "Recording" with a timer that never ends.
                withContext(deps.threads.main) { recorderEnded(rec) }
            } catch (e: CancellationException) {
                // The view closed or the service went away: not a mic failure.
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Recording failed", e)
                withContext(deps.threads.main) { failRecording(R.string.voice_record_failed) }
            }
        }
        tickJob = scope.launch {
            while (recordJob?.isActive == true) {
                delay(200)
                val recNow = recorder ?: break
                val elapsed = recNow.elapsedMs()
                _state.value = VoiceUiState.Recording(elapsed)
                if (elapsed >= VoiceRecorder.MAX_SECONDS * 1000L) {
                    stopAndTranscribe()
                    break
                }
            }
        }
    }

    fun stopAndTranscribe() {
        // Cleared up front so a second stop (user tap racing the 30 s cap)
        // cannot start a second transcription and commit the text twice.
        val rec = recorder ?: return
        recorder = null
        stopRequested = true
        val commit = onText
        tickJob?.cancel()
        tickJob = null
        rec.stop()
        deps.audioFocus.abandon()
        transcribeJob = scope.launch {
            try {
                recordJob?.join()
                if (!rec.hasAudio()) {
                    _state.value = VoiceUiState.Failed(R.string.voice_too_short)
                    return@launch
                }
                if (!rec.hasSpeech()) {
                    // Silence or room noise: Whisper would answer with a
                    // sentence the user never said.
                    _state.value = VoiceUiState.Failed(R.string.voice_no_speech)
                    return@launch
                }
                _state.value = VoiceUiState.Transcribing
                var wav: File? = null
                try {
                    val text = withContext(deps.threads.inference) {
                        val file = rec.writeWav().also { wav = it }
                        deps.engine.transcribe(file.absolutePath)
                    }
                    val cleaned = VoiceTranscript.stripNonSpeech(text)
                    if (cleaned.isEmpty()) {
                        // A blank transcript is silence; a transcript that was
                        // only captions is recognised non-speech.
                        _state.value = VoiceUiState.Failed(
                            if (text.isBlank()) {
                                R.string.voice_empty_result
                            } else {
                                R.string.voice_no_speech
                            }
                        )
                    } else {
                        commit?.invoke("$cleaned ")
                        _state.value = VoiceUiState.Idle
                    }
                } catch (e: CancellationException) {
                    // Keyboard closed mid-transcription: drop the text rather than
                    // typing it into whatever field (or app) has focus now.
                    throw e
                } catch (e: NativeLibraryException) {
                    Log.e(TAG, "Speech engine is not available", e)
                    _state.value = VoiceUiState.Failed(R.string.voice_native_unavailable)
                } catch (e: LinkageError) {
                    Log.e(TAG, "Speech engine is not available", e)
                    _state.value = VoiceUiState.Failed(R.string.voice_native_unavailable)
                } catch (e: Exception) {
                    // Never show e.message: it is untranslated and can carry
                    // cache paths. The detail belongs in logcat.
                    Log.e(TAG, "Transcription failed", e)
                    _state.value = VoiceUiState.Failed(R.string.voice_transcribe_failed)
                } finally {
                    // The recording is the user's voice; don't leave it in cache.
                    withContext(NonCancellable + deps.threads.io) {
                        wav?.delete()
                    }
                }
            } finally {
                // Success or failure, the model is idle from here on.
                scheduleIdleRelease()
            }
        }
    }

    fun cancelRecording() {
        stopRequested = true
        tickJob?.cancel()
        tickJob = null
        recorder?.stop()
        recordJob?.cancel()
        recordJob = null
        transcribeJob?.cancel()
        transcribeJob = null
        recorder = null
        deps.audioFocus.abandon()
        onText = null
        pendingOnText = null
        val current = _state.value
        if (current is VoiceUiState.Recording || current is VoiceUiState.Transcribing) {
            _state.value = supported?.let { stateFromSupported(it) } ?: VoiceUiState.Idle
        }
    }

    /**
     * Stops any recording and frees the model. Cancelling a transcription
     * does not stop native inference that is already running, so the engine
     * frees the model only after that call has returned. This happens on a
     * background thread, so the caller (the service's onDestroy) never waits
     * for it.
     */
    fun release() {
        cancelRecording()
        cancelIdleRelease()
        scope.launch { releaseModel() }
    }

    /**
     * Frees the loaded model unless a recording or a transcription is using
     * it. The service's onTrimMemory calls this: the weights reload in about a
     * second, but cost ~77 MB while an idle keyboard process sits in the
     * background.
     */
    fun trimMemory() {
        val current = _state.value
        if (current is VoiceUiState.Recording || current is VoiceUiState.Transcribing) return
        cancelIdleRelease()
        scope.launch { releaseModel() }
    }

    fun hasMicPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Handles [RecorderSession.start] returning. The caller already checked
     * [stopRequested], so anything still recording ended on its own.
     */
    private fun recorderEnded(rec: RecorderSession) {
        if (stopRequested) return
        if (recorder !== rec || _state.value !is VoiceUiState.Recording) return
        if (rec.elapsedMs() >= VoiceRecorder.MAX_SECONDS * 1000L) {
            // The buffer filled just before the tick job could stop it; the
            // clip is complete, so transcribe it instead of dropping it.
            stopAndTranscribe()
            return
        }
        Log.e(TAG, "Recorder stopped before the user asked it to")
        failRecording(R.string.voice_record_failed)
    }

    private fun failRecording(@StringRes resId: Int) {
        tickJob?.cancel()
        tickJob = null
        recorder = null
        recordJob = null
        deps.audioFocus.abandon()
        _state.value = VoiceUiState.Failed(resId)
    }

    private fun scheduleIdleRelease() {
        idleReleaseJob?.cancel()
        idleReleaseJob = scope.launch {
            delay(deps.idleReleaseMs)
            releaseModel()
        }
    }

    private fun cancelIdleRelease() {
        idleReleaseJob?.cancel()
        idleReleaseJob = null
    }

    /** Native free blocks, and it must wait for a transcription in flight. */
    private suspend fun releaseModel() {
        withContext(deps.threads.inference) { deps.engine.release() }
    }

    companion object {
        private const val TAG = "VoiceInput"

        @Volatile
        private var INSTANCE: VoiceInputController? = null

        fun getInstance(context: Context): VoiceInputController {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: VoiceInputController(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}
