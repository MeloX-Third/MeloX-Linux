package melox.music.provider
import melox.music.model.*
import melox.platform.getPreferences
import melox.provider.local.LocalTrackRecord
import org.junit.Assert.*
import org.junit.Test
class IndexedFavoritesTest {
    private fun rec(key:String,title:String,fav:Boolean=false)=LocalTrackRecord(key,"file:///only-in-index/"+key,"x.wav",title,"A","Album",5000,"audio/wav",999,22,isFavorite=fav)
    private fun input(key:String,source:MusicSource=MusicSource.Local)=MusicTrack(MusicResourceId(source,key),"old title",emptyList())
    @Test fun defaultOffEmptyCreateNeverReadsIndex(){
        val p=getPreferences("n32-test-"+java.util.UUID.randomUUID());val s=UnifiedLocalFavoritesStore(p){error("must not read existing stars for an empty collection")}
        assertFalse(s.enabled());assertFalse(s.initialized());assertEquals(0,s.initialize(false));assertTrue(s.enabled());assertTrue(s.initialized())
    }
    @Test fun optInImportReadsOnlyExistingStarsAndKeepsOrder(){
        val p=getPreferences("n32-test-"+java.util.UUID.randomUUID());var list=listOf(rec("one","Harbor",true),rec("two","Amber"),rec("three","Harbor",true));val store=UnifiedLocalFavoritesStore(p){list}
        assertEquals(2,store.initialize(true));store.set(input("two"),true);store.reorder(input("two"),0);assertEquals(listOf("two","one","three"),store.tracks().map{it.id.value})
        assertFalse(p.getString("local_state_v1","")!!.contains("file:///"));assertFalse(list[1].isFavorite)
        val cold=UnifiedLocalFavoritesStore(p){list};assertEquals(listOf("two","one","three"),cold.tracks().map {it.id.value})
        cold.setEnabled(false);assertFalse(cold.enabled());assertTrue(runCatching{cold.set(input("one"),false)}.isFailure);cold.setEnabled(true);cold.set(input("one"),false);assertEquals(listOf("two","three"),cold.tracks().map{it.id.value})
    }
    @Test fun staleOrForeignIdentityNeverResolvesAnotherSong(){
        val p=getPreferences("n32-test-"+java.util.UUID.randomUUID());var list=listOf(rec("one","Song",true),rec("two","Song",true));val store=UnifiedLocalFavoritesStore(p){list};store.initialize(true)
        list=listOf(rec("two","Renamed",true));val live=store.tracks();assertEquals(TrackAvailability.Unavailable,live[0].availability);assertEquals(ProviderTrackMetadata.Empty,live[0].providerMetadata);assertEquals("Renamed",live[1].title)
        assertFalse(store.contains(input("two",MusicSource.Netease)));assertTrue(runCatching{store.set(input("two",MusicSource.Netease),true)}.isFailure);assertTrue(runCatching{store.set(input("one"),true)}.isFailure);store.set(input("one"),false);assertEquals("two",store.tracks().single().id.value)
    }
    @Test fun countDoesNotLoadTheMediaIndex(){
        val p=getPreferences("n32-test-"+java.util.UUID.randomUUID());var probes=0
        val store=UnifiedLocalFavoritesStore(p){probes++;listOf(rec("a","A",true))};store.initialize(true)
        val initial=probes;assertEquals(1,store.count());assertEquals(initial,probes);assertEquals(1,store.tracks().size);assertEquals(initial+1,probes)
    }
    @Test fun unreadableRecordNeverReinitializedOrOverwritten(){
        val p=getPreferences("n32-test-"+java.util.UUID.randomUUID());val corrupt="""{"initialized":true,"enabled":true,"rows":[{"id":"absent-title"}]}""";p.putString("local_state_v1",corrupt)
        val s=UnifiedLocalFavoritesStore(p){emptyList()};assertTrue(runCatching {s.tracks()}.isFailure);assertTrue(runCatching{s.initialize(false)}.isFailure);assertEquals(corrupt,p.getString("local_state_v1",null))
    }
}
