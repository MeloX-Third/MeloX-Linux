package melox.provider.local

import kotlin.test.*
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import melox.music.model.*
import melox.music.provider.MusicProviderRegistry
import melox.lyrics.*
import melox.platform.getPreferences

class PlainSidecarBehaviorTest {
    @Test fun foundLocalPlainSidecarNeverFansOutAndReloadReadsChangedText()=runBlocking<Unit>{
        val prefs=getPreferences("plain_sidecar_"+java.util.UUID.randomUUID())
        val repo=LocalMusicRepository(prefs)
        val dir=Files.createTempDirectory("melox-sidecar").toFile()
        try {
            val audio=File(dir,"曲 + #.wav").apply{writeBytes(byteArrayOf(1,2,3))}
            val lrc=File(dir,"曲 + #.LRC").apply{writeText("[00:02.00]Local first line\n[00:05.15]Local second line")}
            val other=File(dir,"different.LRC").apply{writeText("[00:01.00]do not match")}
            repo.replaceTracks(listOf(LocalTrackRecord("fixture",audio.toURI().toString(),audio.name,"Local fixture","Example","",7000,"audio/wav",3L,1L)))
            val track=MusicTrack(MusicResourceId(MusicSource.Local,"fixture"),"Local fixture",emptyList())
            val provider=LocalProvider(repository=repo);val registry=MusicProviderRegistry(listOf(provider))
            val fallbackCalls=java.util.concurrent.atomic.AtomicInteger()
            fun unexpected():LyricsDocument { fallbackCalls.incrementAndGet(); error("unexpected provider lookup") }
            val loader=MeloXLyricsLoad(object:LyricDocumentSources(){
                override suspend fun provider(track:MusicTrack,registry:MusicProviderRegistry?,preference:MeloXLyricPreference):LyricsDocument=unexpected()
                override suspend fun amll(track:MusicTrack,registry:MusicProviderRegistry?,preference:MeloXLyricPreference):LyricsDocument=unexpected()
                override suspend fun matchedQq(track:MusicTrack,registry:MusicProviderRegistry?):LyricsDocument=unexpected()
                override suspend fun matchedNetease(track:MusicTrack,registry:MusicProviderRegistry?):LyricsDocument=unexpected()
            })
            val l=loader.load(track,registry)
            assertEquals(listOf(2000L,5150L),l.lines.map{it.timeMs})
            assertEquals(LyricSource.Local,l.source)
            lrc.writeText("[00:02.00]This is the edited line")
            assertEquals(listOf("This is the edited line"),loader.load(track,registry).lines.map{it.text})
            assertEquals(0,fallbackCalls.get())
            assertEquals("[00:01.00]do not match",other.readText())
        } finally {prefs.clear();dir.deleteRecursively()}
    }
    @Test fun candidatesRejectMissingAudioSymlinkBadXmlAndOversizeWhileChoosingTimedTtml(){
        val data=Files.createTempDirectory("melox-sidecar-guard").toFile()
        try {
            val root=File(data,"chosen").apply{mkdir()}
            val audio=File(root,"song.wav").apply{writeBytes(byteArrayOf(1,2,3))}
            val outside=File(data,"outside.lrc").apply{writeText("[00:01.00]Outside not authorized")}
            val symbolic=runCatching{Files.createSymbolicLink(File(root,"song.lrc").toPath(),outside.toPath())}.getOrNull()
            if(symbolic!=null) assertNull(LocalLyricsFiles.read(audio.toURI().toString()))
            val huge=File(root,"song.LRC");java.io.RandomAccessFile(huge,"rw").use{it.setLength(4L*1024*1024+1)}
            assertNull(LocalLyricsFiles.read(audio.toURI().toString()))
            val ttml=File(root,"song.ttml").apply{writeText("""<?xml version="1.0"?><!DOCTYPE tt [<!ENTITY sentinel SYSTEM "file:///not-readable">]><tt xmlns="http://www.w3.org/ns/ttml"><body><div><p begin="00:00:01.000">&sentinel;</p></div></body></tt>""")}
            assertNull(LocalLyricsFiles.read(audio.toURI().toString()))
            ttml.writeText("""<tt xmlns="http://www.w3.org/ns/ttml"><body><div><p begin="00:00:01.000" end="00:00:04.000"><span begin="00:00:01.000" end="00:00:02.000">First</span><span begin="00:00:02.000" end="00:00:03.000">Word</span></p></div></body></tt>""")
            val document=assertNotNull(LocalLyricsFiles.read(audio.toURI().toString()))
            assertTrue(document.lines.single().text.contains("First"))
            assertTrue(document.lines.single().syllables.isNotEmpty())
            assertTrue(ttml.delete())
            File(root,"song.lrc").apply{if(isFile || Files.isSymbolicLink(toPath())) delete()}.writeBytes(
                "[00:01.00]带 BOM 的歌词".toByteArray(Charsets.UTF_16)
            )
            assertEquals("带 BOM 的歌词", assertNotNull(LocalLyricsFiles.read(audio.toURI().toString())).lines.single().text)
            assertNull(LocalLyricsFiles.read(File(root,"missing.wav").toURI().toString()))
            assertEquals("[00:01.00]Outside not authorized",outside.readText())
        } finally {data.deleteRecursively()}
    }
}
