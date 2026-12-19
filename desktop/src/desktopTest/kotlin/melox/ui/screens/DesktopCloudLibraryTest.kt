package melox.ui.screens

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import melox.model.SearchSong
import melox.network.MeloXCloudPage
import melox.network.MeloXCloudSong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopCloudLibraryTest {
    private fun song(id: Long, title: String = "Track $id") =
        MeloXCloudSong(id, SearchSong(id, title, "Fixture Artist", "Fixture Album", null))
    private fun page(vararg songs: MeloXCloudSong, more: Boolean = false, raw: Int = songs.size) =
        MeloXCloudPage(songs.toList(), 23, 0, 0, more, raw)

    @Test fun primaryRowsSurviveAnAppendFailureAndRetryUsesRawOffset() = runBlocking {
        val offsets = mutableListOf<Int>()
        var fail = true
        val library = DesktopCloudLibrary { limit, offset ->
            assertEquals(100, limit)
            offsets += offset
            when (offset) {
                0 -> page(song(1), more = true, raw = 5)
                5 -> if (fail) {
                    fail = false
                    throw IOException("synthetic later failure")
                } else page(song(1, "Do not replace"), song(2, "Only on page two"))
                else -> error("unexpected offset $offset")
            }
        }
        library.refresh()
        assertEquals(listOf(1L), library.current.songs.map { it.id })
        assertEquals(listOf(0), offsets)
        library.append()
        assertTrue(library.current.appendFailed)
        assertEquals(listOf(1L), library.current.songs.map { it.id })
        library.append()
        library.append(retry = true)
        assertEquals(listOf(0, 5, 5), offsets)
        assertEquals(listOf(1L, 2L), library.current.songs.map { it.id })
        assertEquals("Track 1", library.current.songs.first().song.name)
        assertEquals(listOf(2L), library.current.matches(" only ON page ").map { it.id })
        assertFalse(library.current.hasMore)
        assertFalse(library.current.appendFailed)
    }

    @Test fun capAndNoProgressRemainDifferentFromSuccessfulEmptyList() = runBlocking {
        val cap = DesktopCloudLibrary(maxPages = 2) { _, offset ->
            page(song((offset + 1).toLong()), more = true)
        }
        cap.refresh()
        cap.append()
        assertTrue(cap.current.incomplete)
        assertFalse(cap.current.hasMore)

        val stalled = DesktopCloudLibrary { _, _ -> page(more = true) }
        stalled.refresh()
        assertTrue(stalled.current.incomplete)
        assertFalse(stalled.current.hasMore)

        val empty = DesktopCloudLibrary { _, _ -> page() }
        empty.refresh()
        assertTrue(empty.current.songs.isEmpty())
        assertFalse(empty.current.incomplete)
        assertFalse(empty.current.initialFailed)
    }

    @Test fun refreshCancelsOldReadAndPreventsStaleRows() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val pending = CompletableDeferred<MeloXCloudPage>()
        var revision = 0
        val library = DesktopCloudLibrary { _, offset ->
            if (offset == 0) {
                if (++revision == 1) page(song(1), more = true) else page(song(3))
            } else {
                entered.complete(Unit)
                pending.await()
            }
        }
        library.refresh()
        val old = launch { library.append() }
        entered.await()
        library.refresh()
        pending.complete(page(song(2)))
        old.join()
        assertTrue(old.isCancelled)
        assertEquals(listOf(3L), library.current.songs.map { it.id })
        assertFalse(library.current.initialFailed)
        assertFalse(library.current.appendFailed)
    }

    @Test fun leavingInitialReadDoesNotReportAProviderError() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val pending = CompletableDeferred<MeloXCloudPage>()
        val library = DesktopCloudLibrary { _, _ -> entered.complete(Unit); pending.await() }
        val old = launch { library.refresh() }
        entered.await()
        old.cancelAndJoin()
        assertFalse(library.current.initialFailed)
        assertTrue(library.current.songs.isEmpty())
    }

    @Test fun refreshFailurePreservesLoadedRowsAndRetriesFromOffsetZero() = runBlocking {
        val offsets = mutableListOf<Int>()
        val library = DesktopCloudLibrary { _, offset ->
            offsets += offset
            when (offsets.size) {
                1 -> page(song(1), more = true)
                2 -> throw IOException("synthetic refresh failure")
                else -> page(song(3))
            }
        }
        library.refresh()
        library.refresh()
        assertTrue(library.current.initialFailed)
        assertEquals(1L, library.current.songs.single().id)
        library.append() // cannot append an old pagination chain after its refresh failed
        library.refresh()
        assertEquals(listOf(0, 0, 0), offsets)
        assertEquals(3L, library.current.songs.single().id)
        assertFalse(library.current.initialFailed)
    }
}
