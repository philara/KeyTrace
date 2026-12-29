package org.philara.keytrace.input.voice

/**
 * Probes whether the sherpa-onnx native library can actually load in this
 * process. Loading the library is the only honest test — x86 emulators
 * report arm64 ABIs via binary translation but have no native lib to load.
 * [SpeechLibraryProbe] caches its answer in a [lazy]: the load either works
 * for the life of the process or never will.
 */
internal class SpeechLibraryProbe(private val load: (String) -> Unit) {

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
        /** Name of the JNI library the sherpa-onnx AAR bundles. */
        const val LIBRARY = "sherpa-onnx-jni"
    }
}

/**
 * The voice feature's availability gate. Callers must check [isSupported]
 * before touching [SherpaOnnxEngine].
 */
object SpeechAbi {

    private val probe = SpeechLibraryProbe { System.loadLibrary(it) }

    /** True only when the native library loads here; false never throws. */
    fun isSupported(): Boolean = probe.isAvailable()
}
