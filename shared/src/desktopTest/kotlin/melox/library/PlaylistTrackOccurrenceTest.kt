package melox.library

import melox.model.SearchSong
import melox.music.model.MusicArtistRef
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import melox.music.model.MusicTrack
import org.junit.Assert.*
import org.junit.Test

class PlaylistTrackOccurrenceTest {
    private val scope = MusicResourceId(MusicSource.Local, "playlist-01")
    private val peer = MusicResourceId(MusicSource.Local, "playlist-02")
    private val track = MusicResourceId(MusicSource.Local, "blue")
    private val otherTrack = MusicResourceId(MusicSource.Local, "moon")
    private val foreign = MusicResourceId(MusicSource.Netease, "blue")
    private fun song(id: MusicResourceId, title: String = "Same title") =
        SearchSong(11L, title, "Same artist", "", null, providerTrack = MusicTrack(id, title, listOf(MusicArtistRef(name = "Same artist"))))
    private val all = listOf(song(track), song(otherTrack), song(track), song(foreign))
    private val tokens = playlistTrackOccurrences(scope, all)
    private fun resolve(visibleSlots: List<Int>, active: PlaylistTrackOccurrence? = tokens[2], current: MusicResourceId? = track,
                        currentScope: MusicResourceId? = scope) =
        findScopedPlaylistLocation(current, all, visibleSlots.map(all::get), currentScope, active,
            tokens, visibleSlots.map(tokens::get))

    @Test fun repeatedTrackUsesExactSecondOccurrenceNotFirst() {
        assertEquals(0, tokens[0]?.ordinal)
        assertEquals(1, tokens[2]?.ordinal)
        assertEquals(2, tokens[2]?.matchingCount)
        assertEquals(PlaylistLocation.VisibleRow(2), resolve(listOf(0, 1, 2, 3)))
        assertTrue(matchesPlaylistOccurrence(tokens[2], tokens[2]))
        assertFalse(matchesPlaylistOccurrence(tokens[2], tokens[0]))
    }

    @Test fun sourceQualifiedCollisionDoesNotReceiveLocalToken() {
        assertNull(tokens[3])
        assertEquals(PlaylistLocation.ExactOccurrenceUnavailable, resolve(listOf(0, 1, 2, 3), current = foreign))
        assertFalse(matchesPlaylistOccurrence(null, null))
    }

    @Test fun westernAndLocalCatalogDistinguishDifferentPlaylist() {
        val sameListOtherScope = playlistTrackOccurrences(peer, all)
        assertNotEquals(sameListOtherScope[2]?.membershipRevision, tokens[2]?.membershipRevision)
        assertEquals(PlaylistLocation.ExactOccurrenceUnavailable, resolve(listOf(0, 1, 2, 3), active = sameListOtherScope[2]))
        assertEquals(PlaylistLocation.VisibleRow(0), resolve(listOf(0, 1, 2, 3), currentScope = null))
    }

    @Test fun displaySortAndFilteringCarryTokensRatherThanRebuildingThem() {
        assertEquals(PlaylistLocation.VisibleRow(0), resolve(listOf(2, 1, 0, 3)))
        assertEquals(PlaylistLocation.VisibleRow(1), resolve(listOf(3, 2)))
        assertEquals(PlaylistLocation.HiddenByFilter, resolve(listOf(0, 1, 3)))
        assertEquals(PlaylistLocation.HiddenByFilter, resolve(emptyList()))
    }

    @Test fun oldQueueWithoutProvenanceOnlyUsesUniqueMatchingRow() {
        assertEquals(PlaylistLocation.ExactOccurrenceUnavailable, resolve(listOf(0, 1, 2), active = null))
        assertEquals(PlaylistLocation.ExactOccurrenceUnavailable, resolve(listOf(0), active = null))
        assertEquals(PlaylistLocation.VisibleRow(1), resolve(listOf(0, 1, 2), active = null, current = otherTrack))
        assertEquals(PlaylistLocation.OutsideList, resolve(listOf(0, 1, 2), active = null, current = MusicResourceId(MusicSource.Local, "absent")))
        assertEquals(PlaylistLocation.NoTrack, resolve(listOf(0), active = null, current = null))
    }

    @Test fun staleMembershipDoesNotScrollToPlausibleFirstCopy() {
        val newer = listOf(all[0], all[2], all[1], all[3])
        val newTokens = playlistTrackOccurrences(scope, newer)
        assertNotEquals(tokens[2]?.membershipRevision, newTokens[1]?.membershipRevision)
        assertEquals(PlaylistLocation.ExactOccurrenceUnavailable,
            findScopedPlaylistLocation(track, newer, newer, scope, tokens[2], newTokens, newTokens))
    }

    @Test fun malformedOrCollapsedVisibleIdentityNeverClearsFilter() {
        val bad = listOf(tokens[0], tokens[1], tokens[0], null)
        assertEquals(PlaylistLocation.ExactOccurrenceUnavailable,
            findScopedPlaylistLocation(track, all, all, scope, tokens[2], tokens, bad))
        assertEquals(PlaylistLocation.ExactOccurrenceUnavailable,
            findScopedPlaylistLocation(track, all, all, scope, tokens[2], emptyList(), tokens))
        assertEquals(PlaylistLocation.ExactOccurrenceUnavailable,
            findScopedPlaylistLocation(track, all, all, scope, tokens[2], tokens, emptyList()))
    }

    @Test fun metadataChangeDoesNotInvalidateStableOrderedMembership() {
        assertEquals(tokens, playlistTrackOccurrences(scope, listOf(song(track, "New title"), all[1], all[2], all[3])))
        assertTrue(tokens[2]?.membershipRevision?.matches(Regex("[0-9a-f]{64}")) == true)
    }

    @Test fun scopesAndDifferentIdsAreTypedRatherThanConcatenated() {
        val first = listOf(song(MusicResourceId(MusicSource.Local, "ab")), song(MusicResourceId(MusicSource.Local, "c")))
        val second = listOf(song(MusicResourceId(MusicSource.Local, "a")), song(MusicResourceId(MusicSource.Local, "bc")))
        assertNotEquals(playlistTrackOccurrences(scope, first)[0]?.membershipRevision,
            playlistTrackOccurrences(scope, second)[0]?.membershipRevision)
        assertTrue(playlistTrackOccurrences(MusicResourceId(MusicSource.Spotify, "foreign"), first).all { it == null })
    }

    @Test fun malformedStoredProvenanceRejectedAtBoundary() {
        assertTrue(runCatching { PlaylistTrackOccurrence(scope, track, 2, 2, "1".repeat(64)) }.isFailure)
        assertTrue(runCatching { PlaylistTrackOccurrence(scope, track, 0, 2, "not-a-revision") }.isFailure)
        assertTrue(runCatching { PlaylistTrackOccurrence(scope, foreign, 0, 1, "1".repeat(64)) }.isFailure)
    }
}
