package melox.ui.desktop

import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import melox.model.SearchSong
import melox.music.model.*
import melox.network.NeteaseMusicOperationsClient
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class RecommendationFeedbackTest {
    private fun song(track: MusicTrack? = null) =
        SearchSong(42,"Synthetic signal","Fixture","",null,providerTrack=track)
    @Test fun singleUseAndSessionChangeAreGuardedBeforeTransport()=runBlocking<Unit> {
        var session:Long?=null
        var submissions=0
        val gate=RecommendationFeedbackGate({session}) { track, revision ->
            assertEquals("42",track.value); assertEquals(5L,revision)
            submissions++; RecommendationFeedbackOutcome.Sent
        }
        assertNull(gate.open(song()))
        session=5
        val foreign=MusicTrack(MusicResourceId(MusicSource.Local,"42"),"Same fixture",emptyList())
        assertFalse(gate.isAvailable(song(foreign)))
        assertNull(gate.open(song(foreign)))
        val cancelled = assertNotNull(gate.open(song()))
        assertEquals("Synthetic signal",cancelled.songTitle)
        assertEquals(0,submissions)
        val stale=assertNotNull(gate.open(song()))
        session=7
        assertEquals(RecommendationFeedbackOutcome.SessionChanged,stale.submit())
        assertEquals(0,submissions)
        session=5
        val valid=assertNotNull(gate.open(song()))
        assertEquals(RecommendationFeedbackOutcome.Sent,valid.submit())
        assertEquals(RecommendationFeedbackOutcome.Unconfirmed,valid.submit())
        assertEquals(1,submissions)
    }

    @Test fun realTransportAcceptsOnlyPositiveNeteaseAndExplicitReceipt()=runBlocking<Unit> {
        val calls=AtomicInteger()
        var http=200
        var payload="""{"code":200}"""
        var cookie=""
        val noNetwork=OkHttpClient.Builder().dns { error("No actual sockets are allowed in this fixture") }
            .addInterceptor { chain ->
                val request=chain.request()
                assertEquals("music.163.com",request.url.host)
                assertEquals("/weapi/v2/discovery/recommend/dislike",request.url.encodedPath)
                assertEquals("POST",request.method)
                assertTrue(assertNotNull(request.body).isOneShot())
                calls.incrementAndGet()
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(http).message("Synthetic")
                    .body(payload.toResponseBody()).header("Retry-After","0").build()
            }.build()
        val client=NeteaseMusicOperationsClient({cookie},noNetwork)
        val netease=MusicResourceId(MusicSource.Netease,"42")
        assertFailsWith<IOException> { client.sendRecommendationFeedback(netease) }
        assertFailsWith<IllegalArgumentException> { client.sendRecommendationFeedback(MusicResourceId(MusicSource.Local,"42")) }
        assertFailsWith<IllegalArgumentException> { client.sendRecommendationFeedback(netease.copy(value="0")) }
        assertEquals(0,calls.get())
        cookie="MUSIC_U=SYNTHETIC_ONLY; __csrf=fixture"
        payload="""{"code":403}"""
        assertFailsWith<IOException> { client.sendRecommendationFeedback(netease) }
        assertEquals(1,calls.get())
        payload=""
        assertFailsWith<IOException> { client.sendRecommendationFeedback(netease) }
        assertEquals(2,calls.get())
        payload="{}"
        assertFailsWith<IOException> { client.sendRecommendationFeedback(netease) }
        assertEquals(3,calls.get())
        payload="""{"code":200}"""; http=503
        assertFailsWith<IOException> { client.sendRecommendationFeedback(netease) }
        assertEquals(4,calls.get())
        http=200
        client.sendRecommendationFeedback(netease)
        assertEquals(5,calls.get())
    }
}
