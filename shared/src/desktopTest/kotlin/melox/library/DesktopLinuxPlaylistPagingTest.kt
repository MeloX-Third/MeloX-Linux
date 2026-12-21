package melox.library

import kotlinx.coroutines.runBlocking
import melox.music.model.*
import melox.music.provider.PlaylistCapability
import melox.music.provider.loadAllPlaylistTracks
import org.junit.Assert.*
import org.junit.Test

class DesktopLinuxPlaylistPagingTest {
    @Test fun repeatedPageDoesNotDuplicateRowsOrLoop() = runBlocking {
        val p = MusicPlaylistSummary(MusicResourceId(MusicSource.Local, "fixture"),"Fixture",trackCount = 999)
        val items = listOf(MusicTrack(MusicResourceId(MusicSource.Local,"song"),"Title",emptyList()))
        val calls = mutableListOf<Int>()
        val provider = object : PlaylistCapability {
            override suspend fun playlistDetail(playlist: MusicPlaylistSummary, page: Int, pageSize: Int): MusicPlaylistDetail {
                calls += page
                return MusicPlaylistDetail(p,items,total=999)
            }
        }
        assertEquals(items, provider.loadAllPlaylistTracks(p,1).tracks)
        assertEquals(listOf(1,2),calls)
    }
    @Test fun acceptsProviderPageLimitWithoutAdvertisedTotalAndKeepsRepeatedMemberships() = runBlocking {
        val p = MusicPlaylistSummary(MusicResourceId(MusicSource.Local, "fixture"), "Playlist")
        fun track(id: String) = MusicTrack(MusicResourceId(MusicSource.Local,id),id,emptyList())
        val pages = listOf(listOf(track("a"),track("b")), listOf(track("b"),track("c")), emptyList())
        val calls = mutableListOf<Int>()
        val provider = object : PlaylistCapability {
            override suspend fun playlistDetail(playlist: MusicPlaylistSummary, page: Int, pageSize: Int): MusicPlaylistDetail {
                calls += page
                return MusicPlaylistDetail(p,pages[page-1],total=null)
            }
        }
        val got = provider.loadAllPlaylistTracks(p,200)
        assertEquals(listOf("a","b","b","c"),got.tracks.map { it.id.value })
        assertEquals(4,got.summary.trackCount)
        assertEquals(listOf(1,2,3),calls)
    }
}
