package melox.provider.local

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlin.io.path.createTempDirectory
import kotlin.test.*
import melox.lyrics.LyricAgentAlignment
import melox.lyrics.LyricQuality
import melox.lyrics.LyricSource
import melox.lyrics.LyricTimingKind

class LocalLyricifySidecarTest {
    @Test fun selectsTimedWordsAndPreservesOffsetsRolesAndBacking() = withMedia { directory, audio ->
        File(directory, "music + #.lrc").writeText("[00:01.00]Old line")
        File(directory, "MUSIC + #.LYS").writeText(
            """[offset:+100]
[1]Amber(1100,300) clock(1400,360)
[7]Echo(1150,100)
[2]Azure(3000,360)
[5]纯音乐(5000,20)""",
        )
        val document = assertNotNull(LocalLyricsFiles.read(audio.toURI().toString()))
        assertEquals(LyricSource.Local, document.source)
        assertEquals(LyricQuality.WordSynchronized, document.quality)
        assertFalse(document.pseudoTimingAllowed)
        assertEquals(listOf("Amber clock", "Azure"), document.lines.map { it.text })
        assertEquals(listOf(1_000L, 1_300L), document.lines.first().syllables.map { it.startTimeMs })
        assertEquals(1_660L, document.lines.first().syllables.last().endTimeMs)
        assertEquals("Echo", document.lines.first().accompaniment.single().text)
        assertEquals(1_050L, document.lines.first().accompaniment.single().timeMs)
        assertEquals(LyricAgentAlignment.Flipped, document.lines.last().agent?.alignment)
    }

    @Test fun acceptsLegacyChineseLyricifyLinesWithoutSyntheticWords() = withMedia { directory, audio ->
        File(directory, "music + #.lyl").writeBytes(
            "[type:LyricifyLines]\n[offset:-50]\n[1300,1800]纯手工合成行\n[3000,2800]无效".toByteArray(charset("GB18030")),
        )
        val document = assertNotNull(LocalLyricsFiles.read(audio.absolutePath))
        val line = document.lines.single()
        assertEquals("纯手工合成行", line.text)
        assertEquals(1_350L, line.timeMs)
        assertEquals(500L, line.durationMs)
        assertEquals(LyricTimingKind.LineSynchronized, line.timingKind)
        assertEquals(emptyList(), line.syllables)
        assertFalse(document.pseudoTimingAllowed)
    }

    @Test fun acceptsUtf16BomWithoutChangingLrcAndTtmlReaders() = withMedia { directory, audio ->
        val sidecar = File(directory, "music + #.lyl")
        sidecar.writeBytes("[700,1500]UTF-16 line".toByteArray(Charsets.UTF_16))
        assertEquals("UTF-16 line", LocalLyricsFiles.read(audio.absolutePath)?.lines?.single()?.text)
        assertTrue(sidecar.delete()) // Test-owned file only.
        File(directory, "music + #.lrc").writeBytes("[00:02.00]LRC fallback".toByteArray(Charsets.UTF_16))
        assertEquals("LRC fallback", LocalLyricsFiles.read(audio.absolutePath)?.lines?.single()?.text)
        File(directory, "music + #.ttml").writeText(
            """<tt xmlns="http://www.w3.org/ns/ttml"><body><div><p begin="00:00:03.000" end="00:00:04.000">TTML</p><p begin="00:00:04.000" end="00:00:05.000">Line</p></div></body></tt>""",
        )
        assertEquals(listOf("TTML", "Line"), LocalLyricsFiles.read(audio.absolutePath)?.lines?.map { it.text })
    }

    @Test fun invalidAndOversizedNeighborsFallbackRatherThanPoisoningTrack() = withMedia { directory, audio ->
        RandomAccessFile(File(directory, "music + #.lys"), "rw").use { file ->
            file.write("[0]Ignore(1100,100)".toByteArray())
            file.setLength(4L * 1024 * 1024 + 1)
        }
        File(directory, "music + #.lyl").writeText("[9223372036854775807,123]Overflow\n[5,0]Reversed\n[10,50]暂无歌词")
        File(directory, "music + #.lrc").writeText("[00:01.00]Still available")
        assertEquals("Still available", LocalLyricsFiles.read(audio.absolutePath)?.lines?.single()?.text)
    }

    @Test fun ignoresUnrelatedBasenameAndRemoteLocation() = withMedia { directory, audio ->
        File(directory, "another.lys").writeText("[0]Wrong song(900,220)")
        assertNull(LocalLyricsFiles.read(audio.absolutePath))
        assertNull(LocalLyricsFiles.read("https://127.0.0.1/music.ogg"))
        assertNull(LocalLyricsFiles.read("music + #.wav"))
    }

    @Test fun neitherFollowsExternalSidecarSymlinkNorMutatesMedia() = withMedia { directory, audio ->
        val neighbor = File(directory, "other-place").apply { mkdir() }
        val unrelated = File(neighbor, "music + #.lys").apply { writeText("[0]Outside(900,220)") }
        val before = audio.readBytes()
        Files.createSymbolicLink(File(directory, "music + #.lys").toPath(), unrelated.toPath())
        assertNull(LocalLyricsFiles.read(audio.absolutePath))
        assertContentEquals(before, audio.readBytes())
        assertEquals("[0]Outside(900,220)", unrelated.readText())
    }

    @Test fun seesAChangedSidecarWithoutPoisoningTheLocalIndex() = withMedia { directory, audio ->
        val sidecar = File(directory, "music + #.lys").apply { writeText("[0]First version(900,220)") }
        assertEquals("First version", LocalLyricsFiles.read(audio.absolutePath)?.lines?.single()?.text)
        sidecar.writeText("[0]Second version(1800,220)")
        assertEquals("Second version", LocalLyricsFiles.read(audio.absolutePath)?.lines?.single()?.text)
    }

    private fun withMedia(body: (File, File) -> Unit) {
        val directory = createTempDirectory("melox-owned-lyricify-").toFile()
        try {
            val audio = File(directory, "music + #.wav").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            body(directory, audio)
        } finally {
            directory.deleteRecursively() // Test-created sandbox only.
        }
    }
}
