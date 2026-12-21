package melox.download

import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.util.concurrent.CancellationException

/** Copies exclusively from our two offline audio stores. Never moves the original or overwrites any file. */
data class DesktopExportItem(val title: String, val source: File?)
data class DesktopExportResult(val copied: Int, val requested: Int, val folder: File)

object DesktopDownloadExport {
    private val forbidden = Regex("""[\\/:*?"<>|\p{Cc}]""")
    private val devices = Regex("""(?i)^(CON|PRN|AUX|NUL|COM[1-9¹²³]|LPT[1-9¹²³])([.].*)?$""")

    fun copy(items: List<DesktopExportItem>, folder: File, appData: File, active: () -> Unit = {}): DesktopExportResult {
        val parent = folder.toPath().toRealPath()
        val root = appData.toPath().toRealPath()
        if (!Files.isDirectory(parent) || parent.startsWith(root)) throw IOException("Choose an existing folder outside the MeloX data directory.")
        val stores = setOf(root.resolve("melox_downloads"), root.resolve("melox_provider_downloads"))
        var copied = 0
        for (item in items) {
            active()
            try {
                val entered = item.source?.toPath() ?: continue
                val source = entered.toRealPath()
                if (Files.isSymbolicLink(entered) || source.parent !in stores || !Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS) || Files.size(source) == 0L) continue
                val extension = source.fileName.toString().substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)
                // Never export index/credentials/playlist/lyric/artwork as if it were an audio file.
                if (extension !in setOf("mp3","flac","wav","m4a","aac","opus","ogg","oga","aiff","aif","alac","ape","wma","mp4","mka","webm","dsf","dff","audio")) continue
                val sanitized = forbidden.replace(item.title, "_").trim(' ', '.').ifEmpty { "MeloX" }
                val short = String(sanitized.codePoints().limit(40).toArray(), 0, minOf(40, sanitized.codePointCount(0, sanitized.length))).trimEnd(' ', '.').ifBlank { "MeloX" }
                val base = if (devices.matches(short)) "_$short" else short
                for (index in 1..1000) {
                    val filename = if (index == 1) "$base.$extension" else "$base ($index).$extension"
                    val destination = parent.resolve(filename)
                    active()
                    val stream = try {
                        Files.newOutputStream(destination, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
                    } catch (_: FileAlreadyExistsException) { continue }
                    try {
                        stream.use { output ->
                            Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS).use { input ->
                                val buf = ByteArray(65536)
                                while (true) {
                                    active()
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    output.write(buf, 0, n)
                                }
                            }
                        }
                        copied++
                    } catch (e: Throwable) { Files.deleteIfExists(destination); throw e }
                    break
                }
            } catch (e: CancellationException) { throw e }
              catch (_: IOException) { /* Keep earlier successful exports and report the actual tally. */ }
        }
        return DesktopExportResult(copied, items.size, parent.toFile())
    }
}
