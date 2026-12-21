package melox.ui.screens

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import melox.account.NeteaseSessionStore
import melox.music.model.MusicAlbumSummary
import melox.music.model.MusicArtistSummary
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import melox.music.model.MusicTrack
import melox.music.provider.AlbumCapability
import melox.music.provider.ArtistCapability
import melox.music.provider.MusicCapability
import melox.music.provider.MusicProvider
import melox.music.provider.MusicProviderRegistry
import melox.provider.jellyfin.JellyfinSessionStore
import melox.provider.spotify.SpotifySessionStore
import melox.provider.youtubemusic.YouTubeSessionStore

internal sealed interface ProviderSearchCollection {
    val id: MusicResourceId
    val capability: MusicCapability
    val title: String
    val artwork: String?

    data class Album(val summary: MusicAlbumSummary) : ProviderSearchCollection {
        override val id get() = summary.id
        override val capability get() = MusicCapability.Albums
        override val title get() = summary.title
        override val artwork get() = summary.artworkUrl
    }

    data class Artist(val summary: MusicArtistSummary) : ProviderSearchCollection {
        override val id get() = summary.id
        override val capability get() = MusicCapability.Artists
        override val title get() = summary.name
        override val artwork get() = summary.artworkUrl
    }
}

private val noAccountRevision: StateFlow<Long> = MutableStateFlow(0L)

private fun collectionAccountRevision(source: MusicSource): StateFlow<Long> = when (source) {
    MusicSource.Netease -> NeteaseSessionStore.revision
    MusicSource.Jellyfin -> JellyfinSessionStore.revision
    MusicSource.Spotify -> SpotifySessionStore.revision
    MusicSource.YouTubeMusic -> YouTubeSessionStore.revision
    // These providers do not expose a catalog session epoch in the Linux baseline.
    // No credentials, account identifiers, or remote identity probes are used here.
    else -> noAccountRevision
}

internal enum class ProviderCollectionProblem(val stringKey: String, val retryable: Boolean) {
    Unsupported("search_collection_unsupported", false),
    AccountChanged("search_collection_account_changed", false),
    PageLimit("search_collection_page_limit", false),
    LoadFailed("search_content_failed", true),
}

internal class ProviderCollectionLoadException(val problem: ProviderCollectionProblem) : IllegalStateException()

internal data class ProviderCollectionProgress(
    val tracks: List<MusicTrack> = emptyList(),
    val nextPage: Int? = 1,
)

private data class CollectionResponse(val id: MusicResourceId, val tracks: List<MusicTrack>, val total: Long?)

internal class ProviderSearchCollectionSession(
    private val registry: MusicProviderRegistry,
    private val target: ProviderSearchCollection,
    val revision: StateFlow<Long> = collectionAccountRevision(target.id.source),
) {
    val openedAt = revision.value
    private val provider = registry[target.id.source]

    private fun resolveProvider(): MusicProvider {
        if (revision.value != openedAt) throw ProviderCollectionLoadException(ProviderCollectionProblem.AccountChanged)
        return provider?.takeIf { it === registry[target.id.source] && it.supports(target.capability) }
            ?: throw ProviderCollectionLoadException(ProviderCollectionProblem.Unsupported)
    }

    suspend fun next(progress: ProviderCollectionProgress): ProviderCollectionProgress {
        val page = progress.nextPage ?: return progress
        if (page > MaxPages) throw ProviderCollectionLoadException(ProviderCollectionProblem.PageLimit)
        val current = resolveProvider()
        val result = withContext(Dispatchers.IO) {
            resolveProvider()
            when (val item = target) {
                is ProviderSearchCollection.Album -> (current as? AlbumCapability)?.albumDetail(item.summary, page, PageSize)
                    ?.let { CollectionResponse(it.summary.id, it.tracks, it.totalTracks) }
                is ProviderSearchCollection.Artist -> (current as? ArtistCapability)?.artistDetail(item.summary, page, PageSize)
                    ?.let { CollectionResponse(it.summary.id, it.tracks, it.totalTracks) }
            } ?: throw ProviderCollectionLoadException(ProviderCollectionProblem.Unsupported)
        }
        currentCoroutineContext().ensureActive()
        resolveProvider()
        if (result.id != target.id || result.tracks.any { it.id.source != target.id.source }) {
            throw ProviderCollectionLoadException(ProviderCollectionProblem.LoadFailed)
        }
        val ordered = LinkedHashMap<MusicResourceId, MusicTrack>()
        progress.tracks.forEach { ordered[it.id] = it }
        val previousSize = ordered.size
        val offset = (page - 1L) * PageSize
        val total = result.total?.takeIf { it >= offset && it >= result.tracks.size }
        // A few providers return all members in one response, despite the paging arguments.
        val more = total?.let { maxOf(offset + PageSize, result.tracks.size.toLong()) < it }
            ?: (result.tracks.size >= PageSize)
        result.tracks.forEach { ordered.putIfAbsent(it.id, it) }
        if (ordered.size == previousSize && ((total != null && offset < total) || more)) {
            // An empty/repeated page contradicts the announced remainder. Keep prior
            // valid pages and fail at this page instead of inventing completion or spinning.
            throw ProviderCollectionLoadException(ProviderCollectionProblem.LoadFailed)
        }
        return ProviderCollectionProgress(ordered.values.toList(),
            nextPage = (page + 1).takeIf { more && ordered.size > previousSize })
    }

    private companion object {
        const val PageSize = 100
        const val MaxPages = 200
    }
}
