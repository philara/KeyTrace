package io.github.xxparthparekhxx.composekeyboard.input.swipe.nn

import io.github.xxparthparekhxx.composekeyboard.input.swipe.SwipeKeyMap
import io.github.xxparthparekhxx.composekeyboard.input.swipe.SwipeTrace
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.FileInputStream
import kotlin.math.abs

/**
 * Cross-language guard for the time-uniform resampler.
 *
 * [SwipeNeuralDecoder.resampleUniformTime] mirrors `ml/swipe/preprocess.py`'s
 * `_resample`, and AGENTS.md §5.5 calls a divergence between the two a silent
 * failure: no crash, just quietly worse predictions. The fixture
 * `swipe_resample_fixture.json` is read by this test and by
 * `ml/tests/test_preprocess_resampling.py`, so both sides are pinned to the
 * same hand-made traces and 64-point outputs. `ml/tools/make_resample_fixture.py`
 * writes it from the Python resampler; add cases there, not by hand.
 *
 * The 60 Hz grid size is the fragile part: Python computes
 * `int(dur / 1000.0 * 60.0) + 1` in float64, and a float32 version rounds
 * 1050 ms down to 63 intervals instead of 64, which shifts every output point.
 */
@RunWith(RobolectricTestRunner::class)
class SwipeResampleParityTest {

    private class Case(
        val name: String,
        val points: Array<FloatArray>,
        val expected: FloatArray
    )

    @Test
    fun resample_matchesTheSharedFixture() {
        val cases = loadFixture()
        assertTrue("fixture is empty", cases.isNotEmpty())
        val decoder = newDecoder()
        val keys = squareKeyMap()

        for (case in cases) {
            val trace = SwipeTrace()
            // addLiftoff appends unconditionally: some fixture traces dwell on
            // one point, which add() would drop as below the 1 px spacing floor.
            for (p in case.points) trace.addLiftoff(p[1], p[2], p[0].toLong())
            val xy = resample(decoder, trace, keys)
            for (i in 0 until SwipeNet.T_IN) {
                val errX = abs(xy[i * 2] - case.expected[i * 2])
                val errY = abs(xy[i * 2 + 1] - case.expected[i * 2 + 1])
                assertTrue(
                    "${case.name}: point $i drifted (x=$errX, y=$errY, tolerance $TOLERANCE)",
                    errX <= TOLERANCE && errY <= TOLERANCE
                )
            }
        }
    }

    private fun loadFixture(): List<Case> {
        val text = javaClass.getResourceAsStream("/swipe_resample_fixture.json")
            ?.bufferedReader()?.use { it.readText() }
            // Fallback for IDEs that don't put test resources on the classpath.
            ?: listOf(
                File("app/src/test/resources/swipe_resample_fixture.json"),
                File("src/test/resources/swipe_resample_fixture.json"),
                File("../app/src/test/resources/swipe_resample_fixture.json")
            ).firstOrNull { it.exists() }?.readText()
            ?: error("swipe_resample_fixture.json not found")

        val root = JSONObject(text)
        assertEquals(SwipeNet.T_IN, root.getInt("samples"))
        assertEquals(60, root.getInt("hz"))
        val boxes = root.getJSONArray("key_box")
        assertEquals(1000f, boxes.getDouble(2).toFloat(), 0f)

        val traces = root.getJSONArray("traces")
        return (0 until traces.length()).map { t ->
            val json = traces.getJSONObject(t)
            val points = json.getJSONArray("points")
            val expected = json.getJSONArray("expected")
            assertEquals(SwipeNet.T_IN, expected.length())
            Case(
                name = json.getString("name"),
                points = Array(points.length()) { p ->
                    val point = points.getJSONArray(p)
                    FloatArray(3) { c -> point.getDouble(c).toFloat() }
                },
                expected = FloatArray(SwipeNet.T_IN * 2) { i ->
                    val point = expected.getJSONArray(i / 2)
                    point.getDouble(i % 2).toFloat()
                }
            )
        }
    }

    /**
     * A key map whose letter box is exactly [0, 0, 1000, 1000], so the decoder's
     * normalization is a plain divide by 1000 -- the same scaling the fixture's
     * expected values already carry.
     */
    private fun squareKeyMap(): SwipeKeyMap = SwipeKeyMap(
        centerX = FloatArray(SwipeNet.ALPHABET) { COLUMN_X[it % COLUMN_X.size] },
        centerY = FloatArray(SwipeNet.ALPHABET) { ROW_Y[it / COLUMN_X.size] },
        placed = BooleanArray(SwipeNet.ALPHABET) { true },
        keyWidth = KEY_SIZE,
        keyHeight = KEY_SIZE
    )

    private fun newDecoder(): SwipeNeuralDecoder {
        val candidates = listOf(
            File("src/main/assets/swipe_encoder.castfile.bin"),
            File("app/src/main/assets/swipe_encoder.castfile.bin"),
            File("../app/src/main/assets/swipe_encoder.castfile.bin")
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("swipe_encoder.castfile.bin not found in $candidates")
        val net = FileInputStream(file).use { SwipeNet.load(it) }
        val beam = SwipeBeam.build(listOf("hello"), intArrayOf(100))
        val ctor = SwipeNeuralDecoder::class.java.getDeclaredConstructor(
            SwipeNet::class.java, SwipeBeam::class.java, Int::class.javaPrimitiveType
        )
        ctor.isAccessible = true
        return ctor.newInstance(net, beam, 0)
    }

    /** Runs the private resampler and hands back its interleaved `xy` buffer. */
    private fun resample(decoder: SwipeNeuralDecoder, trace: SwipeTrace, keys: SwipeKeyMap): FloatArray {
        val method = SwipeNeuralDecoder::class.java.getDeclaredMethod(
            "resampleUniformTime", SwipeTrace::class.java, SwipeKeyMap::class.java
        )
        method.isAccessible = true
        assertEquals(true, method.invoke(decoder, trace, keys) as Boolean)
        val xy = SwipeNeuralDecoder::class.java.getDeclaredField("xy")
        xy.isAccessible = true
        return xy.get(decoder) as FloatArray
    }

    private companion object {
        /**
         * Measured float32-vs-float64 drift with matching grid sizes is under
         * 1e-6; a mismatched grid shifts points by ~3e-3.
         */
        const val TOLERANCE = 1e-4f
        const val KEY_SIZE = 200f

        /**
         * 9 columns (100..900, step 100) and 3 rows (100, 500, 900) with
         * [KEY_SIZE] keys put the letter box at exactly [0, 0, 1000, 1000].
         */
        val COLUMN_X = floatArrayOf(100f, 200f, 300f, 400f, 500f, 600f, 700f, 800f, 900f)
        val ROW_Y = floatArrayOf(100f, 500f, 900f)
    }
}
