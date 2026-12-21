package melox.ui.screens

import melox.library.*
import melox.model.SearchSong
import melox.music.model.*
import org.junit.Assert.*
import org.junit.Test

class CompactPlaylistSlotTest {
    private val local = MusicResourceId(MusicSource.Local, "shelf")
    private fun song(id: String, title: String, artist: String, album: String) = SearchSong(7L, title, artist, album, null,
        providerTrack = MusicTrack(MusicResourceId(MusicSource.Local, id), title, listOf(MusicArtistRef(name = artist))))
    private val repeat = song("repeat", "Echo", "Jay", "Lake")
    private val rows = listOf(song("z", "Zulu", "First", "Moon"), repeat, song("a", "Acorn", "Zero", "Lake"), repeat)
    private val tokens = playlistTrackOccurrences(local, rows)
    private val playing = rows[3].playlistTrackIdentity()

    @Test fun sameObjectRepeatedGetsTwoDistinctOriginalSlotsInEverySort() {
        for (mode in MeloXPlaylistSortMode.entries) {
            val shown = compactPlaylistSlots(rows, mode, " eChO ")
            assertEquals(listOf(1,3), shown)
            assertSame(rows[shown[0]],rows[shown[1]])
            assertEquals(0,tokens[shown[0]]?.ordinal)
            assertEquals(1,tokens[shown[1]]?.ordinal)
        }
    }
    @Test fun filteringAndShuffleKeepTheChosenOccurrenceAttachedToItsRow() {
        val slots = compactPlaylistSlots(rows, MeloXPlaylistSortMode.Title, "Lake")
        assertEquals(listOf(2,1,3), slots)
        val permutation = listOf(2,0,1)
        val shuffled = permutation.map(slots::get)
        assertEquals(listOf(3,2,1), shuffled)
        assertEquals(1, tokens[shuffled[0]]?.ordinal)
        assertEquals(0, tokens[shuffled[2]]?.ordinal)
    }
    @Test fun locatingRestoresFilterOnlyForExactTargetNeverChoosesFirstDuplicate() {
        fun resolve(query: String, active: PlaylistTrackOccurrence?) : PlaylistLocation {
            val view = compactPlaylistSlots(rows, MeloXPlaylistSortMode.Title, query)
            return findScopedPlaylistLocation(playing,rows,view.map(rows::get),local,active,tokens,view.map(tokens::get))
        }
        assertEquals(PlaylistLocation.HiddenByFilter,resolve("Zulu",tokens[3]))
        assertEquals(PlaylistLocation.VisibleRow(2),resolve("",tokens[3]))
        assertEquals(PlaylistLocation.ExactOccurrenceUnavailable,resolve("",null))
        val other = playlistTrackOccurrences(MusicResourceId(MusicSource.Local, "elsewhere"),rows)
        assertEquals(PlaylistLocation.ExactOccurrenceUnavailable,resolve("",other[3]))
    }
    @Test fun sortedFilterPreservesPlaybackOrderAndSupportsGenuineNoMatches() {
        assertEquals(listOf(0,1,3,2),compactPlaylistSlots(rows,MeloXPlaylistSortMode.Artist,""))
        assertEquals(listOf(2,1,3,0),compactPlaylistSlots(rows,MeloXPlaylistSortMode.Album,""))
        assertEquals(emptyList<Int>(),compactPlaylistSlots(rows,MeloXPlaylistSortMode.Original,"not in this list"))
    }
}
