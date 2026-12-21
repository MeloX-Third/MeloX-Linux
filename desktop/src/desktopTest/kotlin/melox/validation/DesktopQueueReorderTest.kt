package melox.validation

import melox.model.SearchSong
import melox.playback.PlaybackQueueSnapshot
import melox.ui.desktop.UpcomingQueueMove
import melox.ui.desktop.UpcomingQueueMoveDirection.Earlier
import melox.ui.desktop.UpcomingQueueMoveDirection.Later
import melox.ui.desktop.upcomingQueueMove
import org.junit.Assert.*
import org.junit.Test

class DesktopQueueReorderTest {
    // Deliberately the same track/title IDs; only the queue's occurrence identifies a row.
    private val same = SearchSong(4L, "Duplicate", "Fixture", "", null)
    private fun queue(ids: List<String> = listOf("played", "current", "A1", "B", "A2"), index: Int = 1) =
        PlaybackQueueSnapshot(List(ids.size) { same }, index, entryIds = ids)

    @Test fun movesOnlySpecificUpcomingDuplicateWithinBoundary() {
        assertEquals(UpcomingQueueMove(4, 3), upcomingQueueMove(queue(), "A2", Earlier))
        assertEquals(UpcomingQueueMove(2, 3), upcomingQueueMove(queue(), "A1", Later))
        assertEquals(UpcomingQueueMove(3, 4), upcomingQueueMove(queue(), "B", Later))
    }
    @Test fun neverCrossesCurrentOrMovesHistoryOrCurrentOrLastDown() {
        assertNull(upcomingQueueMove(queue(), "played", Later))
        assertNull(upcomingQueueMove(queue(), "current", Later))
        assertNull(upcomingQueueMove(queue(), "A1", Earlier))
        assertNull(upcomingQueueMove(queue(), "A2", Later))
    }
    @Test fun vanishedRowOrNewCurrentMustNotUseOldIndex() {
        assertNull(upcomingQueueMove(queue(listOf("played", "current", "A1", "B")), "A2", Earlier))
        assertNull(upcomingQueueMove(queue(index = 4), "A2", Earlier))
        assertNull(upcomingQueueMove(queue(index = 3), "A2", Earlier))
        assertEquals(UpcomingQueueMove(3, 2), upcomingQueueMove(queue(listOf("played", "current", "A1", "A2", "B")), "A2", Earlier))
    }
    @Test fun ambiguousOrMissingOccurrenceAndBadSnapshotAreNotActionable() {
        assertNull(upcomingQueueMove(queue(listOf("played", "current", "A1", "A1", "A2")), "A1", Later))
        assertNull(upcomingQueueMove(queue(listOf("played", "current", "", "B", "A2")), "B", Earlier))
        assertNull(upcomingQueueMove(queue(listOf("played", "current", "A1", "current", "A2")), "A2", Earlier))
        assertNull(upcomingQueueMove(queue(index = -1), "A1", Later))
        assertNull(upcomingQueueMove(queue().copy(songs = listOf(same)), "A1", Later))
    }
}
