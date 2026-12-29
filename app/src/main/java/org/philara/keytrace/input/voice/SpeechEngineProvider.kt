package org.philara.keytrace.input.voice

import android.content.Context

/**
 * The one loaded speech engine for the whole process. The keyboard's mic
 * and the system recognition service share it, so a 0.6B model is never
 * resident twice; [GuardedModel] already serializes transcriptions.
 */
internal object SpeechEngineProvider {

    @Volatile
    private var engine: SherpaOnnxEngine? = null

    private val lock = Any()

    fun get(context: Context): SherpaOnnxEngine {
        return engine ?: synchronized(lock) {
            engine ?: SherpaOnnxEngine(
                SpeechModelStore.getInstance(context).modelDir()
            ).also { engine = it }
        }
    }
}
