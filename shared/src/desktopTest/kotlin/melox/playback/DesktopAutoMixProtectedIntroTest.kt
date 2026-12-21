package melox.playback

import kotlinx.coroutines.runBlocking
import melox.lyrics.LyricLine
import melox.lyrics.LyricsDocument
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import melox.music.model.MusicTrack
import melox.music.model.ProviderTrackMetadata
import melox.platform.getPreferences
import melox.provider.local.LocalMusicRepository
import melox.provider.local.LocalTrackRecord
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.UUID
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.*

class DesktopAutoMixProtectedIntroTest {
    private val settings = MeloXAutoMixSettings(transitionBars = 4, tailCutBars = 0, tempoMatching = false)
    private val step = 44_100
    private fun pcm(quietMs: Int, earlySoundMs: Int? = null, antiphase: Boolean = false, quietAmplitude: Int = 0): ByteArray {
        val audio = ByteBuffer.allocate(step * 8 * 4).order(ByteOrder.LITTLE_ENDIAN)
        repeat(step * 8) { frame ->
            val time = frame * 1000 / step
            val early = earlySoundMs?.let { time in it..(it + 39) } == true
            val magnitude = if (early || time >= quietMs) 2200 else quietAmplitude
            val sample = (magnitude * sin(2*PI*1000*frame/step)).toInt().toShort()
            audio.putShort(sample).putShort(if (early && antiphase) (-sample).toShort() else sample)
        }
        return audio.array()
    }

    private fun analysis(bytes: ByteArray, offset: Long = 0): MeloXAutoMixTrackAnalysis =
        MeloXAutoMixAudioAnalyzer().analyzePcm(bytes, step, timelineOffsetMs = offset)
            // Hold tempo/late-beat inputs constant so the real PCM opening meter is the only variable.
            .copy(bpm = 120.0, confidence = .95, beatTimesMs = longArrayOf(6000))

    private fun outgoing(): MeloXAutoMixTrackAnalysis {
        val times = LongArray(121) { it * 500L }
        return MeloXAutoMixTrackAnalysis(120.0, .95, 0, 60_000, times, times, longArrayOf(0,60_000),
            (0L..60_000L step 100).map { MeloXAutoMixFrame(it,.6f,.3f,.5f,.2f,.1f,.1f) })
    }

    private fun planned(input: MeloXAutoMixTrackAnalysis, enabled: Boolean, lyric: Long? = null): Long =
        assertNotNull(MeloXAutoMixTransitionScorer.plan(settings.copy(skipQuietOpening = enabled), outgoing(), input, lyric)).incomingStartMs

    @Test fun lateBeatNeverMovesAudibleOpeningWithEitherSetting() {
        val awake = analysis(pcm(0))
        assertEquals(0L, awake.continuousZeroOpeningMs)
        assertEquals(0L, planned(awake, false))
        assertEquals(0L, planned(awake, true))
        val oldUnknown = awake.copy(firstAudibleMs = 4500)
        assertEquals(0L, planned(oldUnknown, true))
        val oldSimple = MeloXAutoMixPlanner.plan(settings, 60_000, MeloXAutoMixAnalysis(120.0,.95),
            MeloXAutoMixAnalysis(120.0,.95,firstAudibleMs=5000))
        assertEquals(0L, oldSimple.incomingStartMs)
    }

    @Test fun onlyContinuousQuietFromRealStereoBeginningCanSkipTwoSeconds() {
        val opening = analysis(pcm(5000))
        assertEquals(2000L, opening.continuousZeroOpeningMs)
        assertEquals(0L, planned(opening, false))
        assertEquals(2000L, planned(opening, true))
        val earlySound = analysis(pcm(5000, earlySoundMs=368, antiphase=true))
        assertEquals(360L, earlySound.continuousZeroOpeningMs, "opposite phase must not hide an opening sound")
        assertEquals(360L, planned(earlySound, true), "quiet later in the song cannot authorize a larger trim")
        assertEquals(0L, analysis(pcm(5000),offset=500).continuousZeroOpeningMs)
        val finite = analysis(pcm(980))
        assertEquals(980L, planned(finite,true))
        val weakContinuous = analysis(pcm(5000, quietAmplitude=20))
        assertEquals(0L, weakContinuous.continuousZeroOpeningMs)
        assertEquals(0L, planned(weakContinuous, true), "a faint periodic opening is not digital silence")
        println("Stereo PCM opening proof: no trim when off, 5000→2000ms cap; antiphase interrupted lead→360ms; 980ms zero lead stays 980ms; faint 20/32768 opening is retained.")
    }

