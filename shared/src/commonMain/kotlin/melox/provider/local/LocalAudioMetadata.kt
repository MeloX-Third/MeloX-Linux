package melox.provider.local

import melox.platform.meloXCacheDir
import melox.player.FfmpegLocator
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.util.Locale
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

internal data class LocalAudioMetadata(
    val durationMs: Long = 0,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val mimeType: String,
)

/**
 * Tags and duration from the authorized indexed file, never from a title or file length estimate.
 * FFmpeg only receives a read-only seekable descriptor for a short-lived private copy. This keeps
 * codecs that need to seek (e.g. M4A with a tail index) working without giving the process access to
 * the original pathname, sibling files, nested external references, or a network input protocol.
 */
internal class LocalAudioMetadataProbe(
    private val decoder: () -> List<String> = { FfmpegLocator.command() },
    private val tempDirectory: () -> Path = { File(meloXCacheDir(), "local-media-probe").toPath() },
    private val byteLimit: Long = 64L * 1024 * 1024,
    private val timeoutMs: Long = 3_000,
) {
    fun read(media: Path, expected: LocalDiskStamp): LocalAudioMetadata? {
        return try {
            val path = media.toAbsolutePath().normalize()
            if (path.toString().startsWith("\\") || path.toString().startsWith("//") ||
                path != path.toRealPath() || localDiskStamp(path) != expected) return null
            val extension = path.fileName.toString().substringAfterLast('.', "").lowercase(Locale.ROOT)
            if (extension == "amr") {
                val amr = readLocalAmrDuration(path, expected.size)
                return amr.takeIf { localDiskStamp(path) == expected }
            }
            val (format, mime) = when (extension) {
                "wav" -> "wav" to "audio/wav"
                "flac" -> "flac" to "audio/flac"
                "mp3" -> "mp3" to "audio/mpeg"
                "m4a" -> "mov" to "audio/mp4"
                "aac" -> "aac" to "audio/aac"
                "ogg", "opus" -> "ogg" to "audio/ogg"
                "wma" -> "asf" to "audio/x-ms-wma"
                else -> return null
            }
            // Lossless PCM needs no child process, bulk file copy or decoder availability.
            val result = if (format == "wav") readPcmWave(path) else boundedDecoderProbe(path, expected, format, mime)
            if (localDiskStamp(path) != expected) null else result
        } catch (interrupted: InterruptedException) {
            throw interrupted
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    private fun boundedDecoderProbe(path: Path, expected: LocalDiskStamp, format: String, mime: String): LocalAudioMetadata? {
        if (expected.size !in 1..byteLimit) return null
        val command = decoder().ifEmpty { return null }
        val root = tempDirectory().toAbsolutePath().normalize()
        val parent = root.parent ?: return null
        if (!Files.isDirectory(parent, NOFOLLOW_LINKS) || parent != parent.toRealPath()) return null
        if (!Files.exists(root, NOFOLLOW_LINKS)) try { Files.createDirectory(root) }
            catch (_: java.nio.file.FileAlreadyExistsException) { /* A concurrent probe prepared it. */ }
        if (root != root.toRealPath() || !Files.isDirectory(root, NOFOLLOW_LINKS)) return null
        val copy = Files.createTempFile(root, "local-probe-", ".bin")
        try {
            val actual = Files.newInputStream(path, NOFOLLOW_LINKS).use { input ->
                Files.newOutputStream(copy, WRITE, TRUNCATE_EXISTING, NOFOLLOW_LINKS).use { output ->
                    var seen = 0L
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException()
                        val n = input.read(buffer)
                        if (n < 0) break
                        seen += n
                        if (seen > byteLimit || seen > expected.size) return null
                        output.write(buffer, 0, n)
                    }
                    seen
                }
            }
            if (actual != expected.size || localDiskStamp(path) != expected) return null
            val args = command + listOf(
                "-hide_banner", "-loglevel", "info", "-nostdin", "-nostats", "-xerror",
                "-max_alloc", "16777216", "-protocol_whitelist", "fd,pipe",
                "-probesize", "8388608", "-analyzeduration", "3000000", "-f", format,
            ) + (if (format == "mov") listOf("-enable_drefs", "0", "-use_absolute_path", "0") else emptyList()) +
                listOf("-fd", "0", "-i", "fd:", "-map", "0:a:0", "-vn", "-sn", "-dn", "-t", "0.025", "-f", "null", "-")
            val process = ProcessBuilder(args).redirectInput(copy.toFile()).redirectErrorStream(true).start()
            val log = FutureTask { process.inputStream.use { it.readNBytes(64 * 1024 + 1) } }
            try {
                Thread(log, "melox-local-metadata-output").apply { isDaemon = true }.start()
                // Do not readText() before waitFor: a bad process or noisy input must honor the deadline.
                if (!process.waitFor(timeoutMs, TimeUnit.MILLISECONDS) || process.exitValue() != 0) return null
                val output = try { log.get(200, TimeUnit.MILLISECONDS) } catch (_: java.util.concurrent.TimeoutException) {
                    return null
                } catch (_: java.util.concurrent.ExecutionException) {
                    return null
                }
                if (output.size > 64 * 1024) return null
                return parseDecoderInfo(output.decodeToString(), mime)
            } finally {
                if (process.isAlive) {
                    process.destroyForcibly()
                    try { process.waitFor(300, TimeUnit.MILLISECONDS) }
                    catch (_: InterruptedException) { Thread.currentThread().interrupt() }
                }
                log.cancel(true)
            }
        } finally {
            try { Files.deleteIfExists(copy) } catch (_: IOException) { copy.toFile().deleteOnExit() }
        }
    }

    /** Fast, bounded RIFF/PCM metadata. Unknown/unsupported encodings use the same scoped decoder. */
    private fun readPcmWave(path: Path): LocalAudioMetadata? {
        return FileChannel.open(path, READ, NOFOLLOW_LINKS).use { channel ->
            val header = channel.read(0, 12) ?: return null
            if (header.ascii(0) != "RIFF" || header.ascii(8) != "WAVE") return null
            val limit = header.uint(4) + 8
            if (limit > channel.size() || limit < 12L) return null
            var rate = 0L
            var alignment = 0
            var dataBytes = 0L
            var current = 12L
            val tags = mutableMapOf<String, String>()
            repeat(256) {
                if (current == limit) {
                    if (rate <= 0 || alignment <= 0 || dataBytes <= 0 || dataBytes % alignment != 0L) return null
                    val ms = dataBytes / alignment * 1_000 / rate
                    return LocalAudioMetadata(ms, tags["INAM"], tags["IART"], tags["IPRD"] ?: tags["IALB"], "audio/wav")
                }
                if (current + 8 > limit) return null
                val chunk = channel.read(current, 8) ?: return null
                val size = chunk.uint(4)
                val begin = current + 8
                val end = begin + size + (size and 1)
                if (end > limit) return null
                when (chunk.ascii(0)) {
                    "fmt " -> {
                        if (size < 16 || rate > 0) return null
                        val encoding = channel.read(begin, 16) ?: return null
                        val format = encoding.ushort(0)
                        val channels = encoding.ushort(2)
                        rate = encoding.uint(4)
                        alignment = encoding.ushort(12)
                        val bits = encoding.ushort(14)
                        if (format !in setOf(1, 3) || channels !in 1..32 || rate !in 1..768_000 ||
                            bits !in setOf(8, 16, 24, 32, 64) || alignment != channels * bits / 8 ||
                            encoding.uint(8) != rate * alignment) return null
                    }
                    "data" -> {
                        if (dataBytes > 0L) return null
                        dataBytes = size
                    }
                    "LIST" -> if (size in 4L..65_536L) {
                        val data = channel.read(begin, size.toInt()) ?: return null
                        if (data.ascii(0) == "INFO") readWaveTags(data, tags)
                    }
                }
                current = end
            }
            null
        }
    }

    private fun readWaveTags(data: ByteBuffer, tags: MutableMap<String, String>) {
        var pos = 4
        while (pos + 8 <= data.limit()) {
            val size = data.uint(pos + 4)
            if (size > data.limit() - pos - 8) return
            val key = data.ascii(pos)
            if (key in setOf("INAM", "IART", "IPRD", "IALB") && size in 1..2_048) {
                val bytes = ByteArray(size.toInt())
                data.get(pos + 8, bytes)
                cleanTag(bytes.decodeToString().substringBefore('\u0000'))?.let { tags.putIfAbsent(key, it) }
            }
            pos += 8 + size.toInt() + (size.toInt() and 1)
        }
    }
}

private fun FileChannel.read(position: Long, bytes: Int): ByteBuffer? {
    val b = ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN)
    var offset = position
    while (b.hasRemaining()) {
        val n = read(b, offset)
        if (n <= 0) return null
        offset += n
    }
    return b.flip()
}

