package melox.library

import melox.model.SearchSong
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource

/** Do not match by title, a legacy hash, or a bare provider-local string. */
fun SearchSong.playlistTrackIdentity(): MusicResourceId? =
    providerTrack?.id ?: id.takeIf { it > 0 }?.let { MusicResourceId(MusicSource.Netease, it.toString()) }

sealed interface PlaylistLocation {
    data object NoTrack : PlaylistLocation
    data object OutsideList : PlaylistLocation
    data object HiddenByFilter : PlaylistLocation
    data class VisibleRow(val rowIndex: Int) : PlaylistLocation
}

fun findPlaylistLocation(
    track: MusicResourceId?,
    all: List<SearchSong>,
    visible: List<SearchSong>,
): PlaylistLocation {
    val id = track ?: return PlaylistLocation.NoTrack
    val row = visible.indexOfFirst { it.playlistTrackIdentity() == id }
    if (row >= 0) return PlaylistLocation.VisibleRow(row)
    return if (all.any { it.playlistTrackIdentity() == id }) PlaylistLocation.HiddenByFilter else PlaylistLocation.OutsideList
}

/** Playlist tracks follow header, optional existing operation status, and a divider. */
fun playlistTrackListIndex(row: Int, hasStatusRow: Boolean): Int {
    require(row >= 0)
    return row + if (hasStatusRow) 3 else 2
}
