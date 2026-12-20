package melox.ui.desktop

import java.util.Locale
import melox.download.MeloXDownloadedSong
import melox.download.MeloXLocalDownloadIndexState
import melox.music.model.MusicSource

internal enum class DownloadedCollectionKind { Album, Artist, Playlist }

/** Only already displayed, completed native records; no file, provider credential or URL fields. */
internal data class DownloadedCollectionTrackKey(val source: MusicSource, val id: Long)
/** A local-index locator, not a playback URL, path, credential, or entitlement. */
internal data class DownloadedCollectionTarget(
    val key: DownloadedCollectionTrackKey,
    val completedAt: Long,
    val bytes: Long,
)

internal data class DownloadedCollectionTrack(
    val key: DownloadedCollectionTrackKey,
    val title: String,
    val artist: String,
    val album: String,
    val target: DownloadedCollectionTarget? = null,
)
internal data class DownloadedCollectionKey(
    val kind: DownloadedCollectionKind,
    val source: MusicSource,
    val id: Long?,
    val fallbackName: String = "",
    val fallbackCredit: String = "",
)
internal data class DownloadedCollection(
    val key: DownloadedCollectionKey,
    val title: String,
    val subtitle: String,
    val tracks: List<DownloadedCollectionTrack>,
)

internal fun indexedDownloadedCollections(
    records: List<MeloXDownloadedSong>,
): Map<DownloadedCollectionKind, List<DownloadedCollection>> {
    data class Bucket(
        val name: String,
        val credit: String,
        val tracks: LinkedHashMap<DownloadedCollectionTrackKey, DownloadedCollectionTrack> = linkedMapOf(),
    )
    val groups = linkedMapOf<DownloadedCollectionKey, Bucket>()
    val seen = HashSet<DownloadedCollectionTrackKey>()
    val native = MusicSource.Netease

    fun add(kind: DownloadedCollectionKind, id: Long?, title: String, credit: String, track: DownloadedCollectionTrack) {
        if (title.isEmpty()) return
        // A name-only album is not enough to claim the same release. A playlist has a required ID.
        val key = if (id != null && id > 0) DownloadedCollectionKey(kind, native, id)
        else DownloadedCollectionKey(kind, native, null, title, credit)
        groups.getOrPut(key) { Bucket(title, credit) }.tracks.putIfAbsent(track.key, track)
    }

    for (record in records) {
        val song = record.song
        // The native app index is the only input. Reject an attached foreign provider identity
        // or an inconsistent legacy ID rather than treating it as a native download.
        val id = song.neteaseSongId?.takeIf { it > 0 && it == song.id } ?: continue
        val key = DownloadedCollectionTrackKey(native, id)
        if (record.byteCount <= 0 || !seen.add(key)) continue
        val album = publicDownloadText(song.album)
        val credit = publicDownloadText(song.artists)
        val title = publicDownloadText(song.name)
        val target = record.downloadedAt.takeIf { it > 0 }
            ?.let { DownloadedCollectionTarget(key, it, record.byteCount) }
        val track = DownloadedCollectionTrack(key, title, credit, album, target)
        add(DownloadedCollectionKind.Album, song.albumId, album, credit, track)
        add(DownloadedCollectionKind.Artist, song.artistId, credit.substringBefore(" / "), "", track)
        record.sourcePlaylists.forEach { ref ->
            if (ref.id > 0) add(DownloadedCollectionKind.Playlist, ref.id, publicDownloadText(ref.name), "", track)
        }
    }
    return groups.map { (key, value) -> DownloadedCollection(key, value.name, value.credit, value.tracks.values.toList()) }
        .sortedWith(compareBy<DownloadedCollection> { it.title.lowercase(Locale.ROOT) }
            .thenBy { it.subtitle.lowercase(Locale.ROOT) }.thenBy { it.key.id })
        .groupBy { it.key.kind }
}

/** Re-check the current native index when clicked, and again when drawing the located row. */
internal fun resolveDownloadedCollectionTarget(
    index: MeloXLocalDownloadIndexState,
    records: List<MeloXDownloadedSong>,
    target: DownloadedCollectionTarget,
): MeloXDownloadedSong? {
    if (index.loading || index.issue != null || target.key.source != MusicSource.Netease ||
        target.key.id <= 0 || target.completedAt <= 0 || target.bytes <= 0
    ) return null
    return records.singleOrNull {
        it.song.neteaseSongId == target.key.id && it.song.id == target.key.id && it.byteCount > 0
    }?.takeIf { it.downloadedAt == target.completedAt && it.byteCount == target.bytes }
}

internal data class FilteredDownloadedCollection(val collection: DownloadedCollection, val visibleCount: Int)

internal fun filterDownloadedCollections(
    groups: List<DownloadedCollection>,
    query: String,
): List<FilteredDownloadedCollection> {
    val term = query.trim()
    return groups.mapNotNull { collection ->
        val count = matchingDownloadedTracks(collection, term).size
        collection.takeIf { count > 0 }?.let { FilteredDownloadedCollection(it, count) }
    }
}

internal fun matchingDownloadedTracks(collection: DownloadedCollection, query: String): List<DownloadedCollectionTrack> {
    val term = query.trim()
    if (term.isEmpty() || collection.title.contains(term, true) || collection.subtitle.contains(term, true)) return collection.tracks
    return collection.tracks.filter { track ->
        track.title.contains(term, true) || track.artist.contains(term, true) || track.album.contains(term, true)
    }
}

private val downloadControls = Regex("[\\u0000-\\u001f\\u007f\\u202a-\\u202e\\u2066-\\u2069]")
private val downloadLinkOrCredential = Regex(
    "(?i)\\b(?:https?|ftp|smb|file|content|melox)\\s*:[/\\\\]|\\b(?:authorization|cookie|set-cookie)\\s*[:=]",
)

/** Metadata is not a link, a locator or an authentication value. */
private fun publicDownloadText(raw: String): String {
    val value = raw.take(1024).replace(downloadControls, " ").trim()
    return if (downloadLinkOrCredential.containsMatchIn(value)) "" else value.take(256)
}
