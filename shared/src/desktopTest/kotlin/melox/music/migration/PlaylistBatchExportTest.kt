package melox.music.migration

import kotlinx.coroutines.*
import melox.platform.getPreferences
import melox.provider.local.*
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.*

class BatchExportFixture(private val tag:String) {
    private val catalog=LocalMusicRepository(getPreferences("d_batch_lib_"+tag))
    val prefs=getPreferences("d_batch_result_"+tag)
    private val jelly=JellyfinMigrationFixture(4)
    val created=mutableListOf<String>(); val appends=mutableListOf<Pair<Long,Long>>()
    var failAt:Pair<Long,Long>?=null
    var stopAfter:()->Unit={}
    var searchStarted:CompletableDeferred<Unit>?=null
    val destination=object:PrivatePlaylistDestination {
        override fun identity()="synthetic-d"
        override suspend fun find(title:String,artist:String):List<TransferTrack> {
            require(artist=="Fixture artist")
            searchStarted?.let { it.complete(Unit);awaitCancellation() }
            val n=title.removePrefix("Song ").toLongOrNull() ?: return emptyList()
            return listOf(TransferTrack((n+1).toString(),title,artist,40000))
        }
        override suspend fun createPrivate(name:String,identity:String):Long {
            require(identity==this.identity());created+=name;return 700L+created.size
        }
        override suspend fun appendOnce(playlist:Long,song:Long,identity:String) {
            require(identity==this.identity());val key=playlist to song;appends+=key
            if(key==failAt) throw IOException("fixture: second append response lost")
            stopAfter()
        }
    }
    fun service()=NeteasePlaylistExport(destination,catalog,prefs,jelly.reader())
    fun seed() {
        catalog.replaceTracks(listOf("0","1","missing").map { LocalTrackRecord("t"+it,"file:///unused"+it,"fixture","Song "+it,"Fixture artist","",40000,"audio/wav",1,1) })
        catalog.savePlaylist(LocalPlaylist("start","Local start",listOf("t0","t0")))
        catalog.savePlaylist(LocalPlaylist("skip","No matching songs",listOf("tmissing")))
        catalog.savePlaylist(LocalPlaylist("last","Local last",listOf("t1")))
    }
    suspend fun choices(s:NeteasePlaylistExport):List<ExportBatchInput> {
        val l=s.lists().associateBy {it.id}
        return listOf(ExportBatchInput.Local(l.getValue("start")),ExportBatchInput.Jellyfin(s.jellyfinLists().single()),
            ExportBatchInput.Local(l.getValue("skip")),ExportBatchInput.Local(LocalPlaylist("removed","Removed before preview",emptyList())),
            ExportBatchInput.Local(l.getValue("last")))
    }
}
class PlaylistBatchExportTest {
    private fun fixture()=BatchExportFixture(java.util.UUID.randomUUID().toString()).apply {seed()}
    @Test fun mixedPreviewThenOnePrivateListPerEligibleChoice()=runBlocking<Unit>{
        val f=fixture();val s=f.service();val input=f.choices(s)
        assertFailsWith<IllegalArgumentException>{s.previewBatch(input+input.first())}
        val p=s.previewBatch(input)
        assertEquals(3,p.ready);assertEquals(listOf(1,2,0,null,1),p.items.map {it.preview?.uniqueSongIds?.size})
        assertEquals(1,p.items[1].preview!!.plan.rows.count {it.local==null})
        assertTrue(f.created.isEmpty());assertNull(s.lastBatchReceipt())
        val events=mutableListOf<Int>()
        val r=s.submitBatch(p,AtomicBoolean()){ events+=it.lines.count {t->t.state==ExportBatchState.Done} }
        assertEquals(listOf(0,1,2,3),events)
        assertEquals(listOf(ExportBatchState.Done,ExportBatchState.Done,ExportBatchState.NotMatched,ExportBatchState.PreviewFailed,ExportBatchState.Done),r.lines.map{it.state})
        assertEquals(listOf("Local start","Fixture Jellyfin","Local last"),f.created)
        assertEquals(listOf(701L to 1L,702L to 1L,702L to 2L,703L to 2L),f.appends)
        assertFailsWith<IllegalStateException>{f.service().submitBatch(p,AtomicBoolean())}
    }
    @Test fun lostAckStopsQueueAndPreReservesUnstartedChildren()=runBlocking<Unit>{
        val f=fixture();val s=f.service();val p=s.previewBatch(f.choices(s))
        f.failAt=702L to 2L
        val r=s.submitBatch(p,AtomicBoolean())
        assertEquals(listOf(ExportBatchState.Done,ExportBatchState.Unknown,ExportBatchState.NotMatched,ExportBatchState.PreviewFailed,ExportBatchState.NotStarted),r.lines.map{it.state})
        assertEquals(1,r.lines[1].confirmed);assertEquals(702L,r.lines[1].listId)
        val reopened=f.service();assertEquals(r,reopened.lastBatchReceipt());val last=reopened.lastReceipt()!!
        assertTrue(reopened.needsReview(last))
        assertFailsWith<IllegalStateException>{reopened.submitBatch(p,AtomicBoolean())}
        reopened.acknowledge(last)
        assertFailsWith<IllegalStateException>{reopened.submitBatch(p,AtomicBoolean())}
        assertFailsWith<IllegalStateException>{reopened.submit(p.items.last().preview!!,AtomicBoolean())}
        assertEquals(listOf("Local start","Fixture Jellyfin"),f.created)
    }
    @Test fun stopDoesNotStartAnyFollowingList()=runBlocking<Unit>{
        val f=fixture();val s=f.service();val p=s.previewBatch(f.choices(s));val stop=AtomicBoolean()
        f.stopAfter={ if(f.appends.size==2) stop.set(true) }
        val r=s.submitBatch(p,stop)
        assertEquals(ExportBatchState.Done,r.lines[0].state)
        assertEquals(ExportBatchState.Stopped,r.lines[1].state);assertEquals(1,r.lines[1].confirmed)
        assertEquals(ExportBatchState.NotStarted,r.lines.last().state);assertEquals(2,f.created.size)
    }
    @Test fun cancelledPreviewWritesNothing()=runBlocking<Unit> {
        val f=fixture();val s=f.service();val picks=f.choices(s)
        val started=CompletableDeferred<Unit>();f.searchStarted=started
        val job=launch {s.previewBatch(picks)}
        withTimeout(3000){started.await()};job.cancelAndJoin()
        assertNull(s.lastReceipt());assertNull(s.lastBatchReceipt());assertTrue(f.created.isEmpty())
    }
}
