package melox.provider.local

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** RFC 4867 single-channel file storage. Duration is frame count, not an estimated bitrate. */
internal fun readLocalAmrDuration(path: Path, bytes: Long): LocalAudioMetadata? {
    if (bytes !in 8..16L * 1024 * 1024) return null
    val result = Files.newInputStream(path, NOFOLLOW_LINKS).buffered(16 * 1024).use { stream ->
        val header = stream.readNBytes(6).decodeToString()
        val wideBand = when (header) {
            "#!AMR\n" -> false
            "#!AMR-" -> if (stream.readNBytes(3).decodeToString() == "WB\n") true else return null
            else -> return null
        }
        var remaining = bytes - if (wideBand) 9 else 6
        var frameCount = 0L
        var hasPayload = false
        val payload = ByteArray(60)
        while (remaining > 0) {
            if ((frameCount and 1023) == 0L && Thread.currentThread().isInterrupted) throw InterruptedException()
            val frame = stream.read()
            if (frame < 0) return null
            val type = (frame ushr 3) and 15
            val speechBits = (if (wideBand) WIDE_BAND_BITS else NARROW_BAND_BITS)[type]
            if (speechBits < 0) return null
            val size = (speechBits + 7) / 8
            remaining -= 1 + size
            if (remaining < 0 || stream.readNBytes(payload, 0, size) != size) return null
            frameCount++
            hasPayload = hasPayload || size > 0
        }
        if (!hasPayload || stream.read() != -1) return null
        LocalAudioMetadata(durationMs = frameCount * 20, mimeType = if (wideBand) "audio/amr-wb" else "audio/amr")
    }
    return result
}

private val NARROW_BAND_BITS = intArrayOf(95, 103, 118, 134, 148, 159, 204, 244, 39, -1, -1, -1, -1, -1, -1, 0)
private val WIDE_BAND_BITS = intArrayOf(132, 177, 253, 285, 317, 365, 397, 461, 477, 40, -1, -1, -1, -1, 0, 0)
