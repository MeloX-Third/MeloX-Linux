package melox.provider.local

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import melox.platform.getPreferences

class LocalPlaylistLifecycleTest {
    @Test fun localRenameKeepsPositionIdentityAndLatestOrder() = fixture { f ->
        val first = f.provider.createPlaylist("First")
        val chosen = f.provider.createPlaylist("Same")
        val other = f.provider.createPlaylist("Same")
        f.seed(chosen.id.value, f.members)
        assertTrue(f.provider.moveAdjacentPlaylistTrack(chosen, "second", "first", true))
        f.provider.renamePlaylist(chosen, "  Single local edit  ")
        val reopened = LocalProvider(repository = LocalMusicRepository(f.prefs))
        assertEquals(listOf(first.id, chosen.id, other.id), reopened.writablePlaylists(1, 50).items.map { it.id })
        val detail = reopened.playlistDetail(chosen, page = 1, pageSize = 50)
        assertEquals(chosen.id, detail.summary.id)
        assertEquals("Single local edit", detail.summary.title)
        assertEquals(listOf("second", "first"), detail.tracks.map { it.id.value })
        assertEquals(listOf("second", "missing fixture id", "first"), f.repository.playlists().single { it.id == chosen.id.value }.trackKeys)
        assertTrue(f.media.all(File::isFile))
    }

    @Test fun deleteOnlyTargetsExactPlaylistAndNeverDeletesAudio() = fixture { f ->
        val one = f.provider.createPlaylist("Duplicate title")
        val two = f.provider.createPlaylist("Duplicate title")
        f.seed(one.id.value, f.members)
        f.seed(two.id.value, listOf("second"))
        val originalBytes = f.media.map(File::readBytes)
        f.provider.deletePlaylist(one)
        val reopened = LocalProvider(repository = LocalMusicRepository(f.prefs))
        assertEquals(listOf(two.id), reopened.writablePlaylists(1, 50).items.map { it.id })
        assertEquals(listOf("second"), reopened.playlistDetail(two, 1, 20).tracks.map { it.id.value })
        assertEquals(2, f.repository.tracks().size)
        f.media.zip(originalBytes).forEach { (file, bytes) -> assertContentEquals(bytes, file.readBytes()) }
        assertFailsWith<IllegalStateException> { reopened.renamePlaylist(one, "Do not resurrect") }
        assertEquals(listOf(two.id), reopened.writablePlaylists(1, 50).items.map { it.id })
    }

    @Test fun invalidOrForeignSourceWithSameRawIdCannotTouchLocalRows() = fixture { f ->
        val local = f.provider.createPlaylist("Original")
        f.seed(local.id.value, f.members)
        val foreign = local.copy(id = MusicResourceId(MusicSource.Netease, local.id.value))
        val before = f.prefs.getString("playlists", null)
        assertFailsWith<IllegalArgumentException> { f.provider.createPlaylist("   ") }
        assertFailsWith<IllegalArgumentException> { f.provider.renamePlaylist(local, "   ") }
        assertFailsWith<IllegalArgumentException> { f.provider.renamePlaylist(foreign, "Forbidden") }
        assertFailsWith<IllegalArgumentException> { f.provider.deletePlaylist(foreign) }
        assertEquals(before, f.prefs.getString("playlists", null))
    }

    @Test fun duplicateTrackTitlesAndStaleRowsDoNotRetargetTheMove() = fixture { f ->
        val list = f.provider.createPlaylist("Offline")
        f.seed(list.id.value, f.members)
        assertFalse(f.provider.moveAdjacentPlaylistTrack(list, "first", "missing fixture id", false))
        assertTrue(f.provider.moveAdjacentPlaylistTrack(list, "first", "second", false))
        assertFalse(f.provider.moveAdjacentPlaylistTrack(list, "first", "second", false))
        assertTrue(f.provider.moveAdjacentPlaylistTrack(list, "first", "second", true))
        assertEquals(f.members, f.repository.playlists().single().trackKeys)
        assertEquals(listOf("Same song", "Same song"), f.provider.playlistDetail(list, 1, 20).tracks.map { it.title })
    }

    @Test fun createWithSelectedLocalSongWritesStableMembershipAndKeepsExistingLists() = fixture { f ->
        val empty = f.provider.createPlaylist("Same name")
        val selected = f.provider.searchSongs("Same song", 1, 20).items.single { it.id.value == "second" }
        val originalBytes = f.media.map(File::readBytes)
        val created = f.provider.createPlaylistWithTrack("  Same name  ", selected)
        val reopened = LocalProvider(repository = LocalMusicRepository(f.prefs))
        assertEquals(listOf(empty.id, created.id), reopened.writablePlaylists(1, 50).items.map { it.id })
        assertEquals(emptyList(), reopened.playlistDetail(empty, 1, 20).tracks)
        val detail = reopened.playlistDetail(created, 1, 20)
        assertEquals("Same name", detail.summary.title)
        assertEquals(1, detail.summary.trackCount)
        assertEquals(listOf("second"), detail.tracks.map { it.id.value })
        assertEquals(listOf("second"), f.repository.playlists().last().trackKeys)
        f.media.zip(originalBytes).forEach { (file, bytes) -> assertContentEquals(bytes, file.readBytes()) }
    }

