package melox.lyrics

import java.io.IOException
import java.security.MessageDigest
import java.util.HexFormat
import java.util.LinkedHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import kotlin.coroutines.resume

/** Deliberately contains no file URI, provider ID, account ID, cookies, or install identifier. */
data class SharedSongQuery(val title: String, val artist: String, val durationMs: Long) {
    fun valid() = title.isNotBlank() && title.length <= 512 && artist.isNotBlank() && artist.length <= 512 &&
        durationMs in 1L..86_400_000L
}

sealed class SharedReadResult {
    data class Hit(val document: LyricsDocument, val cached: Boolean = false, val versionToken: String? = null) : SharedReadResult()
    data object Miss : SharedReadResult()
    data object Unavailable : SharedReadResult()
}

/** Anonymous read-only lane with a small process-local successful-result cache.
 * Calls are owned by the visible player, not by queue prefetch. No writes or redirects. */
class DesktopSharedLyrics internal constructor(
    private val endpoint: HttpUrl,
    private val client: OkHttpClient,
    private val now: () -> Long = System::nanoTime,
) {
    // The media identity is used only for local cache ownership. It must never go on the wire.
    private data class CacheKey(val mediaIdentity: String, val query: SharedSongQuery)
    private data class Cached(val value: SharedReadResult.Hit, val at: Long)
    private val cache = object : LinkedHashMap<CacheKey, Cached>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, Cached>?): Boolean = size > 24
    }
    private val pending = mutableMapOf<CacheKey, Call>()
    private val epoch = MutableStateFlow(0L)
    val generation = epoch.asStateFlow()

    fun clear() {
        val old = synchronized(this) {
            epoch.value++
            cache.clear()
            pending.values.toList().also { pending.clear() }
        }
        old.forEach(Call::cancel)
    }

    suspend fun lookup(
        query: SharedSongQuery,
        mediaIdentity: String = "",
        observedGeneration: Long = generation.value,
    ): SharedReadResult {
        if (!query.valid()) return SharedReadResult.Miss
        val key = CacheKey(mediaIdentity, query)
        val url = endpoint.newBuilder().addQueryParameter("title", query.title)
            .addQueryParameter("artist", query.artist).addQueryParameter("duration", query.durationMs.toString()).build()
        val request = Request.Builder().url(url).get().header("Accept", "application/json").build()
        val answer = suspendCancellableCoroutine<SharedReadResult> { cont ->
            synchronized(this) start@{
                if (!cont.isActive || observedGeneration != epoch.value) {
                    cont.resume(SharedReadResult.Unavailable)
                    return@start
                }
                cache[key]?.takeIf { (now() - it.at) in 0L..TimeUnit.MINUTES.toNanos(10) }?.let {
                    cont.resume(it.value.copy(cached = true))
                    return@start
                }
                val call = client.newCall(request)
                pending.put(key, call)?.cancel()
                cont.invokeOnCancellation {
                    synchronized(this) {
                        if (pending[key] === call) pending.remove(key)
                    }
                    call.cancel()
                }
                call.enqueue(object : Callback {
                    private fun finish(result: SharedReadResult) {
                        val accepted = synchronized(this@DesktopSharedLyrics) complete@{
                            if (pending[key] !== call) return@complete SharedReadResult.Unavailable
                            pending.remove(key)
                            if (!cont.isActive || observedGeneration != epoch.value) {
                                return@complete SharedReadResult.Unavailable
                            }
                            if (result is SharedReadResult.Hit) cache[key] = Cached(result, now())
                            result
                        }
                        cont.resume(accepted)
                    }

                    override fun onFailure(call: Call, e: IOException) = finish(SharedReadResult.Unavailable)

                    override fun onResponse(call: Call, response: Response) {
                        val decoded = try { response.use { r ->
                            when {
                                r.code == 404 -> SharedReadResult.Miss
                                !r.isSuccessful -> SharedReadResult.Unavailable
                                else -> {
                                    val source = r.body.source()
                                    if (r.body.contentLength() > MAX_BYTES || source.request(MAX_BYTES + 1L)) SharedReadResult.Unavailable
                                    else decodeHit(JSONObject(source.readUtf8()), query.durationMs)
                                }
                            }
                        } } catch (_: Exception) { SharedReadResult.Unavailable }
                        finish(decoded)
                    }
                })
            }
        }
        return if (observedGeneration == generation.value) answer else SharedReadResult.Unavailable
    }
    companion object {
        private const val MAX_BYTES = 512L * 1024L
        val shared by lazy {
            DesktopSharedLyrics("https://mapi.lladlam.top/v1/lyrics".toHttpUrl(), OkHttpClient.Builder()
                .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
                .callTimeout(2500, TimeUnit.MILLISECONDS).build())
        }

        internal fun decodeHit(json: JSONObject, durationMs: Long): SharedReadResult {
            val document = decode(json, durationMs) ?: return SharedReadResult.Miss
            // Android associates the first listed version with the displayed shared document.
            // Persist neither the service key nor song/track metadata. Missing identity is not a guess.
            val key = json.opt("key") as? String
            val hash = json.optJSONArray("versions")?.optJSONObject(0)?.opt("contentHash") as? String
            val token = if (key != null && hash != null && key.length in 1..512 && hash.length in 1..256 &&
                key.isNotBlank() && hash.isNotBlank() && key.none(Char::isISOControl) && hash.none(Char::isISOControl)
            ) {
                val bytes = "${key.length}:$key$hash".toByteArray(Charsets.UTF_8)
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
            } else null
            return SharedReadResult.Hit(document, versionToken = token)
        }

        internal fun decode(json: JSONObject, durationMs: Long): LyricsDocument? {
            fun JSONObject.txt(key: String): String? =
                (opt(key) as? String)?.takeIf { it.isNotBlank() && it.length <= 8192 }
            val raw = json.optJSONArray("lines") ?: return null
            if (raw.length() !in 1..3000) return null
            val limit = durationMs + 1000L
            val lines = buildList {
                for (i in 0 until raw.length()) {
                    val obj = raw.optJSONObject(i) ?: continue
                    val text = obj.txt("text") ?: continue
                    val t = obj.optLong("t", -1L).takeIf { it in 0L..limit } ?: continue
                    val syllables = buildList syllables@ {
                        val ss = obj.optJSONArray("s") ?: return@syllables
                        if (ss.length() > 2048) return@syllables
                        for (j in 0 until ss.length()) {
                            val word = ss.optJSONObject(j) ?: continue
                            val x = word.txt("x") ?: continue
                            val u = word.optLong("t", -1L); val v = word.optLong("e", -1L)
                            if (u >= 0 && v > u && v <= limit) add(LyricSyllable(x, u, v))
                        }
                    }.sortedBy { it.startTimeMs }
                    add(LyricLine(timeMs = t, durationMs = obj.optLong("d", -1L).takeIf { it in 1L..limit - t },
                        text = text, translation = obj.txt("tr"), romanization = obj.txt("ro"), syllables = syllables,
                        timingKind = if (syllables.isEmpty()) LyricTimingKind.LineSynchronized else LyricTimingKind.Precise))
                }
            }.sortedBy { it.timeMs }
            if (lines.isEmpty()) return null
            val wordTimed = lines.any { it.syllables.isNotEmpty() }
            val quality = when {
                !wordTimed -> LyricQuality.LineSynchronized
                json.optString("quality") == "authored" -> LyricQuality.Authored
                else -> LyricQuality.WordSynchronized
            }
            return LyricsDocument(lines, LyricSource.Shared, quality, pseudoTimingAllowed = false)
        }
    }
}

