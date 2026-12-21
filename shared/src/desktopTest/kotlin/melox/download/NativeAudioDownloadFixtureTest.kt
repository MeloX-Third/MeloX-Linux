package melox.download

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import melox.audio.MusicQuality
import melox.audio.NeteasePlaybackSource
import melox.model.SearchSong
import melox.platform.getPreferences
import okhttp3.OkHttpClient
import okhttp3.Request

/** Synthetic local HTTP only. No real media, provider account, app home, or proprietary protocol. */
@OptIn(ExperimentalCoroutinesApi::class)
class NativeAudioDownloadFixtureTest {
    @Test fun pauseAndImmediateResumeWaitForOwnerAndRestartWithoutRange() = useFixture { fixture ->
        val id = 951001L
        fixture.holdFirst += id
        val store = fixture.store
        store.start(fixture.song(id), MusicQuality.High)
        until { (store.activeDownloads[id]?.receivedByteCount ?: 0L) >= 64 * 1024 }
        store.pause(id)
        assertTrue(store.isPaused(id))
        assertEquals(MusicQuality.High, store.pausedDownloads[id]?.quality)
        assertNull(store.recordFor(id))
        store.resume(id)
        until { store.recordFor(id) != null && !store.isDownloading(id) && !fixture.hasParts() }
        assertFalse(store.isPaused(id))
        assertNull(store.errorMessage)
        assertEquals(2, fixture.attempts(id))
        assertContentEquals(fixture.audio, File(requireNotNull(store.localPlaybackString(id))).readBytes())
        until { fixture.hasPersisted(id) }
        val newInstance = fixture.newStore()
        until { newInstance.recordFor(id) != null }
        assertTrue(newInstance.activeDownloads.isEmpty())
        assertTrue(newInstance.pausedDownloads.isEmpty())
    }

    @Test fun cancelBeatsDeferredResumeAndDoesNotPublishAnything() = useFixture { fixture ->
        val id = 951002L
        fixture.holdFirst += id
        val store = fixture.store
        store.start(fixture.song(id), MusicQuality.High)
        until { (store.activeDownloads[id]?.receivedByteCount ?: 0) >= 64 * 1024 }
        store.pause(id)
        store.resume(id)
        store.cancel(id)
        until { !store.isPaused(id) && !store.isDownloading(id) && !fixture.hasParts() }
        delay(150)
        assertEquals(1, fixture.attempts(id))
        assertFalse(File(fixture.directory, "$id.wav").exists())
        assertNull(store.recordFor(id))
        assertNull(store.errorMessage)
    }

    @Test fun truncatedResponseCannotCommitAndStandardUserRetryCanComplete() = useFixture { fixture ->
        val id = 951003L
        fixture.shortFirst += id
        val store = fixture.store
        store.start(fixture.song(id), MusicQuality.Standard)
        until { store.errorMessage != null && !store.isDownloading(id) && !fixture.hasParts() }
        assertNull(store.recordFor(id))
        assertFalse(File(fixture.directory, "$id.wav").exists())
        store.start(fixture.song(id), MusicQuality.Standard)
        until { store.recordFor(id) != null && !fixture.hasParts() && fixture.hasPersisted(id) }
        assertNull(store.errorMessage)
        assertEquals(2, fixture.attempts(id))
        assertContentEquals(fixture.audio, File(requireNotNull(store.localPlaybackString(id))).readBytes())
    }

    @Test fun existingUnindexedFileIsNeverOverwrittenOrDeleted() = useFixture { fixture ->
        val id = 951004L
        val sentinel = File(fixture.directory, "$id.wav").apply { writeText("old private bytes") }
        fixture.store.start(fixture.song(id), MusicQuality.Standard)
        until { fixture.store.errorMessage != null && !fixture.store.isDownloading(id) && !fixture.hasParts() }
        assertEquals("old private bytes", sentinel.readText())
        assertNull(fixture.store.recordFor(id))
    }

    @Test fun coherentPartialHttpResponseStillCannotCommit() = useFixture { fixture ->
        val id = 951005L
        fixture.partialResponse += id
        fixture.store.start(fixture.song(id), MusicQuality.Standard)
        until { fixture.store.errorMessage != null && !fixture.store.isDownloading(id) && !fixture.hasParts() }
        assertNull(fixture.store.recordFor(id))
        assertFalse(File(fixture.directory, "$id.wav").exists())
    }

    @Test fun unannouncedBodyLengthStillHasAnHonestBound() = useFixture { fixture ->
        val target = File(fixture.directory, "isolated-bound-probe")
        val call = fixture.client.newCall(Request.Builder().url("${fixture.url}/chunked").build())
        withContext(Dispatchers.IO) {
            assertFailsWith<IOException> { NativeAudioDownload.transfer(call, target, limitBytes = 96) }
        }
        assertTrue(target.length() <= 96)
    }

