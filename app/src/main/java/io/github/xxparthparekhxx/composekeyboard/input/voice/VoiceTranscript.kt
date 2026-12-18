package io.github.xxparthparekhxx.composekeyboard.input.voice

/**
 * Cleans a raw Whisper transcript before it is typed.
 *
 * Whisper labels non-speech with bracketed or parenthesised captions
 * ("[BLANK_AUDIO]", "[MUSIC]", "(wind blowing)"). Those are notes about the
 * audio, not words the user said, and must never reach the field.
 */
internal object VoiceTranscript {

    private val NON_SPEECH = Regex("""\[[^\]]*]|\([^)]*\)""")
    private val WHITESPACE = Regex("""\s+""")

    /**
     * Drops non-speech captions and collapses the gap they leave behind.
     * Returns an empty string when nothing but captions was transcribed.
     */
    fun stripNonSpeech(raw: String): String =
        NON_SPEECH.replace(raw, " ")
            .replace(WHITESPACE, " ")
            .trim()
}
