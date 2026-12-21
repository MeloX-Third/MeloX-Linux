package melox.ui.desktop

import java.util.Locale
import melox.model.SearchSong
import melox.music.model.MusicPlaylistSummary
import melox.music.model.MusicSource

internal data class DesktopLocalPlaylistMove(val itemKey: String, val neighborKey: String, val upward: Boolean) {
    fun label(locale: Locale): String = when {
        locale.language == "zh" -> if (upward) "上移" else "下移"
        else -> if (upward) "Move Up" else "Move Down"
    }

    companion object {
        fun failure(locale: Locale): String = if (locale.language == "zh")
            "歌单顺序已变化，请关闭菜单后重试。" else "This playlist changed. Close the menu and try again."
    }
}

/** Use provider keys and the unfiltered local list, never names or legacy bridge hashes. */
internal fun desktopLocalPlaylistMoves(
    playlist: MusicPlaylistSummary?,
    visibleInput: List<SearchSong>,
    picked: SearchSong,
    filter: String,
): List<DesktopLocalPlaylistMove> {
    if (filter.isNotBlank() || playlist?.id?.source != MusicSource.Local) return emptyList()
    val key = picked.localPlaylistKey() ?: return emptyList()
    val keys = visibleInput.map { it.localPlaylistKey() }
    val index = keys.indexOf(key)
    if (index < 0 || keys.lastIndexOf(key) != index) return emptyList()
    return buildList {
        for (delta in listOf(-1, 1)) {
            val neighbor = keys.getOrNull(index + delta) ?: continue
            if (neighbor != key && keys.indexOf(neighbor) == keys.lastIndexOf(neighbor)) {
                add(DesktopLocalPlaylistMove(key, neighbor, delta < 0))
            }
        }
    }
}

private fun SearchSong.localPlaylistKey(): String? =
    providerTrack?.id?.takeIf { it.source == MusicSource.Local }?.value?.takeIf(String::isNotBlank)
