package melox.lyrics

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.*
import kotlin.test.*
import melox.music.model.*
import melox.music.provider.MusicProviderRegistry
import melox.settings.MeloXSettingsRuntime

@OptIn(ExperimentalCoroutinesApi::class)
class LyricCacheInvalidationTest {
    private val track = MusicTrack(MusicResourceId(MusicSource.Netease, "offline-cache-race-fixture"), "Synthetic", emptyList())
    private fun doc(s: String, timed:Boolean=false)= LyricsDocument(
        listOf(LyricLine(1000L, text=s, syllables=if(timed) listOf(LyricSyllable(s,1000,1800)) else emptyList())),
        if(timed) LyricSource.AmlL else LyricSource.Netease)

    @Test fun completedEntryIsEvictedAndTheNextRequestCachesOnlyFreshData() = runTest {
        val prev=MeloXSettingsRuntime.automaticLyricSelectionEnabled
        MeloXSettingsRuntime.automaticLyricSelectionEnabled=false
        try {
            var calls=0
            val loader=MeloXLyricsLoad(object:LyricDocumentSources(){
                override suspend fun provider(track:MusicTrack, registry:MusicProviderRegistry?, preference:MeloXLyricPreference)=doc("request-${++calls}")
            },backgroundScope)
            assertEquals("request-1",loader.load(track).lines.single().text)
            assertEquals("request-1",loader.load(track).lines.single().text)
            loader.clearMemoryCache();assertEquals(1L,loader.revision.value)
            assertEquals("request-2",loader.load(track).lines.single().text)
            assertEquals("request-2",loader.load(track).lines.single().text)
            assertEquals(2,calls)
        } finally {MeloXSettingsRuntime.automaticLyricSelectionEnabled=prev}
    }
    @Test fun stalledOldRequestCannotReplaceOrRemoveItsNewSuccessor() = runTest {
        val prev=MeloXSettingsRuntime.automaticLyricSelectionEnabled
        MeloXSettingsRuntime.automaticLyricSelectionEnabled=false
        try {
            var calls=0;val oldGate=CompletableDeferred<Unit>()
            val loader=MeloXLyricsLoad(object:LyricDocumentSources(){
                override suspend fun provider(track:MusicTrack, registry:MusicProviderRegistry?, preference:MeloXLyricPreference):LyricsDocument {
                    val n=++calls
                    if(n==1) withContext(NonCancellable){oldGate.await()}
                    return doc("request-$n")
                }
            },backgroundScope)
            val obsolete=backgroundScope.async { loader.load(track) };runCurrent();assertEquals(1,calls)
            loader.clearMemoryCache();val fresh=backgroundScope.async {loader.load(track)}
            runCurrent();assertEquals("request-2",fresh.await().lines.single().text)
            oldGate.complete(Unit);runCurrent();assertTrue(obsolete.isCancelled)
            assertEquals("request-2",loader.load(track).lines.single().text);assertEquals(2,calls)
        } finally {MeloXSettingsRuntime.automaticLyricSelectionEnabled=prev}
    }

    @Test fun oldTimedUpgradeCannotReappearAfterClearInDisplayOrCache()=runTest {
        val prev=MeloXSettingsRuntime.automaticLyricSelectionEnabled
        MeloXSettingsRuntime.automaticLyricSelectionEnabled=true
        try {
            var calls=0;val gate=CompletableDeferred<Unit>();var upgrades=0;var releaseOld=false
            val loader=MeloXLyricsLoad(object:LyricDocumentSources(){
                override suspend fun provider(track:MusicTrack, registry:MusicProviderRegistry?, preference:MeloXLyricPreference)=doc("provider-${++calls}")
                override suspend fun amll(track:MusicTrack, registry:MusicProviderRegistry?, preference:MeloXLyricPreference):LyricsDocument {
                    ++upgrades;if (releaseOld) return LyricsDocument(emptyList())
                    withContext(NonCancellable){gate.await()};return doc("outdated upgrade",true)
                }
                override suspend fun matchedQq(track:MusicTrack, registry:MusicProviderRegistry?)=LyricsDocument(emptyList())
                override suspend fun matchedNetease(track:MusicTrack, registry:MusicProviderRegistry?)=LyricsDocument(emptyList())
            },backgroundScope)
            val received=mutableListOf<LyricsDocument>()
            val collection=backgroundScope.async {loader.observe(track).toList(received)}
            advanceTimeBy(3001);runCurrent();assertEquals(listOf("provider-1"),received.map{it.lines.single().text});assertTrue(upgrades>=2)
            loader.clearMemoryCache();releaseOld=true;gate.complete(Unit);runCurrent();assertTrue(collection.isCancelled)
            assertEquals(listOf("provider-1"),received.map{it.lines.single().text})
            assertEquals("provider-2",loader.load(track).lines.single().text)
            assertEquals("provider-2",loader.load(track).lines.single().text);assertEquals(2,calls)
        } finally {MeloXSettingsRuntime.automaticLyricSelectionEnabled=prev}
    }
}