private fun ByteBuffer.ascii(position: Int): String =
    ByteArray(4).also { get(position, it) }.toString(Charsets.US_ASCII)

private fun ByteBuffer.uint(position: Int): Long = getInt(position).toLong() and 0xFFFF_FFFFL
private fun ByteBuffer.ushort(position: Int): Int = getShort(position).toInt() and 0xFFFF

private fun cleanTag(value: String): String? = value.filterNot(Char::isISOControl).trim().take(512).takeIf(String::isNotBlank)

private val durationLine = Regex("^  Duration: (\\d{2,4}):(\\d{2}):(\\d{2})(?:\\.(\\d{1,3}))?,.*$")
private val tagLine = Regex("^    (title|artist|album_artist|album)\\s*: (.*)$", RegexOption.IGNORE_CASE)
private fun parseDecoderInfo(log: String, mime: String): LocalAudioMetadata? {
    val lines = log.lines()
    val start = lines.indexOfFirst { it.startsWith("Input #0, ") && it.endsWith("from 'fd:':") }
    val stream = lines.indexOfFirst { it.startsWith("  Stream #0:") }
    if (start < 0 || stream <= start || lines.none { it.startsWith("Output #0, null,") }) return null
    val global = lines.subList(start + 1, stream)
    val duration = global.mapNotNull(durationLine::matchEntire).singleOrNull()?.let {
        val (hours, minutes, seconds, fraction) = it.destructured
        val m = minutes.toInt()
        val s = seconds.toInt()
        if (m > 59 || s > 59) null else ((hours.toLong() * 60 + m) * 60 + s) * 1_000 + fraction.padEnd(3, '0').toLong()
    } ?: 0L
    // Ogg/Opus attaches its comments to the first audio stream, whereas MP3 and MP4
    // ordinarily expose them at the container level. Avoid collecting another stream's tags.
    val audioStream = lines.indexOfFirst { it.startsWith("  Stream #0:") && "Audio:" in it }
    val audioTags = if (audioStream < 0) emptyList() else lines.drop(audioStream + 1)
        .takeWhile { it.startsWith("    ") }.map { it.drop(2) }
    val tags = (audioTags + global).mapNotNull { tagLine.matchEntire(it) }.mapNotNull {
        cleanTag(it.groupValues[2])?.let { value -> it.groupValues[1].lowercase(Locale.ROOT) to value }
    }.toMap()
    return LocalAudioMetadata(duration, tags["title"], tags["artist"] ?: tags["album_artist"], tags["album"], mime)
}
