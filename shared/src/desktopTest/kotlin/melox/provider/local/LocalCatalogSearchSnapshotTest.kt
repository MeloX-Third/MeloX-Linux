package melox.provider.local

import kotlin.test.*
import kotlinx.coroutines.runBlocking
import melox.platform.getPreferences
import melox.music.model.MusicSource
import melox.music.provider.SearchCapability

class LocalCatalogSearchSnapshotTest {
    private val prefs=getPreferences("local_catalog_test_"+java.util.UUID.randomUUID())
    private val repo=LocalMusicRepository(prefs)
    private val local=LocalProvider(repository=repo)
    private fun id(i:Int)="999999999999999999999999000"+i.toString().padStart(3,'0')
    private fun item(i:Int,title:String="Fixture collection track "+i.toString().padStart(3,'0'))=
        LocalTrackRecord(id(i),"file:///fixture-path/part-$i.wav","part-$i.wav",title,"Fixture artist","Fixture album",2000L,"audio/wav",1L,1L)
    @AfterTest fun cleanup(){prefs.clear()}

    @Test fun searchMatchesTheNeutralProviderAndEveryLongIdSurvivesPaging()=runBlocking<Unit>{
        repo.replaceTracks((1..128).map { item(it) }+item(129,"Other group"))
        val snapshot=local.openCatalogSearch("  COLLECTION  ")
        assertEquals(128,snapshot.count)
        assertEquals(50,snapshot.visiblePages(1).size);assertEquals(100,snapshot.visiblePages(2).size)
        val final=snapshot.visiblePages(Int.MAX_VALUE)
        assertEquals((1..128).map(::id),final.map{it.id.value})
        assertTrue(final.all{it.id.source==MusicSource.Local})
        val legacy=(local as SearchCapability).searchSongs("collection",2,50).items
        assertEquals(legacy.map{it.id},final.drop(50).take(50).map{it.id})
    }

    @Test fun aRescanDoesNotReorderAnOpenQueryAndTheNextQuerySeesFreshData()=runBlocking<Unit>{
        repo.replaceTracks((1..80).map { item(it) })
        val snapshot=local.openCatalogSearch("collection")
        repo.replaceTracks((81..82).map { item(it) }+item(90,"Glissando"))
        assertEquals((1..80).map(::id),snapshot.visiblePages(2).map{it.id.value})
        assertEquals((81..82).map(::id),local.openCatalogSearch("collection").visiblePages(1).map{it.id.value})
        assertEquals(id(90),local.openCatalogSearch("Glissando").visiblePages(1).single().id.value)
    }

    @Test fun aCorruptIndexIsNotSilentlyReportedAsEmpty()=runBlocking<Unit>{
        assertEquals(0,local.openCatalogSearch("mismatch").count)
        prefs.putString("tracks","not a local index")
        assertFailsWith<org.json.JSONException>{local.openCatalogSearch("mismatch")}
        prefs.putString("tracks","[{}]")
        assertFailsWith<IllegalStateException>{local.openCatalogSearch("mismatch")}
        prefs.remove("tracks")
        assertEquals(0,local.openCatalogSearch("mismatch").count)
    }
}
