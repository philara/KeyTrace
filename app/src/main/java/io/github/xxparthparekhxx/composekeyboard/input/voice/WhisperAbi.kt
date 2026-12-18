package io.github.xxparthparekhxx.composekeyboard.input.voice

/**
 * Probes whether the whisper.cpp native library can actually load in this
 * process.
 *
 * The AAR we ship only contains `arm64-v8a` native code, and `Build.SUPPORTED_ABIS`
 * is not enough to know whether that code can run here: x86_64 Chromebooks and
 * Android 11+ emulators report an arm64 ABI because they translate ARM
 * binaries, but they have no `libwhisper.so` to load. Loading the library is
 * the only honest test — otherwise the 77 MB download is offered and then
 * `Whisper.loadModel` throws an [UnsatisfiedLinkError], which is an [Error] and
 * takes the keyboard down with it.
 *
 * [WhisperLibraryProbe] caches its answer in a [lazy]: the load either works
 * for the life of the process or never will.
 */
internal class WhisperLibraryProbe(private val load: (String) -> Unit) {

    private val available: Boolean by lazy {
        try {
            load(LIBRARY)
            true
        } catch (_: LinkageError) {
            // UnsatisfiedLinkError (no .so) and NoClassDefFoundError (no class)
            // are both LinkageErrors, and both mean "not on this device".
            false
        }
    }

    fun isAvailable(): Boolean = available

    private companion object {
        /** Name of the JNI library the whisper AAR bundles. */
        const val LIBRARY = "whisper"
    }
}

/**
 * The voice feature's availability gate. Callers must check [isSupported]
 * *before* touching [WhisperCppEngine].
 */
object WhisperAbi {

    private val probe = WhisperLibraryProbe { System.loadLibrary(it) }

    /** True only when the native library loads here; false never throws. */
    fun isSupported(): Boolean = probe.isAvailable()
}
