package melox.provider.local

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Index only the directory the user just chose, never default or other remembered roots. */
internal suspend fun importSelectedLocalDirectory(
    directory: File,
    repository: LocalMusicRepository,
    supports: (File) -> Boolean,
    metadata: (File) -> LocalTrackRecord,
    cover: LocalEmbeddedCover = LocalEmbeddedCover(),
): List<LocalTrackRecord> = withContext(Dispatchers.IO) {
    val selected = directory.toPath().toAbsolutePath().normalize()
    fun Path.isLocal() = !toString().startsWith("\\") && !toString().startsWith("//")
    require(selected.isLocal() && Files.isDirectory(selected, NOFOLLOW_LINKS)) { "请选择本机的有效文件夹" }
    val root = selected.toRealPath()
    require(root.isLocal()) { "请选择本机的有效文件夹" }
    val rootUri = root.toUri().toString()
    val records = mutableListOf<LocalTrackRecord>()
    val context = coroutineContext
    val paths = selectedAudioFiles(root, supports) { context.ensureActive() }.iterator()
    while (paths.hasNext()) {
        context.ensureActive()
        val batch = buildList {
            while (paths.hasNext() && size < 2) add(paths.next())
        }
        records += coroutineScope {
            batch.map { candidate -> async {
                runInterruptible {
                    try {
                        val path = candidate.toRealPath()
                        if (!path.startsWith(root) || !Files.isRegularFile(candidate, NOFOLLOW_LINKS)) null
                        else metadata(path.toFile()).copy(sourceRootUri = rootUri, artworkUri = cover.read(path))
                    } catch (_: java.io.IOException) {
                        null // File disappeared, is unreadable, or was replaced during the scan.
                    }
                }
            } }.awaitAll().filterNotNull()
        }
    }
    coroutineContext.ensureActive()
    repository.transaction {
        val previous = repository.tracks()
        val existing = previous.associateBy(LocalTrackRecord::fileKey)
        val current = records.map { scanned ->
            existing[scanned.fileKey]?.let { old ->
                scanned.copy(
                    isFavorite = old.isFavorite,
                    recognizedNeteaseId = old.recognizedNeteaseId,
                    recognizedTitle = old.recognizedTitle,
                    recognizedArtist = old.recognizedArtist,
                    recognizedAlbum = old.recognizedAlbum,
                    recognizedArtworkUrl = old.recognizedArtworkUrl,
                    cachedLyrics = old.cachedLyrics,
                    durationMs = old.durationMs.takeIf { old.lastModifiedMs == scanned.lastModifiedMs } ?: scanned.durationMs,
                )
            } ?: scanned
        }
        val newKeys = current.mapTo(hashSetOf(), LocalTrackRecord::fileKey)
        repository.replaceTracks(previous.filterNot { it.sourceRootUri == rootUri || it.fileKey in newKeys } + current)
        repository.addScanRoot(LocalScanRoot(root.toString(), LOCAL_EXPLICIT_DIRECTORY))
        current
    }
}

/** Check real paths before opening children, including Windows directory junctions. */
private fun selectedAudioFiles(
    root: Path,
    supports: (File) -> Boolean,
    checkCurrent: () -> Unit,
): Sequence<Path> = sequence {
    val pending = ArrayDeque<Path>().apply { addLast(root) }
    val visited = mutableSetOf<Path>()
    while (pending.isNotEmpty()) {
        checkCurrent()
        val candidate = pending.removeLast()
        if (Files.isSymbolicLink(candidate)) continue
        val real = try { candidate.toRealPath() } catch (_: java.io.IOException) { continue }
        if (!real.startsWith(root)) continue
        if (Files.isDirectory(candidate, NOFOLLOW_LINKS) && visited.add(real)) {
            try {
                Files.newDirectoryStream(real).use { entries ->
                    for (entry in entries) { checkCurrent(); pending.addLast(entry) }
                }
            } catch (_: java.io.IOException) {
                // An inaccessible child must not hide other files inside the selected root.
            } catch (_: java.nio.file.DirectoryIteratorException) {
                // Directory access was revoked during enumeration.
            }
        } else if (Files.isRegularFile(candidate, NOFOLLOW_LINKS) && supports(real.toFile())) yield(real)
    }
}

internal const val LOCAL_EXPLICIT_DIRECTORY = 0x10000
