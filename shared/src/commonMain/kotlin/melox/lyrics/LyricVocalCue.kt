package melox.lyrics

/** Own clock for an accompanying part; no dependence on the lead row's highlight. */
enum class LyricVocalPhase { Hidden, Preview, Singing, Tail }

class LyricVocalCue private constructor(
    val display: LyricLine,
    val startsBeforeLead: Boolean,
    val startMs: Long,
    val endMs: Long,
) {
    private val visibleFrom = (startMs - 600L).coerceAtLeast(0L)
    private val visibleThrough = endMs.saturatingAdd(600L)

    fun phaseAt(positionMs: Long): LyricVocalPhase = when {
        positionMs < visibleFrom || positionMs > visibleThrough -> LyricVocalPhase.Hidden
        positionMs < startMs -> LyricVocalPhase.Preview
        positionMs < endMs -> LyricVocalPhase.Singing
        else -> LyricVocalPhase.Tail
    }

    companion object {
        fun build(vocal: LyricAccompaniment, lead: LyricLine): LyricVocalCue {
            val syllables = vocal.syllables.withOuterBracketsRemoved().filter(LyricSyllable::hasAuthoredTime)
            val start = syllables.authoredStartOr(vocal.timeMs)
            val end = vocalEnd(vocal, syllables, start)
            return LyricVocalCue(
                LyricLine(start, (end - start).coerceAtLeast(1L), vocal.text.withOuterBracketsRemoved(), syllables,
                    translation = vocal.translation, agent = vocal.agent, timingKind = vocal.timingKind),
                start < lead.authoredVocalOnsetMs(), start, end,
            )
        }

        internal fun bounds(vocal: LyricAccompaniment): Pair<Long, Long> {
            val syllables = vocal.syllables.withOuterBracketsRemoved().filter(LyricSyllable::hasAuthoredTime)
            val start = syllables.authoredStartOr(vocal.timeMs)
            return start to vocalEnd(vocal, syllables, start)
        }

        private fun vocalEnd(vocal: LyricAccompaniment, syllables: List<LyricSyllable>, start: Long): Long =
            maxOf(start.saturatingAdd(1L),
                vocal.timeMs.coerceAtLeast(0L).saturatingAdd((vocal.durationMs ?: 0L).coerceAtLeast(1L)),
                syllables.maxOfOrNull(LyricSyllable::endTimeMs) ?: start)
    }
}

fun LyricLine.authoredVocalOnsetMs(): Long = syllables.authoredStartOr(timeMs)

internal fun LyricSyllable.hasAuthoredTime(): Boolean =
    text.isNotBlank() && startTimeMs >= 0 && endTimeMs > startTimeMs

private fun List<LyricSyllable>.authoredStartOr(fallback: Long): Long =
    asSequence().filter(LyricSyllable::hasAuthoredTime).minOfOrNull(LyricSyllable::startTimeMs)
        ?: fallback.coerceAtLeast(0L)

private fun Long.saturatingAdd(nonNegative: Long): Long =
    if (this > Long.MAX_VALUE - nonNegative) Long.MAX_VALUE else this + nonNegative

private fun String.hasOuterBrackets(): Boolean =
    length >= 2 && first() in "(（" && last() in ")）"

private fun String.withOuterBracketsRemoved(): String =
    trim().let { if (it.hasOuterBrackets()) it.substring(1, it.lastIndex).trim() else this }

private fun List<LyricSyllable>.withOuterBracketsRemoved(): List<LyricSyllable> {
    if (!joinToString("") { it.text }.trim().hasOuterBrackets()) return this
    val first = indexOfFirst { it.text.isNotBlank() }
    val last = indexOfLast { it.text.isNotBlank() }
    return mapIndexed { index, syllable ->
        var text = syllable.text
        if (index == first) text = text.trimStart().drop(1)
        if (index == last) text = text.trimEnd().dropLast(1)
        if (text == syllable.text) syllable else syllable.copy(text = text)
    }.filterNot { it.text.isBlank() }
}
