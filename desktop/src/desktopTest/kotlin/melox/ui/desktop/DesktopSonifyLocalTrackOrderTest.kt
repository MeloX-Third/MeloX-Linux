package melox.ui.desktop

import java.util.Locale
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.junit.Test
import melox.music.model.MusicAlbumRef
import melox.music.model.MusicArtistRef
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import melox.music.model.MusicTrack

class DesktopSonifyLocalTrackOrderTest {
    private val a = song("amber", "Tidal Signal", listOf("Echo", "Aster"), "Blue Hours", 19000)
    private val b = song("beacon", "Harbor Bells", listOf("Anchor"), "Tidal Collection", 32000)
    private val c = song("coral", "Tidal Signal", listOf("Beacon"), "Blue Hours", null)
    private val red = song("amber", "Remote Tidal Signal", listOf("Echo"), "Blue Hours", 45000, MusicSource.Netease)
    private val index = listOf(a, b, c, red, a)

    @Test fun searchMatchesTitleJoinedArtistsAndAlbumWithoutMixingSources() {
        assertEquals(listOf(a,b,c), visible(text = "TiDaL"))
        assertEquals(listOf(a,c), visible(text = "blue hours"))
        assertEquals(listOf(a), visible(text = "echo / aster"))
        assertEquals(listOf(b), visible(text = "ANCHOR"))
        assertEquals(emptyList(), visible(text = "remote"))
        assertEquals(listOf(a,b,c), visible(text = "   "))
    }

    @Test fun defaultNameFirstArtistAndDurationOrderAreStableAndReversible() {
        assertEquals(listOf(a,b,c), visible())
        assertEquals(listOf(c,b,a), visible(descending = true))
        assertEquals(listOf(b,a,c), visible(sort = SonifyLocalTrackSort.Name))
        assertEquals(listOf(c,a,b), visible(sort = SonifyLocalTrackSort.Name, descending = true))
        assertEquals(listOf(b,c,a), visible(sort = SonifyLocalTrackSort.Artist))
        assertEquals(listOf(c,a,b), visible(sort = SonifyLocalTrackSort.Duration))
        assertEquals(listOf(b,a,c), visible(sort = SonifyLocalTrackSort.Duration, descending = true))
    }

    @Test fun individualAndPlayAllUseExactSortedVisibleQueueAndTypedIdentity() {
        val rows = visible(text = "blue hours", sort = SonifyLocalTrackSort.Duration, descending = true)
        assertEquals(listOf(a,c), rows)
        assertEquals(SonifyLocalTrackPlayback(rows,c.id), sonifyLocalPlayback(rows,picked=c.id))
        assertEquals(SonifyLocalTrackPlayback(rows,a.id), sonifyLocalPlayback(rows))
        assertNull(sonifyLocalPlayback(rows,picked=b.id))
        assertNull(sonifyLocalPlayback(rows,picked=red.id))
        assertNull(sonifyLocalPlayback(emptyList()))
    }

    @Test fun shuffleIsAPermutationOfOnlyVisibleAuthorizedOccurrences() {
        val rows = visible(text = "tidal")
        repeat(30) {
            val plan=assertNotNull(sonifyLocalPlayback(rows + listOf(a,red),shuffle=true,random=Random(it)))
            assertEquals(rows.size,plan.tracks.size)
            assertEquals(rows.toSet(),plan.tracks.toSet())
            assertEquals(plan.tracks.first().id,plan.first)
            assertFalse(plan.tracks.any { it.id.source != MusicSource.Local })
        }
    }

    private fun visible(text: String="", sort: SonifyLocalTrackSort=SonifyLocalTrackSort.Default, descending: Boolean=false) =
        sonifyVisibleLocalTracks(SonifyLocalTrackQuery(index,text,sort,descending,Locale.US))

    private fun song(id: String,name: String,artists: List<String>,album: String,ms: Long?,source: MusicSource=MusicSource.Local) =
        MusicTrack(MusicResourceId(source,id),name,artists.map { MusicArtistRef(name=it) },MusicAlbumRef(name=album),durationMs=ms)
}
