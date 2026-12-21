package melox.ui.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import melox.model.SearchSong
import melox.music.model.MusicAlbumRef
import melox.music.model.MusicArtistRef
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import melox.music.model.MusicTrack
import melox.music.model.ProviderTrackMetadata
import melox.ui.navigation.IndexedLocalGroup

class IndexedLocalGroupDestinationTest {
    private val harbor = fixture("119", "Shared title", "Harbor", "Record")
    private val companion = fixture("122", "Harbor only", "Harbor", "Record")
    private val valley = fixture("123", "Shared title", "Valley", "Record")
    private val otherAlbum = fixture("124", "Other local release", "Harbor", "Other Record")
    private val crossSource = fixture("119", "External Lookalike", "Harbor", "Record", MusicSource.Netease)
    private val index = listOf(crossSource, valley, harbor, companion, otherAlbum)

    private fun fixture(id: String, title: String, artist: String, album: String, source: MusicSource = MusicSource.Local) =
        MusicTrack(MusicResourceId(source, id), title, listOf(MusicArtistRef(name = artist)),
            album = MusicAlbumRef(name = album),
            providerMetadata = if (source == MusicSource.Local) ProviderTrackMetadata.Local("file:/not-read-by-this-test.wav", id) else ProviderTrackMetadata.Empty)

    private fun song(track: MusicTrack) =
        SearchSong(119L, "Stale title", "Stale artist", "Stale album", null, providerTrack = track)

    @Test fun exactLocalOccurrenceReachesExistingAlbumGroupNotSearchTextOrOtherSource() {
        val target = assertNotNull(song(harbor).indexedLocalGroupTarget(SonifyLocalGroupKind.Album))
        val resolved = assertNotNull(resolveIndexedLocalGroup(index, target))
        assertEquals("Record", resolved.title)
        assertEquals(listOf(harbor.id, companion.id), resolved.tracks.map { it.id })
    }

    @Test fun anArtistGroupIsSelectedByTheActualIndexedTrackAndCanCrossItsLocalAlbums() {
        val target = assertNotNull(song(harbor).indexedLocalGroupTarget(SonifyLocalGroupKind.Artist))
        val resolved = assertNotNull(resolveIndexedLocalGroup(index, target))
        assertEquals("Harbor", resolved.title)
        assertEquals(listOf(harbor.id, companion.id, otherAlbum.id), resolved.tracks.map { it.id })
    }

    @Test fun sameNumericIdFromAnotherSourceDoesNotBecomeLocalOrRescueAStaleLocalRequest() {
        assertNull(song(crossSource).indexedLocalGroupTarget(SonifyLocalGroupKind.Album))
        assertNull(resolveIndexedLocalGroup(index, IndexedLocalGroup(crossSource.id, SonifyLocalGroupKind.Album)))
        val target = assertNotNull(song(harbor).indexedLocalGroupTarget(SonifyLocalGroupKind.Album))
        assertNull(resolveIndexedLocalGroup(index - harbor, target))
    }

    @Test fun contradictoryLocalMetadataAndUnknownGroupsAreNeverRescuedByName() {
        val misbound = harbor.copy(providerMetadata = ProviderTrackMetadata.Local("file:/irrelevant.wav", valley.id.value))
        assertNull(assertNotNull(song(misbound).indexedLocalGroupTarget(SonifyLocalGroupKind.Album)).trackId)
        val missing = harbor.copy(album = null)
        val target = assertNotNull(song(missing).indexedLocalGroupTarget(SonifyLocalGroupKind.Album))
        assertNull(resolveIndexedLocalGroup(listOf(missing, companion, valley), target))
        assertNull(resolveIndexedLocalGroup(index + harbor.copy(title = "Conflicting index record"), target))
        val twoArtists = harbor.copy(artists = listOf(MusicArtistRef(name = "Harbor"), MusicArtistRef(name = "Valley")))
        assertNull(resolveIndexedLocalGroup(listOf(twoArtists, companion, valley),
            IndexedLocalGroup(harbor.id, SonifyLocalGroupKind.Artist)))
    }

    @Test fun aLocalTrackCannotSelectAnArtistOrAlbumReferenceOwnedByAnotherSource() {
        val wrongReference = MusicResourceId(MusicSource.Netease, "119")
        val track = harbor.copy(artists = listOf(MusicArtistRef(wrongReference, "Harbor")),
            album = MusicAlbumRef(wrongReference, "Record"))
        SonifyLocalGroupKind.entries.forEach { kind ->
            assertNull(resolveIndexedLocalGroup(listOf(track, companion, valley), IndexedLocalGroup(harbor.id, kind)))
        }
    }
}
