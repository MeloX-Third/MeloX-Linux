package melox.lyrics

import melox.music.model.MusicResourceId

/** Snapshot of the rows the listener pressed, not another provider document. */
class VisibleLyricShare private constructor(
    val trackId: MusicResourceId,
    val lines: List<LyricLine>,
    val initialIndex: Int,
) {
    fun selectedLines(indices: Set<Int>): List<LyricLine> =
        indices.sorted().mapNotNull(lines::getOrNull)

    fun originalText(indices: Set<Int>, title: String, artists: String): String? {
        val chosen = selectedLines(indices)
        if (chosen.isEmpty()) return null
        return chosen.joinToString("\n") { it.text } + "\n——《$title》 · $artists"
    }

    companion object {
        fun capture(trackId: MusicResourceId, visibleLines: List<LyricLine>, initialIndex: Int): VisibleLyricShare? {
            if (initialIndex !in visibleLines.indices) return null
            return VisibleLyricShare(trackId, visibleLines.toList(), initialIndex)
        }
    }
}
