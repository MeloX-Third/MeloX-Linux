package melox.provider.local

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import melox.platform.getPreferences
import melox.player.FfmpegLocator

class LocalAmrImportTest {
    @Test fun selectedAndroidStyleAmrVoiceMemoDecodesAndIndexesExactTime() = fixture { root ->
        val ffmpeg = FfmpegLocator.command().singleOrNull()
            ?: error("AMR fixture requires the app's manifest-verified FFmpeg")
        val chosen = Files.createDirectory(root.resolve("selected"))
        val adjacent = Files.createDirectory(root.resolve("unselected"))
        val source = chosen.resolve("Recorder - Voice Memo.AMR")
        harmlessFixture(ffmpeg, source)
        Files.copy(source, adjacent.resolve("Outside.amr"))
        val prefs = getPreferences("local_amr_" + UUID.randomUUID())
        try {
            val repository = LocalMusicRepository(prefs)
            val row = LocalMediaScanner(repository).importSelectedDirectory(chosen.toFile()).single()
            assertEquals("Voice Memo", row.title)
            assertEquals("Recorder", row.artist)
            assertEquals("audio/amr", row.mimeType)
            assertEquals(2_140L, row.durationMs)
            assertFalse(repository.tracks().any { it.displayName == "Outside.amr" })
            // Decode only synthetic audio into an isolated file. No native sound output.
            val decoded = root.resolve("decoded.pcm")
            val decode = ProcessBuilder(ffmpeg, "-hide_banner", "-v", "error", "-nostdin", "-xerror", "-f", "amr",
                "-i", source.toString(), "-c:a", "pcm_s16le", "-f", "s16le", decoded.toString())
                .redirectError(ProcessBuilder.Redirect.INHERIT).start()
            assertTrue(decode.waitFor(10, TimeUnit.SECONDS))
            assertEquals(0, decode.exitValue())
            assertEquals(row.durationMs * 16, Files.size(decoded))
        } finally { prefs.clear() }
    }

    @Test fun rejectsTruncationReservedFrameAndMultichannelStorage() = fixture { root ->
        val file = root.resolve("invalid.amr")
        val plain = "#!AMR\n".toByteArray()
        // A missing final payload byte, an undefined frame type and unsupported multichannel header.
        for (bytes in listOf(plain + byteArrayOf(60) + ByteArray(30),
            plain + byteArrayOf(76) + ByteArray(8), "#!AMR_MC1.0\n".toByteArray() + ByteArray(16))) {
            Files.write(file, bytes)
            assertNull(readLocalAmrDuration(file, Files.size(file)))
        }
    }

    @Test fun distinguishesWideBandStorageAndCountsCompleteSpeechLostTicks() = fixture { root ->
        val file = root.resolve("wideband.amr")
        // Synthetic structural-only test: AMR-WB FT=0 with 132 bits, then one whole lost tick.
        val bytes = "#!AMR-WB\n".toByteArray() + byteArrayOf(4) + ByteArray(17) + byteArrayOf(112)
        Files.write(file, bytes)
        assertEquals(LocalAudioMetadata(durationMs = 40, mimeType = "audio/amr-wb"), readLocalAmrDuration(file, bytes.size.toLong()))
        assertNull(readLocalAmrDuration(file, bytes.size.toLong() - 2))
    }

    private fun harmlessFixture(ffmpeg: String, file: Path) {
        val generate = ProcessBuilder(ffmpeg, "-hide_banner", "-v", "error", "-f", "lavfi", "-i",
            "sine=frequency=480:duration=2.125", "-ar", "8000", "-ac", "1", "-c:a", "libopencore_amrnb", "-b:a", "12.2k",
            "-f", "amr", file.toString()).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        assertTrue(generate.waitFor(10, TimeUnit.SECONDS))
        assertEquals(0, generate.exitValue())
    }

    private fun fixture(block: suspend (Path) -> Unit) = runBlocking<Unit> {
        val home = File(System.getProperty("user.home"))
        check(File(home, "isolated-l09-fixture.marker").isFile) { "Use the disposable Gradle test home" }
        val temp = Files.createTempDirectory(home.toPath(), "local-amr-")
        try { block(temp) } finally { temp.toFile().deleteRecursively() }
    }
}
