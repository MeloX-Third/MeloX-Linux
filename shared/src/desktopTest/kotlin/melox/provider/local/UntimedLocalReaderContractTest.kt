package melox.provider.local

import java.io.File
import java.nio.file.Files
import melox.lyrics.withPseudoTiming
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Only documents we author here; no decoder, provider, external media or service is used. */
class UntimedLocalReaderContractTest {
    private fun fixture(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("melox-plain-reader-test-").toFile()
        try { block(dir) } finally { dir.deleteRecursively() }
    }
    private fun song(dir: File) = File(dir, "Garden # 2.wav").apply { writeBytes(byteArrayOf(1)) }
    private fun plain(dir: File, value: String) = File(dir, "Garden # 2.txt").apply { writeText(value) }
    private fun read(audio: File) = LocalLyricsFiles.read(audio.toURI().toString())

    @Test fun originalPlainTextStaysReadableWithoutAnInventedTimeline() = fixture { dir ->
        val audio = song(dir)
        plain(dir, "[ti:Garden]\r\nMistral\r\n\r\n海辺\r\nCoda")
        val lyrics = assertNotNull(read(audio))
        assertEquals(listOf("Mistral", "海辺", "Coda"), lyrics.lines.map { it.text })
        assertTrue(lyrics.isUnsynchronized)
        assertNull(lyrics.highlightedIndex(8_000))
        assertTrue(lyrics.withPseudoTiming().lines.all { it.syllables.isEmpty() })
    }

    @Test fun duplicateFilenamesUseOnlyTheCorrespondingAlbumFolder() = fixture { dir ->
        val one = File(dir, "one").apply { mkdir() }; val two = File(dir, "two").apply { mkdir() }
        val a = song(one); val b = song(two)
        plain(one, "Amber draft")
        assertEquals(listOf("Amber draft"), read(a)?.lines?.map { it.text })
        assertNull(read(b))
        plain(two, "Blue second version"); plain(one, "Amber final version")
        assertEquals(listOf("Blue second version"), read(b)?.lines?.map { it.text })
        assertEquals(listOf("Amber final version"), read(a)?.lines?.map { it.text })
    }

    @Test fun authoredTimedLyricsTakePriorityAndKeepTheirActualPositions() = fixture { dir ->
        val audio = song(dir); val text = plain(dir, "No timestamps")
        val timed = File(dir, "Garden # 2.lrc").apply { writeText("[00:04.00]First\n[00:09.00]Last") }
        val lyrics = assertNotNull(read(audio))
        assertEquals(listOf(4_000L, 9_000L), lyrics.lines.map { it.timeMs })
        assertEquals(0, lyrics.highlightedIndex(4_500))
        assertTrue(timed.delete())
        assertEquals(listOf("No timestamps"), read(audio)?.lines?.map { it.text })
        assertEquals("No timestamps", text.readText())
    }
}
