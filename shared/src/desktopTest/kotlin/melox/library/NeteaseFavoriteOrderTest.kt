package melox.library

import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import melox.model.SearchSong
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import kotlin.test.*

class NeteaseFavoriteOrderTest {
    private fun song(id: Long) = SearchSong(id, "Song $id", "Artist", "Album", null)

    private class Fixture {
        var likes = listOf(1L, 2L, 3L)
        var playlistOrder = listOf(3L, 1L, 2L)
        var detailIds = listOf(1L, 2L, 3L)
        var noPlaylist = false
        var detailFails = false
        var malformedPlaylistOrder = false
        var likeFails = false
        var ordinaryFirst = false
        var wrongAccountFavorite = false
        var secondLikes: List<Long>? = null
        var reportedTrackCount: Int? = null
        var afterRoute: (String) -> Unit = {}
        val calls = mutableListOf<String>()
        val cookie = AtomicReference("MUSIC_U=synthetic-favorites-only")
        private var likeCalls = 0

        private fun songJson(id: Long) = JSONObject().put("id", id).put("name", "Song $id")
        private fun playlist(detailed: Boolean) = JSONObject().put("id", 7L)
            .put("specialType", 5).put("trackCount", reportedTrackCount ?: playlistOrder.distinct().size)
            .put("creator", JSONObject().put("userId", if (wrongAccountFavorite) 17 else 42))
            .apply {
                if (detailed && !malformedPlaylistOrder) {
                    put("trackIds", JSONArray(playlistOrder.map { JSONObject().put("id", it) } + JSONObject()))
                    put("tracks", JSONArray())
                }
            }

        val http = OkHttpClient.Builder().addInterceptor { chain ->
            // Synthetic in-process response. No call to chain.proceed, DNS, real cookie, or socket.
            val request = chain.request()
            check(request.header("Cookie").orEmpty().contains("MUSIC_U=synthetic-favorites-only"))
            check(request.method == "POST")
            val path = request.url.encodedPath
            calls += path
            val body = when (path) {
                "/eapi/user/playlist" -> JSONObject().put("code", 200).put("playlist", JSONArray().apply {
                    if (ordinaryFirst || noPlaylist) put(JSONObject().put("id", 6).put("specialType", 0).put("trackCount", 2))
                    if (!noPlaylist) put(playlist(false))
                })
                "/eapi/song/like/get" -> {
                    if (likeFails) JSONObject().put("code", 503)
                    else JSONObject().put("code", 200).apply {
                        if (likeCalls++ == 0 && secondLikes != null) {
                            put("ids", JSONArray(likes))
                            put("hasMore", 1)
                            put("checkPoint", "next-fixture-page")
                        } else put("ids", JSONArray(secondLikes ?: likes))
                    }
                }
                "/eapi/v6/playlist/detail" -> if (detailFails) JSONObject().put("code", 503)
                    else JSONObject().put("code", 200).put("playlist", playlist(true))
                "/weapi/v3/song/detail" -> JSONObject().put("code", 200).put("songs", JSONArray(detailIds.map(::songJson)))
                "/weapi/play-record/song/list" -> JSONObject().put("code", 200).put("data", JSONObject().put("list", JSONArray()))
                else -> error("Unexpected route: $path")
            }
            afterRoute(path)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("fixture").body(body.toString().toResponseBody()).build()
        }.build()

        val client = NeteaseLibraryClient({ cookie.get() }, http)
    }

    @Test fun equalCountsStillUseTheOfficialOrderInBothEntrypoints() = runBlocking {
        val full = Fixture().apply { ordinaryFirst = true }
        val snapshot = full.client.snapshot(42)
        assertEquals(7L, snapshot.likedPlaylistId)
        assertEquals(listOf(3L, 1L, 2L), snapshot.likedSongs.map(SearchSong::id))
        assertEquals(listOf(3L, 1L, 2L), snapshot.favoriteOrderedIds)
        assertEquals(1, full.calls.count { it == "/eapi/v6/playlist/detail" })
        assertTrue("/weapi/play-record/song/list" in full.calls)
        val standalone = Fixture()
        assertEquals(listOf(3L, 1L, 2L), standalone.client.likedSongs(42).map(SearchSong::id))
        assertFalse("/weapi/play-record/song/list" in standalone.calls)
    }

    @Test fun duplicateMissingInvalidIdsAndSecondLikedPageAreTreatedSeparately() = runBlocking {
        val f = Fixture().apply {
            likes = listOf(1L, 1L, 9L, -1L)
            secondLikes = listOf(9L, 11L, 11L)
            playlistOrder = listOf(3L, -1L, 3L, 4L, 1L, 0L)
            detailIds = listOf(11L, 999L, 9L, 1L, 3L)
        }
        val result = f.client.snapshot(42)
        assertEquals(listOf(3L, 4L, 1L, 9L, 11L), result.favoriteOrderedIds)
        assertEquals(listOf(3L, 1L, 9L, 11L), result.likedSongs.map(SearchSong::id))
        assertEquals(2, f.calls.count { it == "/eapi/song/like/get" })
        assertEquals(2, f.calls.count { it == "/weapi/v3/song/detail" })
    }

