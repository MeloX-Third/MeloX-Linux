package melox.provider.local

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import melox.platform.meloXDataDir
import java.io.File
import java.security.MessageDigest

class LocalMediaScanner(
    private val repository: LocalMusicRepository = LocalMusicRepository(),
) {
    private val audioExtensions = setOf("mp3", "flac", "m4a", "aac", "ogg", "opus", "wav", "wma")

    /** Called only after the user accepts the picker in Local Library → Songs. */
    suspend fun importSelectedDirectory(directory: File): List<LocalTrackRecord> =
        importSelectedLocalDirectory(directory, repository, { it.extension.lowercase() in audioExtensions }, ::scanFile)

    suspend fun scanAll(): List<LocalTrackRecord> = withContext(Dispatchers.IO) {
        val savedRoots = repository.scanRoots()
        val roots = savedRoots.filterNot { it.persistedFlags and LOCAL_EXPLICIT_DIRECTORY != 0 }.mapNotNull { root ->
            File(root.uri.removePrefix("file://")).takeIf(File::isDirectory)
        } + listOf(defaultMusicDirectory())
        val importedRootUris = savedRoots.filter { it.persistedFlags and LOCAL_EXPLICIT_DIRECTORY != 0 }
            .mapTo(hashSetOf()) { File(it.uri).toPath().toUri().toString() }
        val previous = repository.tracks().associateBy(LocalTrackRecord::contentUri)
        val scanned = roots.flatMap { scanDirectory(it) }.distinctBy(LocalTrackRecord::contentUri).map { record ->
            record.prepareRescanEvidence(previous[record.contentUri])
        }.map { record ->
            val preview = record.mergeScannedMetadata(previous[record.contentUri])
            record.copy(durationMs = preview.durationMs.takeIf { it > 0L } ?: probeDurationMs(record))
        }
        repository.transaction {
            val latest = repository.tracks()
            val imported = latest.filter { it.sourceRootUri in importedRootUris }
            val byUri = latest.associateBy(LocalTrackRecord::contentUri)
            val retained = imported.mapTo(hashSetOf(), LocalTrackRecord::contentUri)
            val result = imported + scanned.filterNot { it.contentUri in retained }
                .map { it.mergeScannedMetadata(byUri[it.contentUri]) }
            repository.replaceScannedTracks(result)
            result
        }
    }

    private fun defaultMusicDirectory(): File =
        File(meloXDataDir(), "music").takeIf(File::isDirectory) ?: File(System.getProperty("user.home"), "Music")

    /** Read Duration from the bundled FFmpeg so desktop playback can show and seek real time. */
    private fun probeDurationMs(record: LocalTrackRecord): Long {
        val command = melox.player.FfmpegLocator.command()
        if (command.isEmpty()) return 0L
        val file = runCatching {
            when {
                record.contentUri.startsWith("file:", true) -> File(java.net.URI(record.contentUri))
                record.contentUri.contains("://") -> null
                else -> File(record.contentUri)
            }
        }.getOrNull()
        if (file == null || !file.isFile) return 0L
        return runCatching {
            val process = ProcessBuilder(command + listOf("-hide_banner", "-i", file.absolutePath, "-t", "0.01", "-f", "null", "-"))
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            if (!process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) {
                process.destroyForcibly()
                return 0L
            }
            Regex("""Duration:\s*(\d+):(\d+):(\d+(?:\.\d+)?)""").find(output)?.let { match ->
                val (hours, minutes, seconds) = match.destructured
                val totalMs = (hours.toLong() * 3600 + minutes.toLong() * 60) * 1000 + (seconds.toDouble() * 1000).toLong()
                totalMs.takeIf { it > 0L }
            } ?: 0L
        }.getOrDefault(0L)
    }

    private fun scanDirectory(directory: File): List<LocalTrackRecord> = buildList {
        val children = runCatching { directory.listFiles()?.toList() }.getOrNull().orEmpty()
        children.forEach { child ->
            when {
                child.isDirectory -> addAll(scanDirectory(child))
                child.isFile && child.extension.lowercase() in audioExtensions -> {
                    runCatching { scanFile(child) }.getOrNull()?.let(::add)
                }
            }
        }
    }

    private fun scanFile(file: File): LocalTrackRecord {
        val baseName = file.nameWithoutExtension
        val (artist, title) = splitFileName(baseName)
        val disk = localDiskStamp(file.toPath())
        return LocalTrackRecord(
            fileKey = fileKey(file, disk),
            contentUri = file.toURI().toString(),
            displayName = file.name,
            title = title,
            artist = artist,
            album = file.parentFile?.name.orEmpty(),
            durationMs = 0L,
            mimeType = "audio/${file.extension.lowercase()}",
            sizeBytes = disk.size,
            lastModifiedMs = disk.modifiedMs,
            fileObjectKey = disk.objectKey,
            fileModifiedStamp = disk.modifiedStamp,
            sourceRootUri = file.toURI().toString(),
        )
    }

    private fun splitFileName(baseName: String): Pair<String, String> {
        val dash = baseName.indexOf(" - ")
        return if (dash > 0) {
            baseName.substring(0, dash).trim() to baseName.substring(dash + 3).trim()
        } else {
            "" to baseName.trim()
        }
    }

    private fun fileKey(file: File, disk: LocalDiskStamp): String = MessageDigest.getInstance("SHA-256")
        // New objects must not re-use the old path+length key once its former row has gone.
        // A matching existing row still keeps the user's established key in mergeScannedMetadata.
        .digest("indexed-local-v2:\n${file.absolutePath}\n${disk.size}\n${disk.objectKey.orEmpty()}\n${disk.modifiedStamp}".toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
        .take(24)
}
