package melox.playback

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import melox.model.SearchSong
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import melox.music.model.MusicTrack
import melox.music.model.ProviderTrackMetadata
import melox.music.provider.MeloXLegacyUiBridge
import melox.player.AudioPlayer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class LinuxQueueOccurrenceSelectionTest {
    @Test fun anInvalidOrStaleHintCannotSelectADifferentResource() {
        val rows = listOf("A","B","A")
        assertEquals(2,resolveDesktopQueueIndex(rows,2) { it == "A" })
        assertEquals(0,resolveDesktopQueueIndex(rows,1) { it == "A" })
        assertEquals(0,resolveDesktopQueueIndex(rows,90) { it == "A" })
        assertEquals(0,resolveDesktopQueueIndex(rows,null) { it == "A" })
    }

    @Test fun selectingTheSecondLocalOccurrenceAfterAnExcludedRowRetainsItsIdentity() = runTest {
        require(File(System.getProperty("user.home"),"isolated-l09-fixture.marker").isFile)
        val first = MusicTrack(MusicResourceId(MusicSource.Local,"same-fixture-key"),"First membership",emptyList(),
            providerMetadata=ProviderTrackMetadata.Local("file:///fixture/first.wav","same-fixture-key"))
        val second = first.copy(title="Second membership",
            providerMetadata=ProviderTrackMetadata.Local("file:///fixture/second.wav","same-fixture-key"))
        val (a,b) = listOf(first,second).map(MeloXLegacyUiBridge::track)
        assertEquals(a.id,b.id)
        val excluded = SearchSong(1_743_301L,"Excluded legacy row","fixture","",null,1000L)
        val starts = mutableListOf<DesktopPlaybackStart>()
        val player = MeloXDesktopPlayer({ DesktopPlaybackRequest("synthetic-fixture") },{ starts.add(it) },
            backgroundScope,StandardTestDispatcher(testScheduler), {}, { _,_ -> },
            isOnline={false},isDownloaded={true})
        try {
            PlaybackCommands.adoptController(player)
            PlaybackCommands.playQueue(listOf(a,excluded,b),b.id,selectedQueueIndex=2)
            runCurrent()
            val current = player.entries()
            assertEquals(2,current.size)
            assertEquals(1,player.currentMediaItemIndex)
            assertNotEquals(current[0].entryId,current[1].entryId)
            assertEquals("Second membership",starts.last().track.title)
        } finally {
            player.clearQueue()
            player.release()
            AudioPlayer.stop()
        }
    }
}
