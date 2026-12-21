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

    private data class TrackRead(val tracks: List<TransferTrack>, val complete: Boolean)

    private suspend fun inspectTracks(source: MusicSource, list: MusicPlaylistSummary): TrackRead = withContext(Dispatchers.IO) {
        require(source in sources && list.id.source == source)
        val guard = readGuard(source)
        if (source == MusicSource.Netease) {
            val accountCookie = cookie()
            val detail = NeteaseLibraryClient(cookieProvider = { guard(); accountCookie }).playlistDetail(list.id.value.toLong())
            guard()
            check(detail.summary.id.toString() == list.id.value)
            check(detail.songs.size >= detail.summary.trackCount) { "音源未返回整张歌单，请稍后重试" }
            TrackRead(detail.songs.map { TransferTrack(it.id.toString(), it.name, it.artists.substringBefore(" / "), it.durationMs, it.isrc) }, true)
        } else {
            val provider = registry.require(source) as PlaylistCapability
            val end = legacyTransferEnd(source)
            val read = if (provider is PlaylistTransferCatalogCapability) {
                verifiedTransferCatalog(list, provider, guard)
            } else inspectLegacyTransferCatalog(list, end, guard) { page, size ->
                val snapshot = if (end == LegacyPlaylistEnd.OneSnapshot && provider is PlaylistTransferSnapshotCapability) {
                    check(page == 1)
                    provider.transferPlaylistSnapshot(list)
                } else null
                val result = snapshot?.detail ?: provider.playlistDetail(list, page, size)
                LegacyPlaylistPage(result.summary, result.tracks, result.total, snapshot?.reportsUnreadMembers)
            }
            guard()
            TrackRead(read.tracks.map {
                TransferTrack(it.id.value, it.title, it.artists.firstOrNull()?.name.orEmpty(), it.durationMs, it.isrc)
            }, read.complete)
        }
    }

    internal suspend fun readTracks(source: MusicSource, list: MusicPlaylistSummary): List<TransferTrack> {
        val read = inspectTracks(source, list)
        playlistProof(read.complete, PLAYLIST_READ_PROOF_MISSING)
        return read.tracks
    }

    suspend fun preview(source: MusicSource, list: MusicPlaylistSummary): LocalTransferPlan =
        previewReview(source, list).verifiedPlan ?: throw PlaylistReadProofException(PLAYLIST_READ_PROOF_MISSING)

    suspend fun previewReview(source: MusicSource, list: MusicPlaylistSummary): DesktopTransferReview = withContext(Dispatchers.IO) {
        val guard = readGuard(source)
        val read = inspectTracks(source, list)
        guard()
        val plan = LocalPlaylistTransfer.preview(list.title, read.tracks, localSnapshot(), guard)
        guard()
        DesktopTransferReview(plan.name, plan.rows, plan.takeIf { read.complete })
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

private fun legacyTransferEnd(source: MusicSource): LegacyPlaylistEnd = when (source) {
    MusicSource.AppleMusic, MusicSource.Spotify, MusicSource.Kuwo, MusicSource.Jellyfin ->
        LegacyPlaylistEnd.StableTrackTotal
    MusicSource.QQMusic, MusicSource.Kugou -> LegacyPlaylistEnd.SummaryCount
    MusicSource.Bilibili -> LegacyPlaylistEnd.UnmappedRawTotal
    MusicSource.YouTubeMusic -> LegacyPlaylistEnd.OneSnapshot
    else -> LegacyPlaylistEnd.UnmappedRawTotal
}
