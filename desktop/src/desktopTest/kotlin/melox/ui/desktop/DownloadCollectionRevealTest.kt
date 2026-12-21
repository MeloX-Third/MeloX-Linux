package melox.ui.desktop

import melox.audio.MusicQuality
import melox.download.MeloXDownloadedSong
import melox.download.MeloXLocalDownloadIndexIssue
import melox.download.MeloXLocalDownloadIndexState
import melox.model.SearchSong
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import melox.music.model.MusicTrack
import org.junit.Assert.*
import org.junit.Test

class DownloadCollectionRevealTest {
    private fun record(id: Long, source: MusicSource = MusicSource.Netease,
        completedAt: Long = 12345, bytes: Long = 64): MeloXDownloadedSong {
        val song = SearchSong(id, "Same Title", "Fixture Person $id", "Fixture album", "https://cover.invalid/not-a-locator",
            providerTrack = if (source == MusicSource.Netease) null
                else MusicTrack(MusicResourceId(source, id.toString()), "Same Title", emptyList()),
            albumId = 300L)
        return MeloXDownloadedSong(song, MusicQuality.Standard, "fixture-$id.wav", bytes, null, "wav", completedAt)
    }
    private val index = MeloXLocalDownloadIndexState(loading = false)
    private val row = record(35)
    private val target = DownloadedCollectionTarget(DownloadedCollectionTrackKey(MusicSource.Netease,35), 12345,64)

    @Test fun resolvesOneExactNativeEntryWithoutConsultingTitleOrAnotherSource() {
        val foreignSameId = record(35, MusicSource.Spotify)
        val sameTitle = record(36)
        assertSame(row, resolveDownloadedCollectionTarget(index,listOf(sameTitle,foreignSameId,row),target))
        assertNull(resolveDownloadedCollectionTarget(index,listOf(sameTitle,foreignSameId),target))
        assertNull(resolveDownloadedCollectionTarget(index,listOf(row),target.copy(key=target.key.copy(source=MusicSource.Spotify))))
    }

    @Test fun rejectsMissingReplacedAndAmbiguousRecordsRatherThanFallingBack() {
        assertNull(resolveDownloadedCollectionTarget(index,emptyList(),target))
        assertNull(resolveDownloadedCollectionTarget(index,listOf(record(35, completedAt=12346)),target))
        assertNull(resolveDownloadedCollectionTarget(index,listOf(record(35, bytes=65)),target))
        assertNull(resolveDownloadedCollectionTarget(index,listOf(record(35, bytes=0)),target))
        assertNull(resolveDownloadedCollectionTarget(index,listOf(row,record(35, completedAt=12346)),target))
    }

    @Test fun onlyAvailableCurrentLocalIndexMayRevealExistingRecord() {
        assertNull(resolveDownloadedCollectionTarget(index.copy(loading=true),listOf(row),target))
        assertNull(resolveDownloadedCollectionTarget(index.copy(issue=MeloXLocalDownloadIndexIssue.UnreadableIndex),listOf(row),target))
        assertSame(row,resolveDownloadedCollectionTarget(index.copy(unavailableFiles=1),listOf(row),target))
    }

    @Test fun exposesOnlyPlainSafeMetadataAndACompletionIdentity() {
        val groups = indexedDownloadedCollections(listOf(row,record(36, completedAt=0)))
        val tracks = groups.getValue(DownloadedCollectionKind.Album).single().tracks
        assertEquals(target, tracks[0].target)
        assertNull(tracks[1].target)
        assertFalse(tracks.toString().contains("cover.invalid"))
        assertFalse(tracks.toString().contains(".wav"))
    }
}
