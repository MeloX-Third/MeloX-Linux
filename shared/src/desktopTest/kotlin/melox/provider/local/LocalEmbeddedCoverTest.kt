package melox.provider.local

import kotlinx.coroutines.runBlocking
import melox.platform.getPreferences
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import javax.imageio.ImageIO
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue

class LocalEmbeddedCoverTest {
    @Test fun unsupportedOrUntaggedMediaDoesNotLaunchDecoder() {
        val root = Files.createTempDirectory("melox-cover-untagged")
        try {
            var decoderUsed = false
            val reader = LocalEmbeddedCover(root.resolve("cache")) { decoderUsed = true; emptyList() }
            assertNull(reader.read(root.resolve("plain.mp3").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }))
            assertNull(reader.read(root.resolve("file.wav").apply { writeBytes("ID3x".toByteArray()) }))
            assertTrue(!decoderUsed)
            assertTrue(!Files.exists(root.resolve("cache")))
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun importMergesOnlyTheSelectedDirectory() = runBlocking {
        val root = Files.createTempDirectory("melox-cover-scoped")
        val prefs = getPreferences("cover-test-${UUID.randomUUID()}")
        try {
            val selected = root.resolve("selected").createDirectories()
            val other = root.resolve("outside").createDirectories()
            val plain = selected.resolve("Local - Plain.mp3").apply { writeBytes("raw audio".toByteArray()) }
            val external = other.resolve("outside.flac").apply { writeBytes("fLaC".toByteArray()) }
            runCatching { Files.createSymbolicLink(selected.resolve("outside-link"), other) }
            runCatching { Files.createSymbolicLink(selected.resolve("outside-file.flac"), external) }
            val repository = LocalMusicRepository(prefs)
            repository.addScanRoot(LocalScanRoot(other.toString(), 0))
            val scanner = LocalMediaScanner(repository)
            val records = scanner.importSelectedDirectory(selected.toFile())
            assertEquals(listOf("Plain"), records.map { it.title })
            assertEquals(plain.toFile().toURI().toString(), records.single().contentUri)
            assertNull(records.single().artworkUri)
            assertEquals(listOf("Plain"), repository.tracks().map { it.title })
            assertEquals(2, repository.scanRoots().size)
            Files.delete(plain)
            assertTrue(scanner.importSelectedDirectory(selected.toFile()).isEmpty())
            assertTrue(repository.tracks().isEmpty())
        } finally { prefs.clear(); root.toFile().deleteRecursively() }
    }

    @Test fun actualAttachPictureExtractionAndProviderParityFromSyntheticMedia() = runBlocking {
        val fixtureValue = System.getProperty("melox.synthetic.covers")
        assumeTrue("pass the isolated fixture directory built by the evidence script", fixtureValue != null)
        val fixture = Path.of(fixtureValue).resolve("selected")
        val root = Files.createTempDirectory("melox-cover-native")
        val prefs = getPreferences("cover-test-${UUID.randomUUID()}")
        try {
            val repository = LocalMusicRepository(prefs)
            val records = LocalMediaScanner(repository).importSelectedDirectory(fixture.toFile())
            assertEquals(12, records.size)
            val tracks = LocalProvider(repository = repository).aggregationTracks(1, 200).items
            assertEquals(records.associate { it.title to it.artworkUri }, tracks.associate { it.title to it.artworkUrl })
            for (title in listOf("Cover MP3", "Cover FLAC")) {
                val file = Path.of(URI(assertNotNull(tracks.single { it.title == title }.artworkUrl)))
                val artwork = ImageIO.read(file.toFile())
                assertEquals(320, artwork.width); assertEquals(320, artwork.height)
                val rgb = artwork.getRGB(4, 4)
                assertTrue(rgb.shr(16).and(255) > 225 && rgb.shr(8).and(255) < 30)
                assertTrue(Files.size(file) < 2 * 1024 * 1024)
            }
            assertNull(tracks.single { it.title == "Size Limited" }.artworkUrl)
            assertNull(tracks.single { it.title == "Plain" }.artworkUrl)
            assertTrue(tracks.none { "outside" in it.title.lowercase() })
            assertEquals(null, LocalEmbeddedCover(root.resolve("no-decoder")) { emptyList() }.read(fixture.resolve("Fixture - Cover MP3.mp3")))
        } finally { prefs.clear(); root.toFile().deleteRecursively() }
    }
}
