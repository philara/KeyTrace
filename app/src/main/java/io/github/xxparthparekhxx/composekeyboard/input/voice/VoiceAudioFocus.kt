package io.github.xxparthparekhxx.composekeyboard.input.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build

/** Transient audio focus, in an interface so the controller can be tested. */
internal interface AudioFocus {
    fun acquire()

    fun abandon()
}

/**
 * Takes transient exclusive audio focus while dictating, so music and video
 * pause instead of playing into the microphone. Exclusive focus also keeps the
 * ducking behaviour of a phone call from leaving the recorder with a quieter,
 * clipped signal.
 */
internal class VoiceAudioFocus(context: Context) : AudioFocus {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    /** Guarded by [lock]; a second [abandon] must not throw. */
    private val lock = Any()
    private var request: AudioFocusRequest? = null
    private var held = false

    override fun acquire() {
        val manager = audioManager ?: return
        synchronized(lock) {
            if (held) return
            held = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val focusRequest = AudioFocusRequest
                    .Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .build()
                request = focusRequest
                manager.requestAudioFocus(focusRequest)
            } else {
                @Suppress("DEPRECATION")
                manager.requestAudioFocus(
                    null,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
                )
            }
        }
    }

    override fun abandon() {
        val manager = audioManager ?: return
        synchronized(lock) {
            if (!held) return
            held = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                request?.let { manager.abandonAudioFocusRequest(it) }
                request = null
            } else {
                @Suppress("DEPRECATION")
                manager.abandonAudioFocus(null)
            }
        }
    }
}
