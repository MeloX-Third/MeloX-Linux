package melox.provider.local

import melox.lyrics.LyricAccompaniment
import melox.lyrics.LyricAgent
import melox.lyrics.LyricAgentAlignment
import melox.lyrics.LyricLine
import melox.lyrics.LyricSource
import melox.lyrics.LyricSyllable
import melox.lyrics.LyricTimingKind
import melox.lyrics.LyricsDocument
import melox.lyrics.TtmlLyricsParser
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LocalMusicLyricsPersistenceTest {
    @Test fun cachedTtmlRoundTripPreservesBackVocalTimingAndSpeaker() {
        val parsed = localLyricsFixture()
        assertEquals(LyricAgentAlignment.Flipped, parsed.lines.single().agent?.alignment)
        assertEquals(2, parsed.lines.single().accompaniment.single().syllables.size)
        val saved = LocalLyricsCodec.encode(parsed).toString()
        assertEquals(parsed, LocalLyricsCodec.decode(JSONObject(saved)))
        val restored = LocalLyricsCodec.decode(JSONObject(saved)).lines.single().accompaniment.single()
        assertEquals("和声", restored.text)
        assertEquals(listOf(1_500L, 2_250L), restored.syllables.map { it.startTimeMs })
        assertEquals(listOf(2_250L, 3_000L), restored.syllables.map { it.endTimeMs })
        assertEquals(LyricAgentAlignment.Flipped, restored.agent?.alignment)
    }

    @Test fun bothVoicesKeepOptionalTextRolesAndTimingKind() {
        val arrangement = LyricsDocument(listOf(LyricLine(
            timeMs = 1, durationMs = 0, text = "Lead", translation = "首行", romanization = "lead",
            romanizationSyllables = listOf(LyricSyllable("le", 1, 50)), adaptTranslation = true,
            agent = LyricAgent("v1", "Lead"),
            accompaniment = listOf(
                LyricAccompaniment(10, null, "Echo", translation = "回声", romanization = "echo",
                    agent = LyricAgent("v2", "Echo", LyricAgentAlignment.Flipped), timingKind = LyricTimingKind.LineSynchronized),
                LyricAccompaniment(500, 120, "Second", syllables = listOf(LyricSyllable("Se", 500, 530))),
            ),
        )), pseudoTimingAllowed = false)
        assertEquals(arrangement, LocalLyricsCodec.decode(JSONObject(LocalLyricsCodec.encode(arrangement).toString())))
    }

    @Test fun olderCachesReadWithoutMissingAccompanimentOrRole() {
        val older = JSONObject("""{"source":"Local","quality":"LineSynchronized","lines":[{"timeMs":1000,"text":"Old line","translation":"旧行","romanization":"old","syllables":[{"text":"Old","startTimeMs":1100,"endTimeMs":1500}]}]}""")
        val line = LocalLyricsCodec.decode(older).lines.single()
        assertEquals("Old line", line.text)
        assertEquals("旧行", line.translation)
        assertEquals(1500L, line.syllables.single().endTimeMs)
        assertNull(line.agent)
        assertNull(line.durationMs)
        assertTrue(line.accompaniment.isEmpty())
        assertFalse(line.adaptTranslation)
    }

    @Test fun incompatibleFutureFieldsDoNotEraseSupportedVoiceData() {
        val next = JSONObject("""{"lines":[{"text":"Lead","accompaniment":[false,{"text":"Echo","durationMs":null,"agent":{"id":"v2","alignment":"future-role"},"translationLanguage":"ja","timingKind":"future-format"}]}]}""")
        val echo = LocalLyricsCodec.decode(next).lines.single().accompaniment.single()
        assertEquals("Echo", echo.text)
        assertEquals("v2", echo.agent?.id)
        assertEquals(LyricAgentAlignment.Normal, echo.agent?.alignment)
        assertEquals(LyricTimingKind.Precise, echo.timingKind)
        assertNull(echo.durationMs)
    }
}

internal fun localLyricsFixture(): LyricsDocument = TtmlLyricsParser.parse("""
    <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
      <head><metadata><ttm:agent xml:id="v1"/><ttm:agent xml:id="v2"/></metadata></head>
      <body><div><p begin="00:00:01.000" end="00:00:04.000" ttm:agent="v2">
        <span begin="00:00:01.000" end="00:00:02.000">主唱</span>
        <span ttm:role="x-bg" begin="00:00:01.500" end="00:00:03.000">
          <span begin="00:00:01.500" end="00:00:02.250">和</span><span begin="00:00:02.250" end="00:00:03.000">声</span>
        </span>
      </p></div></body>
    </tt>
""".trimIndent()).copy(source = LyricSource.Local)
