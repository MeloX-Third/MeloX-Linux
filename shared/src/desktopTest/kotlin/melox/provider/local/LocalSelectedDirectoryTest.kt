package melox.provider.local

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.AccessDeniedException
import java.nio.file.DirectoryIteratorException
import java.nio.file.DirectoryStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import melox.lyrics.LyricLine
import melox.lyrics.LyricsDocument
import melox.model.SearchSong
import melox.platform.MeloXPreferences
import melox.platform.getPreferences

class LocalSelectedDirectoryTest {
    @Test fun permissionFailureDoesNotPruneOldTracksOrCommitNewOnes() = fixture {
        val blocked = Files.createDirectory(chosen.resolve("blocked"))
        val keep = wave(blocked.resolve("Known.wav"))
        val sibling = wave(chosen.resolve("Witness.wav"))
        scanner.importSelectedDirectory(chosen.toFile())
        enrich("Known.wav")
        val before = snapshot()
        wave(chosen.resolve("Not Yet Indexed.wav"))
        val posix = Files.getFileStore(blocked).supportsFileAttributeView("posix")
        val originalPermissions = if (posix) Files.getPosixFilePermissions(blocked) else null
        try {
            if (originalPermissions != null) Files.setPosixFilePermissions(blocked, emptySet())
            val failure = if (originalPermissions != null && !Files.isReadable(blocked)) {
                assertFailsWith<LocalDirectoryScanIncomplete> { scanner.importSelectedDirectory(chosen.toFile()) }
            } else {
                // Windows or elevated test accounts: exercise the same IO failure without altering ACLs.
                assertFailsWith<LocalDirectoryScanIncomplete> {
                    scan { path ->
                        if (path == blocked) throw AccessDeniedException(path.toString())
                        Files.newDirectoryStream(path)
                    }
                }
            }
            assertIs<IOException>(failure.cause)
            assertEquals(before, snapshot())
        } finally {
            if (originalPermissions != null) Files.setPosixFilePermissions(blocked, originalPermissions)
        }

        assertEquals(3, scanner.importSelectedDirectory(chosen.toFile()).size)
        assertEquals(before.tracks.single { it.displayName == "Known.wav" }, repository.tracks().single { it.displayName == "Known.wav" })
        assertContentEquals(wavBytes, Files.readAllBytes(keep))
        assertContentEquals(wavBytes, Files.readAllBytes(sibling))
    }

    @Test fun partialIteratorFailureNeverCommitsAnApparentlyCompleteSubset() = fixture {
        val first = wave(chosen.resolve("First.wav"))
        wave(chosen.resolve("Second.wav"))
        scanner.importSelectedDirectory(chosen.toFile())
        enrich("Second.wav")
        val before = snapshot()
        var closed = false
        var yielded = false
        val failure = assertFailsWith<LocalDirectoryScanIncomplete> {
            scan {
                object : DirectoryStream<Path> {
                    override fun iterator(): MutableIterator<Path> = object : MutableIterator<Path> {
                        override fun hasNext(): Boolean {
                            if (yielded) throw DirectoryIteratorException(IOException("Synthetic mid-iteration read failure"))
                            return true
                        }
                        override fun next(): Path { yielded = true; return first }
                        override fun remove() = error("Fixture entries are read-only")
                    }
                    override fun close() { closed = true }
                }
            }
        }
        assertIs<DirectoryIteratorException>(failure.cause)
        assertTrue(yielded && closed)
        assertEquals(before, snapshot())
    }

    @Test fun failedFirstScanDoesNotAddAScanRootOrAnyTracks() = fixture {
        val other = Files.createDirectory(chosen.parent.resolve("other"))
        wave(other.resolve("Unrelated.wav"))
        scanner.importSelectedDirectory(other.toFile())
        val before = snapshot()
        wave(chosen.resolve("Unreadable.wav"))
        assertFailsWith<LocalDirectoryScanIncomplete> {
            scan { throw IOException("Synthetic first directory read failure") }
        }
        assertEquals(before, snapshot())
    }

    @Test fun fileReadFailureAndCancellationDoNotChangePriorEnrichment() = fixture {
        wave(chosen.resolve("Carry.wav"))
        scanner.importSelectedDirectory(chosen.toFile())
        enrich("Carry.wav")
        val before = snapshot()
        assertFailsWith<LocalDirectoryScanIncomplete> {
            scan(metadata = { throw IOException("Synthetic unavailable media") })
        }
        assertEquals(before, snapshot())
        assertFailsWith<CancellationException> {
            scan(metadata = { throw CancellationException("Picker left the page") })
        }
        assertEquals(before, snapshot())
    }

    @Test fun aChangingDirectoryIsRetriedRatherThanPublishingAnOldSnapshot() = fixture {
        wave(chosen.resolve("Known.wav"))
        scanner.importSelectedDirectory(chosen.toFile())
        enrich("Known.wav")
        val before = snapshot()
        val nextMtime = Files.getLastModifiedTime(chosen).toMillis() + 6_000
        assertFailsWith<LocalDirectoryScanIncomplete> {
            scan(metadata = { file ->
                wave(chosen.resolve("Arrived After Listing.wav"))
                Files.setLastModifiedTime(chosen, FileTime.fromMillis(nextMtime))
                metadata(file)
            })
        }
        assertEquals(before, snapshot())
        assertEquals(setOf("Known.wav", "Arrived After Listing.wav"), scanner.importSelectedDirectory(chosen.toFile())
            .mapTo(mutableSetOf()) { it.displayName })
    }

