package melox.music.migration

import kotlinx.coroutines.*
import melox.platform.getPreferences
import melox.provider.local.*
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody

class NeteasePlaylistExportTest {
    private class Fake : PrivatePlaylistDestination {
        var searches=0; var creates=0; val adds=mutableListOf<Long>(); var session="mock-A"
        var failCreate=false; var failOn:Long?=null; var afterAdd:()->Unit={}
        override fun identity()=session
        override suspend fun find(title:String,artist:String):List<TransferTrack> {
            searches++
            val id=when(title){"One"->"11"; "Two"->"22";else->return emptyList()}
            return listOf(TransferTrack(id,title,artist,30000))
        }
        override suspend fun createPrivate(name:String,identity:String):Long {
            require(identity==session); creates++; if(failCreate) throw IOException("mock lost acknowledgement"); return 123
        }
        override suspend fun appendOnce(playlist:Long,song:Long,identity:String) {
            require(identity==session && playlist==123L);adds+=song
            if(song==failOn) throw IOException("mock lost acknowledgement")
            afterAdd()
        }
    }
    private fun runCase(block:suspend (NeteasePlaylistExport,Fake,LocalPlaylist,()->NeteasePlaylistExport)->Unit) = runBlocking {
        val tag=UUID.randomUUID().toString()
        val prefs=getPreferences("export_test_$tag"); val catalog=getPreferences("export_library_$tag")
        val lib=LocalMusicRepository(catalog);val fake=Fake();fun service()=NeteasePlaylistExport(fake,lib,prefs)
        try {
            lib.replaceTracks(listOf("One","Two","Absent").map { LocalTrackRecord(it,"file:///$it.wav",it,it,"Artist","",30000,"audio/wav",1,1) })
            val list=LocalPlaylist("generated","Mock private",listOf("One","Absent","Two","One","deleted"))
            lib.savePlaylist(list);block(service(),fake,list,::service)
        } finally {prefs.clear();catalog.clear()}
    }
    @Test fun explicitSubmitOnlyAndNoReplayEvenAfterLaterSuccess()=runCase { s,f,list,_ ->
        val p=s.preview(list); assertEquals(0,f.creates);assertTrue(f.adds.isEmpty())
        assertEquals(3,f.searches);assertEquals(5,p.plan.rows.size);assertEquals(3,p.plan.matched)
        assertEquals(listOf(11L,22L),p.uniqueSongIds);assertNull(p.plan.rows.last().local)
        val first=s.submit(p,AtomicBoolean(false));assertEquals(ExportPhase.Done,first.phase);assertEquals(2,first.confirmed)
        assertFailsWith<IllegalStateException>{s.submit(p,AtomicBoolean())}
        val next=s.preview(list);s.submit(next,AtomicBoolean());assertFailsWith<IllegalStateException>{s.submit(p,AtomicBoolean())}
        assertEquals(2,f.creates);assertEquals(listOf(11L,22L,11L,22L),f.adds)
    }
    @Test fun partialOrUnknownNeverBlindlyRetried()=runCase { s,f,list,reopen ->
        f.failOn=22
        val p=s.preview(list);val result=s.submit(p,AtomicBoolean())
        assertEquals(ExportPhase.Unknown,result.phase);assertEquals(1,result.confirmed);assertEquals(123L,result.listId)
        val again=reopen();assertTrue(again.needsReview(again.lastReceipt()!!))
        assertFailsWith<IllegalStateException>{again.submit(again.preview(list),AtomicBoolean())}
        again.acknowledge(result);assertFailsWith<IllegalStateException>{again.submit(p,AtomicBoolean())}
        assertEquals(1,f.creates);assertEquals(listOf(11L,22L),f.adds)
    }
    @Test fun unknownCreateAndIdentityChange()=runCase { s,f,list,_ ->
        val p=s.preview(list); f.session="another"
        assertFailsWith<IllegalStateException>{s.submit(p,AtomicBoolean())};assertEquals(0,f.creates)
        f.session=p.identity;f.failCreate=true
        val r=s.submit(p,AtomicBoolean()); assertEquals(ExportPhase.Unknown,r.phase);assertNull(r.listId);assertEquals(1,f.creates)
        assertTrue(f.adds.isEmpty());assertTrue(s.needsReview(r))
    }
    @Test fun stopBetweenWritesRetainsAcknowledgedCount()=runCase { s,f,list,_ ->
        val stop=AtomicBoolean();f.afterAdd={stop.set(true)}
        val r=s.submit(s.preview(list),stop);assertEquals(ExportPhase.Stopped,r.phase);assertEquals(1,r.confirmed)
        assertEquals(listOf(11L),f.adds);assertTrue(s.needsReview(r))
    }
    @Test fun productionNetEaseAdapterUsesOneAppendWithoutReplay() = runBlocking {
        val paths = mutableListOf<String>()
        var session = "MUSIC_U=synthetic-test-placeholder"
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            // Terminal offline interceptor: never calls proceed, opens no socket.
            val req = chain.request()
            val path = req.url.encodedPath
            paths += path
            if (path.endsWith("/manipulate/tracks")) throw IOException("mock lost acknowledgement")
            check(path.endsWith("/playlist/create"))
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("fixture only")
                .body("""{"code":200,"playlist":{"id":123,"name":"Mock"}}""".toResponseBody("application/json".toMediaType())).build()
        }.build()
        val target = NeteasePrivateDestination({ session }, transport)
        val identity = target.identity()
        assertEquals(123L,target.createPrivate("Mock",identity))
        assertFailsWith<IOException> {target.appendOnce(123L,11L,identity)}
        assertEquals(2,paths.size)
        session = "MUSIC_U=other-synthetic-placeholder"
        assertFailsWith<IllegalStateException>{target.createPrivate("Mock",identity)}
        assertEquals(2,paths.size)
    }
}
