package io.github.xxparthparekhxx.composekeyboard.input.swipe.nn

import java.io.InputStream
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.ln

/**
 * The swipe encoder, as compiled Kotlin.
 *
 * [GeneratedSwipeEncoder] is the output of castfile, a compiler from ONNX
 * models to plain source code, run on the encoder's ONNX export with
 * `--target kotlin --kt-float-madd` (plain Float multiply-then-add per step,
 * the way this net was written by hand). This class is a thin adapter that
 * keeps the API the decoder was written against.
 *
 * The compiled graph takes the raw trace (planar, [2, T_IN]) plus the 26 key
 * centres and does everything itself: Savitzky-Golay smoothing, curvature, the
 * temporal convolutional trunk, the cosine basis sampling and the CTC emission
 * log-softmax. The adapter therefore only repacks inputs. Callers still build a
 * cosine basis with [basisFor]; the key centres it was built from are
 * remembered alongside it, so [forward] can hand them to the graph.
 *
 * Reads `assets/swipe_encoder.castfile.bin`, the weights blob that castfile
 * writes beside the generated class.
 */
class SwipeNet private constructor(private val net: GeneratedSwipeEncoder) {

    private val trace = net.inputs[0]
    private val keys = net.inputs[1]
    private val gateLogits = FloatArray(T_OUT)

    init {
        require(trace.size == 2 * T_IN && keys.size == 2 * ALPHABET) {
            "encoder inputs are ${trace.size} and ${keys.size} floats, expected ${2 * T_IN} and ${2 * ALPHABET}"
        }
        require(net.outputs[0].size == T_OUT * (ALPHABET + 1) && net.outputs[1].size == T_OUT) {
            "encoder outputs do not have the expected shape"
        }
    }

    /** Per-timestep log emissions over 26 letters + blank, row-major [t][27]. */
    val emissions: FloatArray get() = net.outputs[0]

    /**
     * Raw gate logits, one per output step. The compiled graph returns
     * sigmoid(gate), so this is its logit, recovered with the probability
     * clamped to the f32 range (accurate to f32 rounding except where the gate
     * saturates).
     */
    val gate: FloatArray
        get() {
            val p = net.outputs[1]
            for (t in 0 until T_OUT) {
                val q = p[t].coerceIn(1e-30f, 1f - 1.1920929e-7f)
                gateLogits[t] = ln(q / (1f - q))
            }
            return gateLogits
        }

    /**
     * Runs the network.
     *
     * @param xy trajectory as [x0,y0,x1,y1,...], [T_IN] points, already resampled
     *           uniformly in time and normalized to the keyboard's [0,1] box.
     * @param basis cosine basis for the active layout, from [basisFor].
     */
    fun forward(xy: FloatArray, basis: FloatArray) {
        val n = basis.size / N_COEFF
        require(n == ALPHABET) { "basis covers $n keys, expected $ALPHABET" }
        // the graph wants the trace planar: all x, then all y
        for (t in 0 until T_IN) {
            trace[t] = xy[2 * t]
            trace[T_IN + t] = xy[2 * t + 1]
        }
        (basisKeys[basis] ?: keysFromBasis(basis)).copyInto(keys)
        net.run()
    }

    companion object {
        const val T_IN = 64
        const val T_OUT = 32
        const val ALPHABET = 26
        const val N_DCT = 8
        const val N_COEFF = N_DCT * N_DCT

        private const val PI_F = Math.PI.toFloat()

        /** Key centres (interleaved x, y) that a basis from [basisFor] was built from. */
        private val basisKeys: MutableMap<FloatArray, FloatArray> =
            Collections.synchronizedMap(WeakHashMap())

        /**
         * Separable cosine basis for a layout: row k holds
         * cos(pi*u*x_k) * cos(pi*v*y_k) for u,v in 0 until N_DCT.
         *
         * Depends only on where the keys are, so it is rebuilt when the keyboard
         * is resized and reused for every gesture in between.
         *
         * @param keyX per-key centre x, normalized to [0,1] across the keyboard.
         * @param keyY per-key centre y, likewise.
         */
        fun basisFor(keyX: FloatArray, keyY: FloatArray): FloatArray {
            val n = keyX.size
            val out = FloatArray(n * N_COEFF)
            val cu = FloatArray(N_DCT)
            val cv = FloatArray(N_DCT)
            val centres = FloatArray(2 * n)
            for (k in 0 until n) {
                for (u in 0 until N_DCT) {
                    cu[u] = cos(PI_F * u * keyX[k])
                    cv[u] = cos(PI_F * u * keyY[k])
                }
                val base = k * N_COEFF
                for (u in 0 until N_DCT) {
                    val a = cu[u]
                    for (v in 0 until N_DCT) out[base + u * N_DCT + v] = a * cv[v]
                }
                centres[2 * k] = keyX[k]
                centres[2 * k + 1] = keyY[k]
            }
            basisKeys[out] = centres
            return out
        }

        /**
         * Fallback for a basis that did not come from [basisFor]: the (u=1, v=0)
         * and (u=0, v=1) entries are cos(pi*x) and cos(pi*y), so the key centres
         * in [0,1] come back with acos.
         */
        private fun keysFromBasis(basis: FloatArray): FloatArray {
            val n = basis.size / N_COEFF
            val centres = FloatArray(2 * n)
            for (k in 0 until n) {
                centres[2 * k] = acos(basis[k * N_COEFF + N_DCT].coerceIn(-1f, 1f)) / PI_F
                centres[2 * k + 1] = acos(basis[k * N_COEFF + 1].coerceIn(-1f, 1f)) / PI_F
            }
            return centres
        }

        /** Reads the castfile weights blob (`swipe_encoder.castfile.bin`). */
        fun load(stream: InputStream): SwipeNet = SwipeNet(GeneratedSwipeEncoder(stream))
    }
}
