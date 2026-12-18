package io.github.xxparthparekhxx.composekeyboard.input.swipe

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import io.github.xxparthparekhxx.composekeyboard.data.SwipeDictionary
import io.github.xxparthparekhxx.composekeyboard.input.swipe.nn.SwipeNeuralDecoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference

/**
 * Holds the state of the gesture in flight and drives decoding.
 *
 * Lives across recompositions (`remember`ed by the keyboard) and is only touched
 * from the main thread; the decoder runs on [Dispatchers.Default] against
 * immutable snapshots so a long word never stutters the trail.
 */
@Stable
class SwipeController(
    private val geometry: SwipeKeyGeometry,
    private val dictionary: SwipeDictionary,
    private val scope: CoroutineScope
) : SwipeGestureHandler {

    /**
     * Neural decoder, when its weights are available.
     *
     * Set once from the service after the asset loads. Null means the model is
     * missing or failed to parse, in which case decoding silently falls back to
     * the geometric path -- less accurate, but a keyboard that still types beats
     * a keyboard that does not.
     */
    var neural: SwipeNeuralDecoder? = null

    /** Raw path of the gesture in flight. Read by the trail renderer. */
    val path = SwipeTrace()

    /** True from the moment a touch is recognised as a glide until it lifts. */
    var isSwiping by mutableStateOf(false)
        private set

    /** Best guess so far, shown live while the finger is still down. */
    var preview by mutableStateOf<String?>(null)
        private set

    /**
     * Bumped for every point added to [path]. The trail renderer reads it inside
     * the draw phase, so a moving finger repaints the trail without ever
     * invalidating composition or layout.
     */
    var trailVersion by mutableIntStateOf(0)
        private set

    /** Ranked results of a completed gesture, best first. Reassigned per gesture. */
    var onResult: (List<String>) -> Unit = {}

    /** Fired once per gesture, when it is first recognised as a glide. */
    var onRecognized: () -> Unit = {}

    /**
     * A recognised gesture whose path came out shorter than the decodable floor:
     * that was a drifting tap, not a word. [startKey] is the letter the touch
     * began on; the keyboard commits that letter, standing in for the tap the
     * swipe machinery took over when it consumed the touch's events.
     */
    var onShortGesture: (startKey: Int) -> Unit = {}

    private var gestureStartKey = -1
    private var previewJob: Job? = null
    private var lastPreviewAt = 0L

    /**
     * Decode steps queued by [finish] and [runAfterPendingDecodes], drained one
     * at a time by [pump].
     *
     * A decode costs ~75 ms on a mid-range phone (longer on low-end ones) and
     * the next gesture can lift before the previous decode has finished.
     * Cancelling the running job on every finish -- as the old code did --
     * dropped the first word outright, and nothing otherwise ordered a key tap
     * against a pending decode, so results could overtake each other and a tap
     * could commit before the word it followed. Every step now lands in this
     * queue in gesture order; [pump] delivers result N before N+1 even starts.
     */
    private val pendingSteps = ConcurrentLinkedQueue<suspend () -> Unit>()

    /**
     * The chain currently draining [pendingSteps], or null.
     *
     * Holding the Job rather than a boolean makes the release race-safe: a
     * chain cancelled by [reset] can wake long after a newer chain has taken
     * over (its decode thread stops whenever the stale computation stops), and
     * only the owner must release the slot -- a plain boolean would let the
     * stale chain wrongly release the new one's claim, and two live chains
     * would then drain the queue out of order.
     */
    private val chainOwner = AtomicReference<Job?>(null)

    override fun onTouchDown(position: Offset, startKey: Int, timeMillis: Long) {
        previewJob?.cancel()
        previewJob = null
        gestureStartKey = startKey
        path.clear()
        path.add(position.x, position.y, timeMillis)
        preview = null
        lastPreviewAt = timeMillis
    }

    override fun onTouchMove(position: Offset, timeMillis: Long) {
        if (!path.add(position.x, position.y, timeMillis)) return
        if (!isSwiping) return
        trailVersion++
        updatePreview(timeMillis)
    }

    override fun onSwipeRecognized() {
        isSwiping = true
        trailVersion++
        onRecognized()
    }

    override fun onTouchUp(position: Offset, timeMillis: Long) {
        if (isSwiping) {
            // Ride the lift-off point, with its timestamp, into the decode: a
            // pause on the final key is otherwise lost, which is exactly the
            // timing cue that separates "too" from "to".
            path.addLiftoff(position.x, position.y, timeMillis)
        }
        finish(decode = true)
    }

    override fun onTouchCancel() = finish(decode = false)

    /** Drops any in-flight gesture, e.g. when the keyboard layout changes. */
    fun cancel() = finish(decode = false)

    /**
     * Drops the gesture in flight *and* everything queued behind it -- the
     * running decode, any decode waiting its turn, and any action parked via
     * [runAfterPendingDecodes] -- so a word decoded for the previous field is
     * never committed into the next. [cancel] keeps a finished gesture's decode
     * alive on purpose.
     */
    fun reset() {
        // The chain releases its own slot in its finally -- only while it is
        // still the owner -- so no flag touch is needed here. Cancelling is
        // what stops a queued decode's result from being delivered.
        chainOwner.get()?.cancel()
        pendingSteps.clear()
        finish(decode = false)
    }

    private fun finish(decode: Boolean) {
        previewJob?.cancel()
        previewJob = null

        val wasSwiping = isSwiping
        // One floor for both decoders, applied before either runs. Recognition
        // already fires for a wander of a few pixels, the neural path would
        // happily decode from two points, and only the geometric scorer had a
        // minimum of its own: a trace shorter than one MIN_TRACE_KEY_WIDTHS of
        // path length is a drifting tap, not a word, whatever decoded it.
        val tooShort = decode && wasSwiping &&
            path.length < geometry.keyWidth * SwipeConstants.MIN_TRACE_KEY_WIDTHS
        val shouldDecode = decode && wasSwiping && !tooShort

        val raw = if (shouldDecode) path.snapshot() else null
        val sampled = if (shouldDecode) path.sample(SwipeDecoder.SAMPLES) else null
        val keyMap = if (sampled != null) geometry.snapshot() else null

        path.clear()
        isSwiping = false
        preview = null
        trailVersion++

        // A recognised gesture this short never reaches a decoder, so a whole
        // word can no longer come out of it. The tap itself is gone -- the
        // swipe consumed the touch after recognition -- so hand the starting
        // key back to the keyboard, which commits its letter.
        if (tooShort) onShortGesture(gestureStartKey)

        if (raw == null || sampled == null || keyMap == null) return

        pendingSteps.add {
            val words = withContext(Dispatchers.Default) {
                rank(raw, sampled, keyMap, MAX_SUGGESTIONS)
            }
            if (words.isNotEmpty()) onResult(words)
        }
        pump()
    }

    /**
     * Drains [pendingSteps] one step at a time, so result N is always delivered
     * to [onResult] before N+1 is even computed and at most one chain exists.
     * A step enqueued while a chain is running is picked up by the running
     * chain or, if it lands during the slot handover, restarts the chain.
     */
    private fun pump() {
        while (pendingSteps.isNotEmpty()) {
            val owner = chainOwner.get()
            if (owner != null && owner.isActive) return
            // A dead (cancelled) owner has not released its slot yet; the
            // CAS replaces it. Losing the CAS means another thread (in
            // practice another Unconfined resumption) just claimed it.
            if (chainOwner.compareAndSet(owner, startChain())) return
        }
    }

    private fun startChain(): Job {
        return scope.launch {
            try {
                while (true) {
                    val step = pendingSteps.poll() ?: break
                    step()
                }
            } finally {
                chainOwner.compareAndSet(coroutineContext[Job], null)
            }
            // An enqueue landing between the last poll and the slot release
            // would otherwise wait for the next gesture to restart the chain.
            if (pendingSteps.isNotEmpty()) pump()
        }
    }

    /**
     * True while a finished gesture still has a decode in flight or waiting
     * behind one. Key taps that must not outrun a pending word (see the queue
     * comment) check this via [runAfterPendingDecodes].
     */
    val hasPendingDecode: Boolean
        get() = pendingSteps.isNotEmpty() || chainOwner.get()?.isActive == true

    /**
     * Runs [action] on the scope's thread once nothing waits ahead of it:
     * immediately when there is no pending decode, otherwise just after the
     * last pending result has been delivered -- or dropped by [reset].
     */
    fun runAfterPendingDecodes(action: () -> Unit) {
        if (!hasPendingDecode) {
            action()
            return
        }
        pendingSteps.add { action() }
        pump()
    }

    /**
     * Refreshes the live preview, throttled so a fast finger cannot queue up
     * decodes faster than they complete. Uses the same full decode as lift-off,
     * so the preview is literally "the word you would get if you let go now".
     */
    private fun updatePreview(nowMillis: Long) {
        if (nowMillis - lastPreviewAt < PREVIEW_INTERVAL_MS) return
        if (previewJob?.isActive == true) return
        lastPreviewAt = nowMillis

        val sampled = path.sample(SwipeDecoder.SAMPLES) ?: return
        val keyMap = geometry.snapshot()
        previewJob = scope.launch {
            val words = withContext(Dispatchers.Default) {
                // Geometric decoder for the preview, deliberately.
                //
                // The network costs ~75ms per gesture on a mid-range phone
                // against the geometric decoder's ~0.1ms. Running the network
                // on every preview tick would keep a core busy for the whole
                // gesture for a hint that is about to be replaced anyway. The
                // preview is a guess; the word committed on lift-off is the
                // network's, and that is the one that has to be right.
                SwipeDecoder.decode(sampled, keyMap, dictionary, 1)
            }
            if (isSwiping) preview = words.firstOrNull()
        }
    }

    /**
     * Neural decode, falling back to the geometric decoder if the model is
     * absent or declines to produce anything.
     *
     * Both paths are given the same gesture; they simply read different things
     * out of it. The network sees the raw timestamped points -- it needs the
     * timing -- while the geometric scorer wants the arc-length resample that
     * makes its shape matching speed-invariant.
     */
    private fun rank(
        raw: SwipeTrace?,
        sampled: SampledSwipe?,
        keyMap: SwipeKeyMap,
        maxResults: Int
    ): List<String> {
        val model = neural
        if (model != null && raw != null) {
            val words = model.decode(raw, keyMap, maxResults)
            if (words.isNotEmpty()) return words
        }
        if (sampled == null) return emptyList()
        return SwipeDecoder.decode(sampled, keyMap, dictionary, maxResults)
    }

    companion object {
        const val MAX_SUGGESTIONS = SwipeConstants.MAX_SUGGESTIONS

        private const val PREVIEW_INTERVAL_MS = SwipeConstants.PREVIEW_INTERVAL_MS
    }
}
