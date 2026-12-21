package melox.playback

import melox.library.PlaylistTrackOccurrence
import melox.model.SearchSong
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import org.json.JSONObject

private val SavedPlaylistRevision = Regex("[0-9a-f]{64}")

internal fun validLocalPlaylistOccurrence(song: SearchSong, row: PlaylistTrackOccurrence): Boolean =
    row.playlist.source == MusicSource.Local &&
        row.track.source == MusicSource.Local && song.providerTrack?.id == row.track &&
        row.playlist.value.isNotBlank() && row.playlist.value.length <= 1024 &&
        row.ordinal >= 0 && row.ordinal < row.matchingCount &&
        SavedPlaylistRevision.matches(row.membershipRevision)

/** A malformed or mixed list may still play, but never supplies guessed provenance. */
internal fun vettedLocalPlaylistOccurrences(
    songs: List<SearchSong>, rows: List<PlaylistTrackOccurrence?>,
): List<PlaylistTrackOccurrence?> {
    if (rows.isEmpty() || rows.size != songs.size) return emptyList()
    val first = rows.firstOrNull() ?: return emptyList()
    if (rows.any { it == null || it.playlist != first.playlist || it.membershipRevision != first.membershipRevision } ||
        rows.toSet().size != rows.size
    ) return emptyList()
    if (rows.indices.any { !validLocalPlaylistOccurrence(songs[it], requireNotNull(rows[it])) }) return emptyList()
    return rows.toList()
}

/** Bind the local-only row token to the exact track already restored for this queue entry. */
internal fun localPlaylistOccurrenceToJson(row: PlaylistTrackOccurrence): JSONObject = JSONObject()
    .put("playlist", row.playlist.value).put("track", row.track.value).put("ordinal", row.ordinal)
    .put("count", row.matchingCount).put("revision", row.membershipRevision)

internal fun localPlaylistOccurrenceFromJson(value: JSONObject?, song: SearchSong): PlaylistTrackOccurrence? {
    value ?: return null
    val track = song.providerTrack?.id ?: return null
    if (track.source != MusicSource.Local) return null
    val playlist = value.opt("playlist") as? String ?: return null
    if (value.opt("track") != track.value) return null
    val ordinal = value.opt("ordinal") as? Int ?: return null
    val count = value.opt("count") as? Int ?: return null
    val revision = value.opt("revision") as? String ?: return null
    return runCatching { PlaylistTrackOccurrence(MusicResourceId(MusicSource.Local, playlist), track, ordinal, count, revision) }
        .getOrNull()?.takeIf { validLocalPlaylistOccurrence(song, it) }
}
