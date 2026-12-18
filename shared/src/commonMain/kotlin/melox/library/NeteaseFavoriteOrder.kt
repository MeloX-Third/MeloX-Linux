package melox.library

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import melox.account.NeteaseSessionStore
import melox.model.SearchSong
import org.json.JSONObject

internal data class FavoritePlaylistTracks(
    val orderedIds: List<Long>,
    val songs: Map<Long, SearchSong>,
)

internal data class NeteaseFavorites(
    val songs: List<SearchSong>,
    val verifiedOrder: List<Long>?,
)

internal fun List<NeteasePlaylistSummary>.explicitFavoritePlaylist(userId: Long): NeteasePlaylistSummary? =
    firstOrNull { it.specialType == 5 && it.subscribed != true && (it.creatorUserId == null || it.creatorUserId == userId) }

/** The favorite playlist's own trackIds are the authority, not the like timestamp order. */
internal fun loadNeteaseFavorites(
    owner: Job?,
    guardAccount: () -> Unit,
    playlist: () -> FavoritePlaylistTracks?,
    likes: () -> List<Long>,
    songDetails: (List<Long>) -> List<SearchSong>,
): NeteaseFavorites {
    var firstFailure: IOException? = null
    fun guard() {
        owner?.ensureActive()
        guardAccount()
    }
    fun <T> tryRead(read: () -> T): T? {
        guard()
        val result = try {
            read()
        } catch (failure: IOException) {
            if (firstFailure == null) firstFailure = failure
            null
        }
        guard()
        return result
    }

    val favorite = tryRead(playlist)
    val likeIds = tryRead(likes)
    if (favorite == null && likeIds == null) throw firstFailure ?: IOException("收藏列表暂时不可用")
    val ordered = mergeLikedSongIds(likeIds.orEmpty(), favorite?.orderedIds.orEmpty())
    val byId = favorite?.songs.orEmpty().toMutableMap()
    ordered.filterNot(byId::containsKey).chunked(100).forEach { ids ->
        tryRead { songDetails(ids) }?.forEach { byId[it.id] = it }
    }
    // Isolate intermittent or rejected IDs while keeping good pages and their upstream order.
    ordered.filterNot(byId::containsKey).chunked(50).forEach { ids ->
        tryRead { songDetails(ids) }?.forEach { byId[it.id] = it }
    }
    val songs = ordered.mapNotNull(byId::get)
    // Do not overwrite the last usable library with a transient "empty" result.
    if (ordered.isNotEmpty() && songs.isEmpty()) throw firstFailure ?: IOException("收藏歌曲详情暂时不可用，请稍后重试")
    guard()
    return NeteaseFavorites(songs, ordered.takeIf { favorite != null })
}

internal fun favoriteSessionGuard(cookieProvider: () -> String): () -> Unit {
    val cookie = cookieProvider()
    if (!NeteaseSessionStore.containsMusicU(cookie)) throw IOException("请先登录网易云音乐")
    return {
        if (cookieProvider() != cookie) throw CancellationException("NetEase account changed during favorites refresh")
    }
}

internal fun mergeLikedSongIds(likeIds: List<Long>, playlistIds: List<Long>): List<Long> =
    (playlistIds.asSequence() + likeIds.asSequence()).filter { it > 0 }.distinct().toList()

/** Existing like/get cursor protocol; only the favorites resolver uses this additional reader. */
internal fun readFavoriteLikePages(read: (String?) -> JSONObject): List<Long> {
    val ids = linkedSetOf<Long>()
    val cursors = hashSetOf<String>()
    var checkpoint: String? = null
    repeat(200) {
        val values = try {
            read(checkpoint).also { if (it.optJSONArray("ids") == null) throw IOException("网易云收藏列表响应缺少歌曲 ID") }
        } catch (failure: IOException) {
            if (ids.isEmpty()) throw failure
            return ids.toList()
        }
        val page = requireNotNull(values.optJSONArray("ids"))
        for (index in 0 until page.length()) {
            page.optLong(index).takeIf { it > 0L }?.let(ids::add)
        }
        val hasMore = values.optInt("hasMore", -1) == 1 || values.optBoolean("hasMore", false)
        val next = values.optString("checkPoint").takeIf(String::isNotBlank)
        if (!hasMore || next == null || !cursors.add(next)) return ids.toList()
        checkpoint = next
    }
    return ids.toList()
}

/** Reuse cached metadata, never stale cached membership; the fresh order always wins. */
fun reconcileLikedSongs(fresh: NeteaseLibrarySnapshot, cached: NeteaseLibrarySnapshot?): NeteaseLibrarySnapshot {
    val samePlaylistCache = cached?.takeIf { fresh.likedPlaylistId != null && it.likedPlaylistId == fresh.likedPlaylistId }
    val freshById = fresh.likedSongs.associateBy(SearchSong::id)
    fresh.favoriteOrderedIds?.let { ordered ->
        val cachedById = samePlaylistCache?.likedSongs.orEmpty().associateBy(SearchSong::id)
        return fresh.copy(likedSongs = ordered.mapNotNull { freshById[it] ?: cachedById[it] })
    }
    // A temporary playlist outage can preserve the known relative order of fresh matches,
    // but must not resurrect a track removed from the current membership.
    val cachedOrder = samePlaylistCache?.favoriteOrderedIds ?: return fresh
    val fallbackOrder = mergeLikedSongIds(fresh.likedSongs.map(SearchSong::id), cachedOrder)
    return fresh.copy(likedSongs = fallbackOrder.mapNotNull(freshById::get))
}

internal fun requireUsableFavoriteTrackIds(
    wanted: NeteasePlaylistSummary,
    actual: NeteasePlaylistSummary,
    ids: List<Long>,
    songs: Map<Long, SearchSong>,
    hasTrackIds: Boolean,
): FavoritePlaylistTracks {
    if (wanted.id != actual.id || (actual.specialType != null && actual.specialType != 5) ||
        !hasTrackIds || (ids.isEmpty() && (wanted.trackCount > 0 || actual.trackCount > 0 || songs.isNotEmpty()))
    ) throw IOException("收藏歌单顺序暂时不可用")
    return FavoritePlaylistTracks(ids, songs)
}
