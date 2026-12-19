package melox.provider.local

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import melox.platform.getPreferences
import melox.player.FfmpegLocator

class LocalAudioMetadataTest {
    private companion object {
        val fixtureDecoder by lazy {
            val verified = FfmpegLocator.command().singleOrNull()?.let(::File)
            checkNotNull(verified) { "L01 requires the app's manifest-verified FFmpeg for this test OS (Git LFS pointer is not a decoder)" }
            check(verified.isFile && verified.canExecute()) { "L01: the manifest-verified decoder cannot execute" }
            System.getenv("L01_FIXTURE_DECODER")?.takeIf(String::isNotBlank)?.let { configured ->
                val file = File(configured).canonicalFile
                check(file.isFile && file.canExecute() && Files.mismatch(file.toPath(), verified.toPath()) == -1L) {
                    "L01 fixture decoder override must match the app's manifest-verified binary"
                }
                file
            } ?: verified
        }
    }

    @Test fun pcmDurationAndRiffTagsAreBasedOnActualData() = fixture { root ->
        val track = root.resolve("Wrong name.wav")
        Files.write(track, wave(17_600))
        val result = LocalAudioMetadataProbe(decoder = { error("PCM must not start a decoder") })
            .read(track, localDiskStamp(track))
        assertEquals(LocalAudioMetadata(2200, "WAV title", "WAV artist", "WAV album", "audio/wav"), result)
        Files.write(track, wave(17_600).dropLast(80).toByteArray())
        assertNull(LocalAudioMetadataProbe(decoder = { error("A broken RIFF should not be retried") })
            .read(track, localDiskStamp(track)))
    }

    @Test fun explicitImportStoresTagsAndDurationsAndNeverUsesOtherRoots() = fixture { root ->
        val chosen = Files.createDirectory(root.resolve("chosen"))
        val outside = Files.createDirectory(root.resolve("outside"))
        val marker = outside.resolve("outside.wav")
        Files.write(marker, wave(8_000))
        val own = chosen.resolve("old-artist - wrong name.wav")
        val bytes = wave(16_000)
        Files.write(own, bytes)
        // Inspected synthetic regular file. Link creation is optional on Windows without the privilege.
        try { Files.createSymbolicLink(chosen.resolve("import-boundary-test"), outside) }
        catch (_: UnsupportedOperationException) { }
        catch (_: java.io.IOException) { }
        val prefs = getPreferences("l01_" + UUID.randomUUID())
        try {
            val repository = LocalMusicRepository(prefs)
            val first = LocalMediaScanner(repository).importSelectedDirectory(chosen.toFile()).single()
            assertEquals(2_000L, first.durationMs)
            assertEquals(listOf("WAV title", "WAV artist", "WAV album"), listOf(first.title, first.artist, first.album))
            assertEquals(own.toUri().toString(), Path.of(java.net.URI(first.contentUri)).toUri().toString())
            assertContentEquals(bytes, Files.readAllBytes(own))
            assertEquals(listOf(first.fileKey), repository.tracks().map { it.fileKey })
            assertFalse(repository.tracks().any { it.contentUri.contains("outside") })

            val replacement = chosen.resolve("replace.tmp")
            Files.write(replacement, wave(8_000))
            Files.move(replacement, own, REPLACE_EXISTING)
            val updated = LocalMediaScanner(repository).importSelectedDirectory(chosen.toFile()).single()
            assertEquals(1_000L, updated.durationMs)
            assertNotEquals(first.fileKey, updated.fileKey)
            assertEquals(updated, repository.tracks().single())

            Files.write(own, ByteArray(2_000) { 7 })
            val corrupt = LocalMediaScanner(repository).importSelectedDirectory(chosen.toFile()).single()
            assertEquals(0L, corrupt.durationMs)
            assertEquals("wrong name", corrupt.title)
            assertEquals("old-artist", corrupt.artist)
        } finally {
            prefs.clear()
        }
    }

