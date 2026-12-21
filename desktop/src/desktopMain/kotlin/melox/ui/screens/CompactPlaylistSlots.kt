package melox.ui.screens

import melox.model.SearchSong

internal enum class MeloXPlaylistSortMode { Original, Title, Artist, Album }

/** Preserve original membership slots; equal rows may still be different queue occurrences. */
internal fun compactPlaylistSlots(songs: List<SearchSong>, mode: MeloXPlaylistSortMode, filter: String): List<Int> {
    val ordered = when (mode) {
        MeloXPlaylistSortMode.Original -> songs.indices.toList()
        MeloXPlaylistSortMode.Title -> songs.indices.sortedBy { songs[it].name.lowercase() }
        MeloXPlaylistSortMode.Artist -> songs.indices.sortedWith(compareBy({ songs[it].artists.lowercase() }, { songs[it].name.lowercase() }))
        MeloXPlaylistSortMode.Album -> songs.indices.sortedWith(compareBy({ songs[it].album.lowercase() }, { songs[it].name.lowercase() }))
    }
    val query = filter.trim()
    return if (query.isEmpty()) ordered else ordered.filter { index ->
        songs[index].let { it.name.contains(query, true) || it.artists.contains(query, true) || it.album.contains(query, true) }
    }
}