    private fun useFixture(action: suspend (Fixture) -> Unit) {
        val home = File(System.getProperty("user.home")).canonicalFile
        val gradleTestHome = File("build/parity/test-home").canonicalFile
        org.junit.Assume.assumeTrue("Use a disposable test HOME",
            home == gradleTestHome || File(home, "isolated-d05-fixture.marker").isFile)
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        try {
            runBlocking(Dispatchers.Main) {
                val prefs = getPreferences("melox_downloads")
                val before = prefs.getString("download_lyrics", null)
                prefs.putBoolean("download_lyrics", false)
                try { Fixture(home).use { action(it) } }
                finally {
                    if (before == null) prefs.remove("download_lyrics") else prefs.putString("download_lyrics", before)
                }
            }
        } finally {
            Dispatchers.resetMain()
            main.close()
        }
    }

    private class Fixture(home: File) : AutoCloseable {
        val directory = java.nio.file.Files.createTempDirectory(home.toPath(), "d05-queue-").toFile()
        private val index = File(directory, "index.json").apply { writeText("[]") }
        val audio = wav(220_000)
        val holdFirst = ConcurrentHashMap.newKeySet<Long>()
        val shortFirst = ConcurrentHashMap.newKeySet<Long>()
        val partialResponse = ConcurrentHashMap.newKeySet<Long>()
        private val counts = ConcurrentHashMap<Long, AtomicInteger>()
        private val executor = Executors.newCachedThreadPool()
        private val finishBlocked = CountDownLatch(1)
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val url = "http://127.0.0.1:${server.address.port}"
        val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).retryOnConnectionFailure(false)
            .readTimeout(15, TimeUnit.SECONDS).addInterceptor { chain ->
                check(chain.request().url.host == "127.0.0.1")
                check(chain.request().header("Range") == null)
                check(chain.request().header("Cookie") == null && chain.request().header("Authorization") == null)
                chain.proceed(chain.request())
            }.build()
        val store: MeloXDownloadStore
        init {
            server.executor = executor
            server.createContext("/") { exchange ->
                try {
                    when (val path = exchange.requestURI.path) {
                        "/art" -> exchange.sendResponseHeaders(404, -1)
                        "/chunked" -> {
                            exchange.sendResponseHeaders(200, 0)
                            exchange.responseBody.write(ByteArray(1_024))
                        }
                        else -> {
                            val id = path.substringAfterLast('/').toLong()
                            val attempt = counts.computeIfAbsent(id) { AtomicInteger() }.incrementAndGet()
                            if (id in partialResponse) {
                                exchange.responseHeaders.add("Content-Range", "bytes 0-799/${audio.size}")
                                exchange.sendResponseHeaders(206, 800L)
                                exchange.responseBody.write(audio, 0, 800)
                                return@createContext
                            }
                            exchange.sendResponseHeaders(200, audio.size.toLong())
                            if (attempt == 1 && id in holdFirst) {
                                exchange.responseBody.write(audio, 0, 96 * 1024)
                                exchange.responseBody.flush()
                                finishBlocked.await(12, TimeUnit.SECONDS)
                            } else if (attempt == 1 && id in shortFirst) {
                                exchange.responseBody.write(audio, 0, 800)
                            } else exchange.responseBody.write(audio)
                        }
                    }
                } catch (_: IOException) {
                    // Paused or deliberately incomplete HTTP can close the local socket.
                } finally { exchange.close() }
            }
            server.start()
            store = newStore()
        }
        fun newStore() = MeloXDownloadStore(directory = directory, http = client, sourceLookup = { id, quality ->
            NeteasePlaybackSource("$url/audio/$id", null, "wav", quality)
        })
        fun song(id: Long) = SearchSong(id, "Synthetic track $id", "Test", "Fixture", "$url/art")
        fun attempts(id: Long) = counts[id]?.get() ?: 0
        fun hasParts() = directory.listFiles().orEmpty().any { it.name.endsWith(".part") }
        fun hasPersisted(id: Long) = runCatching { index.readText().contains(id.toString()) }.getOrDefault(false)
        override fun close() {
            finishBlocked.countDown()
            server.stop(0)
            executor.shutdownNow()
            client.dispatcher.executorService.shutdownNow()
            client.connectionPool.evictAll()
        }
    }

    private suspend fun until(condition: () -> Boolean) = withTimeout(8_000L) {
        while (!condition()) delay(15)
    }

    companion object {
        fun wav(pcmLength: Int): ByteArray {
            val head = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            head.put("RIFF".toByteArray()).putInt(36 + pcmLength).put("WAVEfmt ".toByteArray())
            head.putInt(16).putShort(1).putShort(1).putInt(8000).putInt(16000).putShort(2).putShort(16)
            head.put("data".toByteArray()).putInt(pcmLength)
            return head.array() + ByteArray(pcmLength) { (it % 61).toByte() }
        }
    }
}
