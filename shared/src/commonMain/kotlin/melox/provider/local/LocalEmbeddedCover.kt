package melox.provider.local

import melox.platform.meloXDataDir
import melox.player.FfmpegLocator
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream

/** Read an attached image in a selected MP3/FLAC, without resolving any URL or sidecar. */
internal class LocalEmbeddedCover(
    private val cacheDirectory: Path = File(meloXDataDir(), "local-embedded-covers").toPath(),
    private val decoder: () -> List<String> = { FfmpegLocator.command() },
) {
    fun read(media: Path): String? = try {
        val demuxer = when (media.fileName.toString().substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "mp3" -> "mp3"
            "flac" -> "flac"
            else -> null
        }
        if (demuxer == null || !Files.isRegularFile(media, NOFOLLOW_LINKS) || !hasTag(media, demuxer)) null
        else extract(media, demuxer)?.let(::boundedThumbnail)?.let(::save)
    } catch (cancelled: InterruptedException) {
        throw cancelled
    } catch (_: Exception) {
        // Missing decoder, corrupt image or inaccessible cache: keep the ordinary placeholder.
        null
    }

    private fun hasTag(media: Path, demuxer: String): Boolean {
        val header = Files.newInputStream(media, NOFOLLOW_LINKS).use { it.readNBytes(4) }
        return if (demuxer == "mp3") header.take(3) == listOf<Byte>(73, 68, 51)
        else header.contentEquals(byteArrayOf(102, 76, 97, 67))
    }

    private fun extract(media: Path, demuxer: String): ByteArray? {
        val command = decoder().ifEmpty { return null }
        // Under these forced demuxers the video stream is the attached picture. Keep it compressed
        // until the local decoder has checked both its type and dimensions.
        val process = ProcessBuilder(command + listOf(
            "-hide_banner", "-loglevel", "error", "-nostdin", "-max_alloc", "16777216",
            "-protocol_whitelist", "pipe", "-f", demuxer, "-i", "pipe:0",
            "-map", "0:v:0", "-frames:v", "1", "-c:v", "copy", "-f", "image2pipe", "pipe:1",
        )).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        // The native process cannot open files: feed only a bounded prefix of this checked
        // regular file via its private pipe, without following a replacement symlink.
        val input = FutureTask {
            process.outputStream.use { sink ->
                Files.newInputStream(media, NOFOLLOW_LINKS).use { source ->
                    val buffer = ByteArray(32 * 1024)
                    var remaining = MAX_INPUT_BYTES
                    while (remaining > 0) {
                        val read = source.read(buffer, 0, minOf(buffer.size, remaining))
                        if (read < 0) break
                        sink.write(buffer, 0, read)
                        remaining -= read
                    }
                }
            }
        }
        val output = FutureTask { process.inputStream.use { it.readNBytes(MAX_COMPRESSED_BYTES + 1) } }
        try {
            Thread(input, "melox-local-cover-input").apply { isDaemon = true }.start()
            Thread(output, "melox-local-cover-output").apply { isDaemon = true }.start()
            if (!process.waitFor(3, TimeUnit.SECONDS) || process.exitValue() != 0) return null
            return output.get(300, TimeUnit.MILLISECONDS).takeIf { it.size in 1..MAX_COMPRESSED_BYTES }
        } finally {
            if (process.isAlive) process.destroyForcibly()
            input.cancel(true)
            output.cancel(true)
        }
    }

    private fun save(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        Files.createDirectories(cacheDirectory)
        require(Files.isDirectory(cacheDirectory, NOFOLLOW_LINKS))
        val target = cacheDirectory.resolve("$digest.png")
        if (!Files.isRegularFile(target, NOFOLLOW_LINKS)) {
            val temp = Files.createTempFile(cacheDirectory, "embedded-cover-", ".tmp")
            try {
                Files.write(temp, bytes)
                try {
                    Files.move(temp, target, ATOMIC_MOVE, REPLACE_EXISTING)
                } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                    Files.move(temp, target, REPLACE_EXISTING)
                }
            } finally {
                Files.deleteIfExists(temp)
            }
        }
        return target.toUri().toString()
    }

    private companion object {
        const val MAX_INPUT_BYTES = 16 * 1024 * 1024
        const val MAX_COMPRESSED_BYTES = 4 * 1024 * 1024
        const val MAX_OUTPUT_BYTES = 2 * 1024 * 1024
        const val MAX_DIMENSION = 4096
        const val MAX_PIXELS = 8 * 1024 * 1024L
        const val THUMBNAIL_EDGE = 640

        fun boundedThumbnail(data: ByteArray): ByteArray? =
            MemoryCacheImageInputStream(ByteArrayInputStream(data)).use { input ->
                val readers = ImageIO.getImageReaders(input)
                if (!readers.hasNext()) return null
                val reader = readers.next()
                try {
                    if (reader.formatName.lowercase(Locale.ROOT) !in setOf("jpeg", "png")) return null
                    reader.setInput(input, true, true)
                    val w = reader.getWidth(0)
                    val h = reader.getHeight(0)
                    if (w !in 1..MAX_DIMENSION || h !in 1..MAX_DIMENSION || w.toLong() * h > MAX_PIXELS) return null
                    val step = (maxOf(w, h) + THUMBNAIL_EDGE - 1) / THUMBNAIL_EDGE
                    val decoded = reader.read(0, reader.defaultReadParam.apply { setSourceSubsampling(step, step, 0, 0) })
                    val normalized = BufferedImage(decoded.width, decoded.height, BufferedImage.TYPE_INT_ARGB)
                    normalized.createGraphics().let { graphics ->
                        try { graphics.drawImage(decoded, 0, 0, null) } finally { graphics.dispose() }
                    }
                    val output = ByteArrayOutputStream()
                    if (!ImageIO.write(normalized, "png", output) || output.size() > MAX_OUTPUT_BYTES) return null
                    output.toByteArray()
                } finally {
                    reader.dispose()
                }
            }
    }
}
