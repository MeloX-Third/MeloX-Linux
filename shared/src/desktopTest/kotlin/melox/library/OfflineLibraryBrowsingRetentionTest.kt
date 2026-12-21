package melox.library

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import melox.model.SearchSong

/** Real cache store operations, synthetic song/catalogue metadata only; no account or network. */
class OfflineLibraryBrowsingRetentionTest {
    private suspend fun withDirectory(block: suspend (File, NeteaseLibraryCache) -> Unit) {
        val dir = Files.createTempDirectory("melox-owned-library-cache").toFile()
        try { block(dir, NeteaseLibraryCache(dir)) } finally { dir.deleteRecursively() }
    }
    private fun snapshot(ids: List<Long>) = NeteaseLibrarySnapshot(
        playlists = emptyList(), likedSongs = ids.map { SearchSong(it, "Sample $it", "Fixture", "Local", null) },
        recentSongs = emptyList(), likedPlaylistId = 18L, favoriteOrderedIds = ids,
    )
    @Test fun exploringNeverDropsEitherAccountsSavedOrderOrTheRecentPlaylist() = runBlocking {
        withDirectory { dir, cache ->
            cache.saveRefreshedSnapshot(103L, snapshot(listOf(35L, 2L, 78L)))
            cache.saveRefreshedSnapshot(104L, snapshot(listOf(6L)))
            val past = System.currentTimeMillis() - 172_800_000L
            for (id in listOf(103L, 104L)) assertTrue(dir.resolve("library_$id.json").setLastModified(past))
            val p = NeteasePlaylistSummary(19L, "Fixture collection", null, 0, "")
            cache.savePlaylistDetail(19L, NeteasePlaylistDetail(p, emptyList()))
            assertTrue(dir.resolve("playlist_19.json").setLastModified(past))
            repeat(140) { cache.saveExplore("page-$it", listOf(p)) }
            val reopened = NeteaseLibraryCache(dir)
            assertEquals(listOf(35L, 2L, 78L), reopened.loadSnapshot(103L)?.likedSongs?.map { it.id })
            assertEquals(listOf(6L), reopened.loadSnapshot(104L)?.favoriteOrderedIds)
            assertNull(reopened.loadSnapshot(105L))
            assertEquals("Fixture collection", reopened.loadPlaylistDetail(19L)?.summary?.name)
            assertEquals(128, dir.listFiles().orEmpty().count { it.name.startsWith("explore_") })
        }
    }
    @Test fun oversizedDisposableEntryDoesNotEatTheRestOfTheCache() = runBlocking {
        withDirectory { dir, cache ->
            val p = NeteasePlaylistSummary(9L, "Small entry", null, 0, "")
            cache.saveExplore("keep-page", listOf(p))
            val giant = dir.resolve("home_abc123.json")
            RandomAccessFile(giant, "rw").use { it.setLength(33L * 1024L * 1024L) }
            assertTrue(giant.setLastModified(System.currentTimeMillis() + 2_000L))
            cache.saveExplore("latest-page", listOf(p))
            assertFalse(giant.exists())
            assertEquals(listOf(p), cache.loadExplore("keep-page"))
            assertEquals(listOf(p), cache.loadExplore("latest-page"))
        }
    }
    @Test fun normalCacheExpiryStillAppliesToAnOldAccountSnapshot() = runBlocking {
        withDirectory { dir, cache ->
            cache.saveSnapshot(9L, snapshot(listOf(3L)))
            assertTrue(dir.resolve("library_9.json").setLastModified(System.currentTimeMillis() - 31L * 86_400_000L))
            cache.saveExplore("current", emptyList())
            assertNull(NeteaseLibraryCache(dir).loadSnapshot(9L))
        }
    }
}
