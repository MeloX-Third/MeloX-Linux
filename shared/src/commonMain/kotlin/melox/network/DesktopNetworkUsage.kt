package melox.network

import java.io.FilterInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.ResponseCache
import java.net.URLConnection
import java.time.LocalDate
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import melox.platform.getPreferences
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.json.JSONObject

enum class DesktopTrafficCategory(val key: String, val measured: Boolean = true) {
    Playback("playback", false), Prefetch("prefetch", false), Download("download"),
    Lyrics("lyrics"), Artwork("artwork"), Other("other"),
}

data class DesktopTrafficSnapshot(
    val today: Map<DesktopTrafficCategory, Long>,
    val total: Map<DesktopTrafficCategory, Long>,
) {
    val todaySum: Long get() = today.values.fold(0L, ::addBytes)
    val totalSum: Long get() = total.values.fold(0L, ::addBytes)
}

object DesktopNetworkUsage {
    private val ledger by lazy {
        val prefs = getPreferences("melox_desktop_network_usage")
        val worker = Executors.newSingleThreadScheduledExecutor { work ->
            Thread(work, "melox-network-usage-storage").apply { isDaemon = true }
        }
        DesktopTrafficLedger(
            read = { prefs.getString("counts", null) },
            write = { prefs.putValues(mapOf("counts" to it)) },
            schedule = { task -> worker.schedule(Runnable(task), 2, TimeUnit.SECONDS) },
        ).also { local ->
            // Only local aggregate bytes, never a network job. Bulk writes are batched during normal use.
            try { Runtime.getRuntime().addShutdownHook(Thread({ local.flush() }, "melox-network-usage-flush")) }
            catch (_: IllegalStateException) { /* Shutdown already started. */ }
            catch (_: SecurityException) { /* A restricted host may disallow hooks. */ }
        }
    }

    /** Capture the current accounting period before an owned request starts. */
    internal fun begin(category: DesktopTrafficCategory): (Long) -> Unit {
        if (!category.measured) return {}
        val owned = try { ledger.begin(category) } catch (_: Exception) { return {} }
        return { bytes ->
            try { owned(bytes) }
            catch (_: Exception) { /* Counting must not break a successful media read. */ }
        }
    }
    fun snapshot(): DesktopTrafficSnapshot = ledger.snapshot()
    fun reset(): DesktopTrafficSnapshot = ledger.reset()
}

/** Aggregate byte counters only. Writes, reset and snapshots share one lock. */
internal class DesktopTrafficLedger(
    read: () -> String?,
    private val write: (String?) -> Unit,
    private val day: () -> LocalDate = LocalDate::now,
    private val schedule: ((() -> Unit) -> Unit)? = null,
) {
    private val lifetime = mutableMapOf<DesktopTrafficCategory, Long>()
    private val daily = mutableMapOf<LocalDate, MutableMap<DesktopTrafficCategory, Long>>()
    private var dirty = false
    private var queued = false
    private var period = Any()

    init {
        val previous = try { read()?.let(::JSONObject) } catch (_: Exception) { null }
        if (previous != null) {
            lifetime += parseCounts(previous.optJSONObject("total"))
            val byDate = previous.optJSONObject("days")
            val current = day()
            byDate?.keys()?.asSequence()?.forEach { key ->
                val date = try { LocalDate.parse(key) } catch (_: java.time.DateTimeException) { null }
                if (date != null && !date.isBefore(current.minusDays(6)) && !date.isAfter(current)) {
                    daily[date] = parseCounts(byDate.optJSONObject(key)).toMutableMap()
                }
            }
        }
    }

    @Synchronized
    fun begin(category: DesktopTrafficCategory): (Long) -> Unit {
        if (!category.measured) return {}
        val openedIn = period
        return { bytes -> recordIfCurrent(openedIn, category, bytes) }
    }

    @Synchronized
    private fun recordIfCurrent(openedIn: Any, category: DesktopTrafficCategory, bytes: Long) {
        if (openedIn === period) record(category, bytes)
    }

    @Synchronized
    fun record(category: DesktopTrafficCategory, bytes: Long) {
        if (!category.measured || bytes <= 0L) return
        val current = day()
        daily.keys.removeIf { it.isBefore(current.minusDays(6)) || it.isAfter(current) }
        val perDay = daily.getOrPut(current) { mutableMapOf() }
        perDay[category] = addBytes(perDay[category] ?: 0L, bytes)
        lifetime[category] = addBytes(lifetime[category] ?: 0L, bytes)
        dirty = true
        if (!queued && schedule != null) {
            queued = true
            try { schedule.invoke(::flush) }
            catch (_: Exception) { queued = false }
        }
    }

    @Synchronized
    fun snapshot(): DesktopTrafficSnapshot =
        DesktopTrafficSnapshot(daily[day()]?.toMap().orEmpty(), lifetime.toMap())

    @Synchronized
    fun flush() {
        queued = false
        if (!dirty) return
        val days = JSONObject().also { out ->
            daily.forEach { (date, counts) -> out.put(date.toString(), encodeCounts(counts)) }
        }
        val state = JSONObject().put("days", days).put("total", encodeCounts(lifetime)).toString()
        try {
            write(state)
            dirty = false
        } catch (_: Exception) { /* Retain pending totals for the next batch or orderly exit. */ }
    }

    @Synchronized
    fun reset(): DesktopTrafficSnapshot {
        write(null)
        period = Any() // Ignore bytes from pre-clear requests even if headers or bodies arrive later.
        lifetime.clear()
        daily.clear()
        dirty = false
        // Keep any queued batch; if new bytes arrive they belong to the new accounting period.
        return snapshot()
    }

    private fun parseCounts(json: JSONObject?): Map<DesktopTrafficCategory, Long> =
        DesktopTrafficCategory.entries.filter(DesktopTrafficCategory::measured).mapNotNull { category ->
            json?.optLong(category.key)?.takeIf { it > 0 }?.let { category to it }
        }.toMap()

    private fun encodeCounts(values: Map<DesktopTrafficCategory, Long>) = JSONObject().also { json ->
        values.forEach { (category, bytes) -> json.put(category.key, bytes) }
    }
}

