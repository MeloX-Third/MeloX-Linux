package melox.music

import kotlinx.coroutines.runBlocking
import kotlin.test.*
import melox.music.model.*
import melox.music.provider.*

class UnifiedSearchPageContractTest {
    private class Stub(override val source: MusicSource, val reply: suspend (String, Int, Int) -> MusicPage<MusicTrack>): MusicProvider, SearchCapability {
        override val displayName = "Isolated fixture"
        override val capabilities = setOf(MusicCapability.Search)
        override suspend fun searchSongs(query: String, page: Int, pageSize: Int) = reply(query,page,pageSize)
    }
    private fun track(source: MusicSource, id: String) = MusicTrack(MusicResourceId(source,id),"Test "+id,listOf(MusicArtistRef(name="Fixture")))
    @Test fun shorterPageCanOfferMoreAndOneFailureDoesNotHideOtherSource()=runBlocking {
        val calls=mutableListOf<Int>(); val a=Stub(MusicSource.Jellyfin){_,p,n -> calls.add(p);MusicPage(listOf(track(MusicSource.Jellyfin,"id-"+p)),p,n,hasMore=p==1) }
        val b=Stub(MusicSource.Bilibili){_,_,_ -> error("Fixture unavailable") }
        val service=UnifiedMusicService(MusicProviderRegistry(listOf(a,b)))
        val first=service.searchSongs("fixture",setOf(a.source,b.source),1,25);assertTrue(first.hasMore);assertEquals(1,first.tracks.size);assertEquals(1,first.failures.size)
        val last=service.searchSongs("fixture",setOf(a.source,b.source),2,25);assertFalse(last.hasMore);assertEquals(1,last.tracks.size);assertEquals(1,last.failures.size);assertEquals(listOf(1,2),calls)
    }
    @Test fun wrongPageOrWrongCatalogDoesNotImplyAnotherPage()=runBlocking {
        val a=Stub(MusicSource.Jellyfin){_,_,n -> MusicPage(listOf(track(MusicSource.Jellyfin,"id")),1,n,hasMore=true) }
        val b=Stub(MusicSource.Bilibili){_,p,n -> MusicPage(listOf(track(MusicSource.Local,"foreign")),p,n,hasMore=true) }
        val res=UnifiedMusicService(MusicProviderRegistry(listOf(a,b))).searchSongs("fixture",setOf(a.source,b.source),2,25)
        assertFalse(res.hasMore);assertEquals(2,res.failures.size);assertTrue(res.tracks.isEmpty())
    }
}
