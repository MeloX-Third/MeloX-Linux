package melox.library

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/** Browsing recommendations must not consume the budget for saved library/favorites metadata.
 * User snapshots retain their existing expiry/explicit clear behavior; this trims generated
 * catalogue and playlist metadata only. Unknown files (including in-progress writes) are not ours. */
internal object DesktopLibraryCacheBudget {
    private val playlist = Regex("""playlist_-?[0-9]+\.json""")
    private val browsing = Regex("""(?:home_[0-9a-fA-F]+|explore_(?:[0-9a-fA-F]+|-[0-9]+))\.json""")
    private const val MiB = 1024L * 1024L

    fun applyTo(directory: File) {
        val entries = directory.listFiles()?.filter { Files.isRegularFile(it.toPath(), NOFOLLOW_LINKS) }.orEmpty()
        trim(entries.filter { playlist.matches(it.name) }, 48, 64 * MiB)
        trim(entries.filter { browsing.matches(it.name) }, 128, 32 * MiB)
    }

    private fun trim(files: List<File>, limit: Int, budget: Long) {
        var slots = limit
        var remaining = budget
        for (item in files.sortedWith(compareByDescending<File> { it.lastModified() }.thenBy { it.name })) {
            val bytes = item.length()
            if (slots > 0 && bytes <= remaining) {
                slots--
                remaining -= bytes
            } else {
                // An oversize entry is omitted, but must not displace the useful smaller
                // entries which fit after it. An undeletable entry still consumes the budget.
                if (!item.delete() && item.exists()) {
                    slots = (slots - 1).coerceAtLeast(0)
                    remaining = (remaining - bytes).coerceAtLeast(0L)
                }
            }
        }
    }
}
