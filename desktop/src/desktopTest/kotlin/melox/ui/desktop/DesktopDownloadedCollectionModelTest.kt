package melox.ui.desktop

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import melox.audio.MusicQuality
import melox.download.MeloXDownloadPlaylistRef
import melox.download.MeloXDownloadedSong
import melox.model.SearchSong
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import melox.music.model.MusicTrack
import org.junit.Test

class DesktopDownloadedCollectionModelTest {
    @Test fun onlyCompletedConsistentNativeRecordsEnterNewCollections() {
        val foreign = track(11, "FOREIGN TITLE").copy(song = track(11, "FOREIGN TITLE").song.copy(
            providerTrack = MusicTrack(MusicResourceId(MusicSource.Spotify, "11"), "foreign", emptyList()),
        ))
        val inconsistent = track(12, "INCONSISTENT").copy(song = track(12, "INCONSISTENT").song.copy(
            providerTrack = MusicTrack(MusicResourceId(MusicSource.Netease, "22"), "wrong ID", emptyList()),
        ))
        val native = track(11, "Native title")
        val index = indexedDownloadedCollections(listOf(foreign, inconsistent, track(15, "UNFINISHED").copy(byteCount = 0), native, native))
        val songs = index.getValue(DownloadedCollectionKind.Album).single().tracks
        assertEquals(listOf(DownloadedCollectionTrackKey(MusicSource.Netease, 11)), songs.map { it.key })
        assertEquals(listOf("Native title"), songs.map { it.title })
        assertFalse(index.toString().contains("FOREIGN"))
        assertFalse(index.toString().contains("INCONSISTENT"))
        assertFalse(index.toString().contains("UNFINISHED"))
    }

    @Test fun realIdsKeepSameNamedAlbumsArtistsAndPlaylistsSeparate() {
        val a = track(11, "Amber", artist = "Artist", album = "Signals", albumId = 200, artistId = 300,
            refs = listOf(ref(401, "Morning")))
        val b = track(12, "Beacon", artist = "Artist", album = "Signals", albumId = 201, artistId = 301,
            refs = listOf(ref(402, "Morning")))
        val index = indexedDownloadedCollections(listOf(a,b))
        for (kind in DownloadedCollectionKind.entries) {
            val groups = index.getValue(kind)
            assertEquals(2, groups.size)
            assertEquals(listOf(listOf("Amber"), listOf("Beacon")), groups.map { g -> g.tracks.map { it.title } })
            assertEquals(2, groups.map { it.key }.distinct().size)
        }
    }

    @Test fun albumFallbackDoesNotBlendDifferentCreditsAndPlaylistMembershipIsPersistedOnly() {
        val a = track(11, "Amber", artist = "First", album = "Signals", refs = listOf(ref(401, "Morning"),ref(401, "Morning")))
        val b = track(12, "Beacon", artist = "Other", album = "Signals", refs = listOf(ref(402, "Second")))
        val c = track(13, "Coral", artist = "First", album = "Signals", refs = listOf(ref(0, "Invalid")))
        val d = track(14, "Delta", artist = "", album = "")
        val index = indexedDownloadedCollections(listOf(a,b,c,d))
        val albums = index.getValue(DownloadedCollectionKind.Album)
        assertEquals(listOf("First","Other"),albums.map { it.subtitle })
        assertEquals(listOf("Amber","Coral"),albums.first().tracks.map { it.title })
        val groups = index.getValue(DownloadedCollectionKind.Playlist)
        assertEquals(listOf(401L,402L),groups.map { it.key.id })
        assertEquals(listOf(listOf("Amber"),listOf("Beacon")),groups.map { g -> g.tracks.map { it.title } })
    }

    @Test fun metadataProjectionCannotCarryFileUrlCredentialOrArtworkValues() {
        val original = track(11, "https://internal.example/protected?t=SENSITIVE_TOKEN_Z9", artist = "Cookie: SENSITIVE_TOKEN_Z9", album = "Native collection",
            refs = listOf(MeloXDownloadPlaylistRef(401L,"Native playlist","https://secret.example/art/token")))
        val index = indexedDownloadedCollections(listOf(original))
        val metadata = index.toString()
        for (unsafe in listOf("https", "internal.example", "secret.example", "Cookie:", "private.wav", "protected", "SENSITIVE_TOKEN_Z9")) {
            assertFalse(metadata.contains(unsafe), unsafe)
        }
        assertEquals("", index.getValue(DownloadedCollectionKind.Album).single().tracks.single().title)
        assertTrue(metadata.contains("Native collection"))
    }

    @Test fun longAndShortListsFilterWithoutLeakingNonmembers() {
        val long = (1L..135L).map { id ->
            track(id,"Track "+id.toString().padStart(3,'0'), refs = listOf(ref(401,"Long Set")))
        }
        val groups = indexedDownloadedCollections(long+track(901, "Different", refs = listOf(ref(402,"Short Set"))))
            .getValue(DownloadedCollectionKind.Playlist)
        assertEquals(listOf(135,1),filterDownloadedCollections(groups,"").map { it.visibleCount })
        val found = filterDownloadedCollections(groups,"  TRACK 135 ").single()
        assertEquals(1,found.visibleCount)
        assertEquals(401L,found.collection.key.id)
        assertEquals(listOf(135L),matchingDownloadedTracks(found.collection,"track 135").map { it.key.id })
        assertEquals(135, filterDownloadedCollections(groups,"long SET").single().visibleCount)
        assertTrue(filterDownloadedCollections(groups,"Not found").isEmpty())
    }

    @Test fun explicitNativeBackedSameIdRemainsEligible() {
        val saved = track(11,"Native source")
        val attached = saved.copy(song = saved.song.copy(providerTrack =
            MusicTrack(MusicResourceId(MusicSource.Netease,"11"), "Native source",emptyList())))
        val group = assertNotNull(indexedDownloadedCollections(listOf(attached))[DownloadedCollectionKind.Album]).single()
        assertEquals(11L,group.tracks.single().key.id)
    }

    private fun ref(id: Long, title: String) = MeloXDownloadPlaylistRef(id,title)

    private fun track(id: Long, name: String, artist: String = "North", album: String = "Archive",
                      albumId: Long? = null, artistId: Long? = null, refs: List<MeloXDownloadPlaylistRef> = emptyList()) =
        MeloXDownloadedSong(SearchSong(id,name,artist,album,"https://internal.example/protected",durationMs=8000,
            albumId=albumId,artistId=artistId), MusicQuality.Standard,"private.wav",204L,null,"wav",7L, sourcePlaylists=refs)
}
