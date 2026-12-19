package melox.lyrics

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*
import melox.music.model.*
import melox.music.provider.MusicProviderRegistry
import melox.settings.MeloXSettingsRuntime

@OptIn(ExperimentalCoroutinesApi::class)
class ProviderFirstLyricsTest {
    private val track = MusicTrack(MusicResourceId(MusicSource.Netease, "test-fast-lyrics"), "song", emptyList())
    private fun document(text: String, source: LyricSource, word: Boolean = false) = LyricsDocument(
        listOf(LyricLine(1_000L, text = text, syllables = if (word) listOf(LyricSyllable(text, 1_000, 2_000)) else emptyList())),
        source,
    )

    @Test fun slowCrossProviderDoesNotBlockFastProviderAndLazyUpgradeArrives() = runTest {
        val old = MeloXSettingsRuntime.automaticLyricSelectionEnabled
        MeloXSettingsRuntime.automaticLyricSelectionEnabled = true
        try {
            var providerCalls = 0
            var amllCalls = 0
            val loader = MeloXLyricsLoad(object : LyricDocumentSources() {
                override suspend fun provider(track: MusicTrack, registry: MusicProviderRegistry?, preference: MeloXLyricPreference): LyricsDocument {
                    providerCalls++
                    delay(100)
                    return document("provider", LyricSource.Netease)
                }
                override suspend fun amll(track: MusicTrack, registry: MusicProviderRegistry?, preference: MeloXLyricPreference): LyricsDocument {
                    amllCalls++
                    delay(5_000)
                    return document("authored", LyricSource.AmlL, true)
                }
                override suspend fun matchedQq(track: MusicTrack, registry: MusicProviderRegistry?): LyricsDocument {
                    delay(30_000)
                    return document("cross", LyricSource.QQMusic)
                }
            }, backgroundScope)
            val received = mutableListOf<LyricsDocument>()
            val collection = backgroundScope.async { loader.observe(track).toList(received) }
            runCurrent()
            advanceTimeBy(2_101)
            runCurrent()
            assertEquals(listOf("provider"), received.map { it.lines.single().text })
            assertEquals(1, providerCalls)
            advanceTimeBy(5_001)
            runCurrent()
            assertEquals(listOf("provider", "authored"), received.map { it.lines.single().text })
            assertTrue(collection.isCompleted)
            assertEquals(2, amllCalls)
        } finally { MeloXSettingsRuntime.automaticLyricSelectionEnabled = old }
    }

    @Test fun cancelledScreenNeverReceivesUpgradeForPreviousTrack() = runTest {
        val previousAutomatic = MeloXSettingsRuntime.automaticLyricSelectionEnabled
        MeloXSettingsRuntime.automaticLyricSelectionEnabled = true
        try {
            val replacement = track.copy(id = MusicResourceId(MusicSource.Netease, "next-lyrics-fixture"))
            val calls = mutableMapOf<MusicResourceId, Int>()
            var cancelledSourceProduced = false
            val loader = MeloXLyricsLoad(object : LyricDocumentSources() {
                override suspend fun provider(track: MusicTrack, registry: MusicProviderRegistry?, preference: MeloXLyricPreference) =
                    document(if (track.id == replacement.id) "replacement" else "provider", LyricSource.Netease)
                override suspend fun amll(track: MusicTrack, registry: MusicProviderRegistry?, preference: MeloXLyricPreference): LyricsDocument {
                    val count = calls.getOrDefault(track.id, 0) + 1
                    calls[track.id] = count
                    if (count == 1) {
                        // Lose the short first-paint authoring window; the second call is the lazy upgrade.
                        delay(20_000)
                        error("initial authored lookup should be canceled")
                    }
                    if (track.id == replacement.id) {
                        delay(7_000)
                        return document("new-upgrade", LyricSource.AmlL, true)
                    }
                    return withContext(NonCancellable) {
                        delay(4_000)
                        cancelledSourceProduced = true
                        document("old-upgrade", LyricSource.AmlL, true)
                    }
                }
                override suspend fun matchedQq(track: MusicTrack, registry: MusicProviderRegistry?) = LyricsDocument(emptyList())
            }, backgroundScope)
            val old = mutableListOf<LyricsDocument>()
            val oldCollection = backgroundScope.async { loader.observe(track).toList(old) }
            advanceTimeBy(2_001)
            runCurrent()
            assertEquals(listOf("provider"), old.map { it.lines.single().text })
            assertEquals(2, calls[track.id], "prove the old lazy upgrade actually started")
            oldCollection.cancel()

            val fresh = mutableListOf<LyricsDocument>()
            val newCollection = backgroundScope.async { loader.observe(replacement).toList(fresh) }
            advanceTimeBy(6_001)
            runCurrent()
            assertTrue(cancelledSourceProduced, "prove a canceled source produced a stale value while the new collection was active")
            assertFalse(newCollection.isCompleted)
            assertEquals(listOf("provider"), old.map { it.lines.single().text })
            assertEquals(listOf("replacement"), fresh.map { it.lines.single().text })

            advanceTimeBy(5_001)
            runCurrent()
            assertEquals(listOf("replacement", "new-upgrade"), fresh.map { it.lines.single().text })
            assertEquals(listOf("provider"), old.map { it.lines.single().text })
            assertTrue(newCollection.isCompleted)
            assertEquals(2, calls[replacement.id])
        } finally {
            MeloXSettingsRuntime.automaticLyricSelectionEnabled = previousAutomatic
        }
    }

    @Test fun explicitProviderSelectionDoesNotMakeCrossProviderRequests() = runTest {
        val previous = MeloXSettingsRuntime.automaticLyricSelectionEnabled
        MeloXSettingsRuntime.automaticLyricSelectionEnabled = false
        try {
            val loader = MeloXLyricsLoad(object : LyricDocumentSources() {
                override suspend fun provider(track: MusicTrack, registry: MusicProviderRegistry?, preference: MeloXLyricPreference) = document("chosen", LyricSource.Netease)
                override suspend fun amll(track: MusicTrack, registry: MusicProviderRegistry?, preference: MeloXLyricPreference): LyricsDocument = error("must not fetch")
                override suspend fun matchedQq(track: MusicTrack, registry: MusicProviderRegistry?): LyricsDocument = error("must not search")
            }, backgroundScope)
            val result = loader.observe(track).toList()
            assertEquals(listOf("chosen"), result.map { it.lines.single().text })
        } finally { MeloXSettingsRuntime.automaticLyricSelectionEnabled = previous }
    }
}
