package melox.lyrics

import melox.settings.MeloXSettingsPreferences
import melox.settings.MeloXSettingsRuntime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ParenthesizedBackingVocalsTest {
    @Test fun localLrcVoicesPreserveOriginalEndsAndDoNotCreateAFakeInstrumentalGap() {
        val source = LrcLyricsParser.parse("""
            [00:01.00]Lead verse
            [00:03.00](First backing)
            [00:06.00]（Second backing）
            [00:10.00]Next verse
        """.trimIndent(), "[00:03.00]First caption\n[00:06.00]Second caption")
        val display = source.withParenthesizedBackingVocals()
        assertEquals(listOf("Lead verse", "Next verse"), display.lines.map { it.text })
        val lead = display.lines.first()
        assertEquals(listOf("First backing", "Second backing"), lead.accompaniment.map { it.text })
        assertEquals(listOf("First caption", "Second caption"), lead.accompaniment.map { it.translation })
        assertEquals(listOf(3_000L, 6_000L), lead.accompaniment.map { it.timeMs })
        assertEquals(listOf(6_000L, 10_000L), lead.accompaniment.map(LyricTimelineProcessor::accompanimentEndMs))
        assertTrue(MeloXLyricPresentation.interludes(display.lines).none { it.startTimeMs in 3_000L..9_999L })
        assertFalse(display.pseudoTimingAllowed)
        assertEquals(4, source.lines.size)
        assertTrue(source.lines.all { it.accompaniment.isEmpty() })
        assertSame(display, display.withParenthesizedBackingVocals())
    }

    @Test fun authoredLocalWordsShiftWithinBackingClockAndDoNotLightTheLead() {
        val speaker = LyricAgent("fixture", "Lead", LyricAgentAlignment.Flipped)
        val doc = LyricsDocument(listOf(
            LyricLine(1_000, 1_500, "Lead", listOf(LyricSyllable("Lead", 1_000L, 2_500L)), agent = speaker),
            LyricLine(3_000, 2_000, "（Back voice）", listOf(
                LyricSyllable("（Back ", 3_100L, 3_900L),
                LyricSyllable("voice）", 3_950L, 5_000L)),
                translation = "Voice translation", romanization = "Voice reading"),
            LyricLine(6_000, 2_000, "Next"),
        ))
        val display = doc.withParenthesizedBackingVocals()
        val row = display.lines.first()
        val cue = LyricVocalCue.build(row.accompaniment.single(), row)
        assertEquals("Back voice", cue.display.text)
        assertEquals(speaker, cue.display.agent)
        assertEquals(listOf(LyricSyllable("Back ", 2_600L, 3_400L), LyricSyllable("voice", 3_450L, 4_500L)), cue.display.syllables)
        assertEquals("Voice translation", cue.display.translation)
        assertEquals("Voice reading", row.accompaniment.single().romanization)
        assertEquals(5_000L, cue.endMs)
        assertEquals(LyricVocalPhase.Hidden, cue.phaseAt(1_900L))
        assertEquals(LyricVocalPhase.Preview, cue.phaseAt(2_500L))
        assertEquals(LyricVocalPhase.Singing, cue.phaseAt(3_600L))
        assertEquals(LyricVocalPhase.Tail, cue.phaseAt(5_200L))
        assertEquals(LyricVocalPhase.Hidden, cue.phaseAt(5_601L))
        assertEquals(emptySet(), LyricTimelineProcessor.activeTimedLineIndexes(display, 3_600L))
        assertEquals(1, display.highlightedIndex(6_000L))
    }

    @Test fun punctuationOrTimedAuthoredAccompanimentAreNotConsumed() {
        val named = LyricAccompaniment(9_000L, 400L, "Authored harmony")
        val doc = LyricsDocument(listOf(
            LyricLine(1_000, 300, "(Opening)"),
            LyricLine(2_000, 200, "Main (aside)"),
            LyricLine(3_000, 200, "(Many) (phrases)"),
            LyricLine(4_000, 200, "（Mismatch)"),
            LyricLine(5_000, 200, "(Nested (aside))"),
            LyricLine(6_000, 200, "（）"),
            LyricLine(8_000, 1_000, "(Authored)", accompaniment = listOf(named)),
        ))
        assertSame(doc, doc.withParenthesizedBackingVocals())
        assertEquals(named, doc.lines.last().accompaniment.single())
    }

    @Test fun invalidWindowAndExistingVoiceStayIntactAndTheTransformIsIdempotent() {
        val parent = LyricLine(1_000L, 3_000L, "Lead")
        val noRoom = LyricsDocument(listOf(parent, LyricLine(2_000L, 1_000L, "(Too early)")))
        assertSame(noRoom, noRoom.withParenthesizedBackingVocals())
        val exact = LyricsDocument(listOf(
            parent,
            LyricLine(4_500L, 2_000L, "(First)"),
            LyricLine(5_000L, 1_000L, "(Cannot overlap first)"),
            LyricLine(7_000L, 700L, "Lead again"),
        )).withParenthesizedBackingVocals()
        assertEquals(listOf("Lead", "(Cannot overlap first)", "Lead again"), exact.lines.map { it.text })
        assertSame(exact, exact.withParenthesizedBackingVocals())
    }

    @Test fun textWithoutATimelineDoesNotAcquireOneAndExtremeTimesDoNotOverflow() {
        val static = LyricsDocument(listOf(LyricLine(0, null, "Poem"), LyricLine(0, null, "(Echo)")))
        assertSame(static, static.withParenthesizedBackingVocals())
        val giant = LyricsDocument(listOf(
            LyricLine(Long.MAX_VALUE - 1000L, 100L, "Lead"),
            LyricLine(Long.MAX_VALUE - 500L, 10_000L, "(End)")
        )).withParenthesizedBackingVocals()
        val vocal = assertNotNull(giant.lines.first().accompaniment.singleOrNull())
        assertEquals(Long.MAX_VALUE, LyricTimelineProcessor.accompanimentEndMs(vocal))
        assertEquals(900L, vocal.durationMs)
    }

    @Test fun settingIsIndependentOfWordTimingTranslationAndReducedMotionAndRestores() {
        val backing = "lyrics_qq_bracket_backing"
        val old = MeloXSettingsPreferences.boolean(backing, false)
        val translation = MeloXSettingsRuntime.showLyricTranslation
        val words = MeloXSettingsRuntime.lyricWordByWordEnabled
        val reduced = MeloXSettingsRuntime.lyricReduceMotion
        try {
            MeloXSettingsPreferences.setBoolean(backing, true)
            assertTrue(MeloXSettingsPreferences.boolean(backing, false))
            assertTrue(MeloXSettingsRuntime.qqBracketBackingVocals)
            assertEquals(translation, MeloXSettingsRuntime.showLyricTranslation)
            assertEquals(words, MeloXSettingsRuntime.lyricWordByWordEnabled)
            assertEquals(reduced, MeloXSettingsRuntime.lyricReduceMotion)
            MeloXSettingsPreferences.setBoolean(backing, false)
            assertFalse(MeloXSettingsRuntime.qqBracketBackingVocals)
        } finally {
            MeloXSettingsPreferences.setBoolean(backing, old)
        }
    }
}
