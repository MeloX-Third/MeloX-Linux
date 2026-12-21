package melox.ui.screens

import java.awt.image.BufferedImage
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import javax.imageio.ImageIO
import kotlin.test.*

class LyricSharePngFileTest {
    @Test fun writesNewPngWithoutReplacingAnExistingFile() {
        val folder = Files.createTempDirectory("melox-share-png-check").toFile()
        val image = BufferedImage(13, 27, BufferedImage.TYPE_INT_ARGB)
        try {
            val original = folder.resolve("keep.png").apply { writeText("synthetic existing file") }
            val failure = assertFailsWith<IOException> { writeNewLyricSharePng(image, original) }
            assertContains(failure.message.orEmpty(), "已有同名文件")
            assertEquals("synthetic existing file", original.readText())
            val output = folder.resolve("fresh.png")
            writeNewLyricSharePng(image, output)
            assertEquals(13, ImageIO.read(output).width)
            assertEquals(27, ImageIO.read(output).height)
            assertEquals(setOf("keep.png", "fresh.png"), folder.list().orEmpty().toSet())
        } finally { image.flush(); folder.deleteRecursively() }
    }

    @Test fun concurrentWritersCannotBothClaimOneName() {
        val folder = Files.createTempDirectory("melox-share-png-race").toFile()
        val pool = Executors.newFixedThreadPool(2)
        try {
            val destination = folder.resolve("one.png")
            val ready = CountDownLatch(1)
            val results = listOf(21, 37).map { width ->
                pool.submit<Int> {
                    val image = BufferedImage(width, 14, BufferedImage.TYPE_INT_ARGB)
                    ready.await()
                    try {
                        writeNewLyricSharePng(image, destination)
                        width
                    } catch (already: IOException) {
                        assertContains(already.message.orEmpty(), "已有同名文件")
                        0
                    } finally { image.flush() }
                }
            }
            ready.countDown()
            val produced = results.map { it.get() }.filter { it > 0 }
            assertEquals(1, produced.size)
            assertEquals(produced.single(), ImageIO.read(destination).width)
            assertEquals(listOf("one.png"), folder.list().orEmpty().toList())
        } finally { pool.shutdownNow(); folder.deleteRecursively() }
    }
}