    @Test fun defaultAndExplicitFalseDoNotAuthorizeOpeningTrim() {
        val prefs = getPreferences("intro-consent-test-${UUID.randomUUID()}")
        val key = "automix_skip_quiet_opening"
        val input = analysis(pcm(5000))
        try {
            assertFalse(prefs.contains(key))
            assertTrue(MeloXAutoMixSettings().skipQuietOpening, "historical model default is unchanged")
            fun plannedFromPreference() = planned(input, MeloXPlaybackModePreferences.skipQuietOpeningExplicitlyEnabled(prefs))
            assertEquals(0L, plannedFromPreference())
            assertFalse(prefs.contains(key), "checking the initial state must not turn it on")
            prefs.putBoolean(key, true)
            assertEquals(2000L, plannedFromPreference())
            prefs.putBoolean(key, false)
            assertEquals(0L, plannedFromPreference())
            prefs.putString(key, "unrecognized")
            assertEquals(0L, plannedFromPreference())
        } finally { prefs.clear() }
    }

    @Test fun actualIndexedPlainLyricLeavesGuardAndUnknownFormatsAreNotOpened() = runBlocking<Unit> {
        val prefs = getPreferences("automix-intro-unit-${UUID.randomUUID()}")
        val repo = LocalMusicRepository(prefs)
        val dir = Files.createTempDirectory("melox-local-intro").toRealPath()
        fun writeWave(file: java.nio.file.Path, bytes: ByteArray) {
            Files.write(file, ByteBuffer.allocate(44+bytes.size).order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".toByteArray()).putInt(bytes.size+36).put("WAVEfmt ".toByteArray()).putInt(16)
                .putShort(1).putShort(2).putInt(step).putInt(step*4).putShort(4).putShort(16)
                .put("data".toByteArray()).putInt(bytes.size).put(bytes).array())
        }
        val file = dir.resolve("owned.wav")
        val alternate = dir.resolve("other-rendition.wav")
        writeWave(file, pcm(5500))
        writeWave(alternate, pcm(0))
        val id = "authored-${UUID.randomUUID()}"
        val entry = LocalTrackRecord(id,file.toUri().toString(),"owned.wav","Fixture","","",8000,null,Files.size(file),0)
        val track = MusicTrack(MusicResourceId(MusicSource.Local,id),"Fixture",emptyList(),durationMs=8000,
            providerMetadata=ProviderTrackMetadata.Local(entry.contentUri,id))
        val lrc = dir.resolve("owned.lrc")
        try {
            repo.replaceTracks(listOf(entry))
            val decoded = MeloXAutoMixAudioAnalyzer().analyze(id,file.toString())
                .copy(bpm=120.0,confidence=.95,beatTimesMs=longArrayOf(6500))
            assertEquals(2000L, decoded.continuousZeroOpeningMs)
            val stamp = assertNotNull(decoded.openingFileStamp)
            assertEquals(0L, MeloXAutoMixIntro.firstProtectedLineMs(track,file.toString(),null,repo))
            assertNull(MeloXAutoMixIntro.firstProtectedLineMs(track,file.toString(),stamp,repo))
            Files.writeString(lrc,"[00:01.00]Author-created words stay visible\n[00:02.00]Second line")
            val first = MeloXAutoMixIntro.firstProtectedLineMs(track,file.toString(),stamp,repo)
            assertEquals(1000L, first)
            assertEquals(750L, planned(decoded,true,first))
            repo.updateLyrics(id,LyricsDocument(listOf(LyricLine(140,text="Earlier saved local line"))))
            val earlier = MeloXAutoMixIntro.firstProtectedLineMs(track,file.toString(),stamp,repo)
            assertEquals(140L, earlier)
            assertEquals(0L, planned(decoded,true,earlier))
            assertEquals(0L, MeloXAutoMixIntro.firstProtectedLineMs(track,alternate.toString(),stamp,repo))
            // The same ID and title do not authorize a different actual path/rendition.
            val sameIdentityOtherAudio = track.copy(providerMetadata=ProviderTrackMetadata.Local(alternate.toUri().toString(),id))
            repo.replaceTracks(listOf(entry.copy(contentUri=alternate.toUri().toString())))
            assertEquals(track.id, sameIdentityOtherAudio.id)
            assertEquals(track.title, sameIdentityOtherAudio.title)
            val otherLimit = MeloXAutoMixIntro.firstProtectedLineMs(sameIdentityOtherAudio,alternate.toString(),stamp,repo)
            assertEquals(0L, otherLimit)
            assertEquals(0L, planned(decoded,true,otherLimit), "a silent rendition must not seek past a different audible rendition")
            repo.replaceTracks(listOf(entry))
            Files.writeString(dir.resolve("owned.ttml"), "unsupported in this offline scope, must not be parsed")
            assertEquals(0L, MeloXAutoMixIntro.firstProtectedLineMs(track,file.toString(),stamp,repo))
            Files.delete(dir.resolve("owned.ttml"))
            // Also retire the once-valid proof after a replacement at the very same indexed path.
            Files.delete(file)
            writeWave(file, pcm(0))
            assertEquals(0L, MeloXAutoMixIntro.firstProtectedLineMs(track,file.toString(),stamp,repo))
            println("Bundled decoder / own WAV: valid LRC 1000ms→750ms; saved 140ms→0; alternate audible audio with same ID/title and same-path replacement both retain the opening.")

        } finally { prefs.clear(); dir.toFile().deleteRecursively() }
    }
}
