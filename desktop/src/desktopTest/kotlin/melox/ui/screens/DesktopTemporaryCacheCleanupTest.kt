package melox.ui.screens

import java.net.URI
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import kotlin.io.path.createTempDirectory
import kotlin.io.path.writeText
import kotlin.test.*

class DesktopTemporaryCacheCleanupTest {
    @Test fun removesOnlyOwnedTemporaryFilesAndLeavesOwnedRootAndOtherCategories() = fixture { home ->
        val (data, target) = appTemp(home)
        target.resolve("synthetic.tmp").writeText("remove")
        Files.createDirectory(target.resolve("nested")).resolve("also.temp").writeText("remove")
        val privateDownload = Files.createDirectory(data.resolve("melox_downloads")).resolve("audio.wav")
            .apply { writeText("owned downloaded file") }
        val exported = Files.createDirectory(home.resolve("Exports")).resolve("audio.wav")
            .apply { writeText("explicitly exported") }
        data.resolve("automix_analysis_index.json").writeText("local index")
        val secure = Files.newDirectoryStream(home.root).use { it is SecureDirectoryStream<*> }
        if (secure) {
            assertEquals(DesktopTemporaryCacheCleanup.Result(2), DesktopTemporaryCacheCleanup.clear(data))
            assertTrue(Files.isDirectory(target))
            assertTrue(Files.list(target).use { it.findAny().isEmpty })
        } else {
            assertEquals(DesktopTemporaryCacheCleanup.Result(0, true), DesktopTemporaryCacheCleanup.clear(data))
            assertEquals("remove", Files.readString(target.resolve("synthetic.tmp")))
        }
        assertEquals("owned downloaded file", Files.readString(privateDownload))
        assertEquals("explicitly exported", Files.readString(exported))
        assertEquals("local index", Files.readString(data.resolve("automix_analysis_index.json")))
    }

    @Test fun skipsExternalSymbolicDirectoryAndFileAndStillClearsOrdinarySibling() = fixture { home ->
        val (data, target) = appTemp(home)
        val external = Files.createDirectory(home.resolve("sentinel-outside-app"))
        val marker = external.resolve("sentinel.txt").apply { writeText("unaltered") }
        val alias = target.resolve("folder-alias")
        val leaf = target.resolve("file-alias")
        checkedSymlink(alias, external)
        checkedSymlink(leaf, marker)
        target.resolve("owned.tmp").writeText("remove")
        val secure = Files.newDirectoryStream(home.root).use { it is SecureDirectoryStream<*> }
        assertEquals(DesktopTemporaryCacheCleanup.Result(if (secure) 1 else 0, true), DesktopTemporaryCacheCleanup.clear(data))
        assertTrue(Files.isSymbolicLink(alias))
        assertTrue(Files.isSymbolicLink(leaf))
        assertEquals("unaltered", Files.readString(marker))
        assertEquals(!secure, Files.exists(target.resolve("owned.tmp"), NOFOLLOW_LINKS))
    }

    @Test fun willNotOpenAReplacementCacheRootLink() = fixture { home ->
        val data = Files.createDirectory(home.resolve(".melox"))
        val rootLike = Files.createDirectory(home.resolve("external"))
        val marker = Files.createDirectory(rootLike.resolve("automix_analysis")).resolve("untouched.tmp")
            .apply { writeText("do not delete") }
        val alias = data.resolve("cache")
        checkedSymlink(alias, rootLike)
        assertEquals(DesktopTemporaryCacheCleanup.Result(0, true), DesktopTemporaryCacheCleanup.clear(data))
        assertTrue(Files.isSymbolicLink(alias))
        assertEquals("do not delete", Files.readString(marker))
    }

    @Test fun unsupportedProviderLeavesAllEntriesAndReportsSkipped() = fixture { home ->
        val archive = home.resolve("private-cache-fixture.zip")
        FileSystems.newFileSystem(URI("jar:" + archive.toUri()), mapOf("create" to "true")).use { fs ->
            val dir = Files.createDirectories(fs.getPath("/.melox/cache/automix_analysis"))
            val existing = dir.resolve("retained.tmp").apply { writeText("keep") }
            Files.newDirectoryStream(fs.getPath("/")).use { assertFalse(it is SecureDirectoryStream<*>) }
            assertEquals(DesktopTemporaryCacheCleanup.Result(0, true),
                DesktopTemporaryCacheCleanup.clear(fs.getPath("/.melox")))
            assertEquals("keep", Files.readString(existing))
        }
    }

    @Test fun absentTemporaryRootOnSupportedFileSystemIsAnEmptyNoOp() = fixture { home ->
        val data = Files.createDirectories(home.resolve(".melox/cache")).parent
        val secure = Files.newDirectoryStream(home.root).use { it is SecureDirectoryStream<*> }
        assertEquals(DesktopTemporaryCacheCleanup.Result(skipped = !secure), DesktopTemporaryCacheCleanup.clear(data))
    }

    private fun appTemp(home: Path): Pair<Path, Path> {
        val target = Files.createDirectories(home.resolve(".melox/cache/automix_analysis"))
        return target.parent.parent to target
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

    private fun fixture(body: (Path) -> Unit) {
        val temp = createTempDirectory("melox-safe-temp-clear-")
        try {
            body(temp)
        } finally {
            Files.walk(temp).use { it.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }
}
