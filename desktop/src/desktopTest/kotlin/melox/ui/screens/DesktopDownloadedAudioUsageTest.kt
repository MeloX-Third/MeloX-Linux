package melox.ui.screens

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createTempDirectory
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.test.*

class DesktopDownloadedAudioUsageTest {

    @Test fun trueByteLengthsOfTwoCompletedStoresAndNotExternalCopiesOrIndexLengths() = fixture { data, exports ->
        val native = Files.createDirectory(data.resolve("melox_downloads"))
        native.resolve("7.wav").writeBytes(ByteArray(1_137))
        native.resolve("7.lyrics.json").writeBytes(ByteArray(100_000))
        val provider = Files.createDirectory(data.resolve("melox_provider_downloads"))
        val entry = DesktopDownloadedAudioUsage.provider("jellyfin", "track-1", "")
        provider.resolve("${entry.stem}.flac").writeBytes(ByteArray(2_971))
        provider.resolve("in-progress.part").writeBytes(ByteArray(50_000))
        provider.resolve("index.json").writeText("""[{"source":"jellyfin","id":"track-1","fileName":"${entry.stem}.flac","byteCount":44000000}]""")
        exports.resolve("Music.flac").writeBytes(ByteArray(400_000))
        val legacy = listOf(DesktopDownloadedAudioUsage.native(7, "7.wav"))
        assertEquals(4_108L, DesktopDownloadedAudioUsage.measureCompleted(data, legacy).bytes)
        provider.resolve("${entry.stem}.flac").writeBytes(ByteArray(4_200))
        assertEquals(5_337L, DesktopDownloadedAudioUsage.measureCompleted(data, legacy).bytes)
        assertEquals(400_000, Files.size(exports.resolve("Music.flac")).toInt())
    }

    @Test fun duplicatesCountOnceAndMissingOrWrongManagedNameExplicitlyPartial() = fixture { data, exports ->
        val native = Files.createDirectory(data.resolve("melox_downloads"))
        native.resolve("7.wav").writeBytes(ByteArray(44))
        native.resolve("8.wav").writeBytes(ByteArray(222))
        val legacy = listOf(DesktopDownloadedAudioUsage.native(7, "7.wav"), DesktopDownloadedAudioUsage.native(7, "7.wav"),
            DesktopDownloadedAudioUsage.native(9, "9.wav"), DesktopDownloadedAudioUsage.native(12, "8.wav"),
            DesktopDownloadedAudioUsage.native(13, exports.resolve("not-music.wav").toString()))
        assertEquals(DesktopDownloadedAudioUsage.Measurement(44, 3),
            DesktopDownloadedAudioUsage.measureCompleted(data, legacy))
    }

    @Test fun skipsSymlinkedDownloadFolderAndVerifiedPrivateRecordStillCounts() = fixture { data, exports ->
        val native = Files.createDirectory(data.resolve("melox_downloads"))
        native.resolve("1.wav").writeBytes(ByteArray(18))
        exports.resolve("index.json").writeText("[]")
        checkedSymlink(data.resolve("melox_provider_downloads"), exports)
        assertEquals(DesktopDownloadedAudioUsage.Measurement(18, 0, true),
            DesktopDownloadedAudioUsage.measureCompleted(data,listOf(DesktopDownloadedAudioUsage.native(1,"1.wav"))))
        assertEquals("[]", Files.readString(exports.resolve("index.json")))
    }

    @Test fun skipsSymlinkedFileAndUntrustedProviderIndex() = fixture { data, exports ->
        val native = Files.createDirectory(data.resolve("melox_downloads"))
        val sentinel = exports.resolve("outside.wav").apply { writeBytes(ByteArray(12) { 17 }) }
        checkedSymlink(native.resolve("1.wav"), sentinel)
        val provider = Files.createDirectory(data.resolve("melox_provider_downloads"))
        val outsideIndex = exports.resolve("index.json").apply { writeText("""[{"source":"test","id":"one","fileName":"fake.wav"}]""") }
        checkedSymlink(provider.resolve("index.json"), outsideIndex)
        assertEquals(DesktopDownloadedAudioUsage.Measurement(0, 1, true),
            DesktopDownloadedAudioUsage.measureCompleted(data,listOf(DesktopDownloadedAudioUsage.native(1,"1.wav"))))
        assertContentEquals(ByteArray(12) { 17 }, Files.readAllBytes(sentinel))
    }

    @Test fun malformedCommittedIndexReportsPartialRatherThanFabricatingProviderTotal() = fixture { data, _ ->
        val native = Files.createDirectory(data.resolve("melox_downloads"))
        native.resolve("7.wav").writeBytes(ByteArray(21))
        val provider = Files.createDirectory(data.resolve("melox_provider_downloads"))
        provider.resolve("index.json").writeText("not a JSON inventory")
        assertEquals(DesktopDownloadedAudioUsage.Measurement(21, 0, true),
            DesktopDownloadedAudioUsage.measureCompleted(data,listOf(DesktopDownloadedAudioUsage.native(7,"7.wav"))))
    }

    private fun checkedSymlink(link: Path, target: Path) {
        try {
            Files.createSymbolicLink(link, target)
        } catch (failure: UnsupportedOperationException) {
            org.junit.Assume.assumeNoException(failure)
        } catch (failure: java.nio.file.FileSystemException) {
            // Real Windows can require Developer Mode/privilege to create a link; keep non-link tests active.
            if (System.getProperty("os.name").contains("Windows", ignoreCase = true)) org.junit.Assume.assumeNoException(failure)
            else throw failure
        }
    }

    private fun fixture(block: (Path, Path) -> Unit) {
        val temporary = createTempDirectory("melox-storage-logical-bytes-")
        try {
            block(Files.createDirectory(temporary.resolve("private")), Files.createDirectory(temporary.resolve("exported")))
        } finally {
            // Test-only, delete symlink leaves without walking into their targets.
            Files.walk(temporary).use { walk -> walk.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }
}
