package melox.ui.screens

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import melox.music.model.MusicAlbumDetail
import melox.music.model.MusicAlbumSummary
import melox.music.model.MusicArtistDetail
import melox.music.model.MusicArtistSummary
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import melox.music.model.MusicTrack
import melox.music.provider.AlbumCapability
import melox.music.provider.ArtistCapability
import melox.music.provider.MusicCapability
import melox.music.provider.MusicProvider
import melox.music.provider.MusicProviderRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class ProviderSearchCollectionTracksTest {
    @Test fun sameNameOpaqueAlbumsAndArtistsNeverMixAndPageInServiceOrder() = runBlocking {
        val provider = Catalog()
        val base = MusicProviderRegistry(listOf(provider))
        albumAndArtistPairs().forEach { target ->
            val session = ProviderSearchCollectionSession(base, target, MutableStateFlow(0L))
            val first = session.next(ProviderCollectionProgress())
            assertEquals(2, first.nextPage)
            val end = session.next(first)
            assertEquals(null, end.nextPage)
            assertEquals((1..121).map { member(target.id, it).id }, end.tracks.map { it.id })
            assertEquals(listOf(target.id to 1, target.id to 2), provider.calls.takeLast(2))
        }
    }

    @Test fun pageTwoErrorRetainsTheFirstPageAndCanRetryTheSameOffset() = runBlocking {
        val target = albumAndArtistPairs().first()
        val provider = Catalog()
        val session = ProviderSearchCollectionSession(MusicProviderRegistry(listOf(provider)), target, MutableStateFlow(1L))
        val first = session.next(ProviderCollectionProgress())
        provider.mode = "failure"
        assertFailsWith<java.io.IOException> { session.next(first) }
        assertEquals(100, first.tracks.size)
        assertEquals(2, first.nextPage)
        provider.mode = "ok"
        assertEquals(121, session.next(first).tracks.size)
        assertEquals(listOf(1, 2, 2), provider.calls.map { it.second })
    }

    @Test fun unsupportedIsNotEmptyAndExplicitlyEmptyIsNotAnError() = runBlocking {
        val target = albumAndArtistPairs().first()
        val unsupported = object : MusicProvider {
            override val source = target.id.source
            override val displayName = "No catalog capability"
            override val capabilities = emptySet<MusicCapability>()
        }
        val session = ProviderSearchCollectionSession(MusicProviderRegistry(listOf(unsupported)), target, MutableStateFlow(1L))
        assertEquals(ProviderCollectionProblem.Unsupported,
            assertFailsWith<ProviderCollectionLoadException> { session.next(ProviderCollectionProgress()) }.problem)
        val empty = Catalog().apply { mode = "empty" }
        assertEquals(ProviderCollectionProgress(emptyList(), nextPage = null),
            ProviderSearchCollectionSession(MusicProviderRegistry(listOf(empty)), target, MutableStateFlow(1L))
                .next(ProviderCollectionProgress()))
    }

    @Test fun badIdentityWrongSourceAndFalseRemainingAreRejectedBeforePublication() = runBlocking {
        val target = albumAndArtistPairs().first()
        val provider = Catalog()
        val session = ProviderSearchCollectionSession(MusicProviderRegistry(listOf(provider)), target, MutableStateFlow(1L))
        val first = session.next(ProviderCollectionProgress())
        for (fault in listOf("other-resource", "foreign-track", "repeat", "empty-early")) {
            provider.mode = fault
            assertEquals(ProviderCollectionProblem.LoadFailed,
                assertFailsWith<ProviderCollectionLoadException> { session.next(first) }.problem, fault)
            assertEquals(100, first.tracks.size, fault)
        }
    }

    @Test fun fullPageWithoutTotalCanContinueButCompleteProviderResponseNeedsNoSecondCall() = runBlocking {
        val target = albumAndArtistPairs().first()
        val provider = Catalog().apply { mode = "no-total" }
        val session = ProviderSearchCollectionSession(MusicProviderRegistry(listOf(provider)), target, MutableStateFlow(1L))
        val first = session.next(ProviderCollectionProgress())
        assertEquals(2, first.nextPage)
        assertEquals(121, session.next(first).tracks.size)
        provider.mode = "all-in-one"
        val all = session.next(ProviderCollectionProgress())
        assertEquals(121, all.tracks.size)
        assertEquals(null, all.nextPage)
        assertEquals(1, provider.calls.last().second)
    }

    @Test fun accountChangeDuringFetchAndCancelCannotPublishAnOldResponse() = runBlocking {
        withTimeout(5_000) {
            val target = albumAndArtistPairs().last()
            val provider = Catalog()
            val revision = MutableStateFlow(1L)
            val session = ProviderSearchCollectionSession(MusicProviderRegistry(listOf(provider)), target, revision)
            val first = session.next(ProviderCollectionProgress())
            provider.wait = CompletableDeferred()
            val changed = async { runCatching { session.next(first) }.exceptionOrNull() as ProviderCollectionLoadException }
            provider.entered.await()
            revision.value++
            provider.wait?.complete(Unit)
            assertEquals(ProviderCollectionProblem.AccountChanged, changed.await().problem)
            val newSession = ProviderSearchCollectionSession(MusicProviderRegistry(listOf(provider)), target, revision)
            provider.entered = CompletableDeferred()
            provider.wait = CompletableDeferred()
            val cancelled = async { newSession.next(first) }
            provider.entered.await()
            cancelled.cancelAndJoin()
            assertFailsWith<CancellationException> { cancelled.await() }
            assertFalse(provider.wait!!.isCompleted)
        }
    }

    @Test fun cappedCollectionNeverMakesAnExtraRequest() = runBlocking {
        val target = albumAndArtistPairs().first()
        val provider = Catalog()
        val session = ProviderSearchCollectionSession(MusicProviderRegistry(listOf(provider)), target, MutableStateFlow(0L))
        val limited = ProviderCollectionProgress(listOf(member(target.id, 1)), nextPage = 201)
        assertEquals(ProviderCollectionProblem.PageLimit,
            assertFailsWith<ProviderCollectionLoadException> { session.next(limited) }.problem)
        assertEquals(0, provider.calls.size)
    }

    private class Catalog : MusicProvider, AlbumCapability, ArtistCapability {
        override val source = MusicSource.Jellyfin
        override val displayName = "Offline test catalogue"
        override val capabilities = setOf(MusicCapability.Albums, MusicCapability.Artists)
        val calls = mutableListOf<Pair<MusicResourceId, Int>>()
        var mode = "ok"
        var wait: CompletableDeferred<Unit>? = null
        var entered = CompletableDeferred<Unit>()

        override suspend fun albumDetail(album: MusicAlbumSummary, page: Int, pageSize: Int): MusicAlbumDetail =
            response(album.id, page, pageSize).let { (id, tracks, total) -> MusicAlbumDetail(album.copy(id = id), tracks, total) }

        override suspend fun artistDetail(artist: MusicArtistSummary, page: Int, pageSize: Int): MusicArtistDetail =
            response(artist.id, page, pageSize).let { (id, tracks, total) -> MusicArtistDetail(artist.copy(id = id), tracks, total) }

        private suspend fun response(id: MusicResourceId, page: Int, size: Int): Triple<MusicResourceId, List<MusicTrack>, Long?> {
            assertEquals(100, size)
            calls += id to page
            wait?.let { entered.complete(Unit); it.await() }
            val first = (1..100).map { member(id, it) }
            val last = (101..121).map { member(id, it) }
            return when (mode) {
                "all-in-one" -> Triple(id, first + last, 121L)
                "empty" -> Triple(id, emptyList(), 0L)
                else -> if (page == 1) Triple(id, first, (121L).takeUnless { mode == "no-total" }) else when (mode) {
                    "failure" -> throw java.io.IOException("Synthetic local failure")
                    "other-resource" -> Triple(id.copy(value = id.value + "OTHER"), last, 121L)
                    "foreign-track" -> Triple(id, last + last.first().copy(id = MusicResourceId(MusicSource.Spotify, "elsewhere")), 121L)
                    "repeat" -> Triple(id, first, 121L)
                    "empty-early" -> Triple(id, emptyList(), 121L)
                    else -> Triple(id, listOf(first.last()) + last, (121L).takeUnless { mode == "no-total" })
                }
            }
        }
    }

    private companion object {
        fun albumAndArtistPairs(): List<ProviderSearchCollection> = listOf("A", "B").flatMap { tail ->
            val id = MusicResourceId(MusicSource.Jellyfin, "jd-" + "98765432109876543210".repeat(16) + tail)
            listOf(ProviderSearchCollection.Album(MusicAlbumSummary(id, "Same album")),
                ProviderSearchCollection.Artist(MusicArtistSummary(id.copy(value = id.value + "/artist"), "Same artist")))
        }

        fun member(collection: MusicResourceId, number: Int) =
            MusicTrack(collection.copy(value = "${collection.value}#${number}"), "Member $number", emptyList())
    }
}
