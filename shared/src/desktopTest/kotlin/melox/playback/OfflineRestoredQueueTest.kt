package melox.playback

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import melox.model.SearchSong
import melox.player.AudioPlayer
import melox.settings.MeloXSettingsPreferences
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class OfflineRestoredQueueTest {
    @Test fun restoredRemoteOccurrenceWaitsForPlayThenSkipsToFirstDownloadedOccurrenceInOrder() = runTest {
        fixture(startIndex = 1, repeat = PlaybackCommands.REPEAT_OFF, downloads = setOf("earlier-local", "later-local", "last-local")) {
            assertPausedStart(1, "saved-remote", 42_000L)
            reader.togglePlay()
            runCurrent()
            assertEquals(3, reader.currentMediaItemIndex)
            assertEquals(listOf("later-local"), requested)
            assertEquals(0L, starts.single().positionMs)
            assertTrue(starts.single().playWhenReady)
            assertEquals("later-local", starts.single().track.title)
            assertEquals(originalEntries, reader.entries())
            assertEquals(3, MeloXPlaybackQueueStore.read()?.index)
            reader.pause()
            assertFalse(reader.playWhenReady)
            assertEquals(3, reader.currentMediaItemIndex)
        }
    }

    @Test fun alreadyUsableDuplicateOccurrenceKeepsItsAnchorAndPosition() = runTest {
        fixture(startIndex = 3, repeat = PlaybackCommands.REPEAT_OFF, downloads = setOf("earlier-local", "later-local", "last-local")) {
            val expectedId = reader.entries()[3].entryId
            assertNotEquals(reader.entries()[0].entryId, expectedId)
            assertEquals(reader.entries()[0].song.id, reader.entries()[3].song.id)
            assertPausedStart(3, "later-local", 42_000L)
            reader.togglePlay()
            runCurrent()
            assertEquals(expectedId, reader.entries()[reader.currentMediaItemIndex].entryId)
            assertEquals(42_000L, starts.single().positionMs)
            assertEquals(listOf("later-local"), requested)
        }
    }

    @Test fun noForwardLocalCopyKeepsPausedSelectionAndCanBeRetriedAfterReconnect() = runTest {
        fixture(startIndex = 1, repeat = PlaybackCommands.REPEAT_OFF, downloads = setOf("earlier-local")) {
            val failures = mutableListOf<Throwable>()
            reader.onFailure = { failures += it }
            assertPausedStart(1, "saved-remote", 42_000L)
            reader.togglePlay()
            runCurrent()
            assertEquals(1, failures.size)
            assertTrue(failures.single() is IOException)
            assertTrue(startedWithoutResolution())
            assertEquals("saved-remote", AudioPlayer.currentTrack.value?.title)
            assertFalse(reader.playWhenReady)
            assertTrue(AudioPlayer.state.value.isPaused)
            assertEquals(42_000L, MeloXPlaybackQueueStore.read()?.positionMs)
            assertEquals(originalEntries, reader.entries())

            online = true
            reader.togglePlay()
            runCurrent()
            assertEquals(listOf("saved-remote"), requested)
            assertEquals(42_000L, starts.single().positionMs)
            assertTrue(starts.single().playWhenReady)
        }
    }

    @Test fun repeatAllMayWrapButKeepsTheSameOrderAndResetsOnlyTheNewOccurrencePosition() = runTest {
        fixture(startIndex = 4, repeat = PlaybackCommands.REPEAT_ALL, downloads = setOf("earlier-local")) {
            assertPausedStart(4, "last-local", 42_000L)
            reader.togglePlay()
            runCurrent()
            assertEquals(0, reader.currentMediaItemIndex)
            assertEquals(listOf("earlier-local"), requested)
            assertEquals(originalEntries, reader.entries())
            assertEquals(0L, starts.single().positionMs)
        }
    }

    @Test fun suspendedOfflineCandidateCannotStartAfterUserSelectsAnotherEntry() = runTest {
        val first = CompletableDeferred<DesktopPlaybackRequest>()
        fixture(startIndex = 1, repeat = PlaybackCommands.REPEAT_OFF, downloads = setOf("later-local", "last-local"),
            resolver = { entry ->
                if (entry.song.name == "later-local") first.await() else DesktopPlaybackRequest("local-fixture-new")
            }) {
            reader.togglePlay()
            runCurrent()
            assertEquals(listOf("later-local"), requested)
            assertTrue(starts.isEmpty())
            reader.seekToIndex(4, 13_000L)
            runCurrent()
            first.complete(DesktopPlaybackRequest("should-never-start"))
            runCurrent()
            assertEquals(listOf("later-local", "last-local"), requested)
            assertEquals(listOf("last-local"), starts.map { it.track.title })
            assertEquals(13_000L, starts.single().positionMs)
            assertEquals(4, reader.currentMediaItemIndex)
        }
    }

    private class Fixture(val reader: MeloXDesktopPlayer, val starts: MutableList<DesktopPlaybackStart>,
        val requested: MutableList<String>, val originalEntries: List<QueueEntry>, var online: Boolean = false) {
        fun startedWithoutResolution(): Boolean = starts.isEmpty() && requested.isEmpty()
        fun assertPausedStart(index: Int, title: String, position: Long) {
            assertTrue(startedWithoutResolution())
            assertEquals(index, reader.currentMediaItemIndex)
            assertEquals(title, AudioPlayer.currentTrack.value?.title)
            assertEquals(position, AudioPlayer.getCurrentPositionMs())
            assertFalse(reader.playWhenReady)
            assertTrue(AudioPlayer.state.value.isPaused)
            assertNull(AudioPlayer.state.value.error)
        }
    }

    private fun TestScope.fixture(startIndex: Int, repeat: Int, downloads: Set<String>,
        resolver: suspend (QueueEntry) -> DesktopPlaybackRequest = { DesktopPlaybackRequest("synthetic-fixture") },
        test: Fixture.() -> Unit) {
        val oldSave = MeloXSettingsPreferences.boolean("playback_save_queue", true)
        var oldRepeat = PlaybackCommands.REPEAT_OFF
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val starts = mutableListOf<DesktopPlaybackStart>()
        val requested = mutableListOf<String>()
        var writer: MeloXDesktopPlayer? = null
        var reader: MeloXDesktopPlayer? = null
        try {
            MeloXPlaybackQueueStore.clear()
            MeloXSettingsPreferences.setBoolean("playback_save_queue", true)
            writer = MeloXDesktopPlayer({ error("Saving a queue cannot resolve audio") }, { error("Saving a queue cannot start audio") },
                backgroundScope, StandardTestDispatcher(testScheduler), MeloXPlaybackQueueStore::save, { _, _ -> })
            PlaybackCommands.adoptController(writer)
            val tracks = listOf(10L to "earlier-local", 20L to "saved-remote", 30L to "other-remote",
                10L to "later-local", 40L to "last-local")
            writer.setMediaItems(tracks.map { (id, name) -> SearchSong(id, name, "fixture", "", null, 180_000L) }, startIndex, 42_000L)
            val expected = writer.entries()
            MeloXPlaybackQueueStore.save(writer)
            writer.restore(emptyList(), 0, 0)
            lateinit var fixture: Fixture
            reader = MeloXDesktopPlayer({ entry -> requested += entry.song.name; resolver(entry) }, { starts += it },
                backgroundScope, StandardTestDispatcher(testScheduler), MeloXPlaybackQueueStore::save, { _, _ -> },
                isOnline = { fixture.online }, isDownloaded = { it.name in downloads })
            fixture = Fixture(reader, starts, requested, expected)
            PlaybackCommands.adoptController(reader)
            oldRepeat = reader.repeatMode.value
            reader.setRepeatMode(repeat)
            PlaybackCommands.restoreLastQueue()
            runCurrent()
            fixture.test()
        } finally {
            reader?.setRepeatMode(oldRepeat)
            reader?.release()
            writer?.release()
            MeloXPlaybackQueueStore.clear()
            MeloXSettingsPreferences.setBoolean("playback_save_queue", oldSave)
            Dispatchers.resetMain()
        }
    }
}
