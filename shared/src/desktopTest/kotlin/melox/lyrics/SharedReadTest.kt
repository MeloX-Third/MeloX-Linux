package melox.lyrics

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SharedReadTest {
    private val body = """{"quality":"word","lines":[{"t":100,"d":700,"text":"Example","s":[{"t":100,"e":320,"x":"Ex"},{"t":320,"e":660,"x":"ample"}]}]}"""
    private val query = SharedSongQuery("Synthetic & One", "Fixture Artist", 3000)
    private fun client(base: String, clock: () -> Long = System::nanoTime) = DesktopSharedLyrics(base.toHttpUrl(),
        OkHttpClient.Builder().followRedirects(false).callTimeout(2300, TimeUnit.MILLISECONDS).build(), clock)

    @Test fun realLoopbackGetHasNoPrivateFieldsAndCacheExpires() = runBlocking {
        val requests = CopyOnWriteArrayList<String>(); val privateHeaders = CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1",0), 0)
        server.createContext("/v1/lyrics") { ex ->
            requests += ex.requestMethod + " " + ex.requestURI.toASCIIString()
            listOf("Authorization","Cookie","x-melox-device").filter { ex.requestHeaders.containsKey(it) }.forEach(privateHeaders::add)
            val data = body.toByteArray(); ex.sendResponseHeaders(200,data.size.toLong()); ex.responseBody.use { it.write(data) }
        }; server.start()
        try {
            var time = 0L
            val c = client("http://127.0.0.1:${server.address.port}/v1/lyrics") { time }
            val first = c.lookup(query) as SharedReadResult.Hit
            assertEquals(LyricSource.Shared,first.document.source)
            assertEquals(2, first.document.lines.single().syllables.size); assertFalse(first.cached)
            assertTrue((c.lookup(query) as SharedReadResult.Hit).cached); assertEquals(1,requests.size)
            assertEquals("GET /v1/lyrics?title=Synthetic%20%26%20One&artist=Fixture%20Artist&duration=3000", requests.single())
            assertTrue(privateHeaders.isEmpty())
            time += TimeUnit.MINUTES.toNanos(11)
            assertFalse((c.lookup(query) as SharedReadResult.Hit).cached)
            c.clear(); assertFalse((c.lookup(query) as SharedReadResult.Hit).cached)
            assertEquals(3, requests.size)
        } finally { server.stop(0) }
    }

    @Test fun invalidMetadataMissingMalformedOversizeAndRedirectNeverBecomeHits() = runBlocking {
        val count = AtomicInteger(); val redirectHits = AtomicInteger()
        var mode = 404
        val s = HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        s.createContext("/other") { ex -> redirectHits.incrementAndGet(); ex.sendResponseHeaders(404,-1); ex.close() }
        s.createContext("/v1/lyrics") { ex ->
            count.incrementAndGet()
            if (mode == 302) ex.responseHeaders.set("Location","/other")
            val data = when(mode) { 200 -> "{"; 201 -> "x".repeat(524289); else -> "" }.toByteArray()
            ex.sendResponseHeaders(mode, if (data.isEmpty()) -1 else data.size.toLong())
            ex.responseBody.use { if (data.isNotEmpty()) it.write(data) }
        }; s.start()
        try {
            val c = client("http://127.0.0.1:${s.address.port}/v1/lyrics")
            assertSame(SharedReadResult.Miss,c.lookup(query.copy(durationMs=0))); assertEquals(0,count.get())
            assertSame(SharedReadResult.Miss,c.lookup(query))
            for(m in listOf(200,201,302,503)) { mode=m; assertSame(SharedReadResult.Unavailable,c.lookup(query)) }
            assertEquals(0,redirectHits.get())
        } finally { s.stop(0) }
    }

    @Test fun noLateCacheAfterOptOut() = runBlocking {
        val entered=CountDownLatch(1); val release=CountDownLatch(1); val count=AtomicInteger()
        val s=HttpServer.create(InetSocketAddress("127.0.0.1",0),0); s.createContext("/") { ex ->
            count.incrementAndGet(); entered.countDown(); release.await(3,TimeUnit.SECONDS)
            val b=body.toByteArray(); ex.sendResponseHeaders(200,b.size.toLong()); ex.responseBody.use { it.write(b) }
        };s.start()
        try {
            val c=client("http://127.0.0.1:${s.address.port}/"); val late=async(Dispatchers.IO) { c.lookup(query) }
            assertTrue(withContext(Dispatchers.IO){entered.await(2,TimeUnit.SECONDS)}); c.clear();release.countDown()
            assertSame(SharedReadResult.Unavailable,late.await());assertFalse((c.lookup(query) as SharedReadResult.Hit).cached)
            assertEquals(2,count.get())
        } finally {release.countDown();s.stop(0)}
    }

    @Test fun visibleUpgradePreservesTranslationsAndDoesNotOverrideManualOrAuthored() {
        val cand=DesktopSharedLyrics.decode(JSONObject(body),query.durationMs)!!
        val base=LyricsDocument(listOf(LyricLine(timeMs=100,text="Example",translation="译")),quality=LyricQuality.LineSynchronized)
        assertEquals("译",chooseSharedLyrics(base,cand,false)?.lines?.single()?.translation)
        assertNull(chooseSharedLyrics(base,cand,true)); assertNull(chooseSharedLyrics(base.copy(quality=LyricQuality.Authored),cand,false))
        assertNull(chooseSharedLyrics(cand,cand,false))
        assertEquals(LyricQuality.LineSynchronized,DesktopSharedLyrics.decode(JSONObject("""{"quality":"authored","lines":[{"t":1,"text":"no syllables"}]}"""),3000)!!.quality)
        assertNull(DesktopSharedLyrics.decode(JSONObject("""{"lines":[{"t":999999,"text":"out of range"}]}"""),3000))
    }
    @Test fun preferSharedSwitchIsLocalReversibleAndStillHonorsBindingCompatibility() {
        val candidate = DesktopSharedLyrics.decode(JSONObject(body),query.durationMs)!!
        val own = candidate.copy(source = LyricSource.Netease, lines = candidate.lines.map { it.copy(translation = "Synthetic") })
        assertNull(chooseSharedLyrics(own,candidate,false,false))
        assertEquals(LyricSource.Shared,chooseSharedLyrics(own,candidate,false,true)?.source)
        assertEquals("Synthetic",chooseSharedLyrics(own,candidate,false,true)?.lines?.single()?.translation)
        assertNull(chooseSharedLyrics(own,candidate,true,true))
        assertNull(chooseSharedLyrics(own,candidate.copy(lines = candidate.lines.map { it.copy(text="Different recording") }),false,true))
        assertNull(chooseSharedLyrics(own,candidate,false,false))
    }

}
