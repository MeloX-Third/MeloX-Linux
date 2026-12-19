package melox.ui.desktop

import kotlin.test.*
import melox.music.model.*
import melox.music.provider.MeloXLegacyUiBridge

class DesktopLocalPlaylistMoveTest {
    @Test fun menuUsesStableKeysRatherThanNamesOrFilteredPositions() {
        val list=MusicPlaylistSummary(MusicResourceId(MusicSource.Local,"playlist"),"Fixture")
        val rows=listOf("a","b","c").map { key ->
            MeloXLegacyUiBridge.track(MusicTrack(MusicResourceId(MusicSource.Local,key),"Identical",emptyList()))
        }
        assertEquals(listOf(DesktopLocalPlaylistMove("b","a",true),DesktopLocalPlaylistMove("b","c",false)),
            desktopLocalPlaylistMoves(list,rows,rows[1],""))
        assertEquals(listOf(DesktopLocalPlaylistMove("a","b",false)),desktopLocalPlaylistMoves(list,rows,rows[0]," "))
        assertTrue(desktopLocalPlaylistMoves(list,rows,rows[1],"Identical").isEmpty())
        assertTrue(desktopLocalPlaylistMoves(list.copy(id=MusicResourceId(MusicSource.Netease,"42")),rows,rows[1],"").isEmpty())
        assertTrue(desktopLocalPlaylistMoves(list,listOf(rows[1],rows[1]),rows[1],"").isEmpty())
    }
}