    @Test fun failedSecondMetadataPageIsRetriedInSmallerBatchesWithoutLosingGoodPages() {
        val ids = (301L downTo 1L).toList()
        val calls = mutableListOf<List<Long>>()
        val result = loadNeteaseFavorites(null, {}, { FavoritePlaylistTracks(ids, mapOf(301L to song(301))) },
            { listOf(900L, 301L) }) { page ->
            calls += page
            if (page.size == 100 && 200L in page) throw IOException("synthetic temporary server failure")
            page.filterNot { it == 184L }.reversed().map(::song)
        }
        assertEquals(listOf(100, 100, 100, 1, 50, 50), calls.map(List<Long>::size))
        assertEquals(ids + 900L, result.verifiedOrder)
        assertEquals((ids + 900L).filterNot { it == 184L }, result.songs.map(SearchSong::id))
    }

    @Test fun missingOrWrongFavoriteMetadataNeverPromotesAnOrdinaryPlaylist() = runBlocking {
        for (f in listOf(Fixture().apply { noPlaylist = true }, Fixture().apply { wrongAccountFavorite = true })) {
            assertEquals(listOf(1L, 2L, 3L), f.client.likedSongs(42).map(SearchSong::id))
            assertFalse("/eapi/v6/playlist/detail" in f.calls)
        }
        for (f in listOf(Fixture().apply { malformedPlaylistOrder = true }, Fixture().apply { detailFails = true })) {
            val snapshot = f.client.snapshot(42)
            assertNull(snapshot.favoriteOrderedIds)
            assertEquals(listOf(1L, 2L, 3L), snapshot.likedSongs.map(SearchSong::id))
        }
    }

    @Test fun partialLikeFailureCanUseKnownPlaylistButTotalFailureIsNotEmptySuccess() = runBlocking {
        val f = Fixture().apply { likeFails = true }
        assertEquals(listOf(3L, 1L, 2L), f.client.likedSongs(42).map(SearchSong::id))
        f.detailFails = true
        assertFailsWith<IOException> { f.client.likedSongs(42) }
        val blankTracks = Fixture().apply { detailIds = emptyList() }
        assertFailsWith<IOException> { blankTracks.client.likedSongs(42) }
        val actuallyEmpty = Fixture().apply { likes = emptyList(); playlistOrder = emptyList(); detailIds = emptyList() }
        assertTrue(actuallyEmpty.client.likedSongs(42).isEmpty())
        assertFalse("/weapi/v3/song/detail" in actuallyEmpty.calls)
    }

    @Test fun logoutOrAccountChangeStopsDuringActiveRequestsAndPreventsNewCalls() = runBlocking {
        val f = Fixture().apply { cookie.set("") }
        assertFailsWith<IOException> { f.client.likedSongs(42) }
        assertTrue(f.calls.isEmpty())
        f.cookie.set("MUSIC_U=synthetic-favorites-only")
        f.afterRoute = { if (it == "/eapi/user/playlist") f.cookie.set("") }
        assertFailsWith<CancellationException> { f.client.likedSongs(42) }
        assertEquals(listOf("/eapi/user/playlist"), f.calls)
    }

    @Test fun staleUnorderedCacheSuppliesOnlyMetadataWithoutResurrectingUnlikedOrOtherAccounts() = runBlocking {
        val folder = Files.createTempDirectory("synthetic-favorites-cache").toFile()
        try {
            val cache = NeteaseLibraryCache(folder)
            val legacy = NeteaseLibrarySnapshot(emptyList(), listOf(song(1), song(2), song(3), song(99)), emptyList(), 7)
            cache.saveSnapshot(42, legacy)
            val reloaded = assertNotNull(cache.loadSnapshot(42))
            assertNull(reloaded.favoriteOrderedIds)
            val fresh = legacy.copy(likedSongs = listOf(song(3), song(1)),
                favoriteOrderedIds = listOf(3L, 2L, 1L))
            val reconciled = reconcileLikedSongs(fresh, reloaded)
            assertEquals(listOf(3L, 2L, 1L), reconciled.likedSongs.map(SearchSong::id))
            assertNull(cache.loadSnapshot(17))
            assertEquals(listOf(3L, 1L),
                reconcileLikedSongs(fresh, legacy.copy(likedPlaylistId = 18)).likedSongs.map(SearchSong::id))
            cache.saveRefreshedSnapshot(42, reconciled)
            val fallback = legacy.copy(likedSongs = listOf(song(1), song(3)))
            assertEquals(listOf(3L, 1L), reconcileLikedSongs(fallback, reconciled).likedSongs.map(SearchSong::id))
            cache.saveRefreshedSnapshot(42, fallback)
            assertEquals(reconciled, cache.loadSnapshot(42))
        } finally { folder.deleteRecursively() }
    }
}