    @Test fun manifestDecoderSupportsCompressedAndLosslessMetadataFromPrivateFd() = fixture { root ->
        val ffmpeg = fixtureDecoder
        assertTrue(ffmpeg.isFile && ffmpeg.canExecute())
        val fileTypes = mapOf("mp3" to "audio/mpeg", "m4a" to "audio/mp4", "flac" to "audio/flac", "opus" to "audio/ogg")
        for ((ext,mime) in fileTypes) {
            val target = root.resolve("simulated.$ext")
            generate(ffmpeg, target)
            val stash = root.resolve("probe-stage")
            val result = LocalAudioMetadataProbe(decoder = { listOf(ffmpeg.absolutePath) }, tempDirectory = { stash })
                .read(target, localDiskStamp(target))
            assertEquals(mime, result?.mimeType, ext)
            assertTrue(requireNotNull(result).durationMs in 2100L..2250L, "$ext: ${result.durationMs}")
            assertEquals("Fixture title", result.title, ext)
            assertEquals("Fixture artist", result.artist, ext)
            assertEquals("Fixture album", result.album, ext)
            Files.list(stash).use { assertEquals(0L, it.count()) }
            // Known file-size cap must stop before touching the decoder or creating a staging copy.
            val limited = LocalAudioMetadataProbe(decoder = { error("No native invocation after size rejection") },
                tempDirectory = { error("No copy after size rejection") }, byteLimit = 32)
            assertNull(limited.read(target, localDiskStamp(target)))
        }
    }

    @Test fun nativeTimeoutAndRejectedFilesLeaveNoStagingCopy() = fixture { root ->
        val stash = root.resolve("staging")
        val input = root.resolve("bad.mp3")
        Files.write(input, ByteArray(2_000) { 1 })
        val sleeper = File(root.toFile(),"wait.sh").apply {
            writeText("#!/bin/sh\nexec /bin/sleep 3\n")
        }
        if (System.getProperty("os.name").startsWith("Linux")) {
            val start = System.nanoTime()
            val slow = LocalAudioMetadataProbe({ listOf("/bin/sh", sleeper.absolutePath) }, { stash }, timeoutMs = 100)
            assertNull(slow.read(input, localDiskStamp(input)))
            assertTrue((System.nanoTime() - start) / 1_000_000 < 2500)
            Files.list(stash).use { assertEquals(0L, it.count()) }
        }
        val ffmpeg = fixtureDecoder
        val actual = LocalAudioMetadataProbe({ listOf(ffmpeg.absolutePath) }, { stash })
        assertNull(actual.read(input, localDiskStamp(input)))
        Files.list(stash).use { assertEquals(0L, it.count()) }
    }

    @Test fun aRedirectedTemporaryParentIsNotUsed() = fixture { root ->
        val source = root.resolve("safe-copy-test.mp3")
        Files.write(source, ByteArray(2_000) { 1 })
        val outside = Files.createDirectory(root.resolve("outside-cache"))
        val fakeParent = root.resolve("alias")
        try { Files.createSymbolicLink(fakeParent, outside) }
        catch (_: UnsupportedOperationException) { return@fixture }
        catch (_: java.io.IOException) { return@fixture }
        val result = LocalAudioMetadataProbe(decoder = { listOf("will-not-be-started") },
            tempDirectory = { fakeParent.resolve("new-probe-dir") }).read(source, localDiskStamp(source))
        assertNull(result)
        assertFalse(Files.exists(outside.resolve("new-probe-dir")))
    }

    private fun generate(ffmpeg: File, target: Path) {
        val process = ProcessBuilder(ffmpeg.absolutePath, "-hide_banner", "-loglevel", "error", "-f", "lavfi",
            "-i", "sine=frequency=440:duration=2.125", "-metadata", "title=Fixture title", "-metadata",
            "artist=Fixture artist", "-metadata", "album=Fixture album", "-y", target.toString())
            .redirectError(ProcessBuilder.Redirect.INHERIT).start()
        assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(0, process.exitValue())
    }

    private fun fixture(block: suspend (Path) -> Unit) = runBlocking<Unit> {
        val home = File(System.getProperty("user.home"))
        check(File(home, "isolated-l09-fixture.marker").isFile) { "The Gradle test task must supply its isolated disposable home" }
        val path = Files.createTempDirectory(home.toPath(), "l01-")
        try { block(path) } finally { path.toFile().deleteRecursively() }
    }

    private fun wave(frames: Int): ByteArray {
        fun field(key: String, tag: String): ByteArray {
            val bytes = (tag + "\u0000").toByteArray()
            return ByteBuffer.allocate(8 + bytes.size + (bytes.size and 1)).order(ByteOrder.LITTLE_ENDIAN)
                .put(key.toByteArray()).putInt(bytes.size).put(bytes).array()
        }
        val tags = "INFO".toByteArray() + field("INAM", "WAV title") + field("IART", "WAV artist") + field("IPRD", "WAV album")
        val pcm = ByteArray(frames * 2) { (it % 61).toByte() }
        return ByteBuffer.allocate(52 + tags.size + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(44 + tags.size + pcm.size).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(8000).putInt(16000).putShort(2).putShort(16)
            .put("LIST".toByteArray()).putInt(tags.size).put(tags).put("data".toByteArray()).putInt(pcm.size).put(pcm).array()
    }
}
