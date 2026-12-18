package melox.music.provider

import melox.music.model.MusicPlaylistDetail
import melox.music.model.MusicPlaylistSummary
import melox.music.model.MusicTrack
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Do not infer "not liked" from a partial first page or silently truncated library. */
internal suspend fun PlaylistCapability.containsNativeTrack(playlist: MusicPlaylistSummary, track: MusicTrack): Boolean {
    require(playlist.id.source == track.id.source)
    var count = 0L
    val signatures = mutableSetOf<List<String>>()
    for (page in 1..1_000) {
        currentCoroutineContext().ensureActive()
        val loaded = playlistDetail(playlist, page, 100)
        if (loaded.tracks.any { it.id == track.id }) return true
        val ids = loaded.tracks.map { it.id.value }
        if (ids.isNotEmpty()) check(signatures.add(ids)) { "音源重复返回同一页，无法确认喜爱状态" }
        count += ids.size
        if (loaded.total != null && count >= loaded.total) return false
        check(ids.isNotEmpty() || loaded.total == null) { "喜爱曲库尚未完整读取，未更改喜爱状态" }
        if (ids.isEmpty() || loaded.total == null && ids.size < 100) return false
    }
    error("喜爱曲库过大，尚未完整读取，未更改喜爱状态")
}

/** Bound incomplete or looping providers without throwing away legitimate repeated playlist memberships. */
suspend fun PlaylistCapability.loadAllPlaylistTracks(playlist: MusicPlaylistSummary, pageSize: Int = 200): MusicPlaylistDetail {
    val size = pageSize.coerceIn(1, 200)
    val first = playlistDetail(playlist, page = 1, pageSize = size)
    val tracks = first.tracks.toMutableList()
    var target = listOfNotNull(first.total, first.summary.trackCount?.toLong(), playlist.trackCount?.toLong()).filter { it > 0L }.maxOrNull()
    var lastSize = first.tracks.size
    val seenPages = hashSetOf(first.tracks.map { it.id })
    for (page in 2..100) {
        currentCoroutineContext().ensureActive()
        if (lastSize == 0 || target?.let { tracks.size >= it } == true) break
        val next = playlistDetail(playlist, page = page, pageSize = size)
        lastSize = next.tracks.size
        if (lastSize == 0 || !seenPages.add(next.tracks.map { it.id })) break
        target = listOfNotNull(target, next.total, next.summary.trackCount?.toLong()).maxOrNull()
        // Different playlist memberships can legitimately contain the same track.
        tracks += next.tracks
    }
    return first.copy(summary = first.summary.copy(trackCount = tracks.size), tracks = tracks,
        total = maxOf(target ?: 0L, tracks.size.toLong()).takeIf { it > 0L })
}
