package io.github.xxparthparekhxx.composekeyboard.input.voice

import android.Manifest
import android.app.Application
import io.github.xxparthparekhxx.composekeyboard.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger

/**
 * The voice state machine, driven with a fake recorder, engine and audio-focus
 * handle so every finding can be exercised without a microphone or the real
 * 77 MB model.
 */
@RunWith(RobolectricTestRunner::class)
class VoiceInputControllerTest {

    private lateinit var context: Application
    private lateinit var store: WhisperModelStore
    private lateinit var modelFile: File

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        store = WhisperModelStore(
            context,
            { throw AssertionError("tests must not open a connection") },
            { Long.MAX_VALUE }
        )
        modelFile = store.modelFile()
        modelFile.parentFile?.mkdirs()
        RandomAccessFile(modelFile, "rw").use { it.setLength(WhisperModelStore.EXPECTED_BYTES) }
        store.refresh()
    }

    @After
    fun tearDown() {
        modelFile.delete()
    }

    // --- D1: the native library cannot load --------------------------------

    @Test
    fun `a missing native library lands in Failed with a translated message`() {
        val engine = FakeEngine().apply {
            failure = UnsatisfiedLinkError("no libwhisper in this process")
        }
        val controller = controller(engine = engine)

        val committed = recordAndStop(controller)

        val failed = awaitState(controller) { it is VoiceUiState.Failed } as VoiceUiState.Failed
        assertEquals(R.string.voice_native_unavailable, failed.messageRes)
        assertNull(committed.text)
    }

    @Test
    fun `an unsupported device refuses to record`() {
        val recorder = FakeRecorder()
        val controller = controller(recorder = recorder, supported = false)

        // Construction is neutral: the probe runs off the main thread on first ask.
        assertEquals(VoiceUiState.Idle, controller.state.value)

        controller.refresh()
        val failed = awaitState(controller) { it is VoiceUiState.UnsupportedDevice } as VoiceUiState.UnsupportedDevice
        assertEquals(VoiceUiState.UnsupportedDevice, controller.state.value)
        controller.startRecording { }
        assertEquals(VoiceUiState.UnsupportedDevice, controller.state.value)
        assertEquals(0, recorder.startCount.get())
    }

    // --- R2-L6: cancelling a download returns to the download prompt -------

    @Test
    fun cancellingDownload_returnsToNeedModelNotIdle() {
        // No model on disk and the device is supported: a cancelled download
        // must fall back to NeedModel, never a bare Idle record button.
        modelFile.delete()
        store.refresh()
        val blockingStore = WhisperModelStore(
            context,
            { BlockingConnection() },
            { Long.MAX_VALUE }
        )
        val controller = controller(store = blockingStore)

        controller.downloadModel()
        awaitState(controller) { it is VoiceUiState.Downloading }

        controller.cancelModelDownload()

        assertEquals(VoiceUiState.NeedModel, awaitState(controller) { it == VoiceUiState.NeedModel })
    }

    @Test
    fun `cancelRecording on a fresh controller never probes the native library`() {
        var isSupportedCalls = 0
        val controller = controller(isSupported = { isSupportedCalls++; true })

        controller.cancelRecording()

        assertEquals(0, isSupportedCalls)
        assertEquals(VoiceUiState.Idle, controller.state.value)
    }

    // --- D5: silence and captions ------------------------------------------

    @Test
    fun `a silent recording is reported as no speech and types nothing`() {
        val controller = controller(recorder = FakeRecorder(speech = false))

        val committed = recordAndStop(controller)

        val failed = awaitState(controller) { it is VoiceUiState.Failed } as VoiceUiState.Failed
        assertEquals(R.string.voice_no_speech, failed.messageRes)
        assertNull(committed.text)
    }

    @Test
    fun `a caption-only transcript types nothing`() {
        val controller = controller(engine = FakeEngine { "[BLANK_AUDIO]" })

        val committed = recordAndStop(controller)

        val failed = awaitState(controller) { it is VoiceUiState.Failed } as VoiceUiState.Failed
        assertEquals(R.string.voice_no_speech, failed.messageRes)
        assertNull(committed.text)
    }

    @Test
    fun `captions are stripped from real dictation before it is committed`() {
        val controller = controller(engine = FakeEngine { "(wind) hello there [MUSIC]" })

        val committed = recordAndStop(controller)

        awaitState(controller) { it is VoiceUiState.Idle }
        assertEquals("hello there ", committed.text)
    }

    // --- D6: no raw exception text -----------------------------------------

    @Test
    fun `an engine failure shows the translated message, not the exception text`() {
        val engine = FakeEngine().apply {
            failure = IOException(
                "open failed: ${context.cacheDir}/voice-input.wav (Permission denied)"
            )
        }
        val controller = controller(engine = engine)

        val committed = recordAndStop(controller)

        val failed = awaitState(controller) { it is VoiceUiState.Failed } as VoiceUiState.Failed
        assertEquals(R.string.voice_transcribe_failed, failed.messageRes)
        assertNull(committed.text)
    }

    // --- D7: recorder death and audio focus --------------------------------

    @Test
    fun `a recorder that dies mid-clip moves to Failed instead of recording forever`() {
        val controller = controller(recorder = FakeRecorder(endsImmediately = true))

        controller.startRecording { }

        val failed = awaitState(controller) { it is VoiceUiState.Failed } as VoiceUiState.Failed
        assertEquals(R.string.voice_record_failed, failed.messageRes)
    }

    @Test
    fun `a recorder that fills the 30 s buffer still transcribes the clip`() {
        val committed = Holder()
        val controller = controller(
            recorder = FakeRecorder(endsImmediately = true, audioMs = 30_000L)
        )

        controller.startRecording { committed.text = it }

        awaitCondition { committed.text != null }
        assertEquals("hello there ", committed.text)
    }

    @Test
    fun `audio focus is held only while recording`() {
        val focus = FakeAudioFocus()
        val controller = controller(focus = focus)

        controller.startRecording { }
        awaitState(controller) { it is VoiceUiState.Recording }
        assertTrue("recording must take transient focus", focus.held)

        controller.stopAndTranscribe()
        assertFalse("focus must be released as soon as recording stops", focus.held)
    }

    @Test
    fun `a failed recording start does not keep audio focus`() {
        val focus = FakeAudioFocus()
        val controller = controller(recorder = FakeRecorder(failOnStart = true), focus = focus)

        controller.startRecording { }

        awaitState(controller) { it is VoiceUiState.Failed }
        assertFalse(focus.held)
    }

    // --- D3: the model does not stay loaded forever ------------------------

    @Test
    fun `the model is released after the idle timeout`() {
        val engine = FakeEngine()
        val controller = controller(engine = engine, idleReleaseMs = 100L)

        recordAndStop(controller)
        awaitState(controller) { it is VoiceUiState.Idle }
        assertEquals(1, engine.transcribes.get())

        awaitCondition { engine.releases.get() >= 1 }
    }

    @Test
    fun `trimMemory releases an idle model but not a busy one`() {
        val engine = FakeEngine()
        val controller = controller(engine = engine)

        controller.startRecording { }
        awaitState(controller) { it is VoiceUiState.Recording }
        controller.trimMemory()
        assertEquals("a recording still needs the model", 0, engine.releases.get())

        controller.stopAndTranscribe()
        awaitState(controller) { it is VoiceUiState.Idle }
        controller.trimMemory()

        awaitCondition { engine.releases.get() >= 1 }
    }

    @Test
    fun `deleting the model releases the loaded copy`() {
        val engine = FakeEngine()
        val controller = controller(engine = engine)

        recordAndStop(controller)
        awaitState(controller) { it is VoiceUiState.Idle }

        runBlocking { store.delete() }

        awaitCondition { engine.releases.get() >= 1 }
    }

    // --- D8: the controller does not retain the commit lambda --------------

    @Test
    fun `cancelRecording drops the commit sink`() {
        val controller = controller()

        controller.startRecording { }
        controller.cancelRecording()

        assertNull(commitSink(controller))
    }

    @Test
    fun `release drops the commit sink`() {
        val controller = controller()

        controller.startRecording { }
        awaitState(controller) { it is VoiceUiState.Recording }
        controller.release()

        assertNull(commitSink(controller))
    }

    // --- helpers -----------------------------------------------------------

    private fun controller(
        engine: VoiceEngine = FakeEngine(),
        recorder: RecorderSession = FakeRecorder(),
        focus: AudioFocus = FakeAudioFocus(),
        store: WhisperModelStore = this.store,
        idleReleaseMs: Long = 60_000L,
        supported: Boolean = true,
        isSupported: (() -> Boolean)? = null
    ): VoiceInputController = VoiceInputController(
        context,
        VoiceDeps(
            store = store,
            engine = engine,
            newRecorder = { recorder },
            audioFocus = focus,
            threads = VoiceThreads(
                main = Dispatchers.Unconfined,
                io = Dispatchers.Default,
                inference = Dispatchers.Unconfined
            ),
            idleReleaseMs = idleReleaseMs,
            isSupported = isSupported ?: { supported }
        )
    )

    /** Starts a recording, waits until it is running, then stops it. */
    private fun recordAndStop(controller: VoiceInputController): Holder {
        val holder = Holder()
        controller.startRecording { holder.text = it }
        awaitState(controller) { it is VoiceUiState.Recording }
        controller.stopAndTranscribe()
        return holder
    }

    private fun awaitState(
        controller: VoiceInputController,
        timeoutMs: Long = 5_000,
        predicate: (VoiceUiState) -> Boolean
    ): VoiceUiState {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val current = controller.state.value
            if (predicate(current)) return current
            Thread.sleep(5)
        }
        throw AssertionError("state stayed ${controller.state.value} for ${timeoutMs}ms")
    }

    private fun awaitCondition(timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(5)
        }
        throw AssertionError("condition not met within ${timeoutMs}ms")
    }

    private fun commitSink(controller: VoiceInputController): ((String) -> Unit)? {
        val field = VoiceInputController::class.java.getDeclaredField("onText")
        field.isAccessible = true
        return field.get(controller) as? ((String) -> Unit)
    }

    private class Holder {
        @Volatile
        var text: String? = null
    }

    private class FakeEngine(private val text: () -> String = { "hello there" }) : VoiceEngine {        val releases = AtomicInteger()
        val transcribes = AtomicInteger()

        @Volatile
        var failure: Throwable? = null

        override suspend fun transcribe(audioPath: String): String {
            transcribes.incrementAndGet()
            failure?.let { throw it }
            return text()
        }

        override suspend fun release() {
            releases.incrementAndGet()
        }
    }

    private class FakeAudioFocus : AudioFocus {
        @Volatile
        var held = false

        override fun acquire() {
            held = true
        }

        override fun abandon() {
            held = false
        }
    }

    /**
     * Records until stopped, like [VoiceRecorder]. [endsImmediately] models a
     * microphone that stops delivering frames; [failOnStart] models one that
     * cannot be opened at all.
     */
    private class FakeRecorder(
        private val speech: Boolean = true,
        private val audioMs: Long = 1_000L,
        private val failOnStart: Boolean = false,
        private val endsImmediately: Boolean = false,
        private val cacheDir: File = File(System.getProperty("java.io.tmpdir") ?: ".")
    ) : RecorderSession {

        val startCount = AtomicInteger()

        @Volatile
        private var stopped = false

        override fun start() {
            startCount.incrementAndGet()
            if (failOnStart) throw IllegalStateException("microphone is busy")
            if (endsImmediately) return
            val deadline = System.currentTimeMillis() + 5_000
            while (!stopped && System.currentTimeMillis() < deadline) {
                Thread.sleep(2)
            }
        }

        override fun stop() {
            stopped = true
        }

        override fun writeWav(): File {
            val file = File(cacheDir, "voice-input.wav")
            WavPcm.writeMono16(file, ShortArray(1_600))
            return file
        }

        override fun elapsedMs(): Long = audioMs

        override fun hasAudio(): Boolean = true

        override fun hasSpeech(): Boolean = speech
    }

    /**
     * A connection whose input stream blocks until the thread is interrupted
     * or [disconnect] is called, so a download stays in Downloading long
     * enough to be cancelled (R2-L6).
     */
    private class BlockingConnection : HttpURLConnection(URL("https://example.invalid/ggml-tiny.en.bin")) {

        @Volatile
        private var cancelled = false

        override fun connect() {}

        override fun disconnect() {
            cancelled = true
        }

        override fun usingProxy(): Boolean = false

        override fun getResponseCode(): Int = 200

        override fun getInputStream(): InputStream = object : InputStream() {
            override fun read(): Int {
                while (!cancelled && !Thread.interrupted()) {
                    try { Thread.sleep(50) } catch (e: InterruptedException) { return -1 }
                }
                return -1
            }
        }
    }
}
