package melox.download

import melox.platform.MeloXPreferences
import melox.platform.getPreferences
import melox.platform.meloXDataDir
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale

/** A persistent selection is separate from the one-off export picker and is never used by automatic cache. */
class DesktopManualDownloadFolder(
    private val appData: File = File(meloXDataDir()),
    private val prefs: MeloXPreferences = getPreferences("manual_download_folder"),
) {
    data class Selection(val path: String, val volume: String, val type: String, val identity: String)
    private val forbidden=Regex("""[\\/:*?"<>|\p{Cc}]""")
    private val devices=Regex("""(?i)^(CON|PRN|AUX|NUL|COM[1-9¹²³]|LPT[1-9¹²³])([.].*)?$""")
    private val key="directory"

    fun selected(): Selection? = prefs.getString(key,null)?.let {
        val v=JSONObject(it)
        Selection(v.getString("path"),v.getString("volume"),v.getString("type"),v.getString("identity"))
    }
    fun set(folder: File) {
        val p=folder.toPath().toRealPath()
        val s=identify(p)
        prefs.putString(key,JSONObject().put("path",s.path).put("volume",s.volume).put("type",s.type).put("identity",s.identity).toString())
    }
    fun clear() = prefs.remove(key)

    private fun identify(p: Path): Selection {
        val root=appData.toPath().toRealPath()
        val info=Files.readAttributes(p,BasicFileAttributes::class.java,NOFOLLOW_LINKS)
        if(!info.isDirectory || p.startsWith(root) || !Files.isWritable(p)) throw IOException("下载目录不可用")
        val volume=Files.getFileStore(p)
        // Windows may provide no fileKey; retain the birth time and drive identity as well.
        return Selection(p.toString(),volume.name(),volume.type(),"${info.fileKey()}|${info.creationTime()}")
    }
    private fun validate(s: Selection): Path {
        val recorded=Path.of(s.path)
        if(selected()!=s || recorded.toRealPath(NOFOLLOW_LINKS)!=recorded || recorded.toRealPath()!=recorded ||
            identify(recorded)!=s) throw IOException("下载目录已断开或选择已改变")
        return recorded
    }

    internal fun publishNative(s: Selection, input: File, title: String, expectedBytes: Long, active: () -> Unit): File =
        publish("melox_downloads",s,input,title,expectedBytes,active)

    internal fun publishProvider(s: Selection, input: File, title: String, expectedBytes: Long, active: () -> Unit): File =
        publish("melox_provider_downloads",s,input,title,expectedBytes,active)

    /** Only validated audio from an exact application download store. Never any sidecar, index or user path. */
    private fun publish(store: String, s: Selection, input: File, title: String, expectedBytes: Long, active: () -> Unit): File {
        active()
        val parent=validate(s)
        val root=appData.toPath().toRealPath().resolve(store)
        val source=input.toPath()
        val canonical=source.toRealPath()
        val ext=input.extension.lowercase(Locale.ROOT)
        if(canonical.parent!=root || canonical.parent!=source.toAbsolutePath().normalize().parent ||
            !Files.isRegularFile(source,NOFOLLOW_LINKS) || expectedBytes<=0 || Files.size(canonical)!=expectedBytes)
            throw IOException("不是可发布的原生下载")
        Files.newInputStream(canonical,NOFOLLOW_LINKS).use {
            val header=it.readNBytes(12)
            val signature=header.toString(Charsets.ISO_8859_1)
            val recognized=when(ext) {
                "mp3" -> signature.startsWith("ID3") ||
                    (header.size>=2 && (header[0].toInt() and 255) == 255 && (header[1].toInt() and 224) == 224)
                "flac" -> signature.startsWith("fLaC")
                "wav" -> signature.startsWith("RIFF") && signature.drop(8).startsWith("WAVE")
                "ogg","oga","opus" -> signature.startsWith("OggS")
                "m4a","mp4" -> signature.drop(4).startsWith("ftyp")
                else -> false
            }
            if(!recognized) throw IOException("不支持将这种文件发布到自选目录")
        }

        val cleaned=forbidden.replace(title,"_").trim(' ','.').ifBlank {"MeloX"}
        val cps=cleaned.codePoints().limit(60).toArray()
        val stem=String(cps,0,cps.size).trimEnd(' ','.').ifBlank {"MeloX"}.let { if(devices.matches(it)) "_$it" else it }
        val stage=Files.createTempFile(parent,".melox-download-",".part")
        fun attrs()=Files.readAttributes(stage,BasicFileAttributes::class.java,NOFOLLOW_LINKS)
        val created=attrs()
        fun owned(info:BasicFileAttributes)=info.isRegularFile && created.fileKey()==info.fileKey() &&
            created.creationTime()==info.creationTime()
        try {
            Files.newOutputStream(stage,WRITE,TRUNCATE_EXISTING,NOFOLLOW_LINKS).buffered().use { out ->
                Files.newInputStream(canonical,NOFOLLOW_LINKS).use { src ->
                    val buffer=ByteArray(64*1024); var total=0L
                    while(true) {
                        active()
                        val n=src.read(buffer)
                        if(n<0) break
                        total+=n
                        if(total>expectedBytes) throw IOException("下载原件发生变化")
                        out.write(buffer,0,n)
                    }
                    if(total!=expectedBytes) throw IOException("下载原件不完整")
                }
            }
            // A hard link publishes finished bytes atomically, refuses existing names and never uses replace-existing.
            // Unsupported filesystems fail closed; the original remains private and usable.
            for(n in 1..1000) {
                active(); validate(s)
                val info=attrs()
                if(!owned(info) || info.size()!=expectedBytes) throw IOException("暂存文件已改变")
                val name=if(n==1) "$stem.$ext" else "$stem ($n).$ext"
                val target=parent.resolve(name)
                try { Files.createLink(target,stage); return target.toFile() }
                catch(_:FileAlreadyExistsException) { continue }
            }
            throw IOException("无法分配一个未占用的文件名")
        } finally {
            // Only our random staging name; never a published file or an existing user filename.
            runCatching { if(identify(parent)==s && owned(attrs())) Files.deleteIfExists(stage) }
        }
    }
}
