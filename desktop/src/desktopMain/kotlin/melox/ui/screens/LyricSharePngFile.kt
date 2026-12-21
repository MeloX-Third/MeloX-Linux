package melox.ui.screens

import java.awt.image.BufferedImage
import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import javax.imageio.ImageIO

/** Save only a new PNG. Choosing an existing name is not approval to replace that file. */
internal fun writeNewLyricSharePng(image: BufferedImage, destination: File) {
    val target = destination.toPath().toAbsolutePath().normalize()
    if (Files.exists(target, NOFOLLOW_LINKS)) throw IOException("已有同名文件，请换个名字", FileAlreadyExistsException(target.toString()))
    val temporary = Files.createTempFile(target.parent, ".melox-lyrics-", ".png")
    try {
        check(ImageIO.write(image, "png", temporary.toFile())) { "PNG 编码失败" }
        try {
            // Most local filesystems can publish the already complete file without a clobber race.
            Files.createLink(target, temporary)
        } catch (already: FileAlreadyExistsException) {
            throw already
        } catch (_: UnsupportedOperationException) {
            Files.copy(temporary, target)
        } catch (_: FileSystemException) {
            // Some removable filesystems cannot link; copy still does not permit replacement.
            Files.copy(temporary, target)
        }
    } catch (already: FileAlreadyExistsException) {
        throw IOException("已有同名文件，请换个名字", already)
    } finally {
        Files.deleteIfExists(temporary)
    }
}
