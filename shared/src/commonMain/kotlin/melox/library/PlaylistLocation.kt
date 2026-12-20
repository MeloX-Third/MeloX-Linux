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
    data object ExactOccurrenceUnavailable : PlaylistLocation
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

/**
 * Resolve only authenticated row provenance when a Local playlist contains repeats.
 * A supplied but stale occurrence never turns into a scroll to the first copy.
 * Existing non-Local paths retain their historical source-qualified song lookup.
 */
fun findScopedPlaylistLocation(
    track: MusicResourceId?,
    all: List<SearchSong>,
    visible: List<SearchSong>,
    localPlaylist: MusicResourceId?,
    activeOccurrence: PlaylistTrackOccurrence?,
    allOccurrences: List<PlaylistTrackOccurrence?>,
    visibleOccurrences: List<PlaylistTrackOccurrence?>,
): PlaylistLocation {
    if (localPlaylist?.isLocalPlaylistResource() != true) {
        return findPlaylistLocation(track, all, visible)
    }
    val id = track ?: return PlaylistLocation.NoTrack
    val originalRows = all.indices.filter { all[it].playlistTrackIdentity() == id }
    if (originalRows.isEmpty()) return PlaylistLocation.OutsideList
    if (activeOccurrence == null) {
        return if (originalRows.size == 1) findPlaylistLocation(id, all, visible)
        else PlaylistLocation.ExactOccurrenceUnavailable
    }
    if (activeOccurrence.track != id || activeOccurrence.playlist != localPlaylist ||
        activeOccurrence.matchingCount != originalRows.size ||
        all.size != allOccurrences.size || visible.size != visibleOccurrences.size
    ) return PlaylistLocation.ExactOccurrenceUnavailable
    val originals = originalRows.filter { matchesPlaylistOccurrence(activeOccurrence, allOccurrences[it]) }
    if (originals.size != 1) return PlaylistLocation.ExactOccurrenceUnavailable
    // Every visible copy needs a distinct original token. Otherwise the absence
    // of a token could be bad mapping, not evidence that the filter hid it.
    val known = originalRows.mapNotNull { allOccurrences[it] }.toSet()
    if (known.size != originalRows.size || known.any {
            it.track != id || it.playlist != localPlaylist ||
                it.matchingCount != originalRows.size || it.membershipRevision != activeOccurrence.membershipRevision
        }
    ) return PlaylistLocation.ExactOccurrenceUnavailable
    val visibleRows = visible.indices.filter { visible[it].playlistTrackIdentity() == id }
    val visibleTokens = visibleRows.map { visibleOccurrences[it] }
    if (visibleTokens.toSet().size != visibleTokens.size || visibleTokens.any { it == null || it !in known }) {
        return PlaylistLocation.ExactOccurrenceUnavailable
    }
    val row = visibleRows.singleOrNull { matchesPlaylistOccurrence(activeOccurrence, visibleOccurrences[it]) }
    return if (row == null) PlaylistLocation.HiddenByFilter else PlaylistLocation.VisibleRow(row)
}

/** Playlist tracks follow header, optional existing operation status, and a divider. */
fun playlistTrackListIndex(row: Int, hasStatusRow: Boolean): Int {
    require(row >= 0)
    return row + if (hasStatusRow) 3 else 2
}
