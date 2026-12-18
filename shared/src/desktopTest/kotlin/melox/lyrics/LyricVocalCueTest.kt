package melox.lyrics

import kotlin.test.*

class LyricVocalCueTest {
    @Test fun orderingUsesFirstAudibleWordNotContainerStart() {
        val lead = LyricLine(600, 8000, "main", listOf(
            LyricSyllable(" ", 10, 400), LyricSyllable("main", 2000, 2600),
        ))
        val anticipation = LyricAccompaniment(2100, 1900, "early", listOf(
            LyricSyllable("early", 1300, 2090),
        ))
        val next = LyricAccompaniment(400, 5600, "late", listOf(
            LyricSyllable(" ", 10, 300), LyricSyllable("late", 2800, 4100),
        ))
        assertTrue(LyricVocalCue.build(anticipation, lead).startsBeforeLead)
        assertFalse(LyricVocalCue.build(next, lead).startsBeforeLead)
        val simultaneous = next.copy(syllables = listOf(LyricSyllable("late", 2000, 4100)))
        assertFalse(LyricVocalCue.build(simultaneous, lead).startsBeforeLead)
        assertEquals(2000L, lead.authoredVocalOnsetMs())
    }

    @Test fun phaseAndLastWordSurviveTooShortDeclaredDurationThenExit() {
        val lead = LyricLine(2000, 600, "main", listOf(LyricSyllable("main", 2000, 2600)))
        val vocal = LyricAccompaniment(2700, 210, "late word", listOf(
            LyricSyllable("late ", 3000, 3350), LyricSyllable("word", 3350, 4900),
        ), translation = "translated")
        val cue = LyricVocalCue.build(vocal, lead)
        assertEquals(3000L, cue.startMs)
        assertEquals(4900L, cue.endMs)
        assertEquals(LyricVocalPhase.Hidden, cue.phaseAt(2399))
        assertEquals(LyricVocalPhase.Preview, cue.phaseAt(2400))
        assertEquals(LyricVocalPhase.Preview, cue.phaseAt(2999))
        assertEquals(LyricVocalPhase.Singing, cue.phaseAt(3000))
        assertEquals(LyricVocalPhase.Singing, cue.phaseAt(4899))
        assertEquals(LyricVocalPhase.Tail, cue.phaseAt(4900))
        assertEquals(LyricVocalPhase.Tail, cue.phaseAt(5500))
        assertEquals(LyricVocalPhase.Hidden, cue.phaseAt(5501))
        assertEquals("translated", cue.display.translation)
        assertEquals(4900L, LyricTimelineProcessor.accompanimentEndMs(vocal))
        assertEquals(LyricVocalPhase.Preview, cue.phaseAt(2600)) // backward seek
    }

    @Test fun optionalBracketsAndSymbolsDoNotDestroyAuthoredWordTimes() {
        val lead = LyricLine(5000, text = "main")
        val voice = LyricAccompaniment(2000, text = "（ah (mid) oh）",
            syllables = listOf(LyricSyllable("（", 1900, 2100), LyricSyllable("ah ", 2200, 2300),
                LyricSyllable("(mid) ", 2300, 2800), LyricSyllable("oh）", 2800, 3200)))
        val cue = LyricVocalCue.build(voice, lead)
        assertEquals("ah (mid) oh", cue.display.text)
        assertEquals(listOf("ah ", "(mid) ", "oh"), cue.display.syllables.map { it.text })
        assertEquals(listOf(2200L to 2300L, 2300L to 2800L, 2800L to 3200L),
            cue.display.syllables.map { it.startTimeMs to it.endTimeMs })
        assertEquals(2200L, cue.startMs)
        assertEquals(3200L, cue.endMs)
        assertEquals("word", LyricVocalCue.build(voice.copy(text = "(word)",
            syllables = listOf(LyricSyllable("(word)", 2100, 2300))), lead).display.syllables.single().text)
    }

    @Test fun leadStopsOnItsOwnLastWordWhileFollowingVocalRemainsActive() {
        val vocal = LyricAccompaniment(1800, 210, "tail", listOf(LyricSyllable("tail", 3100, 5700)))
        val lead = LyricLine(0, 5900, "main", listOf(LyricSyllable("main", 2100, 2600)),
            accompaniment = listOf(vocal))
        val other = LyricLine(4200, 800, "next", listOf(LyricSyllable("next", 4200, 4800)))
        val d = LyricsDocument(listOf(lead, other))
        assertTrue(LyricTimelineProcessor.activeTimedLineIndexes(d, 1900).isEmpty())
        assertEquals(setOf(0), LyricTimelineProcessor.activeTimedLineIndexes(d, 2500))
        assertEquals(setOf(1), LyricTimelineProcessor.activeTimedLineIndexes(d, 4500))
        assertTrue(LyricTimelineProcessor.accompanimentIsActive(vocal, 4500))
        assertEquals(5700L, LyricTimelineProcessor.nextEventTimeMs(d, 5200))
    }

    @Test fun untimedAndInvalidWordsFallbackWithoutOverflow() {
        val lead = LyricLine(5000, text="main")
        val bad = LyricAccompaniment(1000, null, "fallback",
            listOf(LyricSyllable(" ", 10, 900), LyricSyllable("x", -5, 500), LyricSyllable("y", 14, 14)))
        val cue = LyricVocalCue.build(bad, lead)
        assertEquals(1000L,cue.startMs); assertEquals(1001L,cue.endMs)
        assertTrue(cue.display.syllables.isEmpty()); assertTrue(cue.startsBeforeLead)
        val huge = LyricVocalCue.build(bad.copy(timeMs=Long.MAX_VALUE-1L,durationMs=Long.MAX_VALUE),lead)
        assertEquals(Long.MAX_VALUE,huge.endMs)
        assertEquals(LyricVocalPhase.Singing,huge.phaseAt(Long.MAX_VALUE-1L))
    }
}
