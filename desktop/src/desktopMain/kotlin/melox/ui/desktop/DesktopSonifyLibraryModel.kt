package melox.ui.desktop

import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import melox.music.model.MusicTrack

internal enum class SonifyLibraryPage(val shortcut: String? = null) {
    UnifiedFavorites,
    OnlineArtists("Artists"), OnlinePlaylists("Playlists"), Daily, OnlineAlbums("Albums"), OnlineFavorites("Songs"),
    History("History"), Cloud("Cloud"), Podcasts("Podcasts"),
    LocalSongs, LocalAlbums, LocalArtists, LocalPlaylists, LocalFavorites, Downloads("Downloads"),
}

internal fun sonifyLibraryShortcut(page: String?, source: MusicSource?, available: Set<SonifyLibraryPage>): SonifyLibraryPage? {
    val localPage = if (source == MusicSource.Local) when (page) {
        "Songs" -> SonifyLibraryPage.LocalSongs
        "Albums" -> SonifyLibraryPage.LocalAlbums
        "Artists" -> SonifyLibraryPage.LocalArtists
        "Playlists" -> SonifyLibraryPage.LocalPlaylists
        else -> null
    } else null
    return (localPage ?: SonifyLibraryPage.entries.firstOrNull { page != null && it.shortcut == page })
        ?.takeIf { it in available }
}

internal enum class SonifyLocalGroupKind { Album, Artist }

// Use a reference ID if the index has one; otherwise only use actual, verbatim local tags.
// Album-name-only keys would alias unrelated releases from different artists.
internal data class SonifyLocalGroupKey(val resource: MusicResourceId?, val name: String = "", val credits: List<String> = emptyList())
internal data class SonifyLocalGroup(val key: SonifyLocalGroupKey, val title: String, val subtitle: String, val tracks: List<MusicTrack>)

internal fun sonifyLocalGroups(tracks: List<MusicTrack>, kind: SonifyLocalGroupKind): List<SonifyLocalGroup> {
    data class Tag(val name: String, val track: MusicTrack, val subtitle: String)
    val entries = linkedMapOf<SonifyLocalGroupKey, MutableList<Tag>>()
    for (track in tracks.asSequence().filter { it.id.source == MusicSource.Local }.distinctBy { it.id }) {
        val artists = track.artists.map { it.name.trim() }.filter(String::isNotBlank).distinct().sorted()
        when (kind) {
            SonifyLocalGroupKind.Album -> {
                val album = track.album ?: continue
                val name = album.name.trim().takeIf(String::isNotBlank) ?: continue
                val key = album.id?.takeIf { it.source == MusicSource.Local }?.let(::SonifyLocalGroupKey)
                    ?: SonifyLocalGroupKey(null, name, artists)
                entries.getOrPut(key) { mutableListOf() }.add(Tag(name, track, artists.joinToString(" / ")))
            }
            SonifyLocalGroupKind.Artist -> track.artists.forEach { artist ->
                val name = artist.name.trim().takeIf(String::isNotBlank) ?: return@forEach
                val key = artist.id?.takeIf { it.source == MusicSource.Local }?.let(::SonifyLocalGroupKey)
                    ?: SonifyLocalGroupKey(null, name)
                entries.getOrPut(key) { mutableListOf() }.add(Tag(name, track, ""))
            }
        }
    }
    return entries.map { (key, tags) ->
        val first = tags.first()
        SonifyLocalGroup(key, first.name, first.subtitle, tags.map { it.track }.distinctBy { it.id })
    }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { group: SonifyLocalGroup -> group.title }
        .thenBy { it.subtitle }.thenBy { it.key.resource?.value.orEmpty() })
}
