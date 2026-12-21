package melox.lyrics

import kotlin.test.*

class LyricTimelineProcessorTest {
    @Test fun accompanimentParagraphFocusUsesVocalOnsetsAndLeadSyllableEnd() {
        val line = LyricLine(
            timeMs = 0,
            durationMs = 5_000,
            text = "lead",
            syllables = listOf(LyricSyllable("lead", 1_000, 2_000)),
            accompaniment = listOf(LyricAccompaniment(
                timeMs = 0,
                durationMs = 5_000,
                text = "background",
                syllables = listOf(LyricSyllable("background", 500, 4_000)),
            )),
        )
        val document = LyricsDocument(listOf(line))
        assertTrue(LyricTimelineProcessor.activeTimedLineIndexes(document, 800).isEmpty())
        assertEquals(setOf(0), LyricTimelineProcessor.activeTimedLineIndexes(document, 1_000))
        assertEquals(setOf(0), LyricTimelineProcessor.activeTimedLineIndexes(document, 1_999))
        assertTrue(LyricTimelineProcessor.activeTimedLineIndexes(document, 2_000).isEmpty())
        assertEquals(1_000L, LyricTimelineProcessor.nextEventTimeMs(document, 800))
        assertEquals(2_000L, LyricTimelineProcessor.nextEventTimeMs(document, 1_500))
        assertTrue(LyricTimelineProcessor.accompanimentIsActive(line.accompaniment.single(), 800))
        assertTrue(LyricTimelineProcessor.accompanimentIsActive(line.accompaniment.single(), 4_500))
        assertEquals(5_000L, LyricTimelineProcessor.nextEventTimeMs(document, 4_500))
        assertFalse(LyricTimelineProcessor.accompanimentIsActive(line.accompaniment.single(), 5_000))
    }

    @Test fun lineWithoutAccompanimentKeepsItsAuthoredStart() {
        val document = LyricsDocument(listOf(LyricLine(
            timeMs = 1_000,
            durationMs = 1_000,
            text = "line",
            syllables = listOf(LyricSyllable("line", 1_200, 1_800)),
        )))
        assertEquals(setOf(0), LyricTimelineProcessor.activeTimedLineIndexes(document, 1_000))
        assertTrue(LyricTimelineProcessor.activeTimedLineIndexes(document, 2_000).isEmpty())
    }
}
