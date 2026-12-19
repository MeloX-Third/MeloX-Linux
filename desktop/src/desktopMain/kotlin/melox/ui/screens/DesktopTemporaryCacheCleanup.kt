package melox.ui.screens

import java.io.IOException
import java.nio.file.FileStore
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes

/** Fixed app cache only: never follows links, and never falls back to unanchored recursive deletion. */
internal object DesktopTemporaryCacheCleanup {
    data class Result(val removedFiles: Int = 0, val skipped: Boolean = false)

    fun clear(appData: Path): Result {
        val data = appData.toAbsolutePath().normalize()
        val target = data.resolve("cache").resolve("automix_analysis")
        val root = data.root ?: return Result(skipped = true)
        val counts = Counts()
        try {
            Files.newDirectoryStream(root).use { opened ->
                if (opened !is SecureDirectoryStream<Path>) {
                    // In particular the standard Windows provider does not expose secure relative
                    // directory handles here. Do not emulate them with a check-then-delete walk.
                    return Result(skipped = true)
                }
                descend(opened, root, target.iterator().asSequence().toList(), counts)
            }
        } catch (_: NoSuchFileException) {
            // A wholly absent cache has nothing to clear.
        } catch (_: IOException) {
            counts.skipped = true
        } catch (_: SecurityException) {
            counts.skipped = true
        } catch (_: UnsupportedOperationException) {
            counts.skipped = true
        } catch (_: java.nio.file.DirectoryIteratorException) {
            counts.skipped = true
        }
        return Result(counts.removed, counts.skipped)
    }

    private class Counts(var removed: Int = 0, var skipped: Boolean = false)

    private fun descend(owner: SecureDirectoryStream<Path>, path: Path, parts: List<Path>, counts: Counts) {
        if (parts.isEmpty()) {
            if (!sameDirectory(owner, path)) { counts.skipped = true; return }
            purge(owner, path, Files.getFileStore(path), counts, 0)
            return
        }
        val name = parts.first()
        val child = path.resolve(name)
        val attributes = owner.attributes(name)
        if (!attributes.isDirectory || attributes.isSymbolicLink || child.toRealPath() != child) {
            counts.skipped = true
            return
        }
        owner.newDirectoryStream(name, NOFOLLOW_LINKS).use {
            if (it.selfAttributes().fileKey() != attributes.fileKey()) { counts.skipped = true; return }
            descend(it, child, parts.drop(1), counts)
        }
    }

    private fun purge(owner: SecureDirectoryStream<Path>, path: Path, store: FileStore, counts: Counts, level: Int) {
        if (level >= 64) { counts.skipped = true; return }
        for (entry in owner) {
            val name = entry.fileName
            val child = path.resolve(name)
            try {
                if (!sameDirectory(owner, path)) { counts.skipped = true; return }
                val info = owner.attributes(name)
                if (info.isSymbolicLink || child.toRealPath() != child || Files.getFileStore(child) != store ||
                    info.fileKey() == null) {
                    counts.skipped = true
                    continue
                }
                when {
                    info.isDirectory -> {
                        // A nested result is independent: any uncertain child keeps its containing folder.
                        val nested = Counts()
                        owner.newDirectoryStream(name, NOFOLLOW_LINKS).use { opened ->
                            if (opened.selfAttributes().fileKey() == info.fileKey()) purge(opened, child, store, nested, level + 1)
                            else nested.skipped = true
                        }
                        counts.removed += nested.removed
                        if (nested.skipped || !sameDirectory(owner, path) || owner.attributes(name).fileKey() != info.fileKey()) {
                            counts.skipped = true
                        } else owner.deleteDirectory(name)
                    }
                    info.isRegularFile && owner.attributes(name).fileKey() == info.fileKey() -> {
                        // Unlink a leaf through the anchored handle, never through an absolute parent.
                        owner.deleteFile(name)
                        counts.removed++
                    }
                    else -> counts.skipped = true
                }
            } catch (_: IOException) {
                counts.skipped = true
            } catch (_: SecurityException) {
                counts.skipped = true
            } catch (_: UnsupportedOperationException) {
                counts.skipped = true
            } catch (_: java.nio.file.DirectoryIteratorException) {
                counts.skipped = true
            }
        }
    }

    private fun sameDirectory(owner: SecureDirectoryStream<Path>, path: Path): Boolean {
        val pinned = owner.selfAttributes()
        val current = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        return current.isDirectory && !current.isSymbolicLink && pinned.fileKey() != null &&
            current.fileKey() == pinned.fileKey() && path.toRealPath() == path
    }

    private fun SecureDirectoryStream<Path>.selfAttributes() =
        getFileAttributeView(BasicFileAttributeView::class.java)?.readAttributes()
            ?: throw IOException("Safe cache attributes are unavailable")

    private fun SecureDirectoryStream<Path>.attributes(name: Path) =
        getFileAttributeView(name, BasicFileAttributeView::class.java, NOFOLLOW_LINKS)?.readAttributes()
            ?: throw IOException("Safe cache attributes are unavailable")
}
