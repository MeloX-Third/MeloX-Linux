package melox.ui.desktop

import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlin.test.*
import melox.music.model.*
import melox.music.provider.MeloXLegacyUiBridge
import melox.platform.getPreferences
import melox.provider.local.*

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
    @Test fun persistsAndRejectsStaleAnchorWithoutDeletingHiddenSlots()=runBlocking<Unit>{
        val prefs=getPreferences("local_playlist_order_"+UUID.randomUUID())
        val repo=LocalMusicRepository(prefs)
        val temp=Files.createTempDirectory("playlist-order").toFile()
        val a="a-"+"x".repeat(110); val b="b-"+"x".repeat(110); val c="c-"+"x".repeat(110)
        try {
            repo.replaceTracks(listOf(a,b,c).mapIndexed { i,key ->
                val f=File(temp,"track-$i.wav").apply{writeBytes(byteArrayOf(1,2,3))}
                LocalTrackRecord(key,f.toURI().toString(),f.name,"Identical","Artist $i","",5000,"audio/wav",3L,1L)
            })
            repo.savePlaylist(LocalPlaylist("first","First",listOf(a)))
            repo.savePlaylist(LocalPlaylist("list","Fixture",listOf(a,"missing",b,c)))
            repo.savePlaylist(LocalPlaylist("third","Third",listOf(c)))
            val provider=LocalProvider(repository=repo)
            val list=MusicPlaylistSummary(MusicResourceId(MusicSource.Local,"list"),"Fixture")
            assertFalse(provider.moveAdjacentPlaylistTrack(list,b,c,true))
            assertTrue(provider.moveAdjacentPlaylistTrack(list,b,a,true))
            assertFalse(provider.moveAdjacentPlaylistTrack(list,b,a,true))
            val reopened=LocalMusicRepository(prefs)
            assertEquals(listOf("first","list","third"),reopened.playlists().map { it.id })
            assertEquals(listOf(b,"missing",a,c),reopened.playlists()[1].trackKeys)
            assertEquals(listOf(b,a,c),LocalProvider(repository=reopened).playlistDetail(list,1,25).tracks.map { it.id.value })
            assertEquals(listOf(a,b,c),reopened.tracks().map{it.fileKey})
            assertEquals(3L,File(temp,"track-0.wav").length())
            assertFailsWith<IllegalArgumentException> {
                provider.moveAdjacentPlaylistTrack(list.copy(id=MusicResourceId(MusicSource.Netease,"list")),b,a,false)
            }
            assertTrue(provider.moveAdjacentPlaylistTrack(list,b,a,false))
            assertEquals(listOf(a,"missing",b,c),repo.playlists()[1].trackKeys)
        } finally { prefs.clear(); temp.deleteRecursively() }
    }
}
