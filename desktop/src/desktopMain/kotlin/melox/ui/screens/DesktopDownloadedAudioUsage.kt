package melox.ui.screens

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import org.json.JSONArray

/** Logical audio bytes in the two app-owned completed-download inventories; never follows export paths. */
internal object DesktopDownloadedAudioUsage {
    private val audioExtension = Regex("[A-Za-z0-9]{1,16}")

    enum class Store(val directory: String) {
        NATIVE("melox_downloads"), PROVIDER("melox_provider_downloads"),
    }

    data class Entry(val store: Store, val stem: String, val fileName: String)
    data class Measurement(val bytes: Long = 0, val unavailable: Int = 0, val providerIndexUnreadable: Boolean = false)
    private const val MAX_INDEX_BYTES = 16 * 1024 * 1024

    /** Read the persisted provider records without instantiating its jobs or cleaning staging files. */
    fun measureCompleted(dataDirectory: Path, legacy: List<Entry>): Measurement {
        val data = dataDirectory.toAbsolutePath().normalize()
        if (!isOwnedDirectory(data)) return Measurement(unavailable = legacy.size, providerIndexUnreadable = true)
        val directory = data.resolve(Store.PROVIDER.directory)
        val providerEntries: List<Entry> = try {
            val dirAttributes = Files.readAttributes(directory, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (!dirAttributes.isDirectory || !isOwnedDirectory(directory)) return measure(data, legacy).copy(providerIndexUnreadable = true)
            val index = directory.resolve("index.json")
            val info = Files.readAttributes(index, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (!info.isRegularFile || !Files.isReadable(index) || info.size() !in 1L..MAX_INDEX_BYTES.toLong() ||
                index.toRealPath(NOFOLLOW_LINKS) != index) {
                return measure(data, legacy).copy(providerIndexUnreadable = true)
            }
            val payload = Files.newInputStream(index, NOFOLLOW_LINKS).use { it.readNBytes(MAX_INDEX_BYTES + 1) }
            require(payload.size <= MAX_INDEX_BYTES)
            val entries = JSONArray(payload.decodeToString())
            buildList<Entry> {
                for (i in 0 until entries.length()) {
                    val entry = entries.getJSONObject(i)
                    val source = entry.getString("source").takeIf { it.isNotBlank() } ?: error("Incomplete source record")
                    val id = entry.getString("id").takeIf { it.isNotBlank() } ?: error("Incomplete resource record")
                    add(provider(source, id, entry.getString("fileName")))
                }
            }
        } catch (_: NoSuchFileException) {
            emptyList() // No completed provider inventory yet.
        } catch (_: Exception) {
            return measure(data, legacy).copy(providerIndexUnreadable = true)
        }
        return measure(data, legacy + providerEntries)
    }

    fun native(id: Long, fileName: String) = Entry(Store.NATIVE, id.toString(), fileName)

    fun provider(sourceIdentity: String, resourceId: String, fileName: String): Entry {
        val stem = MessageDigest.getInstance("SHA-256").digest("$sourceIdentity:$resourceId".toByteArray())
            .joinToString("") { "%02x".format(it) }
        return Entry(Store.PROVIDER, stem, fileName)
    }

    fun measure(dataDirectory: Path, entries: List<Entry>): Measurement {
        val data = dataDirectory.toAbsolutePath().normalize()
        val distinct = entries.distinct()
        if (distinct.isEmpty()) return Measurement()
        if (!isOwnedDirectory(data)) return Measurement(unavailable = distinct.size)

        var bytes = 0L
        var unavailable = 0
        val measured = mutableSetOf<Path>()
        for ((store, group) in distinct.groupBy(Entry::store)) {
            val directory = data.resolve(store.directory)
            if (!isOwnedDirectory(directory)) {
                unavailable += group.size
                continue
            }
            for (entry in group) {
                val ext = entry.fileName.substringAfterLast('.', "")
                if (entry.fileName != "${entry.stem}.$ext" || !audioExtension.matches(ext) ||
                    !matchesManagedStem(store, entry.stem)) {
                    unavailable++
                    continue
                }
                val file = directory.resolve(entry.fileName)
                if (!measured.add(file)) continue
                try {
                    val attributes = Files.readAttributes(file, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                    if (!attributes.isRegularFile || !Files.isReadable(file) || file.toRealPath(NOFOLLOW_LINKS) != file) {
                        unavailable++
                        continue
                    }
                    // The displayed metric is logical file length (not allocated filesystem blocks).
                    bytes = Math.addExact(bytes, attributes.size())
                } catch (_: NoSuchFileException) {
                    unavailable++ // Stale inventory, not a trustworthy zero for this row.
                } catch (_: IOException) {
                    unavailable++
                } catch (_: SecurityException) {
                    unavailable++
                } catch (_: ArithmeticException) {
                    unavailable++
                }
            }
        }
        return Measurement(bytes, unavailable)
    }

    private fun matchesManagedStem(store: Store, stem: String): Boolean = when (store) {
        Store.NATIVE -> (stem.toLongOrNull() ?: 0L) > 0L
        Store.PROVIDER -> stem.length == 64 && stem.all { it in 'a'..'f' || it in '0'..'9' }
    }

    // Validate each ancestor using metadata only. Windows junctions may report "directory";
    // compare resolved identity as well as the no-follow attribute. Never list an unchecked root.
    internal fun isOwnedDirectory(directory: Path): Boolean = try {
        var current = requireNotNull(directory.root)
        directory.all { element ->
            current = current.resolve(element)
            val attributes = Files.readAttributes(current, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            attributes.isDirectory && !attributes.isSymbolicLink && current.toRealPath() == current
        }
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
