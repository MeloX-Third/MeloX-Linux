package melox.music.migration

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import melox.account.NeteaseSessionStore
import melox.library.NeteaseLibraryClient
import melox.music.model.*
import melox.music.provider.*
import melox.network.NeteaseSearchClient
import melox.provider.jellyfin.JellyfinSessionStore
import melox.provider.spotify.SpotifySessionStore
import melox.provider.youtubemusic.YouTubeSessionStore
import melox.provider.local.LocalMusicRepository
import melox.provider.local.LocalPlaylist

/** Only providers' read surfaces are acquired. The sole destination is the local library. */
class DesktopPlaylistTransfer(
    private val registry: MusicProviderRegistry = MeloXMusicProviders.create(),
    private val local: LocalMusicRepository = LocalMusicRepository(),
) {
    private val cookie = { NeteaseSessionStore.readCookie() }
    val sourceRevisions = mapOf(
        MusicSource.Netease to NeteaseSessionStore.revision,
        MusicSource.Jellyfin to JellyfinSessionStore.revision,
        MusicSource.Spotify to SpotifySessionStore.revision,
        MusicSource.YouTubeMusic to YouTubeSessionStore.revision,
    )

    fun sourceRevision(source: MusicSource): Long = sourceRevisions[source]?.value ?: 0L

    private suspend fun readGuard(source: MusicSource): () -> Unit {
        val owner = currentCoroutineContext()
        val revision = sourceRevision(source)
        return {
            owner.ensureActive()
            if (sourceRevision(source) != revision) throw CancellationException("Playlist transfer account changed")
        }
    }
    val sources = registry.providers.filter {
        it.source == MusicSource.Netease || (it.source != MusicSource.Local && it is UserLibraryCapability &&
            it is PlaylistCapability && it.supports(MusicCapability.Library) && it.supports(MusicCapability.Playlists))
    }.map { it.source }

    suspend fun lists(source: MusicSource): List<MusicPlaylistSummary> = withContext(Dispatchers.IO) {
        require(source in sources)
        val guard = readGuard(source)
        if (source == MusicSource.Netease) {
            val accountCookie = cookie()
            val pinnedCookie = { guard(); accountCookie }
            val account = NeteaseSearchClient(cookieProvider = pinnedCookie).accountProfile()
            guard()
            val playlists = NeteaseLibraryClient(pinnedCookie).userPlaylists(account.userId)
            guard()
            return@withContext playlists.map {
                MusicPlaylistSummary(MusicResourceId(source, it.id.toString()), it.name, trackCount = it.trackCount)
            }
        }
        val reader = registry.require(source) as UserLibraryCapability
        val items = linkedMapOf<MusicResourceId,MusicPlaylistSummary>()
        var page = 1
        do {
            guard()
            val result = reader.userPlaylists(page++, 50)
            guard()
            val before = items.size
            result.items.forEach { require(it.id.source == source); items[it.id] = it }
            check(!result.hasMore || items.size > before) { "歌单列表分页未前进" }
        } while (result.hasMore)
        items.values.toList()
    }

    internal suspend fun readTracks(source: MusicSource, list: MusicPlaylistSummary): List<TransferTrack> = withContext(Dispatchers.IO) {
        require(source in sources && list.id.source == source)
        val guard = readGuard(source)
        if (source == MusicSource.Netease) {
            val accountCookie = cookie()
            val detail = NeteaseLibraryClient(cookieProvider = { guard(); accountCookie }).playlistDetail(list.id.value.toLong())
            guard()
            check(detail.summary.id.toString() == list.id.value)
            check(detail.songs.size >= detail.summary.trackCount) { "音源未返回整张歌单，请稍后重试" }
            detail.songs.map { TransferTrack(it.id.toString(), it.name, it.artists.substringBefore(" / "), it.durationMs, it.isrc) }
        } else {
            val provider = registry.require(source) as PlaylistCapability
            buildList {
                var page = 1
                val seen = hashSetOf<List<MusicResourceId>>()
                var declaredTotal: Long? = null
                do {
                    guard()
                    val result = provider.playlistDetail(list, page++, 50)
                    guard()
                    require(result.summary.id == list.id && result.tracks.all { it.id.source == source })
                    result.total?.let { current ->
                        check(current >= 0L && (declaredTotal == null || declaredTotal == current)) { "歌单总数在读取期间变更" }
                        declaredTotal = current
                    }
                    val ids = result.tracks.map { it.id }
                    val more = result.total?.let { size.toLong() + ids.size < it } ?: (ids.size == 50)
                    check(!more || (ids.isNotEmpty() && seen.add(ids))) { "曲目分页未前进" }
                    result.tracks.forEach { add(TransferTrack(it.id.value, it.title, it.artists.firstOrNull()?.name.orEmpty(), it.durationMs, it.isrc)) }
                    if (!more) {
                        check(declaredTotal?.let { size.toLong() == it } != false) { "音源未返回整张歌单，请重试" }
                        break
                    }
                } while (true)
            }
        }
    }

    suspend fun preview(source: MusicSource, list: MusicPlaylistSummary): LocalTransferPlan = withContext(Dispatchers.IO) {
        val guard = readGuard(source)
        val tracks = readTracks(source,list)
        guard()
        LocalPlaylistTransfer.preview(list.title, tracks, localSnapshot(), guard).also { guard() }
    }

    private fun localSnapshot() = local.tracks().map {
        TransferTrack(it.fileKey, it.title, it.artist.substringBefore(" / "), it.durationMs)
    }

    /** Caller must confirm the preview first. One local write including ordered duplicate keys, no partial new list. */
    suspend fun confirm(plan: LocalTransferPlan) = withContext(Dispatchers.IO) {
        val owner = currentCoroutineContext()
        local.transaction {
            val keys = LocalPlaylistTransfer.confirmedKeys(plan, localSnapshot())
            owner.ensureActive()
            val before = local.playlists().firstOrNull { it.id == plan.operationId }
            if (before == null) local.savePlaylist(LocalPlaylist(plan.operationId, plan.name, keys))
            else check(before.name == plan.name && before.trackKeys == keys) { "此歌单已保存并修改，未覆盖" }
        }
    }
}
