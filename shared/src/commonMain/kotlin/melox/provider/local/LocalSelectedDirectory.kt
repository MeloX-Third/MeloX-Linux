package melox.provider.local

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.DirectoryStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

/** The selected directory was not read in full, so no change to its library index was made. */
class LocalDirectoryScanIncomplete(cause: Exception) : IOException("The selected music directory could not be read in full", cause)

/** Index only the directory the user just chose, never default or other remembered roots. */
internal suspend fun importSelectedLocalDirectory(
    directory: File,
    repository: LocalMusicRepository,
    supports: (File) -> Boolean,
    metadata: (File) -> LocalTrackRecord,
    cover: LocalEmbeddedCover = LocalEmbeddedCover(),
    openDirectory: (Path) -> DirectoryStream<Path> = { Files.newDirectoryStream(it) },
): List<LocalTrackRecord> = withContext(Dispatchers.IO) {
    val selected = directory.toPath().toAbsolutePath().normalize()
    fun Path.isLocal() = !toString().startsWith("\\") && !toString().startsWith("//")
    require(selected.isLocal()) { "请选择本机的有效文件夹" }
    val context = coroutineContext
    val observations = linkedMapOf<Path, DirectoryObservation>()

    // A successful empty listing means deletion. A failed listing, stat, or read does not.
    // Collect and verify everything before entering the repository write transaction.
    val (root, rootUri, records) = try {
        if (!selected.attributes().isDirectory) throw IOException("The selected directory is no longer a directory")
        val root = selected.toRealPath()
        require(root.isLocal()) { "请选择本机的有效文件夹" }
        val rootUri = root.toUri().toString()
        val previousByUri = repository.tracks().associateBy(LocalTrackRecord::contentUri)
        val records = mutableListOf<LocalTrackRecord>()
        val paths = selectedAudioFiles(root, supports, observations, openDirectory) { context.ensureActive() }.iterator()
        while (paths.hasNext()) {
            context.ensureActive()
            val batch = buildList {
                while (paths.hasNext() && size < 2) add(paths.next())
            }
            records += coroutineScope {
                batch.map { candidate -> async {
                    runInterruptible {
                        if (candidate.toRealPath() != candidate || !candidate.attributes().isRegularFile) {
                            throw IOException("A selected music file changed during the scan")
                        }
                        // An optional metadata decoder can legitimately return no tags. Verify file
                        // readability separately so access errors are not mistaken for missing tags.
                        Files.newInputStream(candidate, NOFOLLOW_LINKS).use { it.read() }
                        metadata(candidate.toFile()).copy(sourceRootUri = rootUri, artworkUri = cover.read(candidate))
                            .let { it.prepareRescanEvidence(previousByUri[it.contentUri]) }
                    }
                } }.awaitAll()
            }
        }
        // If a directory changed after we listed it (including the last file being removed
        // during the scan), retry on a fresh listing instead of publishing a mixed snapshot.
        observations.forEach { (path, observed) ->
            context.ensureActive()
            if (path.toRealPath() != path || path.attributes().directoryObservation() != observed) {
                throw IOException("The selected directory changed during the scan")
            }
        }
        CompleteDirectoryScan(root, rootUri, records)
    } catch (error: DirectoryIteratorException) {
        throw LocalDirectoryScanIncomplete(error)
    } catch (error: IOException) {
        context.ensureActive()
        throw LocalDirectoryScanIncomplete(error)
    } catch (error: SecurityException) {
        throw LocalDirectoryScanIncomplete(error)
    }

    repository.transaction {
        context.ensureActive()
        val previous = repository.tracks()
        val existing = previous.associateBy(LocalTrackRecord::contentUri)
        val current = records.map { it.mergeScannedMetadata(existing[it.contentUri]) }
        val indexedUris = current.mapTo(hashSetOf(), LocalTrackRecord::contentUri)
        val reconciled = previous.filterNot { it.sourceRootUri == rootUri || it.contentUri in indexedUris } + current
        context.ensureActive()
        repository.commitSelectedDirectoryScan(reconciled, LocalScanRoot(root.toString(), LOCAL_EXPLICIT_DIRECTORY))
        current
    }
}

private data class CompleteDirectoryScan(val root: Path, val rootUri: String, val records: List<LocalTrackRecord>)
private data class DirectoryObservation(val creation: FileTime, val lastModified: FileTime, val key: Any?)
private fun Path.attributes() = Files.readAttributes(this, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
private fun BasicFileAttributes.directoryObservation(): DirectoryObservation? =
    if (isDirectory) DirectoryObservation(creationTime(), lastModifiedTime(), fileKey()) else null

/** Check real paths before opening children, including Windows directory junctions. */
private fun selectedAudioFiles(
    root: Path,
    supports: (File) -> Boolean,
    observations: MutableMap<Path, DirectoryObservation>,
    openDirectory: (Path) -> DirectoryStream<Path>,
    checkCurrent: () -> Unit,
): Sequence<Path> = sequence {
    val pending = ArrayDeque<Path>().apply { addLast(root) }
    while (pending.isNotEmpty()) {
        checkCurrent()
        val candidate = pending.removeLast()
        // Error-aware attributes, unlike isDirectory/isRegularFile, distinguish failure from false.
        val attributes = candidate.attributes()
        if (candidate == root && !attributes.isDirectory) throw IOException("The selected directory changed during the scan")
        if (attributes.isSymbolicLink) continue
        val real = candidate.toRealPath()
        if (candidate == root && real != root) throw IOException("The selected directory changed during the scan")
        if (!real.startsWith(root)) continue
        val observed = (if (real == candidate) attributes else real.attributes()).directoryObservation()
        if (observed != null && observations.putIfAbsent(real, observed) == null) {
            openDirectory(real).use { entries ->
                for (entry in entries) { checkCurrent(); pending.addLast(entry) }
            }
        } else if (attributes.isRegularFile && supports(real.toFile())) yield(real)
    }
}

internal const val LOCAL_EXPLICIT_DIRECTORY = 0x10000
