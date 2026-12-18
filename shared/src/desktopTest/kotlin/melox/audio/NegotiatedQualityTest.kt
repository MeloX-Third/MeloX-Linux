package melox.audio

import java.io.IOException
import melox.music.model.AudioQualityTier
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NegotiatedQualityTest {
    @Test fun fallbackOrderAndLevelNames() {
        val d = MusicQuality.Dolby
        val m = MusicQuality.UltraClearMaster
        assertEquals(d, MusicQuality.fromApiLevel("dolby"))
        assertEquals(listOf(d,m,MusicQuality.ImmersiveSurround,MusicQuality.HighDefinitionSurround,
            MusicQuality.HiResolution,MusicQuality.Lossless,MusicQuality.High,MusicQuality.Standard), d.playbackCandidates(SongAudioAvailability.Unknown))
        assertEquals(listOf(m,d), m.playbackFallbacks.take(2))
        assertFalse(d.requiresImmersiveType)
        assertTrue(MusicQuality.ImmersiveSurround.requiresImmersiveType)
    }

    @Test fun availabilityMatchesIdAndDoesNotConfuseEmptyObjectsWithResources() {
        val json=JSONObject("""{"songs":[{"id":8,"dl":{"br":123}},{"id":7,"l":{"br":128000},"dl":{},"hr":{},"privilege":{"flag":4096}}],"privileges":[{"id":8,"flag":16384},{"id":7,"playMaxBrLevel":"hires"}]}""")
        val a=parseQualityAvailability(json,7)
        assertTrue(a.isKnown)
        assertEquals(true,a.supports("hires"))
        assertNull(a.supports("dolby"))
        assertEquals(false,a.supports("jymaster"))
        assertEquals(128000,a.standard?.bitrate)
        assertNull(parseQualityAvailability(json,404).supports("standard"))
        assertEquals(true,parseQualityAvailability(json,8).supports("dolby"))
    }

    @Test fun requiresPositiveServerConfirmationForDolby() {
        for (text in listOf("{}", """{"level":"unknown"}""")) {
            try { negotiatedQuality(JSONObject(text),MusicQuality.Dolby); fail("unknown Dolby must not be claimed") }
            catch (_: IOException) {}
        }
        assertEquals(MusicQuality.Lossless,negotiatedQuality(JSONObject("""{"level":"lossless"}"""),MusicQuality.Dolby))
        assertEquals(MusicQuality.Dolby,negotiatedQuality(JSONObject("""{"level":"dolby"}"""),MusicQuality.Dolby))
    }

    @Test fun selectedQualityDoesNotOverwriteDownloadedOrNegotiatedLabels() {
        val selected = MusicQuality.Dolby
        assertEquals(MusicQuality.High, resolveDisplayedQuality(MusicQuality.High,MusicQuality.Lossless,AudioQualityTier.Master,selected))
        assertEquals(MusicQuality.Lossless, resolveDisplayedQuality(null,MusicQuality.Lossless,AudioQualityTier.Master,selected))
        assertEquals(MusicQuality.UltraClearMaster, resolveDisplayedQuality(null,null,AudioQualityTier.Master,selected))
        assertEquals(selected, resolveDisplayedQuality(null,null,null,selected))
    }

    /** Real desktop playback client, intercepted at its injected HTTP transport; no Internet or account. */
    @Test fun playerEntryRejectsUnconfirmedDolbyAndShowsNegotiatedFallbackMetadata() {
        val id=771190031L
        val old=MusicQualityRuntime.selected
        val paths=mutableListOf<String>()
        var attempts=0
        val http=OkHttpClient.Builder().addInterceptor { chain ->
            val path=chain.request().url.encodedPath
            paths += path
            val json=when {
                path.endsWith("/song/detail") -> """{"songs":[{"id":$id,"l":{"br":128000},"jm":{"br":1000000}}]}"""
                path.endsWith("/player/url/v1") -> {
                    attempts++
                    if(attempts==1) """{"data":[{"id":$id,"url":"https://fixture.invalid/one"}]}"""
                    else """{"data":[{"id":$id,"level":"lossless","br":900000,"type":"flac","url":"https://fixture.invalid/two"}]}"""
                }
                else -> error("Unexpected request: $path")
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(json.toResponseBody("application/json".toMediaType())).build()
        }.build()
        try {
            MusicQualityRuntime.selected=MusicQuality.Dolby
            val resolved=NeteaseQualityClient(cookieProvider={ "" }, httpClient=http).playbackSourceBlocking(id,MusicQuality.Dolby)
            assertEquals(3,paths.size)
            assertEquals(2,attempts)
            assertEquals("https://fixture.invalid/two",resolved.url)
            assertEquals(MusicQuality.Lossless,MusicQualityRuntime.actualFor(id))
            assertEquals(900000,MusicQualityRuntime.bitrateFor(id))
            assertEquals("flac",MusicQualityRuntime.formatFor(id))
            MusicQualityRuntime.recordActual(id,MusicQuality.Standard,MusicQuality.Standard,100,"mp3")
            assertEquals(MusicQuality.Lossless,MusicQualityRuntime.actualFor(id))
            MusicQualityRuntime.selected=MusicQuality.High
            assertNull(MusicQualityRuntime.actualFor(id))
            assertNull(MusicQualityRuntime.bitrateFor(id))
        } finally {
            MusicQualityRuntime.clear(id)
            MusicQualityRuntime.selected=old
            http.connectionPool.evictAll()
        }
    }
}
