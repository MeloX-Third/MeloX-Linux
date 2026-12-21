package melox.library

import melox.model.SearchSong

/** The read result and, only when available, the provider's validated ordered membership. */
data class NeteaseLibraryFavoriteView(val songs: List<SearchSong>, val verifiedOrder: List<Long>?, val playlistId: Long?)
