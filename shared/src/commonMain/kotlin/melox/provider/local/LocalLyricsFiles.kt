package melox.provider.local

import melox.lyrics.LrcLyricsParser
import melox.lyrics.LyricLine
import melox.lyrics.LyricTimingKind
import melox.lyrics.LyricifyLyricsParser
import melox.lyrics.LyricSource
import melox.lyrics.LyricsDocument
import melox.lyrics.TtmlLyricsParser
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.CharacterCodingException

/** Local portable plaintext formats only. No account, online fetch, or external package. */
internal object LocalLyricsFiles {
    private fun text(bytes: ByteArray, legacyChinese: Boolean): String {
        val b0=bytes.getOrNull(0)?.toInt()?.and(255)
        val b1=bytes.getOrNull(1)?.toInt()?.and(255)
        val charset=if((b0==0xff && b1==0xfe)||(b0==0xfe && b1==0xff)) Charsets.UTF_16 else Charsets.UTF_8
        fun decode(using: java.nio.charset.Charset) = using.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        return try {
            decode(charset)
        } catch (badEncoding: CharacterCodingException) {
            if (!legacyChinese || charset != Charsets.UTF_8) throw badEncoding
            decode(charset("GB18030"))
        }
    }
    fun read(location:String):LyricsDocument? =
        LocalSidecarCandidates.read(location, setOf("lrc", "ttml", "lys", "lyl", "txt")) { ext, bytes ->
            val decoded = text(bytes, legacyChinese = ext == "lys" || ext == "lyl")
            when (ext) {
                "txt" -> readPlainText(decoded)
                "ttml" -> TtmlLyricsParser.parse(decoded)
                "lys" -> LyricifyLyricsParser.parseSyllable(decoded)
                "lyl" -> LyricifyLyricsParser.parseLines(decoded)
                else -> LrcLyricsParser.parse(decoded)
            }.copy(source = LyricSource.Local, pseudoTimingAllowed = false)
        }.maxWithOrNull(compareBy<LyricsDocument> { !it.isUnsynchronized }
            .thenBy {document->document.lines.count{it.syllables.isNotEmpty()}}
            .thenBy {it.lines.size})

    private val metadataLine = Regex("^\\[(ar|al|ti|by|offset|re|ve|length):[^]\\r\\n]*]$", RegexOption.IGNORE_CASE)
    private val taggedTime = Regex("^\\[\\d{1,4}:\\d{2}(?:[.:]\\d{1,3})?]")
    private const val PlainMaxLines = 20_000
    private const val PlainMaxLineChars = 16_384

    private fun readPlainText(decoded: String): LyricsDocument {
        val empty = LyricsDocument(emptyList(), pseudoTimingAllowed = false)
        if (decoded.any { it.isISOControl() && it != '\r' && it != '\n' && it != '\t' }) return empty
        val content = decoded.lineSequence().map(String::trim).filter { it.isNotEmpty() && !metadataLine.matches(it) }
            .take(PlainMaxLines + 1).toList()
        // Use a timed sidecar extension for timed data: do not fake timestamps in the reader.
        if (content.size > PlainMaxLines || content.any { it.length > PlainMaxLineChars || taggedTime.containsMatchIn(it) }) return empty
        return LyricsDocument(content.map { LyricLine(timeMs = 0L, text = it, timingKind = LyricTimingKind.Untimed) },
            pseudoTimingAllowed = false)
    }
}
