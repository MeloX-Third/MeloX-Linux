package melox.music.migration

import kotlinx.coroutines.*
import melox.platform.getPreferences
import melox.provider.jellyfin.JellyfinSession
import melox.provider.local.LocalMusicRepository
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.*

/** Real Jellyfin reader and pagination with terminal HTTP responses and a non-network target. */
class JellyfinMigrationFixture(val size:Int=51) {
    var session = JellyfinSession("https://fixture.invalid","only-fixture","tester","server","tester")
    val reads=mutableListOf<String>(); val queries=mutableListOf<Pair<String,String>>()
    var creates=0; val appended=mutableListOf<Long>()
    var badCount=false; var failAppend: Long?=null; var searchStarted:CompletableDeferred<Unit>?=null
    val tag=UUID.randomUUID().toString()
    private val prefs=getPreferences("migrate_jellyfin_test_"+tag)
    private val localPrefs=getPreferences("migrate_jellyfin_lib_"+tag)
    private val http=OkHttpClient.Builder().addInterceptor { chain ->
        val req=chain.request();check(req.method=="GET" && req.url.host=="fixture.invalid" && req.header("X-Emby-Token")=="only-fixture")
        val path=req.url.encodedPath;val offset=req.url.queryParameter("StartIndex")!!.toInt()
        reads.add("$path:$offset")
        val rows=JSONArray()
        val total=when(path) {
            "/Users/tester/Items" -> { check(offset==0); rows.put(JSONObject().put("Name","Fixture Jellyfin").put("Id","my-list").put("ChildCount",size));1 }
            "/Playlists/my-list/Items" -> {
                for(i in offset until minOf(offset+50,size)) {
                    val key=when {i==size-1->"missing"; i==size-2->"0"; else->i.toString()}
                    rows.put(JSONObject().put("Id","private-source-$key").put("Name","Song $key")
                        .put("PlaylistItemId","fixture-membership-$i").put("AlbumArtist","Fixture artist").put("RunTimeTicks",400_000_000L)
                        .put("ProviderIds",JSONObject().put("ISRC",if(i==0) "usabc2000001" else "bad")))
                }
                if(badCount && offset>0) size-1 else size
            }
            else -> error("unexpected offline request")
        }
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
            .body(JSONObject().put("StartIndex",offset).put("TotalRecordCount",total).put("Items",rows).toString().toResponseBody("application/json".toMediaType())).build()
    }.build()
    val destination=object:PrivatePlaylistDestination {
        override fun identity()="target-fixture"
        override suspend fun find(title:String,artist:String):List<TransferTrack> {
            require(title.startsWith("Song ") && artist=="Fixture artist")
            queries+=title to artist
            searchStarted?.let {it.complete(Unit);awaitCancellation()}
            val key=title.removePrefix("Song ").toLongOrNull() ?: return emptyList()
            return listOf(TransferTrack((key+1).toString(),title,artist,40000))
        }
        override suspend fun createPrivate(name:String,identity:String):Long { require(name=="Fixture Jellyfin" && identity=="target-fixture");creates++;return 456 }
        override suspend fun appendOnce(playlist:Long,song:Long,identity:String) { require(playlist==456L && identity=="target-fixture");appended+=song; if(song==failAppend) throw java.io.IOException("synthetic missing ACK") }
    }
    fun reader() = JellyfinExportSource({session},http)
    fun service() = NeteasePlaylistExport(destination,LocalMusicRepository(localPrefs),prefs,JellyfinExportSource({session},http))
    fun close() { prefs.clear();localPrefs.clear() }
}
class JellyfinExportSourceTest {
    @Test fun serverRecordingCodesSurviveSourceReadWithoutTargetWrites()=runBlocking<Unit>{
        val f=JellyfinMigrationFixture(size=4)
        try {
            val reader=f.reader()
            val tracks=reader.tracks(reader.lists().single())
            assertEquals(listOf("USABC2000001",null,null,null),tracks.map { it.isrc })
            assertTrue(f.queries.isEmpty());assertEquals(0,f.creates);assertTrue(f.appended.isEmpty())
        } finally { f.close() }
    }

    @Test fun fullSourcePaginationIsReadOnlyAndSafeToSubmit()=runBlocking<Unit>{
        val f=JellyfinMigrationFixture()
        try {
            val service=f.service(); val choice=service.jellyfinLists().single()
            assertEquals(listOf("/Users/tester/Items:0"),f.reads);assertEquals(0,f.queries.size)
            val p=service.preview(choice)
            assertEquals(listOf("/Users/tester/Items:0","/Playlists/my-list/Items:0","/Playlists/my-list/Items:50"),f.reads)
            assertEquals(51,p.plan.rows.size);assertEquals(50,p.plan.matched); assertEquals(49,p.uniqueSongIds.size)
            assertEquals(1L,p.uniqueSongIds.first());assertEquals("Song missing",p.plan.rows.last().original.title);assertNull(p.plan.rows.last().local)
            assertEquals(50,f.queries.size);assertEquals(0,f.creates);assertTrue(f.appended.isEmpty())
            val done=service.submit(p,AtomicBoolean());assertEquals(ExportPhase.Done,done.phase);assertEquals(49,done.confirmed)
            assertEquals((1L..49L).toList(),f.appended);assertFailsWith<IllegalStateException>{f.service().submit(p,AtomicBoolean())}
            assertEquals(1,f.creates)
        } finally { f.close() }
    }
    @Test fun sourceBindingAndAdvertisedCountsMustHold()=runBlocking<Unit>{
        val f=JellyfinMigrationFixture()
        try {
            val service=f.service();val pick=service.jellyfinLists().single()
            f.badCount=true;assertFailsWith<IllegalStateException>{service.preview(pick)}
            assertTrue(f.queries.isEmpty());f.badCount=false
            val p=service.preview(pick)
            f.session=f.session.copy(serverId="changed")
            assertFailsWith<IllegalStateException>{service.preview(pick)}
            assertFailsWith<IllegalStateException>{service.submit(p,AtomicBoolean())}
            assertEquals(0,f.creates);assertTrue(f.appended.isEmpty());assertNull(service.lastReceipt())
        } finally {f.close()}
    }
    @Test fun cancelCloudPreviewDoesNotWrite()=runBlocking<Unit>{
        val f=JellyfinMigrationFixture(4)
        try {
            val service=f.service();val choice=service.jellyfinLists().single()
            val started=CompletableDeferred<Unit>();f.searchStarted=started
            val job=launch{service.preview(choice)}
            withTimeout(3000){started.await()};job.cancelAndJoin()
            assertNull(service.lastReceipt());assertEquals(0,f.creates);assertTrue(f.appended.isEmpty())
        } finally {f.close()}
    }
}
