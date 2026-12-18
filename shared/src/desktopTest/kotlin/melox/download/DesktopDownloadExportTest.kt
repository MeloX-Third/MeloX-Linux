package melox.download

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import kotlin.test.*

class DesktopDownloadExportTest {
    private fun runCase(block:(File,File,File)->Unit) {
        val base=Files.createTempDirectory("melox-device-export").toFile()
        try {
            val root=File(base,"private").apply { mkdir() }
            val song=File(File(root,"melox_downloads").apply { mkdir() },"123.flac").apply { writeBytes(ByteArray(150000){(it%213).toByte()}) }
            block(root,song,File(base,"chosen").apply { mkdir() })
        } finally { base.deleteRecursively() }
    }

    @Test fun copiesRealBytesToChosenFolderLeavesCacheAndPreexistingFilesUntouched() = runCase { root, song, folder ->
        val existing=File(folder,"song.flac").apply { writeText("existing library version") }
        val result=DesktopDownloadExport.copy(listOf(DesktopExportItem("song",song),DesktopExportItem("song",song),DesktopExportItem("missing",null)), folder, root)
        assertEquals(2,result.copied); assertEquals(3,result.requested);assertContentEquals(song.readBytes(),File(folder,"song (2).flac").readBytes())
        assertContentEquals(song.readBytes(),File(folder,"song (3).flac").readBytes());assertEquals("existing library version",existing.readText())
    }
    @Test fun sanitizesSeparatorsWindowsDevicesAndLongUnicodeWithoutSplittingSurrogates() = runCase { root, song, folder ->
        val names=listOf("A/../B","CON","NUL.txt","🎧".repeat(200),"..","音 楽")
        assertEquals(names.size,DesktopDownloadExport.copy(names.map { DesktopExportItem(it,song) },folder,root).copied)
        assertEquals(setOf("A_.._B", "_CON","_NUL.txt","🎧".repeat(40),"MeloX","音 楽"),folder.listFiles()!!.map { it.nameWithoutExtension }.toSet())
    }
    @Test fun rejectsPrivateOrMissingDestinationAndDoesNotPublishFilesOutsideTheTwoStores() = runCase { root, song, folder ->
        val sourceInOtherFolder=File(root,"secret.flac").apply { writeText("not music-library data") }
        val index=File(song.parentFile,"index.json").apply { writeText("{}") }
        val items=listOf(DesktopExportItem("secret",sourceInOtherFolder),DesktopExportItem("index",index))
        assertFailsWith<java.io.IOException> { DesktopDownloadExport.copy(items,root,root) }
        assertFailsWith<java.io.IOException> { DesktopDownloadExport.copy(items,File(folder,"unmounted"),root) }
        assertEquals(0,DesktopDownloadExport.copy(items,folder,root).copied);assertTrue(folder.listFiles()!!.isEmpty())
    }
    @Test fun interruptionRemovesOnlyIncompleteTargetBeforeReturning() = runCase { root,song,folder ->
        val existing=File(folder,"song.flac").apply{writeText("keep")}
        var calls=0
        assertFailsWith<CancellationException> {
            DesktopDownloadExport.copy(listOf(DesktopExportItem("song",song)),folder,root) {
                if (++calls==5) throw CancellationException("fixture")
            }
        }
        assertEquals(listOf(existing),folder.listFiles()!!.toList());assertEquals("keep",existing.readText());assertTrue(song.isFile)
    }
    @Test fun simultaneousSameNameExportsUseCreateNewAndNeverClobber() = runCase { root,song,folder ->
        val pool=Executors.newFixedThreadPool(4)
        try {
            val futures=(1..6).map{pool.submit<Int>{ DesktopDownloadExport.copy(listOf(DesktopExportItem("same",song)),folder,root).copied }}
            assertEquals(6,futures.sumOf { it.get() });assertEquals(6,folder.listFiles()!!.size)
            folder.listFiles()!!.forEach{assertContentEquals(song.readBytes(),it.readBytes())}
        } finally { pool.shutdownNow() }
    }
    @Test fun respectsProviderStoreFilesAndNeverFollowsSymlinksOrOverwritesLinkTargets()=runCase { root,song,folder ->
        val prov=File(root,"melox_provider_downloads").apply{mkdir()};val other=File(prov,"a.wav").apply{writeText("fixture PCM")}
        val external=File(root,"external.flac").apply{writeText("unchanged")}
        val link=File(song.parentFile,"link.flac"); val destLink=File(folder,"name.wav")
        val symlinks=runCatching {
            Files.createSymbolicLink(link.toPath(),external.toPath())
            Files.createSymbolicLink(destLink.toPath(),external.toPath());true
        }.getOrDefault(false)
        assertEquals(1,DesktopDownloadExport.copy(listOf(DesktopExportItem("x",link),DesktopExportItem("name",other)),folder,root).copied)
        assertEquals("unchanged",external.readText())
        assertEquals("fixture PCM",File(folder,if(symlinks) "name (2).wav" else "name.wav").readText())
    }
}
