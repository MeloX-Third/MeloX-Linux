package melox.ui.desktop

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import melox.library.NeteaseLibraryCache
import melox.library.NeteaseLibraryFavoriteView
import melox.library.NeteaseLibrarySnapshot
import melox.library.NeteasePlaylistSummary
import melox.model.SearchSong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class WideLibraryOfflineTest {
    private fun song(id: Long, title: String = "Synthetic $id") = SearchSong(id, title, "Original fixture", "", null)
    private fun list(id: Long) = NeteasePlaylistSummary(id, "Shared name", null, 1, "Fixture", creatorUserId = 1)

    @Test fun storedAndVerifiedOrderWinNeitherMetadataNorMembershipAreGuessed() {
        val saved = NeteaseLibrarySnapshot(emptyList(), listOf(song(1), song(2), song(3), song(77)), emptyList(), 42,
            listOf(3, 1, 2, 1)).savedWideFavorites()
        assertEquals(listOf(3L, 1L, 2L), saved.songs.map { it.id })
        val read = NeteaseLibraryFavoriteView(listOf(song(1, "New title"), song(4), song(88)), listOf(4, 2, 1, 2), 42)
        val updated = retainWideFavoriteOrder(read, saved)
        assertEquals(listOf(4L, 2L, 1L), updated.songs.map { it.id })
        assertEquals("New title", updated.songs.last().name)
        val foreign = retainWideFavoriteOrder(read.copy(playlistId = 99), saved)
        assertEquals(listOf(4L, 1L), foreign.songs.map { it.id })
    }

    @Test fun unknownOrderCanUseRelativeOrderButCannotRecreateRemovedRows() {
        val saved = NeteaseLibraryFavoriteView(listOf(song(3), song(1), song(2)), listOf(3, 1, 2), 42)
        val read = NeteaseLibraryFavoriteView(listOf(song(2), song(1), song(2)), null, 42)
        val filtered = retainWideFavoriteOrder(read, saved)
        assertNull(filtered.verifiedOrder)
        assertEquals(listOf(1L, 2L), filtered.songs.map { it.id })
        assertEquals(listOf(2L, 1L), retainWideFavoriteOrder(read.copy(playlistId = null), saved).songs.map { it.id })
        assertEquals(emptyList(), retainWideFavoriteOrder(read.copy(songs = emptyList()), saved).songs)
    }

    @Test fun wrongOwnerAndOldRevisionCannotReadOrPublishAndConfirmedRemovalRemainsDeadOnRetry() {
        val memory = WideLibraryMemory()
        val first = WideLibraryOwner(123, 7)
        val resignedIn = first.copy(revision = 8)
        val second = WideLibraryOwner(456, 9)
        memory.bind(first)
        memory.recordFavorites(first, NeteaseLibraryFavoriteView(listOf(song(10)), listOf(10), 77))
        assertEquals(listOf(3L, 2L, 1L), memory.recordPlaylists(first, listOf(list(3), list(2), list(1), list(2))).map { it.id })
        memory.confirmRemoval(first, 2)
        assertEquals(listOf(3L, 1L), memory.recordPlaylists(first, listOf(list(3), list(2), list(1))).map { it.id })
        assertEquals(listOf(1L), memory.recordPlaylists(first, listOf(list(1))).map { it.id })
        assertEquals(listOf(1L), memory.recordPlaylists(first, listOf(list(2), list(1))).map { it.id })
        assertNull(memory.playlists(resignedIn))
        assertNull(memory.favorites(second))
        assertFailsWith<CancellationException> { memory.recordPlaylists(second, listOf(list(2))) }
        memory.bind(second)
        memory.recordFavorites(first, NeteaseLibraryFavoriteView(listOf(song(10)), listOf(10), 77))
        assertNull(memory.favorites(second))
        assertEquals(listOf(2L), memory.recordPlaylists(second, listOf(list(2))).map { it.id })
        memory.bind(null)
        assertNull(memory.playlists(second))
    }

    @Test fun partialUpdatesOnlyTouchOwnedSavedFileAndNeverExtendOtherSectionsAge() = withCache { root, cache ->
        val old = NeteaseLibrarySnapshot(listOf(list(3), list(2), list(1)), listOf(song(3), song(2)), listOf(song(9)),
            88, listOf(3, 2))
        cache.saveSnapshot(100, old)
        cache.saveSnapshot(200, old.copy(playlists = listOf(list(5))))
        val stable = File(root, "library_200.json").readBytes().toList()
        val selected = File(root, "library_100.json").toPath()
        Files.setLastModifiedTime(selected, FileTime.fromMillis(System.currentTimeMillis() - 4L * 24 * 60 * 60 * 1000))
        val stamp = Files.getLastModifiedTime(selected)
        cache.updateExistingLibrarySnapshot(100, {}) { it.copy(playlists = it.playlists.filterNot { row -> row.id == 2L }) }
        val fresh = assertNotNull(cache.loadSnapshot(100))
        assertEquals(listOf(3L, 1L), fresh.playlists.map { it.id })
        assertEquals(old.likedSongs, fresh.likedSongs)
        assertEquals(old.recentSongs, fresh.recentSongs)
        assertEquals(old.favoriteOrderedIds, fresh.favoriteOrderedIds)
        assertEquals(stamp, Files.getLastModifiedTime(selected))
        assertEquals(stable, File(root, "library_200.json").readBytes().toList())
        cache.updateExistingLibrarySnapshot(303, {}) { error("Do not fabricate unknown archive or another account's data") }
        assertNull(cache.loadSnapshot(303))
    }

    @Test fun losingOwnerDuringPartialWriteLeavesTheValidOldSnapshotByteExact() = withCache { root, cache ->
        cache.saveSnapshot(17, NeteaseLibrarySnapshot(listOf(list(2)), emptyList(), emptyList(), null))
        val file = File(root, "library_17.json")
        val before = file.readBytes().toList()
        var active = true
        assertFailsWith<CancellationException> {
            cache.updateExistingLibrarySnapshot(17, { if (!active) throw CancellationException("owner changed") }) {
                active = false
                it.copy(playlists = emptyList())
            }
        }
        assertEquals(before, file.readBytes().toList())
        assertEquals(listOf("library_17.json"), root.list()?.toList())
    }

    private fun withCache(block: suspend (File, NeteaseLibraryCache) -> Unit) = runBlocking<Unit> {
        val path = Files.createTempDirectory("wide-library-qa").toFile()
        try { block(path, NeteaseLibraryCache(path)) } finally { path.deleteRecursively() }
    }
}
