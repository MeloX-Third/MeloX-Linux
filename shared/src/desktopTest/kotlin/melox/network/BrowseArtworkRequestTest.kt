package melox.network

import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class BrowseArtworkRequestTest {
    private val netease = "https://p1.music.126.net/a.jpg"
    private val qq = "https://y.qq.com/music/photo_new/T002R500x500M000id.jpg?max_age=10"

    @Test fun allProviderRules() {
        assertEquals(netease + "?param=160y160", browseThumbnailUrl(netease + "?param=500y500", 100))
        assertEquals(qq.replace("500x500", "150x150"), browseThumbnailUrl(qq, 150))
        assertEquals("https://is1.mzstatic.com/images/320x320bb.jpg", browseThumbnailUrl("https://is1.mzstatic.com/images/800x800bb.jpg", 180))
        assertEquals("https://imge.kugou.com/stdmusic/150/id.jpg", browseThumbnailUrl("https://imge.kugou.com/stdmusic/480/id.jpg", 150))
        assertEquals("https://img3.kuwo.cn/star/albumcover/120/id.jpg", browseThumbnailUrl("https://img3.kuwo.cn/star/albumcover/500/id.jpg", 120))
        assertEquals("https://lh3.googleusercontent.com/id=w160-h90-l90", browseThumbnailUrl("https://lh3.googleusercontent.com/id=w640-h360-l90", 160))
        assertEquals("https://i0.hdslb.com/bfs/archive/a.jpg@160w.webp", browseThumbnailUrl("https://i0.hdslb.com/bfs/archive/a.jpg", 120))
    }

    @Test fun measuredPhysicalPixelsChooseVariantBeforeCacheBucketing() {
        for ((size, expected) in mapOf(1 to 160, 150 to 160, 160 to 160, 161 to 320, 320 to 320, 321 to 480)) {
            assertEquals(netease + "?param=" + expected + "y" + expected, browseThumbnailUrl(netease, size))
        }
        assertEquals(qq.replace("500x500", "300x300"), browseThumbnailUrl(qq, 151))
        assertNull(browseThumbnailUrl("https://imge.kugou.com/stdmusic/480/id.jpg", 151))
    }

    @Test fun skipsAlreadySmallUnknownProtectedAndNonNetworkSources() {
        for (url in listOf(netease + "?param=100y100", netease + "?param=500y100", netease + "?param=weird",
            netease + "?ToKeN=abc", netease + "?x-amz-signature=abc", "https://user:pw@p1.music.126.net/a.jpg",
            "https://p1.music.126.net.example.org/a.jpg", "https://library.invalid/Items/1/Images/Primary",
            "melox-plugin-image://cover", "file:///tmp/cover.jpg", "https://i0.hdslb.com/bfs/a.jpg@160w.webp")) {
            assertNull(url, browseThumbnailUrl(url, 120))
        }
    }

    @Test fun noVariantReadsOriginalOnlyOnce() {
        for (v in listOf(null, netease)) {
            val attempts = mutableListOf<String>()
            assertEquals(netease, readBrowseArtwork(netease, v) { attempts += it; it })
            assertEquals(listOf(netease), attempts)
        }
    }

    @Test fun neverRetriesCancellationSecurityOrVmFailures() {
        for (failure in listOf(CancellationException(), SecurityException(), OutOfMemoryError("test"))) {
            val attempts = mutableListOf<String>()
            val actual = runCatching { readBrowseArtwork(netease, "thumb") { attempts += it; throw failure } }.exceptionOrNull()
            assertSame(failure, actual)
            assertEquals(listOf("thumb"), attempts)
        }
    }

    @Test fun failedOriginalSurfacesOnce() {
        val attempts = mutableListOf<String>()
        val failed = IOException("original")
        val actual = runCatching { readBrowseArtwork(netease, "thumb") { s ->
            attempts += s
            if (s == "thumb") throw IllegalArgumentException("bad image") else throw failed
        } }.exceptionOrNull()
        assertSame(failed, actual)
        assertEquals(listOf("thumb", netease), attempts)
    }

    /** Real HTTP at loopback, not a live provider or a signed-in user's library. */
    @Test fun httpFetchOrderSuccessThenMissingVariantFallback() {
        val paths = java.util.Collections.synchronizedList(mutableListOf<String>())
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val path = exchange.requestURI.path
            paths += path
            val response = path.toByteArray()
            exchange.sendResponseHeaders(if (path == "/missing") 404 else 200, response.size.toLong())
            exchange.responseBody.use { it.write(response) }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:" + server.address.port
            fun read(url: String) = URI(url).toURL().openStream().bufferedReader().use { it.readText() }
            assertEquals("/thumb", readBrowseArtwork(base + "/source", base + "/thumb", ::read))
            assertEquals(listOf("/thumb"), paths.toList())
            paths.clear()
            assertEquals("/source", readBrowseArtwork(base + "/source", base + "/missing", ::read))
            assertEquals(listOf("/missing", "/source"), paths.toList())
        } finally { server.stop(0) }
    }
}
