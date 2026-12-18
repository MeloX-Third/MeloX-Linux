package melox.network

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Files
import java.time.LocalDate
import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

class DesktopNetworkUsageTest {
    @Test fun localDayKeepsSevenBucketsAndLifetimePersistsAcrossYearChange() {
        var raw: String? = null
        var now = LocalDate.of(2025, 12, 30)
        fun meter() = DesktopTrafficLedger({ raw }, { raw = it }, { now })
        val usage = meter()
        usage.record(DesktopTrafficCategory.Artwork, 100)
        usage.record(DesktopTrafficCategory.Playback, 9999) // unsupported still not tracked
        now = now.plusDays(3)
        usage.record(DesktopTrafficCategory.Lyrics, 50)
        usage.flush()
        assertEquals(50L, meter().snapshot().todaySum)
        assertEquals(150L, meter().snapshot().totalSum)
        assertTrue(raw!!.contains("2025-12-30"))
        now = now.plusDays(5)
        usage.record(DesktopTrafficCategory.Download, 100)
        usage.flush()
        assertFalse(raw!!.contains("2025-12-30"))
        assertTrue(raw!!.contains("2026-01-02"))
        assertEquals(250L, meter().snapshot().totalSum)
    }

    @Test fun pendingBatchCannotResurrectCountersAfterReset() {
        var raw: String? = null
        val jobs = ArrayDeque<() -> Unit>()
        val usage = DesktopTrafficLedger({ raw }, { raw = it }, schedule = { jobs += it })
        usage.record(DesktopTrafficCategory.Download, 512)
        usage.record(DesktopTrafficCategory.Download, 1024)
        assertEquals(1, jobs.size)
        assertEquals(1_536L, usage.snapshot().totalSum)
        assertEquals(0L, usage.reset().totalSum)
        jobs.removeFirst().invoke()
        assertNull(raw)
        usage.record(DesktopTrafficCategory.Other, 12)
        usage.record(DesktopTrafficCategory.Other, 0)
        jobs.removeFirst().invoke()
        assertEquals(12L, DesktopTrafficLedger({ raw }, {}).snapshot().totalSum)
    }

    @Test fun saturatesLargeTotalsAndRecoversFromCorruptLocalData() {
        val usage = DesktopTrafficLedger({ "[bad local data" }, {})
        assertEquals(0L, usage.snapshot().todaySum)
        usage.record(DesktopTrafficCategory.Lyrics, Long.MAX_VALUE - 5L)
        usage.record(DesktopTrafficCategory.Lyrics, 100L)
        usage.record(DesktopTrafficCategory.Artwork, 1L)
        assertEquals(Long.MAX_VALUE, usage.snapshot().todaySum)
        assertEquals(Long.MAX_VALUE, usage.snapshot().totalSum)
        assertEquals(1L, usage.snapshot().total[DesktopTrafficCategory.Artwork])
    }

    @Test fun realLoopbackBodiesAreCountedWhileCacheHitsAnd304ReuseAreNot() {
        val fixture = Fixture()
        var raw: String? = null
        val ledger = DesktopTrafficLedger({ raw }, { raw = it })
        val cachePath = Files.createTempDirectory("melox-traffic-cache-test").toFile()
        val client = OkHttpClient.Builder().cache(Cache(cachePath, 1024L * 1024))
            .addInterceptor(DesktopTrafficInterceptor(ledger::record)).build()
        try {
            fun get(path: String, category: DesktopTrafficCategory? = null) {
                val req = Request.Builder().url(fixture.url + path).apply { category?.let(::trafficCategory) }.build()
                client.newCall(req).execute().use { assertEquals(Fixture.Size, it.body.bytes().size) }
            }
            get("/cover.png?tag=synthetic-private-value")
            get("/cover.png?tag=synthetic-private-value")
            get("/validate", DesktopTrafficCategory.Lyrics)
            get("/validate", DesktopTrafficCategory.Lyrics)
            get("/asset", DesktopTrafficCategory.Download)
            get("/search?only=.lrc")
            assertEquals(5, fixture.exchanges.get())
            val totals = ledger.snapshot().total
            for (it in listOf(DesktopTrafficCategory.Artwork, DesktopTrafficCategory.Lyrics, DesktopTrafficCategory.Download, DesktopTrafficCategory.Other)) {
                assertEquals(it.key, Fixture.Size.toLong(), totals[it])
            }
            assertFalse(fixture.leakedUsageHeader.get())
            ledger.flush()
            assertFalse(raw!!.contains("synthetic-private-value"))
            assertFalse(raw!!.contains("127.0.0.1"))
        } finally {
            fixture.close()
            client.connectionPool.evictAll()
            client.cache?.close()
            cachePath.deleteRecursively()
        }
    }

    @Test fun urlConnectionArtworkCountsNetworkButNotLocalFiles() {
        val fixture = Fixture()
        val local = kotlin.io.path.createTempFile().toFile().apply { writeBytes(ByteArray(Fixture.Size)) }
        val ledger = DesktopTrafficLedger({ null }, {})
        try {
            URI(fixture.url + "/picture").toURL().openConnection().apply { useCaches = false }
                .openCountedArtwork(ledger::record).use { stream ->
                    assertEquals(Fixture.Size, stream.readBytes().size)
                }
            local.toURI().toURL().openConnection().openCountedArtwork(ledger::record).use {
                assertEquals(Fixture.Size, it.readBytes().size)
            }
            assertEquals(Fixture.Size.toLong(), ledger.snapshot().total[DesktopTrafficCategory.Artwork])
        } finally {
            fixture.close()
            local.delete()
        }
    }

    private class Fixture {
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val url get() = "http://127.0.0.1:" + server.address.port
        val exchanges = java.util.concurrent.atomic.AtomicInteger()
        val leakedUsageHeader = java.util.concurrent.atomic.AtomicBoolean()
        init {
            server.createContext("/") { x ->
                exchanges.incrementAndGet()
                if (x.requestHeaders.containsKey("X-MeloX-Usage")) leakedUsageHeader.set(true)
                x.use {
                    if (x.requestURI.path == "/validate") {
                        x.responseHeaders.add("Cache-Control", "max-age=0")
                        x.responseHeaders.add("ETag", "\"same\"")
                        if (x.requestHeaders.getFirst("If-None-Match") == "\"same\"") {
                            x.sendResponseHeaders(304, -1)
                            return@createContext
                        }
                    } else {
                        x.responseHeaders.add("Cache-Control", "public, max-age=3600")
                    }
                    x.sendResponseHeaders(200, Size.toLong())
                    x.responseBody.write(ByteArray(Size) { 7 })
                }
            }
            server.start()
        }
        fun close() = server.stop(0)
        companion object { const val Size = 512 }
    }
}
