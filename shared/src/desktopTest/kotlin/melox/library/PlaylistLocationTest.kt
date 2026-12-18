package melox.library

import kotlinx.coroutines.runBlocking
import melox.model.SearchSong
import melox.music.model.*
import melox.music.provider.PlaylistCapability
import melox.music.provider.loadAllPlaylistTracks
import org.junit.Assert.*
import org.junit.Test

class PlaylistLocationTest {
    private fun track(source: MusicSource, value: String) =
        MusicTrack(MusicResourceId(source, value), "Same Title", listOf(MusicArtistRef(name = "Same Artist")))
    private fun song(track: MusicTrack) = SearchSong(99L, track.title, track.artistText, "", null, providerTrack = track)

    @Test fun identityDoesNotCollideWithAnotherSourceOrSameTitleAndLegacyId() {
        val a = track(MusicSource.Spotify, "101")
        val b = track(MusicSource.Local, "101")
        val c = track(MusicSource.Local, "102")
        val rows = listOf(a, b, c).map(::song)
        assertEquals(PlaylistLocation.VisibleRow(1), findPlaylistLocation(b.id, rows, rows))
        assertEquals(PlaylistLocation.VisibleRow(2), findPlaylistLocation(c.id, rows, rows))
        assertEquals(PlaylistLocation.OutsideList, findPlaylistLocation(MusicResourceId(MusicSource.Netease, "101"), rows, rows))
    }

    @Test fun filteredTrackOnlyClearsFilterWhenItsIdentityReallyExists() {
        val current = track(MusicSource.Local, "213")
        val visible = listOf(song(track(MusicSource.Local, "007")))
        assertEquals(PlaylistLocation.HiddenByFilter, findPlaylistLocation(current.id, visible + song(current), visible))
        assertEquals(PlaylistLocation.OutsideList, findPlaylistLocation(current.id, visible, visible))
        assertEquals(PlaylistLocation.NoTrack, findPlaylistLocation(null, visible, visible))
    }

    @Test fun sameResourceInMultipleRowsUsesFirstCurrentlyVisibleOccurrence() {
        val current = track(MusicSource.Local, "213")
        val other = track(MusicSource.Local, "001")
        val rows = listOf(song(other), song(current), song(current))
        assertEquals(PlaylistLocation.VisibleRow(1), findPlaylistLocation(current.id, rows, rows))
        assertEquals(PlaylistLocation.VisibleRow(0), findPlaylistLocation(current.id, rows, rows.drop(2)))
        assertEquals(2, playlistTrackListIndex(0, false))
        assertEquals(3, playlistTrackListIndex(0, true))
    }

    @Test fun legacyNeteaseRowsOnlyMatchTheirOwnSource() {
        val rows = listOf(SearchSong(67L, "Same Title", "Artist", "", null))
        assertEquals(PlaylistLocation.VisibleRow(0), findPlaylistLocation(MusicResourceId(MusicSource.Netease, "67"), rows, rows))
        assertEquals(PlaylistLocation.OutsideList, findPlaylistLocation(MusicResourceId(MusicSource.Local, "67"), rows, rows))
    }

    @Test fun secondProviderPageCanContainCurrentTrack() = runBlocking {
        val p = MusicPlaylistSummary(MusicResourceId(MusicSource.Local, "fixture"),"Fixture",trackCount = 213)
        val source = (1..213).map { track(MusicSource.Local, it.toString()) }
        val calls = mutableListOf<Int>()
        val provider = object : PlaylistCapability {
            override suspend fun playlistDetail(playlist: MusicPlaylistSummary, page: Int, pageSize: Int): MusicPlaylistDetail {
                calls += page
                return MusicPlaylistDetail(p, source.drop((page - 1) * pageSize).take(pageSize), source.size.toLong())
            }
        }
        val rows = provider.loadAllPlaylistTracks(p).tracks.map(::song)
        assertEquals(listOf(1,2), calls)
        assertEquals(213, rows.size)
        assertEquals(PlaylistLocation.VisibleRow(212), findPlaylistLocation(source.last().id, rows, rows))
        assertEquals(214, playlistTrackListIndex(212, false))
    }
}
