package io.github.xxparthparekhxx.composekeyboard.input.swipe

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * S11: the space-bar trackpad threshold was a raw 35 px, so one caret step
 * covered about 12.7 dp on a 2.75x phone and 35 dp on an mdpi screen -- the
 * caret moved almost three times as easily on a dense panel.
 */
class DragThresholdTest {

    /** The pixel threshold the UI derives at the given display density. */
    private fun thresholdPx(density: Float): Float =
        with(Density(density)) { SwipeConstants.DRAG_THRESHOLD_DP.dp.toPx() }

    @Test
    fun thresholdIsTheSamePhysicalDistanceOnEveryScreen() {
        assertEquals(13f, thresholdPx(1f), 1e-3f)
        assertEquals(13f * 2.75f, thresholdPx(2.75f), 1e-3f)
        assertEquals(13f * 3.5f, thresholdPx(3.5f), 1e-3f)
    }

    @Test
    fun thresholdKeepsTodaysFeelWhereTheOldValueWasTuned() {
        // 35 px was tuned on a ~2.75x phone; 13 dp is 35.75 px there, so the
        // caret does not move noticeably more easily after the change.
        assertEquals(35f, thresholdPx(2.75f), 1f)
    }

    @Test
    fun keyboardScreenConvertsTheThresholdWithTheCurrentDensity() {
        val candidates = listOf(
            File("src/main/java/io/github/xxparthparekhxx/composekeyboard/ui/keyboard/KeyboardScreen.kt"),
            File("app/src/main/java/io/github/xxparthparekhxx/composekeyboard/ui/keyboard/KeyboardScreen.kt"),
            File("../app/src/main/java/io/github/xxparthparekhxx/composekeyboard/ui/keyboard/KeyboardScreen.kt")
        )
        val file = candidates.firstOrNull { it.exists() } ?: error("KeyboardScreen.kt not found")
        val text = file.readText()
        assertTrue(
            "KeyboardScreen must convert the threshold with the current density",
            "SwipeConstants.DRAG_THRESHOLD_DP.dp.toPx()" in text
        )
        assertFalse("the raw-pixel threshold must be gone", "DRAG_THRESHOLD_PX" in text)
    }
}