    @Test fun successfulEnumerationRemovesGenuinelyAbsentTracksOnlyFromTheChosenRoot() = fixture {
        val a = wave(chosen.resolve("Remove.wav"))
        val b = wave(chosen.resolve("Keep.wav"))
        val other = Files.createDirectory(chosen.parent.resolve("other"))
        val outsider = wave(other.resolve("Other Root.wav"))
        scanner.importSelectedDirectory(other.toFile())
        val initial = scanner.importSelectedDirectory(chosen.toFile())
        assertEquals(listOf(1000L, 1000L), initial.map { it.durationMs })
        enrich("Keep.wav")
        val surviving = repository.tracks().single { it.displayName == "Keep.wav" }
        Files.delete(a)

        assertEquals(listOf(surviving), scanner.importSelectedDirectory(chosen.toFile()))
        assertEquals(setOf("Keep.wav", "Other Root.wav"), repository.tracks().mapTo(mutableSetOf()) { it.displayName })
        assertEquals(2, repository.scanRoots().size)

        Files.delete(b)
        assertTrue(scanner.importSelectedDirectory(chosen.toFile()).isEmpty())
        assertEquals("Other Root.wav", repository.tracks().single().displayName)
        assertContentEquals(wavBytes, Files.readAllBytes(outsider))
    }

    @Test fun aRemovedRootIsDifferentFromAnAccessibleEmptyRoot() = fixture {
        val track = wave(chosen.resolve("Known.wav"))
        scanner.importSelectedDirectory(chosen.toFile())
        enrich("Known.wav")
        val before = snapshot()
        Files.delete(track)
        Files.delete(chosen)
        assertFailsWith<LocalDirectoryScanIncomplete> { scanner.importSelectedDirectory(chosen.toFile()) }
        assertEquals(before, snapshot())
        Files.createDirectory(chosen)
        assertTrue(scanner.importSelectedDirectory(chosen.toFile()).isEmpty())
        assertTrue(repository.tracks().isEmpty())
    }

    private data class Snapshot(
        val tracks: List<LocalTrackRecord>,
        val roots: List<LocalScanRoot>,
        val playlists: List<LocalPlaylist>,
        val persisted: List<String?>,
    )

    private class Fixture(val chosen: Path, val preferences: MeloXPreferences) {
        val repository = LocalMusicRepository(preferences)
        val scanner = LocalMediaScanner(repository)

        fun snapshot() = Snapshot(repository.tracks(), repository.scanRoots(), repository.playlists(),
            listOf("tracks", "roots", "playlists").map { preferences.getString(it, null) })

        fun enrich(title: String) {
            val row = repository.tracks().single { it.displayName == title }
            check(repository.updateRecognition(row.fileKey, SearchSong(735, "Synthetic match", "Local fixture", "", null)))
            check(repository.updateLyrics(row.fileKey, LyricsDocument(listOf(LyricLine(0, text = "Original fixture line")))))
            repository.setFavorite(row.fileKey, true)
            repository.savePlaylist(LocalPlaylist("local-fixture", "Retained", listOf(row.fileKey)))
        }

        fun metadata(file: File): LocalTrackRecord {
            val disk = localDiskStamp(file.toPath())
            return LocalTrackRecord("fixture-" + file.name, file.toURI().toString(), file.name, file.nameWithoutExtension,
                "", "", 1000, "audio/wav", disk.size, disk.modifiedMs)
        }

        suspend fun scan(metadata: (File) -> LocalTrackRecord = ::metadata,
            open: (Path) -> DirectoryStream<Path> = { Files.newDirectoryStream(it) }) =
            importSelectedLocalDirectory(chosen.toFile(), repository, { it.extension == "wav" }, metadata,
                LocalEmbeddedCover(chosen.parent.resolve("cover-fixture"), decoder = { error("WAV does not need a decoder") }),
                openDirectory = open)
    }

    private fun fixture(block: suspend Fixture.() -> Unit) = runBlocking<Unit> {
        val folder = Files.createTempDirectory("melox-picked-directory-fixture")
        val prefs = getPreferences("local_scan_fixture_" + UUID.randomUUID())
        try {
            Fixture(Files.createDirectory(folder.resolve("chosen")).toRealPath(), prefs).block()
        } finally {
            prefs.clear()
            folder.toFile().deleteRecursively()
        }
    }

    companion object {
        private val wavBytes: ByteArray = ByteBuffer.allocate(44 + 16_000).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + 16_000).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(8_000).putInt(16_000).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(16_000).put(ByteArray(16_000) { (it % 61).toByte() }).array()
        private fun wave(path: Path): Path = Files.write(path, wavBytes)
    }
}
