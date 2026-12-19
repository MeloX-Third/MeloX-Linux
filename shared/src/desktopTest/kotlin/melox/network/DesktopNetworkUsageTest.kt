package melox.network

import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Files
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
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
            .addInterceptor(DesktopTrafficInterceptor(ledger::begin)).build()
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
                .openCountedArtwork(ledger::begin).use { stream ->
                    assertEquals(Fixture.Size, stream.readBytes().size)
                }
            local.toURI().toURL().openConnection().openCountedArtwork(ledger::begin).use {
                assertEquals(Fixture.Size, it.readBytes().size)
            }
            assertEquals(Fixture.Size.toLong(), ledger.snapshot().total[DesktopTrafficCategory.Artwork])
        } finally {
            fixture.close()
            local.delete()
        }
    }

    @Test fun clearRevokesOldRecordersAndFailedClearDoesNot() {
        var saved: String? = null
        var refuseWrite = false
        val jobs = ArrayDeque<() -> Unit>()
        val ledger = DesktopTrafficLedger({ saved }, {
            if (refuseWrite) throw IOException("synthetic disk denial")
            saved = it
        }, schedule = { jobs += it })
        val old = ledger.begin(DesktopTrafficCategory.Download)
        old(3)
        refuseWrite = true
        assertTrue(runCatching { ledger.reset() }.isFailure)
        old(2)
        assertEquals(5L, ledger.snapshot().totalSum)

        refuseWrite = false
        ledger.reset()
        old(100)
        assertEquals(0L, ledger.snapshot().totalSum)
        jobs.removeFirst().invoke()
        assertNull(saved)

        ledger.begin(DesktopTrafficCategory.Download)(11)
        ledger.begin(DesktopTrafficCategory.Playback)(999)
        ledger.begin(DesktopTrafficCategory.Prefetch)(999)
        jobs.removeFirst().invoke()
        assertEquals(11L, DesktopTrafficLedger({ saved }, {}).snapshot().totalSum)
    }

    @Test fun aCallStartedBeforeClearAndAnAlreadyOpenBodyCannotCountLaterBytes() {
        var saved: String? = null
        val oldHeadersStarted = CountDownLatch(1)
        val allowOldHeaders = CountDownLatch(1)
        val workers = Executors.newCachedThreadPool()
        val caller = Executors.newSingleThreadExecutor()
        val local = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        local.executor = workers
        val payload = ByteArray(32_768) { 3 }
        local.createContext("/") { request ->
            request.use {
                if (request.requestURI.path == "/late") {
                    oldHeadersStarted.countDown()
                    check(allowOldHeaders.await(5, TimeUnit.SECONDS))
                }
                request.responseHeaders.add("Cache-Control", "no-store")
                request.sendResponseHeaders(200, payload.size.toLong())
                request.responseBody.write(payload)
            }
        }
        val ledger = DesktopTrafficLedger({ saved }, { saved = it })
        val client = OkHttpClient.Builder().addInterceptor(DesktopTrafficInterceptor(ledger::begin))
            .callTimeout(8, TimeUnit.SECONDS).build()
        local.start()
        val base = "http://127.0.0.1:${local.address.port}"
        fun request(path: String) = Request.Builder().url(base + path).trafficCategory(DesktopTrafficCategory.Download).build()
        try {
            val delayed = caller.submit<Int> { client.newCall(request("/late")).execute().use { it.body.bytes().size } }
            assertTrue(oldHeadersStarted.await(5, TimeUnit.SECONDS))
            client.newCall(request("/chunked")).execute().use { open ->
                assertEquals(3.toByte(), open.body.source().readByte())
                assertTrue(ledger.snapshot().totalSum in 1L until payload.size.toLong())
                ledger.reset()
                allowOldHeaders.countDown()
                assertEquals(payload.size, delayed.get(5, TimeUnit.SECONDS).toInt())
                assertEquals(payload.size - 1, open.body.source().readByteArray().size)
                assertEquals(0L, ledger.snapshot().totalSum)
            }
            // A new explicit retry begins in the new period. Only actually read data is counted.
            repeat(2) {
                client.newCall(request("/late")).execute().use {
                    assertEquals(payload.size, it.body.bytes().size)
                }
            }
            ledger.flush()
            assertEquals(2L * payload.size, DesktopTrafficLedger({ saved }, {}).snapshot().todaySum)
        } finally {
            allowOldHeaders.countDown()
            local.stop(0)
            client.connectionPool.evictAll()
            workers.shutdownNow()
            caller.shutdownNow()
        }
    }

    @Test fun artworkBindsBeforeGetInputStreamReturnsAndDoesNotCountOldBuffer() {
        val ledger = DesktopTrafficLedger({ null }, {})
        fun artwork(onOpen: () -> Unit): HttpURLConnection =
            object : HttpURLConnection(URI("http://127.0.0.1/fixture.png").toURL()) {
                override fun connect() = Unit
                override fun usingProxy() = false
                override fun disconnect() = Unit
                override fun getInputStream(): ByteArrayInputStream {
                    onOpen()
                    return ByteArrayInputStream(ByteArray(9) { 1 })
                }
            }.apply { useCaches = false }
        artwork { ledger.reset() }.openCountedArtwork(ledger::begin).use {
            assertEquals(9, it.readBytes().size)
        }
        assertEquals(0L, ledger.snapshot().totalSum)
        artwork {}.openCountedArtwork(ledger::begin).use {
            assertEquals(1, it.read())
            ledger.reset()
            assertEquals(8, it.readBytes().size)
        }
        assertEquals(0L, ledger.snapshot().totalSum)
        artwork {}.openCountedArtwork(ledger::begin).use {
            assertEquals(9, it.readBytes().size)
        }
        assertEquals(9L, ledger.snapshot().total[DesktopTrafficCategory.Artwork])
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
