package io.github.xxparthparekhxx.composekeyboard.input.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceTranscriptTest {

    @Test
    fun `drops bracketed non-speech captions`() {
        assertEquals("Hello there", VoiceTranscript.stripNonSpeech("[BLANK_AUDIO] Hello there"))
        assertEquals("one two", VoiceTranscript.stripNonSpeech("one [MUSIC] two"))
    }

    @Test
    fun `drops parenthesised non-speech captions`() {
        assertEquals("Good morning", VoiceTranscript.stripNonSpeech("(wind blowing) Good morning"))
    }

    @Test
    fun `a transcript that is only captions is empty`() {
        assertEquals("", VoiceTranscript.stripNonSpeech("[BLANK_AUDIO]"))
        assertEquals("", VoiceTranscript.stripNonSpeech("(music)"))
        assertEquals("", VoiceTranscript.stripNonSpeech("  [MUSIC] (applause)  "))
    }

    @Test
    fun `ordinary dictation is untouched apart from spacing`() {
        assertEquals("How are you?", VoiceTranscript.stripNonSpeech("  How are you?  "))
        assertEquals("I paid 5 dollars", VoiceTranscript.stripNonSpeech("I paid 5 dollars"))
    }
}