private fun addBytes(a: Long, b: Long): Long = if (b >= Long.MAX_VALUE - a) Long.MAX_VALUE else a + b

/** This metadata stays on the in-process OkHttp request; it is not a header. */
fun Request.Builder.trafficCategory(category: DesktopTrafficCategory): Request.Builder =
    tag(DesktopTrafficCategory::class.java, category)

internal class DesktopTrafficInterceptor(
    private val begin: (DesktopTrafficCategory) -> (Long) -> Unit = DesktopNetworkUsage::begin,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val category = request.tag(DesktopTrafficCategory::class.java) ?: categoryFromPath(request.url.encodedPath)
        val record = begin(category)
        val response = chain.proceed(request)
        val network = response.networkResponse ?: return response
        if (network.code == 304) return response // HTTP cache revalidation can still deliver a cached body.
        val delegate = response.body
        val body = object : ResponseBody() {
            override fun contentType() = delegate.contentType()
            override fun contentLength() = delegate.contentLength()
            private val counted = object : ForwardingSource(delegate.source()) {
                override fun read(sink: Buffer, byteCount: Long): Long =
                    super.read(sink, byteCount).also { if (it > 0) record(it) }
            }.buffer()
            override fun source() = counted
        }
        return response.newBuilder().body(body).build()
    }
}

/** Inspect only a transient path to select a category. Never retains or persists a URL, query, or host. */
internal fun categoryFromPath(encodedPath: String): DesktopTrafficCategory {
    val path = encodedPath.lowercase(Locale.ROOT)
    return when {
        path.split('/').any { it in setOf("lyric", "lyrics") } ||
            listOf(".lrc", ".krc", ".qrc", ".yrc", ".ttml").any(path::endsWith) -> DesktopTrafficCategory.Lyrics
        listOf(".jpg", ".jpeg", ".png", ".webp", ".heic", ".avif").any(path::endsWith) -> DesktopTrafficCategory.Artwork
        else -> DesktopTrafficCategory.Other
    }
}

/** The desktop artwork decoder reads these real HTTP streams outside the shared OkHttp client. */
fun URLConnection.openCountedArtwork(): InputStream =
    openCountedArtwork(DesktopNetworkUsage::begin)

internal fun URLConnection.openCountedArtwork(begin: (DesktopTrafficCategory) -> (Long) -> Unit): InputStream {
    // URLConnection does not identify cache hits. Exclude uncertain responses if Java ResponseCache is installed.
    if (this !is HttpURLConnection || (useCaches && ResponseCache.getDefault() != null)) return getInputStream()
    val record = begin(DesktopTrafficCategory.Artwork)
    return object : FilterInputStream(getInputStream()) {
        override fun read(): Int = `in`.read().also { if (it >= 0) record(1L) }
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            `in`.read(b, off, len).also { if (it > 0) record(it.toLong()) }
    }
}
