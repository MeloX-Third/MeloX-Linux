package melox.platform

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MeloXSystemMediaControlsTest {
    private val first = SystemMediaInput("private-occurrence-a", "A title", listOf("An artist"), "A record",
        hasMedia = true, positionMs = 1_500, durationMs = 8_000, next = true)
    @Test fun publishesOnlyTheActualPlaybackStateAndNeverTheEntryIdentifier() {
        val model = SystemMediaModel()
        assertEquals(SystemMediaStatus.Stopped, model.snapshot(SystemMediaInput()).status)
        val paused = model.snapshot(first)
        assertEquals(SystemMediaStatus.Paused, paused.status)
        assertEquals(1_500_000L, paused.positionUs)
        assertEquals("A title", paused.track?.title)
        assertTrue(paused.trackId?.startsWith("/org/mpris/MediaPlayer2/Track/t") == true)
        assertFalse(paused.toString().contains("private-occurrence-a"))
        val buffering = model.snapshot(first.copy(playRequested = true))
        assertEquals(SystemMediaStatus.Paused, buffering.status)
        assertEquals(SystemMediaAction.Pause, buffering.actionFor(paused.revision, SystemMediaCommand.PlayPause))
        assertEquals(SystemMediaStatus.Playing, model.snapshot(first.copy(playing = true, playRequested = true)).status)
    }
    @Test fun stopClearsOsMetadataAndKeepsAPausedQueueResumable() {
        val model = SystemMediaModel()
        val before = model.snapshot(first)
        model.stop(before)
        val stopped = model.snapshot(first)
        assertNull(stopped.track)
        assertEquals(0L, stopped.positionUs)
        assertEquals(SystemMediaStatus.Stopped, stopped.status)
        assertEquals(SystemMediaAction.Play, stopped.actionFor(stopped.revision, SystemMediaCommand.Play))
        assertFalse(stopped.canSeek)
        assertEquals("A title", model.snapshot(first.copy(playRequested = true)).track?.title)
        val empty = model.snapshot(SystemMediaInput())
        assertNull(empty.track)
        assertNull(empty.actionFor(empty.revision, SystemMediaCommand.Play))
    }
    @Test fun rejectsOldTrackTokensIncludingASecondOccurrenceOfTheSameTitle() {
        val model = SystemMediaModel()
        val before = model.snapshot(first)
        val after = model.snapshot(first.copy(occurrence = "private-occurrence-b", previous = true))
        assertNotEquals(before.trackId, after.trackId)
        assertNull(after.actionFor(before.revision, SystemMediaCommand.Next))
        assertNull(after.actionFor(after.revision, SystemMediaCommand.SetPosition(before.trackId!!, 60)))
        assertEquals(SystemMediaAction.Previous, after.actionFor(after.revision, SystemMediaCommand.Previous))
        assertNull(before.actionFor(before.revision, SystemMediaCommand.Previous))
    }
    @Test fun clampsRelativeSeekAndIgnoresInvalidAbsolutePositionAndUnknownDuration() {
        val model = SystemMediaModel()
        val item = model.snapshot(first)
        assertEquals(SystemMediaAction.Seek(0), item.actionFor(item.revision, SystemMediaCommand.Seek(Long.MIN_VALUE)))
        assertEquals(SystemMediaAction.Seek(8000), item.actionFor(item.revision, SystemMediaCommand.Seek(Long.MAX_VALUE)))
        assertEquals(SystemMediaAction.Seek(1751), item.actionFor(item.revision, SystemMediaCommand.SetPosition(item.trackId!!, 1_751_999L)))
        assertNull(item.actionFor(item.revision, SystemMediaCommand.SetPosition(item.trackId!!, 8_000_001L)))
        assertNull(item.actionFor(item.revision, SystemMediaCommand.SetPosition(item.trackId!!, -1L)))
        val unavailable = model.snapshot(first.copy(durationMs = 0))
        assertFalse(unavailable.canSeek)
        assertNull(unavailable.actionFor(unavailable.revision, SystemMediaCommand.Seek(50L)))
    }
    @Test fun transitionDoesNotShowOldMetadataUntilNewSelectionExists() {
        val model = SystemMediaModel()
        model.snapshot(first)
        val transition = model.snapshot(first.copy(occurrence = "another", hasMedia = false, title = "Other title"))
        assertNull(transition.track)
        assertEquals(0L, transition.positionUs)
        assertEquals("Other title", model.snapshot(first.copy(occurrence = "another", title = "Other title")).track?.title)
    }
}
