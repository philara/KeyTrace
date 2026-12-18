package io.github.xxparthparekhxx.composekeyboard.ui.keyboard

import androidx.compose.ui.geometry.Offset
import io.github.xxparthparekhxx.composekeyboard.data.KeyType
import io.github.xxparthparekhxx.composekeyboard.data.KeyboardMode
import io.github.xxparthparekhxx.composekeyboard.data.SwipeDictionary
import io.github.xxparthparekhxx.composekeyboard.data.SwipeDictionaryTest
import io.github.xxparthparekhxx.composekeyboard.input.swipe.SwipeController
import io.github.xxparthparekhxx.composekeyboard.input.swipe.SwipeKeyGeometry
import io.github.xxparthparekhxx.composekeyboard.input.swipe.nn.SwipeBeam
import io.github.xxparthparekhxx.composekeyboard.input.swipe.nn.SwipeNeuralDecoder
import io.github.xxparthparekhxx.composekeyboard.input.swipe.nn.SwipeNet
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A7: a key tap must not overtake a swipe decode that is still running.
 *
 * The decode is pinned in flight the way [io.github.xxparthparekhxx.composekeyboard.input.swipe.SwipeControllerTest]
 * pins it — by holding the decoder's monitor, since its decode entry point is
 * `@Synchronized` — which makes "the tap arrives while the word is still
 * decoding" repeatable instead of a race.
 */
class TypingDispatcherTest {

    private val jobs = mutableListOf<Job>()

    /** Fake tap clock shared by the dispatcher under test. */
    private var now = 10_000L
    private val clock: () -> Long = { now }

    @After
    fun tearDown() {
        for (job in jobs) job.cancel()
    }

    /** Records what the dispatcher asked the typing state to do. */
    private class Recorder : TypingActions {
        private val lock = Any()
        private val entries = mutableListOf<String>()

        val log: List<String>
            get() = synchronized(lock) { entries.toList() }

        private fun add(entry: String) = synchronized(lock) { entries.add(entry) }

        override fun commitText(text: String) { add("text:$text") }
        override fun deleteBackward() { add("delete") }
        override fun performAction(actionId: Int) { add("action:$actionId") }
        override fun switchIme() { add("switchIme") }
        override fun commitSwipeWord(word: String) { add("swipe:$word") }
        override fun replaceSwipeWord(word: String) { add("replace:$word") }
        override fun pickSuggestion(word: String) { add("pick:$word") }
        override fun doubleSpacePeriod() { add("period") }
    }

    private fun newController(dictionary: SwipeDictionary): SwipeController {
        val job = Job()
        jobs += job
        // Unconfined so the decode chain starts on this thread; only the ranking
        // itself hops to Dispatchers.Default.
        return SwipeController(SwipeKeyGeometry(), dictionary, CoroutineScope(job + Dispatchers.Unconfined))
    }

    private fun loadSwipeNet(): SwipeNet {
        val candidates = listOf(
            File("src/main/assets/swipe_encoder.castfile.bin"),
            File("app/src/main/assets/swipe_encoder.castfile.bin"),
            File("../app/src/main/assets/swipe_encoder.castfile.bin")
        )
        val file = candidates.firstOrNull { it.exists() }
        assertNotNull("swipe_encoder.castfile.bin not found", file)
        return FileInputStream(file!!).use { SwipeNet.load(it) }
    }

    private fun buildNeuralDecoder(net: SwipeNet, beam: SwipeBeam): SwipeNeuralDecoder {
        val constructor = SwipeNeuralDecoder::class.java.getDeclaredConstructor(
            SwipeNet::class.java, SwipeBeam::class.java, Int::class.javaPrimitiveType
        )
        constructor.isAccessible = true
        return constructor.newInstance(net, beam, 0) as SwipeNeuralDecoder
    }

    /** Polls [condition] on wall-clock time; the decode runs on a real pool. */
    private fun awaitUntil(timeoutMs: Int, condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (true) {
            if (condition()) return true
            if (System.nanoTime() >= deadline) return false
            Thread.sleep(5)
        }
    }

    /**
     * Pins a decode in flight deterministically: the blocker thread grabs the
     * decoder's monitor (its decode entry point is `@Synchronized`) and reports
     * via [acquired] before waiting on [gate]. The test waits for [acquired]
     * before gesturing, so it knows the monitor is held before the decode can
     * start — no timing race between the blocker and the decode coroutine.
     * Releasing [gate] lets the decode finish.
     *
     * Returns the release latch and the blocker thread, which the caller joins
     * once the decode has drained.
     */
    private fun pinDecode(decoder: SwipeNeuralDecoder): Pair<CountDownLatch, Thread> {
        val gate = CountDownLatch(1)
        val acquired = CountDownLatch(1)
        val blocker = thread(start = true, name = "decode-pinner") {
            synchronized(decoder) {
                acquired.countDown()
                gate.await()
            }
        }
        assertTrue("decoder monitor not acquired by the pinner", acquired.await(5, TimeUnit.SECONDS))
        return gate to blocker
    }

