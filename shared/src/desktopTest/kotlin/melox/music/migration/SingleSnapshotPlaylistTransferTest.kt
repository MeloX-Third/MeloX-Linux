package melox.music.migration

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import melox.music.model.MusicAccountSummary
import melox.music.model.MusicArtistRef
import melox.music.model.MusicPage
import melox.music.model.MusicPlaylistDetail
import melox.music.model.MusicPlaylistSummary
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import melox.music.model.MusicTrack
import melox.music.provider.MusicCapability
import melox.music.provider.MusicProvider
import melox.music.provider.MusicProviderRegistry
import melox.music.provider.PlaylistCapability
import melox.music.provider.UserLibraryCapability
import melox.platform.getPreferences
import melox.provider.local.LocalMusicRepository
import melox.provider.local.LocalPlaylist
import melox.provider.local.LocalTrackRecord

class SingleSnapshotPlaylistTransferTest {
    @Test fun reportedMoreCancelsCompletionEvenWhenStaleListedAndReturnedCountsMatch() =
        withFixture(listedCount = 2, returnedTracks = 2, reportsMore = true) { transfer, provider, local ->
            val initial = local.playlists()
            val review = transfer.previewReview(provider.source, provider.playlist)
            assertEquals(2, review.rows.size)
            assertEquals(2, review.matched)
            assertNull(review.verifiedPlan)
            assertEquals(1, provider.snapshots)
            assertEquals(initial, local.playlists())

            assertFailsWith<PlaylistReadProofException> { transfer.preview(provider.source, provider.playlist) }
            assertEquals(2, provider.snapshots) // two explicit previews, one read per preview
            assertEquals(initial, local.playlists())
        }

    @Test fun neitherClaimedLocalPageSizeNorAbsentContinuationProvesAnUncountedList() =
        withFixture(listedCount = null, returnedTracks = 2, reportsMore = false) { transfer, provider, local ->
            val initial = local.playlists()
            val review = transfer.previewReview(provider.source, provider.playlist)
            assertEquals(2, review.matched)
            assertNull(review.verifiedPlan)
            assertEquals(1, provider.snapshots)
            assertEquals(initial, local.playlists())
        }

    @Test fun aKnownLargerListRemainsUnverifiedEvenWithoutAReportedContinuation() =
        withFixture(listedCount = 3, returnedTracks = 2, reportsMore = false) { transfer, provider, local ->
            val initial = local.playlists()
            val review = transfer.previewReview(provider.source, provider.playlist)
            assertEquals(2, review.matched)
            assertNull(review.verifiedPlan)
            assertEquals(1, provider.snapshots)
            assertEquals(initial, local.playlists())
        }

    @Test fun genuinelyCompleteSmallListStillCreatesOneNewOrderedPlaylistWithoutOverwriting() =
        withFixture(listedCount = 2, returnedTracks = 2, reportsMore = false) { transfer, provider, local ->
            val initial = local.playlists().single()
            val review = transfer.previewReview(provider.source, provider.playlist)
            assertEquals(listOf("Original Song 1", "Original Song 2"), review.rows.map { it.original.title })
            val plan = assertNotNull(review.verifiedPlan)
            assertEquals(listOf(initial), local.playlists())

            transfer.confirm(plan)
            val byId = local.playlists().associateBy(LocalPlaylist::id)
            assertEquals(2, byId.size)
            assertEquals(initial, byId.getValue(initial.id))
            assertEquals(listOf("local-1", "local-2"), byId.getValue(plan.operationId).trackKeys)
            assertEquals(1, provider.snapshots)
        }

    private fun withFixture(
        listedCount: Int?,
        returnedTracks: Int,
        reportsMore: Boolean,
        block: suspend (DesktopPlaylistTransfer, FakeAuthorizedCatalog, LocalMusicRepository) -> Unit,
    ) = runBlocking<Unit> {
        val preferences = getPreferences("melox_owned_transfer_fixture_" + UUID.randomUUID())
        val local = LocalMusicRepository(preferences)
        try {
            val provider = FakeAuthorizedCatalog(listedCount, returnedTracks, reportsMore)
            local.replaceTracks((1..returnedTracks).map { i ->
                LocalTrackRecord("local-$i", "file:///synthetic-not-opened-$i.wav", "fixture-$i.wav", "Original Song $i",
                    "Original Performer", "", 80_000L + i, "audio/wav", 1, 1)
            })
            local.savePlaylist(LocalPlaylist("existing", "Existing personal playlist", listOf("local-2")))
            block(DesktopPlaylistTransfer(MusicProviderRegistry(listOf(provider)), local), provider, local)
        } finally {
            preferences.clear()
        }
    }

    private class FakeAuthorizedCatalog(listedCount: Int?, returnedTracks: Int, private val reportsMore: Boolean) :
        MusicProvider, PlaylistCapability, PlaylistTransferSnapshotCapability, UserLibraryCapability {
        override val source = MusicSource.YouTubeMusic
        override val displayName = "Authored offline fixture"
        override val capabilities = setOf(MusicCapability.Library, MusicCapability.Playlists)
        val playlist = MusicPlaylistSummary(MusicResourceId(source, "authored-list"), "Original Playlist", trackCount = listedCount)
        private val tracks = (1..returnedTracks).map { i ->
            MusicTrack(MusicResourceId(source, "original-$i"), "Original Song $i",
                listOf(MusicArtistRef(name = "Original Performer")), durationMs = 80_000L + i)
        }
        var snapshots = 0
            private set

        override suspend fun accountSummary(): MusicAccountSummary? = null
        override suspend fun userPlaylists(page: Int, pageSize: Int) =
            MusicPage(listOf(playlist), page, pageSize, 1)

        override suspend fun playlistDetail(playlist: MusicPlaylistSummary, page: Int, pageSize: Int): MusicPlaylistDetail =
            error("The one-response presence flag must go through the transfer snapshot capability")

        override suspend fun transferPlaylistSnapshot(playlist: MusicPlaylistSummary): PlaylistTransferSnapshot {
            check(playlist == this.playlist)
            snapshots++
            // Detail total is intentionally only the current response size, not an independent count.
            return PlaylistTransferSnapshot(MusicPlaylistDetail(playlist, tracks, tracks.size.toLong()), reportsMore)
        }
    }
}
