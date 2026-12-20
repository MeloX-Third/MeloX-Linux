package melox.ui.desktop

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import melox.music.model.MusicAlbumRef
import melox.music.model.MusicArtistRef
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import melox.music.model.MusicTrack

class DesktopSonifyLibraryTest {
    @Test fun localShortcutsNeverFallThroughToOnlineOrUnlistedRoutes() {
        val available = setOf(SonifyLibraryPage.LocalSongs, SonifyLibraryPage.LocalAlbums, SonifyLibraryPage.LocalPlaylists,
            SonifyLibraryPage.OnlineArtists, SonifyLibraryPage.OnlinePlaylists, SonifyLibraryPage.Downloads)
        assertEquals(SonifyLibraryPage.LocalSongs, sonifyLibraryShortcut("Songs", MusicSource.Local, available))
        assertEquals(SonifyLibraryPage.LocalPlaylists, sonifyLibraryShortcut("Playlists", MusicSource.Local, available))
        assertEquals(SonifyLibraryPage.LocalAlbums, sonifyLibraryShortcut("Albums", MusicSource.Local, available))
        assertNull(sonifyLibraryShortcut("Artists", MusicSource.Local, available))
        assertEquals(SonifyLibraryPage.OnlineArtists, sonifyLibraryShortcut("Artists", MusicSource.Netease, available))
        assertEquals(SonifyLibraryPage.Downloads, sonifyLibraryShortcut("Downloads", null, available))
        assertNull(sonifyLibraryShortcut("Songs", null, available))
        assertNull(sonifyLibraryShortcut("Gallery", null, available))
        assertNull(sonifyLibraryShortcut(null, MusicSource.Netease, available))
    }

    @Test fun sameAlbumTitleByDifferentArtistsDoesNotBorrowTracks() {
        val left = track("r1", "Coral", album = "Signals", artist = "Anchor")
        val right = track("r2", "Delta", album = "Signals", artist = "Beacon")
        val remote = track("r1", "Not an imported file", album = "Signals", artist = "Anchor", source = MusicSource.Netease)
        val absent = track("r3", "Untitled tag", album = "    ", artist = "")
        val groups = sonifyLocalGroups(listOf(left, right, left, remote, absent), SonifyLocalGroupKind.Album)
        assertEquals(listOf("Signals", "Signals"), groups.map { it.title })
        assertEquals(listOf("Anchor", "Beacon"), groups.map { it.subtitle })
        assertEquals(listOf(listOf(left), listOf(right)), groups.map { it.tracks })
        assertEquals(2, groups.map { it.key }.distinct().size)
    }

    @Test fun artistAlsoUsesReferenceIdentityAndKeepsOrderOfRealTracks() {
        val a = MusicArtistRef(MusicResourceId(MusicSource.Local, "artist-a"), "Same name")
        val b = MusicArtistRef(MusicResourceId(MusicSource.Local, "artist-b"), "Same name")
        val first = track("r1", "First").copy(artists = listOf(a, a))
        val second = track("r2", "Second").copy(artists = listOf(a, b))
        val remote = track("r1", "Impostor", source = MusicSource.Netease).copy(artists = listOf(a))
        val groups = sonifyLocalGroups(listOf(first, second, remote), SonifyLocalGroupKind.Artist)
        assertEquals(listOf(a.id,b.id), groups.map { it.key.resource })
        assertEquals(listOf(listOf(first, second),listOf(second)), groups.map { it.tracks })
        assertTrue(sonifyLocalGroups(listOf(track("foo", "No artist", artist = "")), SonifyLocalGroupKind.Artist).isEmpty())
    }

    @Test fun exactAlbumIdCombinesCollaboratingArtistsButDoesNotMergeUnidentifiedRecords() {
        val album = MusicAlbumRef(MusicResourceId(MusicSource.Local, "shared-id"), "Collaboration")
        val first = track("r1", "One", artist = "Violet").copy(album = album)
        val second = track("r2", "Two", artist = "Orange").copy(album = album)
        val tagOnly = track("r3", "Three", artist = "Orange", album = "Collaboration")
        val groups = sonifyLocalGroups(listOf(first, second, tagOnly), SonifyLocalGroupKind.Album)
        assertEquals(listOf(first, second), groups.single { it.key.resource == album.id }.tracks)
        assertEquals(listOf(tagOnly), groups.single { it.key.resource == null }.tracks)
    }

    private fun track(id: String, title: String, album: String = "", artist: String = "",
                      source: MusicSource = MusicSource.Local) =
        MusicTrack(MusicResourceId(source,id), title, listOf(MusicArtistRef(name = artist)), MusicAlbumRef(name = album))
}
