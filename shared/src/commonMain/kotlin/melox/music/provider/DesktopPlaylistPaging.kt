package melox.music.provider

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import melox.music.model.MusicPlaylistDetail
import melox.music.model.MusicPlaylistSummary

/** Older Linux provider contract exposes totals, not membership IDs or hasMore. */
suspend fun PlaylistCapability.loadAllPlaylistTracks(playlist: MusicPlaylistSummary, pageSize: Int = 200): MusicPlaylistDetail {
    val size = pageSize.coerceIn(1, 200)
    val first = playlistDetail(playlist, page = 1, pageSize = size)
    val tracks = first.tracks.toMutableList()
    var target: Long? = first.total ?: first.summary.trackCount?.toLong() ?: playlist.trackCount?.toLong()
    var lastSize = first.tracks.size
    val seenPages = hashSetOf(first.tracks.map { it.id })
    for (page in 2..100) {
        currentCoroutineContext().ensureActive()
        if (lastSize == 0 || (target?.let { tracks.size >= it } ?: (lastSize < size))) break
        val next = playlistDetail(playlist, page = page, pageSize = size)
        lastSize = next.tracks.size
        if (lastSize == 0 || !seenPages.add(next.tracks.map { it.id })) break
        target = listOfNotNull(target, next.total, next.summary.trackCount?.toLong()).maxOrNull()
        // Different playlist memberships can legitimately contain the same track.
        tracks += next.tracks
    }
    return first.copy(tracks = tracks, total = target)
}