    /**
     * Leaves a decode parked in flight: the gesture is long enough to decode,
     * but no keys are placed, so the decode produces no word. That is enough to
     * keep the queue busy — which is all the ordering guarantee depends on.
     */
    private fun startPendingDecode(controller: SwipeController) {
        controller.onTouchDown(Offset(0f, 0f), 't' - 'a', 0L)
        controller.onTouchMove(Offset(40f, 10f), 10L)
        controller.onTouchMove(Offset(80f, 20f), 20L)
        controller.onSwipeRecognized()
        controller.onTouchUp(Offset(120f, 30f), 30L)
    }

    @Test
    fun keyTap_waitsForTheDecodeBeforeIt() {
        val dictionary = SwipeDictionaryTest.createTestDictionary()
        val decoder = buildNeuralDecoder(loadSwipeNet(), SwipeBeam.build(listOf("there"), intArrayOf(120)))
        val controller = newController(dictionary)
        controller.neural = decoder
        val recorder = Recorder()
        val dispatcher = TypingDispatcher(controller, TypingState(KeyboardMode.LOWERCASE, recorder), clock)

        val (gate, blocker) = pinDecode(decoder)
        try {
            startPendingDecode(controller)
            assertTrue(controller.hasPendingDecode)

            dispatcher.onKeyPress(KeyType.Character(","))
            assertEquals("the comma must not be committed before the word", emptyList<String>(), recorder.log)

            gate.countDown()
            assertTrue(awaitUntil(5000) { recorder.log.isNotEmpty() })
            assertEquals(listOf("text:,"), recorder.log)
        } finally {
            gate.countDown()
            blocker.join()
        }
    }

// S-taps-after-hide: once the input view is hidden, any taps parked behind a
// pending decode must be dropped, not delivered after the keyboard closed.
    @Test
    fun tappedBehindDecode_droppedWhenControllerReset() {
        val dictionary = SwipeDictionaryTest.createTestDictionary()
        val decoder = buildNeuralDecoder(loadSwipeNet(), SwipeBeam.build(listOf("there"), intArrayOf(120)))
        val controller = newController(dictionary)
        controller.neural = decoder
        val recorder = Recorder()
        val dispatcher = TypingDispatcher(controller, TypingState(KeyboardMode.LOWERCASE, recorder), clock)

        val (gate, blocker) = pinDecode(decoder)
        try {
            startPendingDecode(controller)
            assertTrue(controller.hasPendingDecode)

            dispatcher.onTextInput("😀")
            assertTrue(controller.hasPendingDecode)

            // The input view hides: pending actions are dropped.
            controller.reset()
            assertFalse(controller.hasPendingDecode)

            gate.countDown()
            assertFalse(awaitUntil(5000) { recorder.log.isNotEmpty() })
            assertTrue(recorder.log.isEmpty())
        } finally {
            gate.countDown()
            blocker.join()
        }
    }

    @Test
    fun pickedText_waitsForTheDecodeBeforeIt() {
        val dictionary = SwipeDictionaryTest.createTestDictionary()
        val decoder = buildNeuralDecoder(loadSwipeNet(), SwipeBeam.build(listOf("there"), intArrayOf(120)))
        val controller = newController(dictionary)
        controller.neural = decoder
        val recorder = Recorder()
        val dispatcher = TypingDispatcher(controller, TypingState(KeyboardMode.LOWERCASE, recorder), clock)

        val (gate, blocker) = pinDecode(decoder)
        try {
            startPendingDecode(controller)
            assertTrue(controller.hasPendingDecode)

            dispatcher.onTextInput("😀")
            assertEquals("the emoji must not be committed before the word", emptyList<String>(), recorder.log)

            gate.countDown()
            assertTrue(awaitUntil(5000) { recorder.log.isNotEmpty() })
            assertEquals(listOf("text:😀"), recorder.log)
        } finally {
            gate.countDown()
            blocker.join()
        }
    }

    @Test
    fun keyTap_withNothingPending_isCommittedImmediately() {
        val dictionary = SwipeDictionaryTest.createTestDictionary()
        val controller = newController(dictionary)
        val recorder = Recorder()
        val dispatcher = TypingDispatcher(controller, TypingState(KeyboardMode.LOWERCASE, recorder), clock)

        assertFalse(controller.hasPendingDecode)
        dispatcher.onKeyPress(KeyType.Character("h"))
        assertEquals(listOf("text:h"), recorder.log)
    }

    @Test
    fun suggestionPick_waitsForTheDecodeBeforeIt() {
        val dictionary = SwipeDictionaryTest.createTestDictionary()
        val decoder = buildNeuralDecoder(loadSwipeNet(), SwipeBeam.build(listOf("there"), intArrayOf(120)))
        val controller = newController(dictionary)
        controller.neural = decoder
        val recorder = Recorder()
        val dispatcher = TypingDispatcher(controller, TypingState(KeyboardMode.LOWERCASE, recorder), clock)

        val (gate, blocker) = pinDecode(decoder)
        try {
            startPendingDecode(controller)
            dispatcher.onSuggestionSelected(0, listOf("hello"))
            assertEquals(emptyList<String>(), recorder.log)

            gate.countDown()
            assertTrue(awaitUntil(5000) { recorder.log.isNotEmpty() })
            assertEquals(listOf("pick:hello"), recorder.log)
        } finally {
            gate.countDown()
            blocker.join()
        }
    }
}
