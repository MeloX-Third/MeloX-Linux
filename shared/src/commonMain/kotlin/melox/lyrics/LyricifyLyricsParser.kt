package melox.lyrics

/**
 * MeloX Android's Lyricify Lines and Syllable formats, using absolute milliseconds.
 * Format reference: WXRIW/Lyricify-Lyrics-Helper (Apache-2.0).
 */
internal object LyricifyLyricsParser {
    private val lineTiming = Regex("^\\[(-?\\d{1,9}),(-?\\d{1,9})](.*)$")
    private val syllableLine = Regex("^\\[([0-8])](.*)$")
    private val wordTiming = Regex("\\((\\d{1,9}),(\\d{1,9})\\)")
    private val offsetTag = Regex("(?im)^\\[offset:([+-]?\\d{1,9})][ \\t]*$")
    private val placeholderLines = setOf("纯音乐请欣赏", "纯音乐请您欣赏", "纯音乐",
        "純音樂請欣賞", "純音樂請您欣賞", "純音樂", "暂无歌词", "暫無歌詞",
        "此歌曲暂无歌词", "此歌曲暫無歌詞", "此歌曲为没有填词的纯音乐请您欣赏",
        "此歌曲为没有填词的纯音乐请欣赏", "此歌曲為沒有填詞的純音樂請您欣賞",
        "此歌曲為沒有填詞的純音樂請欣賞", "此歌曲为dj舞曲请您欣赏", "此歌曲为没有填词的dj舞曲请您欣赏")

    fun parseLines(value: String): LyricsDocument {
        val offset = offset(value)
        val lines = value.lineSequence().mapNotNull { raw ->
            val match = lineTiming.matchEntire(raw.trim()) ?: return@mapNotNull null
            val start = match.groupValues[1].toLong()
            val end = match.groupValues[2].toLong()
            val text = match.groupValues[3].trim()
            if (end < start || !hasLyrics(text)) return@mapNotNull null
            LyricLine(start - offset, end - start, text, timingKind = LyricTimingKind.LineSynchronized)
        }.sortedBy { it.timeMs }.toList()
        return LyricsDocument(lines, quality = LyricQuality.LineSynchronized, pseudoTimingAllowed = false)
    }

    fun parseSyllable(value: String): LyricsDocument {
        val offset = offset(value)
        val lines = mutableListOf<LyricLine>()
        val backing = mutableListOf<LyricAccompaniment>()
        fun finishBacking() {
            if (backing.isEmpty()) return
            lines[lines.lastIndex] = lines.last().copy(accompaniment = backing.toList())
            backing.clear()
        }
        for (raw in value.lineSequence()) {
            val match = syllableLine.matchEntire(raw.trim()) ?: continue
            val properties = match.groupValues[1].toInt()
            val body = match.groupValues[2]
            // Scan bounded numeric delimiters, not one unbounded wildcard search per character.
            var begin = 0
            val words = wordTiming.findAll(body).map { word ->
                val start = word.groupValues[1].toLong() - offset
                val duration = word.groupValues[2].toLong()
                val text = body.substring(begin, word.range.first)
                begin = word.range.last + 1
                LyricSyllable(text, start, start + duration)
            }.toList()
            if (words.isEmpty()) continue
            val text = words.joinToString("") { it.text }
            if (!hasLyrics(text)) continue
            val start = words.minOf { it.startTimeMs }
            val end = words.maxOf { it.endTimeMs }
            val agent = when (properties % 3) {
                1 -> LyricAgent("left", "", LyricAgentAlignment.Normal)
                2 -> LyricAgent("right", "", LyricAgentAlignment.Flipped)
                else -> null
            }
            if (properties >= 6 && lines.isNotEmpty()) {
                backing += LyricAccompaniment(start, end - start, text, words, agent = agent)
            } else {
                finishBacking()
                lines += LyricLine(start, end - start, text, syllables = words, agent = agent)
            }
        }
        finishBacking()
        return LyricsDocument(lines.sortedBy { it.timeMs }, quality = LyricQuality.WordSynchronized,
            pseudoTimingAllowed = false)
    }

    private fun offset(value: String): Long = offsetTag.find(value)?.groupValues?.get(1)?.toLong() ?: 0
    private fun hasLyrics(text: String): Boolean =
        text.isNotBlank() && text.filter { it.isLetterOrDigit() }.lowercase() !in placeholderLines
}