    @Test fun invalidOrStaleSelectionCannotLeaveAnEmptyCreatedList() = fixture { f ->
        f.provider.createPlaylist("Keep this")
        val available = f.provider.searchSongs("Same song", 1, 20).items.first()
        val wrongSource = available.copy(id = MusicResourceId(MusicSource.Netease, available.id.value))
        val absent = available.copy(id = MusicResourceId(MusicSource.Local, "not in the index"))
        val before = f.prefs.getString("playlists", null)
        assertFailsWith<IllegalArgumentException> { f.provider.createPlaylistWithTrack("   ", available) }
        assertFailsWith<IllegalArgumentException> { f.provider.createPlaylistWithTrack("Foreign", wrongSource) }
        assertFailsWith<IllegalArgumentException> { f.provider.createPlaylistWithTrack("Missing", absent) }
        assertEquals(before, f.prefs.getString("playlists", null))
    }

    @Test fun removingSecondOccurrenceKeepsTheFirstRawSlotsAndAllOtherUserData() = fixture { f ->
        val beforeList = f.provider.createPlaylist("Before")
        val selected = f.provider.createPlaylist("Editable list")
        val afterList = f.provider.createPlaylist("After")
        val records = listOf("first", "missing fixture id", "second", "first")
        f.seed(selected.id.value, records)
        f.seed(afterList.id.value, listOf("first", "first"))
        f.repository.setFavorite("first", true)
        val media = f.media.map(File::readBytes)
        val indexedBefore = f.repository.tracks()
        val rows = f.provider.playlistDetail(selected, 1, 20).tracks.map { track ->
            melox.model.SearchSong(0, track.title, "", "", null, providerTrack = track)
        }
        val token = requireNotNull(melox.library.playlistTrackOccurrences(selected.id, rows).last())
        assertEquals(1, token.ordinal)
        assertEquals(2, token.matchingCount)
        assertTrue(f.provider.removePlaylistOccurrence(selected, token))
        val reopened = LocalProvider(repository = LocalMusicRepository(f.prefs))
        assertEquals(listOf(beforeList.id, selected.id, afterList.id), reopened.writablePlaylists(1, 50).items.map { it.id })
        assertEquals(listOf("first", "second"), reopened.playlistDetail(selected, 1, 20).tracks.map { it.id.value })
        assertEquals(listOf("first", "missing fixture id", "second"), f.repository.playlists().single { it.id == selected.id.value }.trackKeys)
        assertEquals(listOf("first", "first"), f.repository.playlists().single { it.id == afterList.id.value }.trackKeys)
        assertEquals(indexedBefore, f.repository.tracks())
        f.media.zip(media).forEach { (file, bytes) -> assertContentEquals(bytes, file.readBytes()) }
        assertFalse(reopened.removePlaylistOccurrence(selected, token), "an already-committed request must not remove another entry")
    }

    @Test fun staleMembershipAndForeignSourceRejectTheExactRemovalWithoutWrites() = fixture { f ->
        val selected = f.provider.createPlaylist("Local")
        val other = f.provider.createPlaylist("Local")
        f.seed(selected.id.value, listOf("first", "second", "first"))
        val rows = f.provider.playlistDetail(selected, 1, 20).tracks.map { track ->
            melox.model.SearchSong(0, track.title, "", "", null, providerTrack = track)
        }
        val token = requireNotNull(melox.library.playlistTrackOccurrences(selected.id, rows).last())
        f.seed(selected.id.value, listOf("first", "first", "second")) // an update while the confirmation was open
        val before = f.prefs.getString("playlists", null)
        assertFalse(f.provider.removePlaylistOccurrence(selected, token))
        assertFailsWith<IllegalArgumentException> { f.provider.removePlaylistOccurrence(other, token) }
        val foreign = selected.copy(id = MusicResourceId(MusicSource.Netease, selected.id.value))
        assertFailsWith<IllegalArgumentException> { f.provider.removePlaylistOccurrence(foreign, token) }
        assertEquals(before, f.prefs.getString("playlists", null))
    }

    private fun fixture(block: suspend (Fixture) -> Unit) = runBlocking<Unit> {
        val home = File(System.getProperty("user.home"))
        check(File(home, "isolated-l09-fixture.marker").isFile) { "A disposable home is required" }
        val directory = Files.createTempDirectory(home.toPath(), "l09-").toFile()
        val prefs = getPreferences("local_playlist_l09_" + UUID.randomUUID())
        val repository = LocalMusicRepository(prefs)
        val keys = listOf("first", "second")
        val media = keys.mapIndexed { i, key -> File(directory, "$key.wav").apply { writeBytes(silentWave((i + 1).toByte())) } }
        repository.replaceTracks(media.zip(keys).map { (file, key) ->
            LocalTrackRecord(key, file.toURI().toString(), file.name, "Same song", "Fixture Artist", "",
                5L, "audio/wav", file.length(), file.lastModified())
        })
        try { block(Fixture(prefs, repository, LocalProvider(repository = repository), media)) }
        finally { prefs.clear(); directory.deleteRecursively() }
    }

    private data class Fixture(
        val prefs: melox.platform.MeloXPreferences,
        val repository: LocalMusicRepository,
        val provider: LocalProvider,
        val media: List<File>,
    ) {
        val members = listOf("first", "missing fixture id", "second")
        fun seed(id: String, members: List<String>) {
            val before = repository.playlists()
            // Test-only fixture adjustment maintains already observed playlist list positions.
            before.forEach { repository.savePlaylist(if (it.id == id) it.copy(trackKeys = members) else it) }
        }
    }

    private fun silentWave(byteValue: Byte): ByteArray {
        val pcm = ByteArray(80) { byteValue }
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVEfmt ".toByteArray())
        header.putInt(16).putShort(1).putShort(1).putInt(8000).putInt(16000).putShort(2).putShort(16)
        header.put("data".toByteArray()).putInt(pcm.size)
        return header.array() + pcm
    }
}
