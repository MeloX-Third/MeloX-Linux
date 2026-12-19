package melox.lyrics

/**
 * A reversible display transform for the Android convention: a whole lyric line
 * enclosed by one pair of parentheses can belong to the prior lead line.
 * It never edits the source file or discovers a provider from a lyric string.
 */
internal fun LyricsDocument.withParenthesizedBackingVocals(): LyricsDocument {
    if (lines.size < 2 || lines.last().timeMs <= lines.first().timeMs) return this
    val output = ArrayList<LyricLine>(lines.size)
    var previousBackingEnd = 0L
    var converted = false
    lines.forEachIndexed { index, line ->
        val lead = output.lastOrNull()
        val body = line.text.parenthesizedBody()
        if (lead != null && body != null && lead.timeMs >= 0L && line.timeMs > lead.timeMs &&
            line.accompaniment.isEmpty()) {
            val leadEnd = maxOf(lead.timeMs.plusLyricDuration(
                lead.durationMs?.takeIf { it > 0L } ?: (line.timeMs - lead.timeMs)),
                lead.syllables.filter(LyricSyllable::hasAuthoredTime).maxOfOrNull { it.endTimeMs } ?: lead.timeMs)
            val start = maxOf(leadEnd, previousBackingEnd,
                lead.accompaniment.maxOfOrNull(LyricTimelineProcessor::accompanimentEndMs) ?: lead.timeMs)
            val duration = line.durationMs?.takeIf { it > 0L }
                ?: lines.getOrNull(index + 1)?.timeMs?.takeIf { it > line.timeMs }?.minus(line.timeMs)
                ?: (line.text.length * 320L).coerceIn(800L, 8_000L)
            val end = line.timeMs.plusLyricDuration(duration)
            if (end > start) {
                val backing = LyricAccompaniment(timeMs = start, durationMs = end - start, text = body,
                    syllables = line.syllables.intoBackingWindow(line.timeMs, start, end),
                    translation = line.translation, romanization = line.romanization,
                    agent = lead.agent, timingKind = line.timingKind)
                output[output.lastIndex] = lead.copy(accompaniment = lead.accompaniment + backing)
                previousBackingEnd = end
                converted = true
                return@forEachIndexed
            }
        }
        output += line
        previousBackingEnd = 0L
    }
    return if (converted) copy(lines = output) else this
}

private fun String.parenthesizedBody(): String? {
    val value = trim()
    if (value.length < 3) return null
    val paired = (value.first() == '(' && value.last() == ')') ||
        (value.first() == '（' && value.last() == '）')
    if (!paired) return null
    // Avoid eating multiple adjacent parentheses, inline lyrics, or nested cues.
    return value.substring(1, value.lastIndex).trim()
        .takeIf { it.isNotBlank() && it.none { char -> char in "()（）" } }
}

internal fun Long.plusLyricDuration(duration: Long): Long =
    coerceAtLeast(0L).let { start ->
        if (start > Long.MAX_VALUE - duration.coerceAtLeast(0L)) Long.MAX_VALUE
        else start + duration.coerceAtLeast(0L)
    }

private fun List<LyricSyllable>.intoBackingWindow(oldStart: Long, start: Long, end: Long): List<LyricSyllable> {
    val wrapped = joinToString("") { it.text }.parenthesizedBody() != null
    val first = indexOfFirst { it.text.isNotBlank() }
    val last = indexOfLast { it.text.isNotBlank() }
    fun move(time: Long): Long = start.plusLyricDuration(if (time < oldStart) 0L else time - oldStart)
    return mapIndexedNotNull { index, syllable ->
        if (!syllable.hasAuthoredTime()) return@mapIndexedNotNull null
        var text = syllable.text
        if (wrapped && index == first) text = text.trimStart().drop(1)
        if (wrapped && index == last) text = text.trimEnd().dropLast(1)
        if (text.isBlank()) return@mapIndexedNotNull null
        val shifted = move(syllable.startTimeMs).coerceIn(start, end - 1L)
        syllable.copy(text = text, startTimeMs = shifted,
            endTimeMs = move(syllable.endTimeMs).coerceIn(shifted + 1L, end))
    }
}
