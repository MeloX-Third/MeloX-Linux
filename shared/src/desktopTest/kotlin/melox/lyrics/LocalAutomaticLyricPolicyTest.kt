package melox.lyrics

import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import melox.music.model.MusicTrack
import melox.music.provider.MusicProviderRegistry
import melox.platform.getPreferences
import melox.provider.local.LocalMusicRepository
import melox.provider.local.LocalProvider
import melox.provider.local.LocalTrackRecord
import melox.settings.MeloXSettingsRuntime

/** All potential online sources are replaced with local counters; no fixture can resolve a provider. */
class LocalAutomaticLyricPolicyTest {
    private class Spy(private val providerGate: (suspend () -> Unit)? = null) : LyricDocumentSources() {
        private val attempts = AtomicInteger()
        val calls get() = attempts.get()
        private fun count(): LyricsDocument {
            attempts.incrementAndGet()
            return LyricsDocument(emptyList())
        }
        override suspend fun provider(track: MusicTrack, registry: MusicProviderRegistry?, preference: MeloXLyricPreference): LyricsDocument {
            val result = count()
            providerGate?.invoke()
            return result
        }
        override suspend fun amll(track: MusicTrack, registry: MusicProviderRegistry?, preference: MeloXLyricPreference) = count()
        override suspend fun matchedQq(track: MusicTrack, registry: MusicProviderRegistry?) = count()
        override suspend fun matchedNetease(track: MusicTrack, registry: MusicProviderRegistry?) = count()
    }

    private class Fixture(val tracks: List<MusicTrack>, val registry: MusicProviderRegistry)

    private suspend fun withFixture(automatic: Boolean, action: suspend (Fixture) -> Unit) {
        val old = MeloXSettingsRuntime.automaticLyricSelectionEnabled
        val strong = MeloXSettingsRuntime.lyricStrongBindingEnabled
        val dir = Files.createTempDirectory("melox-local-lyric-policy-").toFile()
        val prefs = getPreferences("local-lyric-policy-" + UUID.randomUUID())
        try {
            MeloXSettingsRuntime.automaticLyricSelectionEnabled = automatic
            MeloXSettingsRuntime.lyricStrongBindingEnabled = false
            val local = LocalMusicRepository(prefs)
            val records = listOf("sidecar", "cached", "missing").map { id ->
                val file = dir.resolve("$id.wav").also { it.writeBytes(byteArrayOf()) }
                LocalTrackRecord(id, file.toURI().toString(), file.name, id, "Synthetic", "Synthetic", 1000L,
                    "audio/wav", 0L, 1L)
            }
            dir.resolve("sidecar.lrc").writeText("[00:00.50]APP_OWNED_SIDECAR\n")
            local.replaceTracks(records)
            assertTrue(local.updateLyrics("cached", LyricsDocument(listOf(LyricLine(timeMs = 0L, text = "PREVIOUSLY_SAVED_ONLY")))))
            val tracks = records.map { MusicTrack(MusicResourceId(MusicSource.Local, it.fileKey), it.title, emptyList()) }
            action(Fixture(tracks, MusicProviderRegistry(listOf(LocalProvider(repository = local)))))
        } finally {
            MeloXSettingsRuntime.automaticLyricSelectionEnabled = old
            MeloXSettingsRuntime.lyricStrongBindingEnabled = strong
            prefs.clear()
            dir.deleteRecursively()
        }
    }

    @Test
    fun disabledLocalUsesSidecarOrSavedDataAndNeverFallsThrough() = runBlocking {
        withFixture(automatic = false) { f ->
            val spy = Spy()
            val loader = MeloXLyricsLoad(spy)
            assertEquals("APP_OWNED_SIDECAR", loader.load(f.tracks[0], f.registry).lines.single().text)
            assertEquals("PREVIOUSLY_SAVED_ONLY", loader.load(f.tracks[1], f.registry).lines.single().text)
            assertTrue(loader.load(f.tracks[2], f.registry).lines.isEmpty())
            assertEquals(0, spy.calls)
        }
    }

    @Test
    fun enabledLocalStillAllowsTheExistingProviderChoice() = runBlocking {
        withFixture(automatic = true) { f ->
            val spy = Spy()
            val loader = MeloXLyricsLoad(spy)
            loader.load(f.tracks[2], f.registry)
            assertTrue(spy.calls > 0)
        }
    }

    @Test
    fun disablingRetiresTheOldAutomaticLocalJobEvenIfReenabled() = runBlocking {
        withFixture(automatic = true) { f ->
            val began = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val spy = Spy { began.complete(Unit); release.await() }
            val loader = MeloXLyricsLoad(spy)
            coroutineScope {
                val old = async { runCatching { loader.load(f.tracks[2], f.registry) } }
                try {
                    withTimeout(5_000L) { began.await() }
                    MeloXSettingsRuntime.automaticLyricSelectionEnabled = false
                    loader.cancelLocalAutomaticLoads()
                    assertEquals("APP_OWNED_SIDECAR", loader.load(f.tracks[0], f.registry).lines.single().text)
                    MeloXSettingsRuntime.automaticLyricSelectionEnabled = true
                    release.complete(Unit)
                    assertIs<CancellationException>(withTimeout(5_000L) { old.await().exceptionOrNull() })
                } finally {
                    release.complete(Unit)
                    old.cancel()
                }
            }
        }
    }

    @Test
    fun disabledNonLocalRetainsItsDirectProviderPolicy() = runBlocking {
        withFixture(automatic = false) { f ->
            val spy = Spy()
            val loader = MeloXLyricsLoad(spy)
            loader.load(MusicTrack(MusicResourceId(MusicSource.QQMusic, "synthetic"), "Synthetic", emptyList()), f.registry)
            assertEquals(1, spy.calls)
        }
    }
}
