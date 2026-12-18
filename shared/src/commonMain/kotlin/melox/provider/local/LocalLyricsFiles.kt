package melox.provider.local

import melox.lyrics.LrcLyricsParser
import melox.lyrics.LyricSource
import melox.lyrics.LyricsDocument
import melox.lyrics.TtmlLyricsParser
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** Local portable plaintext formats only. No account, online fetch, or external package. */
internal object LocalLyricsFiles {
    private fun text(bytes:ByteArray):String {
        val b0=bytes.getOrNull(0)?.toInt()?.and(255)
        val b1=bytes.getOrNull(1)?.toInt()?.and(255)
        val charset=if((b0==0xff && b1==0xfe)||(b0==0xfe && b1==0xff)) Charsets.UTF_16 else Charsets.UTF_8
        return charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
    }
    fun read(location:String):LyricsDocument? =
        LocalSidecarCandidates.read(location,setOf("lrc","ttml")) { ext, bytes ->
            val decoded=text(bytes)
            (if(ext=="ttml") TtmlLyricsParser.parse(decoded) else LrcLyricsParser.parse(decoded))
                .copy(source=LyricSource.Local,pseudoTimingAllowed=false)
        }.maxWithOrNull(compareBy<LyricsDocument> {document->document.lines.count{it.syllables.isNotEmpty()}}
            .thenBy {it.lines.size})
}
