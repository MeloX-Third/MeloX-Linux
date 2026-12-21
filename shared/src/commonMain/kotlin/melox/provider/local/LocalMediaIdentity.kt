package melox.provider.local

import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

/** A canonical indexed file, not an album title or display name. */
internal data class LocalDiskStamp(val size: Long, val modifiedMs: Long, val modifiedStamp: String, val objectKey: String?)

internal fun localDiskStamp(path: Path): LocalDiskStamp {
    val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
    if (!attrs.isRegularFile) throw IOException("The indexed media path is no longer a file")
    return LocalDiskStamp(attrs.size(), attrs.lastModifiedTime().toMillis(), attrs.lastModifiedTime().toString(),
        attrs.fileKey()?.toString())
}

private fun LocalTrackRecord.diskPath(): Path? = runCatching {
    val path = if (contentUri.startsWith("file:", ignoreCase = true)) Path.of(URI(contentUri))
        else File(contentUri).toPath().takeIf { it.isAbsolute } ?: return null
    path.toAbsolutePath().normalize().takeIf {
        !it.toString().startsWith("\\") && !it.toString().startsWith("//") && it == it.toRealPath()
    }
}.getOrNull()

private fun LocalTrackRecord.matchesDisk(stamp: LocalDiskStamp): Boolean =
    sizeBytes == stamp.size && lastModifiedMs == stamp.modifiedMs &&
        (fileModifiedStamp == null || fileModifiedStamp == stamp.modifiedStamp) &&
        (fileObjectKey == null || stamp.objectKey == null || fileObjectKey == stamp.objectKey)

internal fun LocalTrackRecord.stillHasDiskStamp(expected: LocalDiskStamp): Boolean =
    runCatching { diskPath()?.let(::localDiskStamp) == expected }.getOrDefault(false)

private const val MAX_LOCAL_IDENTITY_BYTES = 16L * 1024 * 1024

/** Only bounded full-file fingerprints for indexed/selected local media; never used for an upload. */
internal fun LocalTrackRecord.checkRecognitionDisk(): Pair<LocalDiskStamp, String?>? {
    val path = diskPath() ?: return null
    return try {
        val before = localDiskStamp(path)
        if (!matchesDisk(before)) return null
        val fingerprint = if (before.size in 1..MAX_LOCAL_IDENTITY_BYTES) {
            val digest = MessageDigest.getInstance("SHA-256")
            Files.newInputStream(path, NOFOLLOW_LINKS).use { stream ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = stream.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > before.size) return null
                    digest.update(buffer, 0, n)
                }
                if (total != before.size) return null
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        } else null
        if (before != localDiskStamp(path)) null else before to fingerprint
    } catch (_: IOException) { null }
    catch (_: SecurityException) { null }
}

internal fun LocalTrackRecord.hasSameIndexedSnapshot(other: LocalTrackRecord): Boolean =
    fileKey == other.fileKey && sameStat(other) && !differentObject(other)

private fun LocalTrackRecord.differentObject(other: LocalTrackRecord): Boolean =
    fileObjectKey != null && other.fileObjectKey != null && fileObjectKey != other.fileObjectKey

private fun LocalTrackRecord.sameStat(other: LocalTrackRecord): Boolean =
    contentUri == other.contentUri && sizeBytes == other.sizeBytes && lastModifiedMs == other.lastModifiedMs &&
        (fileModifiedStamp == null || other.fileModifiedStamp == null || fileModifiedStamp == other.fileModifiedStamp)

internal fun LocalTrackRecord.sameRecognition(other: LocalTrackRecord): Boolean =
    recognizedNeteaseId == other.recognizedNeteaseId &&
        recognizedTitle == other.recognizedTitle && recognizedArtist == other.recognizedArtist &&
        recognizedAlbum == other.recognizedAlbum && recognizedArtworkUrl == other.recognizedArtworkUrl

private fun LocalTrackRecord.hasEnrichment(): Boolean =
    recognizedNeteaseId != null || recognizedTitle != null || recognizedArtist != null ||
        recognizedAlbum != null || recognizedArtworkUrl != null || cachedLyrics != null

/** A touch, unlike changed content, can validate against a previously saved fingerprint. */
internal fun LocalTrackRecord.prepareRescanEvidence(old: LocalTrackRecord?): LocalTrackRecord {
    if (old == null || !old.hasEnrichment() || contentUri != old.contentUri || differentObject(old) ||
        sizeBytes != old.sizeBytes) return this
    val fingerprint = if (sameStat(old)) old.recognitionFingerprint ?: checkRecognitionDisk()?.second
        else if (old.recognitionFingerprint != null) checkRecognitionDisk()?.second else null
    return copy(recognitionFingerprint = fingerprint)
}

/** Always merge against the latest index row inside the repository write lock. */
internal fun LocalTrackRecord.mergeScannedMetadata(old: LocalTrackRecord?): LocalTrackRecord {
    if (old == null || contentUri != old.contentUri) return this
    val sameObject = fileObjectKey != null && fileObjectKey == old.fileObjectKey
    val exactBytes = recognitionFingerprint != null && recognitionFingerprint == old.recognitionFingerprint
    val compatibleDuration = durationMs <= 0L || old.durationMs <= 0L || durationMs == old.durationMs
    val sameContent = !differentObject(old) && compatibleDuration && (sameStat(old) || exactBytes)
    if (!sameContent && !sameObject) {
        // A distinct replacement should not inherit the old favourite or any stable playlist key.
        val newKey = if (fileKey != old.fileKey) fileKey else MessageDigest.getInstance("SHA-256")
            .digest("$fileKey:${old.fileKey}:$fileObjectKey:$fileModifiedStamp:$lastModifiedMs".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(24)
        return copy(fileKey = newKey, recognitionFingerprint = null)
    }
    if (!sameContent) return copy(fileKey = old.fileKey, isFavorite = old.isFavorite, recognitionFingerprint = null)
    return copy(
        fileKey = old.fileKey,
        isFavorite = old.isFavorite,
        artworkUri = artworkUri ?: old.artworkUri,
        recognizedNeteaseId = old.recognizedNeteaseId,
        recognizedTitle = old.recognizedTitle,
        recognizedArtist = old.recognizedArtist,
        recognizedAlbum = old.recognizedAlbum,
        recognizedArtworkUrl = old.recognizedArtworkUrl,
        cachedLyrics = old.cachedLyrics,
        durationMs = durationMs.takeIf { it > 0 } ?: old.durationMs,
        recognitionFingerprint = (recognitionFingerprint ?: old.recognitionFingerprint).takeIf { old.hasEnrichment() },
    )
}
