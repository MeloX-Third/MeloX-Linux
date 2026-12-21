package melox.autosync

import kotlin.math.exp
import kotlin.math.ln

/** Standard CTC best path for a fixed transcript; non-alignable transcripts produce no timing. */
internal object CtcForcedAligner {
    data class Span(val startFrame: Int, val endFrame: Int, val score: Double)
    data class Alignment(val spans: List<Span?>, val meanScore: Double, val feasible: Boolean)

    fun align(logProbs: Array<DoubleArray>, targets: List<Int>, blank: Int = 0): Alignment {
        fun unavailable() = Alignment(emptyList(), Double.NEGATIVE_INFINITY, false)
        if (targets.size !in 1..160 || logProbs.size !in 1..620) return unavailable()
        val width = logProbs[0].size
        if (blank !in 0 until width || targets.any { it == blank || it !in 0 until width } ||
            logProbs.any { it.size != width }) return unavailable()

        // Between two adjacent repeated symbols CTC must emit a blank.
        val symbols = IntArray(targets.size * 2 + 1) { state -> if (state % 2 == 0) blank else targets[state / 2] }
        val back = Array(logProbs.size) { ShortArray(symbols.size) { -1 } }
        var score = DoubleArray(symbols.size) { Double.NEGATIVE_INFINITY }
        score[0] = logProbs[0][blank]
        score[1] = logProbs[0][targets[0]]
        for (frame in 1 until logProbs.size) {
            score = DoubleArray(symbols.size) { state ->
                val lower = (state - 2).coerceAtLeast(0)
                var predecessor = state
                for (from in state - 1 downTo lower) {
                    if (from == state - 2 && (symbols[state] == blank || symbols[state] == symbols[from])) continue
                    if (score[from] > score[predecessor]) predecessor = from
                }
                if (score[predecessor].isFinite()) back[frame][state] = predecessor.toShort()
                score[predecessor] + logProbs[frame][symbols[state]]
            }
        }
        val last = symbols.lastIndex
        var state = if (score[last] >= score[last - 1]) last else last - 1
        if (!score[state].isFinite()) return unavailable()

        val first = IntArray(targets.size) { Int.MAX_VALUE }
        val stop = IntArray(targets.size) { -1 }
        val sum = DoubleArray(targets.size)
        for (frame in logProbs.lastIndex downTo 0) {
            if (state % 2 == 1) {
                val index = state / 2
                first[index] = frame
                if (stop[index] < 0) stop[index] = frame
                sum[index] += logProbs[frame][symbols[state]]
            }
            if (frame != 0) {
                state = back[frame][state].toInt()
                if (state < 0) return unavailable()
            }
        }
        if (stop.any { it < 0 }) return unavailable()
        val spans = targets.indices.map { i -> Span(first[i], stop[i], sum[i] / (stop[i] - first[i] + 1)) }
        if (spans.size >= 4 && spans.any { (it.endFrame - it.startFrame + 1) * 2 > logProbs.size }) return unavailable()
        return Alignment(spans, spans.map(Span::score).average(), true)
    }

    fun logSoftmax(logits: FloatArray): DoubleArray {
        val max = logits.max()
        val logTotal = ln(logits.sumOf { exp((it - max).toDouble()) })
        return DoubleArray(logits.size) { logits[it] - max - logTotal }
    }
}
