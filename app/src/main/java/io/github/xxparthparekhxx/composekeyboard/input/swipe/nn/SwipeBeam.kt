package io.github.xxparthparekhxx.composekeyboard.input.swipe.nn

import io.github.xxparthparekhxx.composekeyboard.input.swipe.SwipeConstants
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow

/**
 * Lexicon trie plus CTC prefix beam search.
 *
 * Two things earn their keep here.
 *
 * **Blank semantics decide doubled letters.** Extending a prefix by the letter
 * it already ends with is only permitted out of the blank-ending probability
 * mass. So "putt" scores well only if the network actually emitted a blank
 * between the two t's — which it does when the finger dwelt on the key. The
 * geometric decoder cannot represent this distinction at all: "put" and "putt"
 * trace the same path through the same keys, and no amount of shape matching
 * separates them. Timing is the only evidence there is, and this is where it
 * gets used.
 *
 * **Length-aware pruning.** Log-probability only ever decreases as a prefix
 * grows, so a plain top-k beam quietly strangles long words in favour of short
 * ones that have not yet paid for their remaining letters. Pruning on
 * `s / depth^gamma + beta * depth` compensates for that bias.
 *
 * The trie is built once per dictionary load. Search allocates nothing.
 */
class SwipeBeam(
    /** Word for each terminal node, parallel to [nodeWord]. */
    private val words: Array<String>,
    private val wordScore: IntArray,
    /**
     * Word → index into [words], for [bumpScore]. Built by [build], which runs
     * off the main thread: [bumpScore] fires there for almost every word the
     * user types, and a 150k-entry map does not belong in that path.
     */
    private val wordIndex: Map<String, Int>,
    private val childStart: IntArray,
    private val childLetter: ByteArray,
    private val childNode: IntArray,
    private val nodeWord: IntArray,
    /** For each word index, the next word sharing the same terminal node (-1 = end of chain). */
    private val nextSameNode: IntArray,
    private val nodeDepth: ByteArray,
    private val nodeLast: ByteArray
) {

    private val nodeCount = nodeWord.size

    /** Number of words in the trie. */
    val wordCount: Int get() = words.size

    // Open-addressed map from node id to slot in the frontier being built.
    private var capacity = 1 shl 14
    private var mapKey = IntArray(capacity) { -1 }
    private var mapSlot = IntArray(capacity)

    private var curNode = IntArray(MAX_FRONTIER)
    private var curBlank = FloatArray(MAX_FRONTIER)
    private var curNon = FloatArray(MAX_FRONTIER)
    private var curSize = 0

    private var nxtNode = IntArray(MAX_FRONTIER)
    private var nxtBlank = FloatArray(MAX_FRONTIER)
    private var nxtNon = FloatArray(MAX_FRONTIER)
    private var nxtSize = 0

    private val order = IntArray(MAX_FRONTIER)
    private val pruneScore = FloatArray(MAX_FRONTIER)

    /**
     * @param emissions log emissions, [t * 27 + k], blank at index 26.
     * @param out receives the best words, highest score first.
     * @return how many entries of [out] were filled.
     */
    fun search(
        emissions: FloatArray,
        beamWidth: Int,
        out: Array<String?>,
        outScore: FloatArray,
        gammaPrune: Float = GAMMA_PRUNE,
        betaPrune: Float = BETA_PRUNE,
        gammaScore: Float = GAMMA_SCORE,
        lambdaFreq: Float = LAMBDA_FREQ,
        betaLen: Float = BETA_LEN
    ): Int {
        curSize = 1
        curNode[0] = 0
        curBlank[0] = 0f
        curNon[0] = NEG_INF

        val steps = emissions.size / STRIDE
        for (t in 0 until steps) {
            val base = t * STRIDE
            val lpBlank = emissions[base + ALPHABET]
            clearMap()
            nxtSize = 0

            for (i in 0 until curSize) {
                val node = curNode[i]
                val pb = curBlank[i]
                val pnb = curNon[i]
                val total = logAddExp(pb, pnb)
                val last = nodeLast[node].toInt()

                // stay put, emitting blank
                push(node, total + lpBlank, NEG_INF)

                // repeat the final letter with no blank between
                if (last >= 0) push(node, NEG_INF, pnb + emissions[base + last])

                var c = childStart[node]
                val end = childStart[node + 1]
                while (c < end) {
                    val letter = childLetter[c].toInt()
                    // a repeat may only grow out of blank-ending mass
                    val src = if (letter == last) pb else total
                    if (src > NEG_INF_HALF) {
                        push(childNode[c], NEG_INF, src + emissions[base + letter])
                    }
                    c++
                }
            }

            prune(beamWidth, gammaPrune, betaPrune)
        }

        return collect(out, outScore, gammaScore, lambdaFreq, betaLen)
    }

    /**
     * Updates a word already in this trie to a new frequency score, in place.
     *
     * The score only ever feeds [collect]'s `lambdaFreq * wordScore[wi]` term
     * at read time, so writing the array directly is enough — no node, child,
     * or word-selection state depends on it after [build] has run. That is
     * what makes this safe (and cheap) without rebuilding the trie: a reused
     * word's learning boost can reach the beam the same session it happens,
     * rather than waiting for the next full rebuild.
     *
     * Returns false when [word] is not part of this beam (not yet promoted
     * into the lexicon, or the beam predates it) — a normal, silent no-op.
     */
    fun bumpScore(word: String, newScore: Int): Boolean {
        val i = wordIndex[word] ?: return false
        wordScore[i] = newScore
        return true
    }

    private fun push(node: Int, pb: Float, pnb: Float) {
        var h = (node * -0x61c88647) ushr 18 and (capacity - 1)
        while (true) {
            val k = mapKey[h]
            if (k == node) {
                val s = mapSlot[h]
                nxtBlank[s] = logAddExp(nxtBlank[s], pb)
                nxtNon[s] = logAddExp(nxtNon[s], pnb)
                return
            }
            if (k == -1) {
                if (nxtSize >= MAX_FRONTIER) return    // frontier full; drop the tail
                mapKey[h] = node
                mapSlot[h] = nxtSize
                nxtNode[nxtSize] = node
                nxtBlank[nxtSize] = pb
                nxtNon[nxtSize] = pnb
                nxtSize++
                return
            }
            h = (h + 1) and (capacity - 1)
        }
    }

    private fun clearMap() = java.util.Arrays.fill(mapKey, -1)

    private fun prune(beamWidth: Int, gammaPrune: Float, betaPrune: Float) {
        if (nxtSize <= beamWidth) {
            swapFrontiers(nxtSize)
            return
        }
        for (i in 0 until nxtSize) {
            val d = nodeDepth[nxtNode[i]].toInt()
            val s = logAddExp(nxtBlank[i], nxtNon[i])
            val denom = if (d < 1) 1f else d.toFloat().pow(gammaPrune)
            pruneScore[i] = s / denom + betaPrune * d
            order[i] = i
        }
        // partial selection: only the top `beamWidth` need to be in order
        selectTop(beamWidth)
        val keep = beamWidth
        for (i in 0 until keep) {
            val src = order[i]
            curNode[i] = nxtNode[src]
            curBlank[i] = nxtBlank[src]
            curNon[i] = nxtNon[src]
        }
        curSize = keep
    }

    /**
     * Put the [k] highest-scoring candidates into `order[0 until k]`.
     *
     * A bounded min-heap rather than a selection sort: the frontier runs to a
     * few thousand entries every timestep, so O(n log k) beats O(n*k) by more
     * than an order of magnitude and keeps pruning off the critical path.
     * The k survivors come out unordered, which is fine — the next round
     * re-scores them all anyway.
     */
    private fun selectTop(k: Int) {
        for (i in 0 until k) order[i] = i
        // heapify the first k on pruneScore, smallest at the root
        for (i in k / 2 - 1 downTo 0) siftDown(i, k)
        for (i in k until nxtSize) {
            if (pruneScore[i] > pruneScore[order[0]]) {
                order[0] = i
                siftDown(0, k)
            }
        }
    }

    private fun siftDown(start: Int, size: Int) {
        var root = start
        while (true) {
            val left = 2 * root + 1
            if (left >= size) return
            var child = left
            val right = left + 1
            if (right < size && pruneScore[order[right]] < pruneScore[order[left]]) child = right
            if (pruneScore[order[child]] >= pruneScore[order[root]]) return
            val tmp = order[root]; order[root] = order[child]; order[child] = tmp
            root = child
        }
    }

    private fun swapFrontiers(size: Int) {
        var t: IntArray = curNode; curNode = nxtNode; nxtNode = t
        var f: FloatArray = curBlank; curBlank = nxtBlank; nxtBlank = f
        f = curNon; curNon = nxtNon; nxtNon = f
        curSize = size
    }

    private fun collect(
        out: Array<String?>, outScore: FloatArray,
        gammaScore: Float, lambdaFreq: Float, betaLen: Float
    ): Int {
        var n = 0
        for (i in 0 until curSize) {
            // Every spelling that shares this terminal node is a candidate; rank
            // them together so "were" can still beat "we're" when the evidence
            // says so (B1).
            var wi = nodeWord[curNode[i]]
            while (wi >= 0) {
                val word = words[wi]
                val len = word.length
                val ctc = logAddExp(curBlank[i], curNon[i])
                val score = ctc / len.toFloat().pow(gammaScore) +
                    lambdaFreq * wordScore[wi] + betaLen * len

                // insertion sort into the fixed-size result window
                if (n < out.size) {
                    var j = n++
                    while (j > 0 && outScore[j - 1] < score) {
                        outScore[j] = outScore[j - 1]; out[j] = out[j - 1]; j--
                    }
                    outScore[j] = score; out[j] = word
                } else if (score > outScore[n - 1]) {
                    var j = n - 1
                    while (j > 0 && outScore[j - 1] < score) {
                        outScore[j] = outScore[j - 1]; out[j] = out[j - 1]; j--
                    }
                    outScore[j] = score; out[j] = word
                }
                wi = nextSameNode[wi]
            }
        }
        return n
    }

    private fun logAddExp(a: Float, b: Float): Float {
        if (a <= NEG_INF_HALF) return b
        if (b <= NEG_INF_HALF) return a
        return if (a > b) a + ln(1f + exp(b - a)) else b + ln(1f + exp(a - b))
    }

    companion object {
        const val ALPHABET = 26
        const val STRIDE = ALPHABET + 1
        const val NEG_INF = -1e30f
        private const val NEG_INF_HALF = -1e29f
        private const val MAX_FRONTIER = SwipeConstants.MAX_FRONTIER

        // Tuned on the dev split by ml/tools/tune_scoring.py.
        const val GAMMA_PRUNE = SwipeConstants.GAMMA_PRUNE
        const val BETA_PRUNE = SwipeConstants.BETA_PRUNE
        const val GAMMA_SCORE = SwipeConstants.GAMMA_SCORE
        const val LAMBDA_FREQ = SwipeConstants.LAMBDA_FREQ
        const val BETA_LEN = SwipeConstants.BETA_LEN

        /**
         * Builds the compact trie. Children live in one flat array indexed by
         * [childStart], so walking a node's edges is a contiguous scan.
         *
         * Construction uses a linked edge list over growable primitive arrays
         * instead of `Array<IntArray>` per node — the latter peaked around
         * 70 MB for a 150k-word lexicon because every child append copied a
         * tiny array. The finished beam is a handful of packed arrays.
         */
        fun build(words: List<String>, scores: IntArray): SwipeBeam {
            var nodeCap = 1 shl 16
            var firstChild = IntArray(nodeCap) { -1 }
            var wordAt = IntArray(nodeCap) { -1 }
            var depth = ByteArray(nodeCap)
            var last = ByteArray(nodeCap) { (-1).toByte() }
            // Indexed by word, not by node: a word's next spelling on the same path.
            val nextSameNode = IntArray(words.size) { -1 }
            var nodeCount = 1

            var edgeCap = 1 shl 16
            var edgeLetter = ByteArray(edgeCap)
            var edgeNode = IntArray(edgeCap)
            var edgeNext = IntArray(edgeCap) { -1 }
            var edgeCount = 0

            fun growNodes() {
                val n = nodeCap * 2
                firstChild = firstChild.copyOf(n).also { java.util.Arrays.fill(it, nodeCap, n, -1) }
                wordAt = wordAt.copyOf(n).also { java.util.Arrays.fill(it, nodeCap, n, -1) }
                depth = depth.copyOf(n)
                last = last.copyOf(n).also { java.util.Arrays.fill(it, nodeCap, n, (-1).toByte()) }
                nodeCap = n
            }

            fun growEdges() {
                val n = edgeCap * 2
                edgeLetter = edgeLetter.copyOf(n)
                edgeNode = edgeNode.copyOf(n)
                edgeNext = edgeNext.copyOf(n).also { java.util.Arrays.fill(it, edgeCap, n, -1) }
                edgeCap = n
            }

            fun findChild(parent: Int, letter: Int): Int {
                var e = firstChild[parent]
                while (e >= 0) {
                    if (edgeLetter[e].toInt() == letter) return edgeNode[e]
                    e = edgeNext[e]
                }
                return -1
            }

            fun addChild(parent: Int, letter: Int, child: Int) {
                if (edgeCount >= edgeCap) growEdges()
                val e = edgeCount++
                edgeLetter[e] = letter.toByte()
                edgeNode[e] = child
                edgeNext[e] = firstChild[parent]
                firstChild[parent] = e
            }

            for ((wi, w) in words.withIndex()) {
                var node = 0
                var d = 0
                for (ch in w) {
                    if (ch < 'a' || ch > 'z') continue
                    val letter = ch - 'a'
                    var next = findChild(node, letter)
                    if (next < 0) {
                        if (nodeCount >= nodeCap) growNodes()
                        next = nodeCount++
                        depth[next] = (d + 1).toByte()
                        last[next] = letter.toByte()
                        addChild(node, letter, next)
                    }
                    node = next
                    d++
                }
                if (node != 0) {
                    // Chain every spelling at this terminal node so the beam can rank
                    // them all instead of keeping only the highest-scored spelling.
                    nextSameNode[wi] = wordAt[node]
                    wordAt[node] = wi
                }
            }

            val childCount = IntArray(nodeCount)
            for (n in 0 until nodeCount) {
                var edge = firstChild[n]
                var c = 0
                while (edge >= 0) {
                    c++
                    edge = edgeNext[edge]
                }
                childCount[n] = c
            }

            val start = IntArray(nodeCount + 1)
            for (i in 0 until nodeCount) start[i + 1] = start[i] + childCount[i]
            val cl = ByteArray(start[nodeCount])
            val cn = IntArray(start[nodeCount])
            for (i in 0 until nodeCount) {
                var slot = start[i + 1]
                var edge = firstChild[i]
                while (edge >= 0) {
                    slot--
                    cl[slot] = edgeLetter[edge]
                    cn[slot] = edgeNode[edge]
                    edge = edgeNext[edge]
                }
            }

            return SwipeBeam(
                words.toTypedArray(),
                scores,
                HashMap<String, Int>(words.size).apply {
                    for (i in words.indices) put(words[i], i)
                },
                start,
                cl,
                cn,
                wordAt.copyOf(nodeCount),
                nextSameNode,
                depth.copyOf(nodeCount),
                last.copyOf(nodeCount)
            )
        }
    }
}
