package melox.provider.local

import java.net.URI
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.Locale
import kotlinx.coroutines.CancellationException
import melox.lyrics.LyricsDocument

/** Read-only, bounded candidates belonging to the exact same real directory as an indexed audio file. */
internal object LocalSidecarCandidates {
    private const val MaxFileBytes=4*1024*1024
    private const val MaxCandidates=16

    fun read(location:String,extensions:Set<String>,parse:(String,ByteArray)->LyricsDocument):List<LyricsDocument> {
        val audio=try {
            if(location.startsWith("file:",ignoreCase=true)) Path.of(URI(location)).toAbsolutePath().normalize()
            else {
                if(location.contains("://")) return emptyList()
                Path.of(location).takeIf(Path::isAbsolute)?.normalize() ?: return emptyList()
            }
        } catch(_:Exception){return emptyList()}
        val parent=audio.parent ?: return emptyList()
        if(!Files.isRegularFile(audio,NOFOLLOW_LINKS) || runCatching {audio.toRealPath()}.getOrNull()!=audio) return emptyList()
        val base=audio.fileName.toString().substringBeforeLast('.')
        val candidates=try {
            Files.newDirectoryStream(parent) { entry ->
                val name=entry.fileName.toString()
                val ext=name.substringAfterLast('.',"").lowercase(Locale.ROOT)
                ext in extensions && name.substringBeforeLast('.').equals(base,ignoreCase=true)
            }.use { files -> files.filter { candidate -> Files.isRegularFile(candidate,NOFOLLOW_LINKS) }
                // A plain-text fallback cannot displace an already eligible timed candidate.
                .sortedWith(compareBy<Path> { it.fileName.toString().endsWith(".txt", ignoreCase = true) }
                    .thenBy { it.fileName.toString().lowercase(Locale.ROOT) }.thenBy {it.fileName.toString()})
                .take(MaxCandidates) }
        } catch(_:Exception){return emptyList()}
        return candidates.mapNotNull { eligible ->
            try {
                if(eligible.toRealPath()!=eligible || Files.size(eligible)>MaxFileBytes) return@mapNotNull null
                val data=Files.newInputStream(eligible,NOFOLLOW_LINKS).use { it.readNBytes(MaxFileBytes+1) }
                if(data.size>MaxFileBytes) null
                else parse(eligible.fileName.toString().substringAfterLast('.').lowercase(Locale.ROOT),data)
                    .takeIf {it.lines.isNotEmpty()}
            } catch(e:CancellationException){throw e}
              catch(_:Exception){null}
        }
    }
}
