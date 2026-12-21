package melox.diagnostics

import melox.MeloXBuildConfig
import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

data class MeloXLogExportResult(
    val lineCount: Int,
    val outputFile: File? = null,
)

data class MeloXLogDeviceInfo(
    val androidVersion: String,
    val phoneModel: String,
    val systemVersion: String,
    val loggedMusicSources: List<String>,
)

/** A frozen, already-redacted, current-process review; neither a live stream nor a file read. */
class MeloXLogReview internal constructor(
    val entries: List<String>,
    val retainedEntries: Int,
    val truncated: Boolean,
)

class MeloXLogDestinationExistsException(cause: FileAlreadyExistsException) : IOException(cause)

object MeloXLogExporter {
    const val PreviewBudgetBytes = 96 * 1024

    fun collectDeviceInfo(): MeloXLogDeviceInfo = MeloXLogDeviceInfo(
        androidVersion = "${System.getProperty("os.version").orEmpty()} (Desktop JVM)",
        phoneModel = "${System.getProperty("os.name").orEmpty()} ${System.getProperty("os.arch").orEmpty()}".trim(),
        systemVersion = System.getProperty("os.name").orEmpty(),
        loggedMusicSources = emptyList(), // Diagnostic review does not probe accounts.
    )

    fun previewRecentLogs(): MeloXLogReview = MeloXProcessLogs.reviewSnapshot(PreviewBudgetBytes)

    fun exportRecentLogs(
        outputFile: File,
        deviceInfo: MeloXLogDeviceInfo = collectDeviceInfo(),
    ): MeloXLogExportResult = exportReviewedLogs(outputFile, previewRecentLogs(), deviceInfo)

    /** Export the exact entries already shown, not a new snapshot after the chooser closes. */
    fun exportReviewedLogs(
        outputFile: File,
        review: MeloXLogReview,
        deviceInfo: MeloXLogDeviceInfo = collectDeviceInfo(),
    ): MeloXLogExportResult {
        val content = buildString {
            appendLine("MeloX Desktop diagnostics")
            appendLine("Scope: reviewed, redacted entries from this MeloX process only.")
            appendLine("Platform: ${MeloXProcessLogs.redact(deviceInfo.phoneModel).take(160)}")
            appendLine("Build: ${MeloXBuildConfig.BUILD_COMMIT}")
            appendLine("Entries: ${review.entries.size} / ${review.retainedEntries}")
            if (review.truncated) appendLine("Earlier or long entries were shortened or omitted.")
            appendLine()
            if (review.entries.isEmpty()) appendLine("(No current-process entries)")
            else review.entries.forEach { appendLine(it) }
        }
        writeNewFile(outputFile, content)
        return MeloXLogExportResult(review.entries.size, outputFile)
    }

    private fun writeNewFile(file: File, content: String) {
        val target = file.toPath().toAbsolutePath().normalize()
        if (Files.exists(target, NOFOLLOW_LINKS)) throw MeloXLogDestinationExistsException(FileAlreadyExistsException(target.toString()))
        val parent = target.parent ?: throw IOException("Invalid diagnostic export destination")
        if (!Files.isDirectory(parent, NOFOLLOW_LINKS)) throw IOException("The selected directory is unavailable")
        val temporary = Files.createTempFile(parent, ".melox-logs-", ".tmp")
        try {
            Files.writeString(temporary, content, Charsets.UTF_8)
            try {
                Files.createLink(target, temporary)
            } catch (existing: FileAlreadyExistsException) {
                throw existing
            } catch (unsupported: UnsupportedOperationException) {
                // No portable atomic no-overwrite fallback. A streamed copy could leave a partial
                // final path and deleting it on failure could delete somebody else's replacement.
                throw IOException("The selected directory cannot publish a complete diagnostic file safely", unsupported)
            }
        } catch (existing: FileAlreadyExistsException) {
            throw MeloXLogDestinationExistsException(existing)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }
}
