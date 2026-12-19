package melox.download

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

internal const val DownloadArtworkLimit = 16 * 1024 * 1024
internal const val DownloadLyricsLimit = 8 * 1024 * 1024
private const val ManagedTimestampToleranceMs = 2000L

/** Single owned basename, no links or special files. Never fall back to a user export directory. */
internal fun managedDownloadFile(root: File, name: String): Path? = runCatching {
    if (name.isBlank() || name == "." || name == ".." || name.any { it in "/\\\\:" }) return null
    val managed = root.toPath().toAbsolutePath().normalize()
    if (!Files.isDirectory(managed, NOFOLLOW_LINKS) || managed.toRealPath() != managed) return null
    val child = managed.resolve(name)
    child.takeIf { Files.isRegularFile(it, NOFOLLOW_LINKS) }
}.getOrNull()

private fun readAttributes(file: Path): BasicFileAttributes =
    Files.readAttributes(file, BasicFileAttributes::class.java, NOFOLLOW_LINKS)

/** Validate the current stored audio and keep attachment lifetime tied to that download. */
internal fun matchingDownloadedMedia(
    root: File, fileName: String, expectedPrefix: String, committedSize: Long, committedAt: Long,
): BasicFileAttributes? = runCatching {
    if (committedSize <= 0 || committedAt <= 0 ||
        !fileName.startsWith("$expectedPrefix.") ||
        !fileName.removePrefix("$expectedPrefix.").matches(Regex("[a-z0-9]{1,24}")) ||
        fileName.endsWith(".jpg") || fileName.endsWith(".json")) return null
    val file = managedDownloadFile(root, fileName) ?: return null
    readAttributes(file).takeIf {
        it.isRegularFile && it.size() == committedSize &&
            it.lastModifiedTime().toMillis() - committedAt <= ManagedTimestampToleranceMs
    }
}.getOrNull()

internal fun readManagedDownloadBytes(
    root: File, name: String, limit: Int,
    audio: BasicFileAttributes? = null, committedAt: Long? = null,
): ByteArray? = runCatching {
    val file = managedDownloadFile(root, name) ?: return null
    val before = readAttributes(file)
    val time = before.lastModifiedTime().toMillis()
    if (before.size() !in 1L..limit.toLong() ||
        audio != null && time - audio.lastModifiedTime().toMillis() < -ManagedTimestampToleranceMs ||
        committedAt != null && time - committedAt > ManagedTimestampToleranceMs) return null
    val bytes = Files.newInputStream(file, NOFOLLOW_LINKS).use { it.readNBytes(limit + 1) }
    val after = readAttributes(file)
    bytes.takeIf {
        it.size.toLong() == before.size() && before.size() == after.size() &&
            before.lastModifiedTime() == after.lastModifiedTime() && before.fileKey() == after.fileKey() &&
            managedDownloadFile(root, name) == file
    }
}.getOrNull()