/** Only genuine improvements over an existing provider document; never replace a manually bound version. */
fun chooseSharedLyrics(base: LyricsDocument?, candidate: LyricsDocument?, manuallyBound: Boolean): LyricsDocument? =
    chooseSharedLyrics(base, candidate, manuallyBound, preferShared = false)

/** Choosing the shared version never opts into transport; the player can switch using an existing result. */
fun chooseSharedLyrics(base: LyricsDocument?, candidate: LyricsDocument?, manuallyBound: Boolean, preferShared: Boolean): LyricsDocument? {
    if (manuallyBound || candidate == null || candidate.lines.isEmpty()) return null
    if (base == null || base.lines.isEmpty()) return candidate
    if (!preferShared && (base.source == LyricSource.AmlL || base.quality == LyricQuality.Authored)) return null
    val ratio = candidate.lines.size.toDouble() / base.lines.size
    if (ratio !in 0.5..2.0) return null
    // Do not replace a different recording solely because it has a comparable number of lines.
    val oldText = base.lines.mapTo(hashSetOf()) { it.text.trim().lowercase() }
    if (candidate.lines.none { it.text.trim().lowercase() in oldText }) return null
    fun rank(doc: LyricsDocument) = when {
        doc.lines.any { it.syllables.isNotEmpty() } -> if (doc.quality == LyricQuality.Authored) 3 else 2
        doc.lines.all { it.timeMs == 0L } && doc.quality == LyricQuality.Fallback -> 0
        else -> 1
    }
    if (!preferShared && rank(candidate) <= rank(base)) return null
    // Exact text+time only: no borrowing translations from a different line or recording.
    val old = base.lines.associateBy { it.timeMs to it.text }
    return candidate.copy(lines = candidate.lines.map { line ->
        old[line.timeMs to line.text]?.let { prior ->
            line.copy(translation = line.translation ?: prior.translation, romanization = line.romanization ?: prior.romanization)
        } ?: line
    })
}
