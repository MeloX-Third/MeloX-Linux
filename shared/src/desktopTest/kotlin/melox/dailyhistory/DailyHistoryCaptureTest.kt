package melox.dailyhistory

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Files
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import melox.model.SearchSong
import org.junit.Assert.*
import org.junit.Test

class DailyHistoryCaptureTest {
    private val song = SearchSong(11L, "Synthetic day", "Synthetic artist", "Synthetic album", null, durationMs = 183000L)
    private val before = LocalDate.of(2026, 11, 30)
    private val after = before.plusDays(1)
    private val fixtureCookie = "MUSIC_U=synthetic-not-a-credential"
    private val key = DailyHistoryStore.accountKey(fixtureCookie)

    @Test fun rolloverUsesLocalDateAtVisibleHandOffEvenWhenReadStartedYesterday() { runBlocking {
        val root = Files.createTempDirectory("daily-history-capture").toFile()
        val store = DailyHistoryStore(root)
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val reviews = AtomicInteger()
        http.createContext("/synthetic") { ex ->
            check(ex.requestMethod == "GET" && ex.requestHeaders["Cookie"] == null)
            reviews.incrementAndGet()
            val bytes = "SYNTHETIC_DAILY".toByteArray()
            ex.sendResponseHeaders(200, bytes.size.toLong()); ex.responseBody.use { it.write(bytes) }
        }
        http.start()
        try {
            assertTrue(store.archive(key, before.toString(), listOf(song.copy(name = "Previous archive"))))
            var localDate = before
            val shown = mutableListOf<SearchSong>()
            val result = openAndArchiveDailyRecommendations(store, { fixtureCookie }, { it == fixtureCookie },
                fetch = { cookie ->
                    assertEquals(fixtureCookie, cookie)
                    val payload = withContext(Dispatchers.IO) {
                        URI("http://127.0.0.1:${http.address.port}/synthetic").toURL().readText()
                    }
                    assertEquals("SYNTHETIC_DAILY", payload)
                    localDate = after // fake completed past local midnight
                    listOf(song)
                },
                display = { shown += it }, today = { localDate })
            assertEquals(DailyHistoryCapture.Saved, result)
            assertEquals(listOf(song), shown)
            assertEquals(listOf(after.toString(), before.toString()), store.listDates(key))
            assertEquals("Previous archive", store.read(key,before.toString())!!.songs.single().name)
            assertEquals(song, store.read(key,after.toString())!!.songs.single())
            assertEquals(1, reviews.get())
        } finally { http.stop(0); root.deleteRecursively() }
    } }

    @Test fun guestAndSwitchedAccountNeverPublishOrCreateArchives() { runBlocking {
        val root = Files.createTempDirectory("daily-history-boundaries").toFile()
        val store = DailyHistoryStore(root)
        try {
            var shown = false
            var fetched = false
            val guest = openAndArchiveDailyRecommendations(store, { "" }, String::isNotBlank,
                fetch = { fetched = true; listOf(song) }, display = { shown = true })
            assertEquals(DailyHistoryCapture.LoginRequired, guest)
            assertFalse(fetched); assertFalse(shown)
            var session = fixtureCookie
            val switched = openAndArchiveDailyRecommendations(store, { session }, String::isNotBlank,
                fetch = { session = "synthetic-other"; listOf(song) }, display = { shown = true })
            assertEquals(DailyHistoryCapture.AccountChanged, switched)
            assertFalse(shown)
            assertTrue(store.listDates(key).isEmpty())
            assertTrue(store.listDates(DailyHistoryStore.accountKey(session)).isEmpty())
        } finally { root.deleteRecursively() }
    } }

    @Test fun emptyFetchCannotEraseEarlierSameDateOrLeakOtherAccount() { runBlocking {
        val root = Files.createTempDirectory("daily-history-empty").toFile()
        val store = DailyHistoryStore(root)
        try {
            val date = after.toString()
            assertTrue(store.archive(key,date,listOf(song)))
            val result = openAndArchiveDailyRecommendations(store,{fixtureCookie},String::isNotBlank,
                fetch={emptyList()},display={ error("No empty preview") },today={after})
            assertEquals(DailyHistoryCapture.Empty,result)
            assertEquals(song,store.read(key,date)!!.songs.single())
            val different = DailyHistoryStore.accountKey("synthetic-other")
            assertNull(store.read(different,date))
            assertTrue(store.listDates(different).isEmpty())
        } finally { root.deleteRecursively() }
    } }

    @Test fun retentionIsThirtySeenDatesNotThirtyCalendarDaysAndReadDoesNotWrite() { runBlocking {
        val root = Files.createTempDirectory("daily-history-retention").toFile()
        val store = DailyHistoryStore(root)
        try {
            repeat(32) { gap -> assertTrue(store.archive(key,after.minusDays(gap*2L).toString(),listOf(song))) }
            val selected = after.minusDays(58L).toString()
            assertTrue(selected in store.listDates(key))
            assertFalse(after.minusDays(60L).toString() in store.listDates(key))
            val files = File(root,key).listFiles().orEmpty().associate { it.name to it.readBytes().toList() }
            assertEquals(30,files.size)
            assertNotNull(store.read(key,selected))
            assertNull(store.read(key,"malformed-date"))
            assertEquals(files,File(root,key).listFiles().orEmpty().associate { it.name to it.readBytes().toList() })
        } finally { root.deleteRecursively() }
    } }
}
