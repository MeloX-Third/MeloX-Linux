package melox.dailyhistory

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import melox.model.SearchSong
import melox.platform.meloXDataDir
import org.json.JSONArray
import org.json.JSONObject

data class DailyHistoryEntry(val date: String, val songs: List<SearchSong>)

/** Android edc829e daily archive, using Windows atomic replacement instead of renameTo. */
class DailyHistoryStore(private val directory: File = File(meloXDataDir(), "melox_daily_history")) {
    companion object {
        // Accessors keep the generated replay able to read the real store without a platform entry point.
        @JvmStatic
        fun current(): DailyHistoryStore = instance
        @JvmStatic
        fun use(store: DailyHistoryStore) {
            instanceHolder = lazyOf(store)
        }
        private var instanceHolder: Lazy<DailyHistoryStore> = lazy { DailyHistoryStore() }
        val instance: DailyHistoryStore get() = instanceHolder.value
        fun accountKey(cookie: String): String = MessageDigest.getInstance("SHA-256")
            .digest(cookie.ifBlank { "anonymous" }.toByteArray(Charsets.UTF_8))
            .take(8).joinToString("") { "%02x".format(it.toInt() and 255) }

        const val RETAINED_DAYS = 30

        fun validDate(key: String): Boolean = runCatching {
            LocalDate.parse(key).toString() == key && Regex("\\d{4}-\\d{2}-\\d{2}").matches(key)
        }.getOrDefault(false)
    }

    private val mutex = Mutex()
    private fun accountDir(key: String): File {
        require(Regex("[0-9a-f]{16}").matches(key)) { "Invalid daily history account" }
        return File(directory, key)
    }
    private fun dates(dir: File): List<String> = dir.listFiles().orEmpty()
        .filter { it.isFile && it.extension == "json" && validDate(it.nameWithoutExtension) }
        .map { it.nameWithoutExtension }.sortedDescending()

    suspend fun archive(account: String, date: String, songs: List<SearchSong>): Boolean {
        if (songs.isEmpty() || !validDate(date)) return false
        return mutex.withLock {
            withContext(Dispatchers.IO) {
                val dir = accountDir(account)
                runCatching {
                    dir.mkdirs()
                    val encoded = JSONObject().put("date", date).put("songs", JSONArray().apply {
                        songs.forEach { song -> put(JSONObject().apply {
                            put("id", song.id); put("name", song.name); put("artists", song.artists)
                            put("album", song.album); put("artworkUrl", song.artworkUrl.orEmpty())
                            put("durationMs", song.durationMs); put("albumId", song.albumId ?: -1)
                            put("artistId", song.artistId ?: -1)
                        }) }
                    }).toString()
                    val destination = File(dir, "$date.json")
                    writeAtomic(destination, encoded)
                    dates(dir).drop(RETAINED_DAYS).forEach { Files.deleteIfExists(File(dir, "$it.json").toPath()) }
                }.isSuccess
            }
        }
    }

    /**
     * Windows cannot atomically move over a locked file and deletes it before the rename, so a failed
     * replacement would lose the day (Android `34b150fb`). Replace explicitly and restore the previous
     * complete record when the new one cannot be committed. [replace] runs the actual file swap.
     */
    private fun writeAtomic(destination: File, encoded: String,
        replace: (File) -> Unit = { source ->
            try {
                Files.move(source.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(source.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }) {
        val previous = if (destination.isFile) java.nio.file.Files.readAllBytes(destination.toPath()) else null
        val temporary = Files.createTempFile(destination.parentFile.toPath(), "${destination.name}-", ".tmp").toFile()
        try {
            temporary.writeText(encoded)
            try {
                replace(temporary)
            } catch (failure: IOException) {
                if (previous != null) {
                    runCatching { Files.write(destination.toPath(), previous) }
                        .onFailure { failure.addSuppressed(it) }
                }
                throw failure
            }
        } finally { temporary.delete() }
    }

    suspend fun listDates(account: String): List<String> = mutex.withLock {
        withContext(Dispatchers.IO) { dates(accountDir(account)) }
    }

    suspend fun read(account: String, date: String): DailyHistoryEntry? {
        if (!validDate(date)) return null
        return mutex.withLock {
            withContext(Dispatchers.IO) {
                val dir = accountDir(account)
                runCatching {
                    val value = JSONObject(File(dir, "$date.json").readText())
                    check(value.getString("date") == date)
                    val values = value.getJSONArray("songs")
                    DailyHistoryEntry(date, List(values.length()) { index ->
                        val song = values.getJSONObject(index)
                        SearchSong(song.getLong("id"), song.getString("name"), song.getString("artists"),
                            song.getString("album"), song.optString("artworkUrl").takeIf(String::isNotBlank),
                            durationMs = song.optLong("durationMs"),
                            albumId = song.optLong("albumId", -1).takeIf { it > 0 },
                            artistId = song.optLong("artistId", -1).takeIf { it > 0 })
                    })
                }.getOrNull()
            }
        }
    }
}
