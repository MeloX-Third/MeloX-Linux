package melox.playback

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import melox.model.SearchSong
import melox.player.AudioPlayer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class QueueOccurrenceActivationTest {
    private var active: MeloXDesktopPlayer? = null
    private val amber = SearchSong(61,"Synthetic Amber","No external artist","Fixture",null,60_000L)
    private val blue = SearchSong(62,"Synthetic Blue","No external artist","Fixture",null,60_000L)
    private fun TestScope.setup(starts: MutableList<DesktopPlaybackStart>, index: Int = 0): MeloXDesktopPlayer {
        require(File(System.getProperty("user.home"),"isolated-l09-fixture.marker").isFile)
        val player = MeloXDesktopPlayer({ DesktopPlaybackRequest("synthetic-fixture") }, { starts.add(it) },
            backgroundScope, StandardTestDispatcher(testScheduler), {}, { _,_ -> },
            isOnline={false},isDownloaded={true})
        PlaybackCommands.adoptController(player)
        player.setMediaItems(listOf(amber,amber,blue),index,18_000L)
        player.prepare(resolveAudio=false)
        PlaybackCommands.publishQueue(player)
        active = player
        return player
    }

    @AfterTest fun cleanup() {
        active?.clearQueue()
        active?.release()
        AudioPlayer.stop()
    }

    @Test fun genericJumpToAlreadyCurrentRemainsIdempotentButExplicitQueueRowRestarts() = runTest {
        val starts = mutableListOf<DesktopPlaybackStart>()
        val player = setup(starts,1)
        val id = player.entries()[1].entryId
        player.seekToIndex(1)
        runCurrent()
        assertEquals(18_000L,player.currentPosition)
        assertTrue(starts.isEmpty())
        PlaybackCommands.activateQueueEntry("stale-entry")
        runCurrent()
        assertFalse(player.playWhenReady)
        PlaybackCommands.activateQueueEntry(id)
        runCurrent()
        assertTrue(player.playWhenReady)
        assertEquals(id, PlaybackCommands.queue.value.entryIds[player.currentMediaItemIndex])
        assertEquals(0L,starts.single().positionMs)
    }

    @Test fun moveSkipAndRemoveUseUniqueOccurrenceNotTrackId() = runTest {
        val starts = mutableListOf<DesktopPlaybackStart>()
        val player = setup(starts)
        val (first,second,third) = player.entries().map { it.entryId }
        assertNotEquals(first,second)
        player.move(1,2)
        assertEquals(listOf(first,third,second),PlaybackCommands.queue.value.entryIds)
        assertEquals(first,PlaybackCommands.queue.value.entryIds[player.currentMediaItemIndex])
        PlaybackCommands.activateQueueEntry(second)
        runCurrent()
        assertEquals(second,PlaybackCommands.queue.value.entryIds[player.currentMediaItemIndex])
        assertEquals(0L,starts.last().positionMs)
        player.removeAt(0)
        assertEquals(listOf(third,second),PlaybackCommands.queue.value.entryIds)
        assertEquals(second,PlaybackCommands.queue.value.entryIds[player.currentMediaItemIndex])
        PlaybackCommands.activateQueueEntry(first)
        runCurrent()
        assertEquals(second,PlaybackCommands.queue.value.entryIds[player.currentMediaItemIndex])
    }
}
