package org.philara.keytrace.input.voice

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** What the controller needs from the speech engine; faked in JVM tests. */
internal interface VoiceEngine {
    /** Transcribes a 16 kHz mono WAV; returns the raw recognizer text. */
    suspend fun transcribe(audioPath: String): String

    /** Frees the loaded model once nothing is transcribing. */
    suspend fun release()
}

/**
 * sherpa-onnx OfflineRecognizer over an imported transducer model directory
 * (NVIDIA Parakeet or compatible). Isolated so ART never resolves the sherpa
 * JNI classes unless this file's methods actually run — [SpeechAbi.isSupported]
 * must be true first.
 *
 * The model lives in a [GuardedModel]: [release] waits for a transcription
 * that is already inside native code instead of freeing the model underneath
 * it, and two first transcriptions cannot load the model twice.
 */
internal class SherpaOnnxEngine(private val modelDir: File) : VoiceEngine {

    private val model = GuardedModel(
        load = { createRecognizer() },
        free = { it.release() }
    )

    override suspend fun transcribe(audioPath: String): String = model.use { recognizer ->
        val (samples, sampleRate) = readMono16PcmWav(audioPath)
        val stream = recognizer.createStream()
        stream.acceptWaveform(samples, sampleRate)
        recognizer.decode(stream)
        recognizer.getResult(stream).text.trim()
    }

    override suspend fun release() = model.release()

    private fun createRecognizer(): OfflineRecognizer {
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = 16_000, featureDim = 80),
            modelConfig = OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = File(modelDir, SpeechModelStore.ENCODER_FILE).absolutePath,
                    decoder = File(modelDir, SpeechModelStore.DECODER_FILE).absolutePath,
                    joiner = File(modelDir, SpeechModelStore.JOINER_FILE).absolutePath
                ),
                tokens = File(modelDir, SpeechModelStore.TOKENS_FILE).absolutePath,
                numThreads = 4,
                debug = false
            )
        )
        return OfflineRecognizer(null, config)
    }
}

/** Reads a mono 16-bit PCM WAV into float samples plus its sample rate. */
private fun readMono16PcmWav(path: String): Pair<FloatArray, Int> {
    val bytes = File(path).readBytes()
    require(bytes.size > 44) { "WAV file too short" }
    require(
        String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
            String(bytes, 8, 4, Charsets.US_ASCII) == "WAVE"
    ) { "Not a WAV file" }
    var sampleRate = 16_000
    var channels = 1
    var bitsPerSample = 16
    var dataOffset = -1
    var dataLength = 0
    var pos = 12
    while (pos + 8 <= bytes.size) {
        val id = String(bytes, pos, 4, Charsets.US_ASCII)
        val size = ByteBuffer.wrap(bytes, pos + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
        when (id) {
            "fmt " -> {
                channels = ByteBuffer.wrap(bytes, pos + 10, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
                sampleRate = ByteBuffer.wrap(bytes, pos + 12, 4).order(ByteOrder.LITTLE_ENDIAN).int
                bitsPerSample = ByteBuffer.wrap(bytes, pos + 22, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
            }
            "data" -> {
                dataOffset = pos + 8
                dataLength = minOf(size, bytes.size - dataOffset)
            }
        }
        if (dataOffset >= 0) break
        pos += 8 + size + (size and 1)
    }
    require(dataOffset > 0) { "WAV has no data chunk" }
    require(channels == 1 && bitsPerSample == 16) { "Expected mono 16-bit PCM" }
    val pcm = ShortArray(dataLength / 2)
    ByteBuffer.wrap(bytes, dataOffset, dataLength).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm)
    val samples = FloatArray(pcm.size)
    for (i in pcm.indices) samples[i] = pcm[i] / 32768f
    return samples to sampleRate
}
