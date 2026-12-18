package io.github.xxparthparekhxx.composekeyboard.ui.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

/**
 * Clip timestamps must follow the locale's conventions and the system's
 * 12/24-hour selection, instead of the old hard-coded "MMM d, HH:mm".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35]) // SDK 36+ needs Java 21; 35 is the newest this suite runs (see ComposeInputMethodServiceTest).
class ClipboardTimestampPatternTest {

    @Test
    fun pattern_followsThe12HourSetting() {
        val twelve = clipboardTimestampPattern(is24Hour = false, locale = Locale.US)
        assertTrue("12-hour pattern should use am/pm: $twelve", twelve.contains("a"))
        assertFalse("12-hour pattern should not use 24h hour: $twelve", twelve.contains("H"))
    }

    @Test
    fun pattern_followsThe24HourSetting() {
        val twentyFour = clipboardTimestampPattern(is24Hour = true, locale = Locale.US)
        assertFalse("24-hour pattern should not use am/pm: $twentyFour", twentyFour.contains("a"))
    }

    @Test
    fun pattern_keepsTheDayAndMonth() {
        for (is24Hour in listOf(true, false)) {
            val pattern = clipboardTimestampPattern(is24Hour = is24Hour, locale = Locale.US)
            assertTrue(pattern.contains("MMM"))
            assertTrue(pattern.contains("d"))
            assertTrue(pattern.contains("m"))
        }
    }
}
