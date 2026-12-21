package melox.autosync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import melox.lyrics.LrcLyricsParser
import org.json.JSONObject

/** Synthetic timing vectors only; a green result does not qualify an acoustic model. */
class EnglishTimingContractTest {
    private fun frame(value: Int) = CtcForcedAligner.logSoftmax(FloatArray(32) { if (it == value) 9f else -9f })
    private val vocabulary get() = LocalCtcWords.vocabulary(
        JSONObject((listOf("<pad>", "<s>", "</s>", "<unk>", "|") + ('A'..'Z').map(Char::toString) + "'")
            .withIndex().associate { it.value to it.index }).toString().encodeToByteArray()
    )
    @Test fun adjacentRepeatedLettersRequireAnInterveningBlank() {
        assertFalse(CtcForcedAligner.align(arrayOf(frame(6), frame(6)), listOf(6, 6)).feasible)
        val aligned = CtcForcedAligner.align(arrayOf(frame(6), frame(0), frame(6)), listOf(6, 6))
        assertTrue(aligned.feasible)
        assertEquals(listOf(0 to 0, 2 to 2), aligned.spans.map { requireNotNull(it).let { s -> s.startFrame to s.endFrame } })
    }

    @Test fun malformedShapesAndEmptyTargetsHaveNoAlignment() {
        val invalid = listOf(
            CtcForcedAligner.align(emptyArray(), listOf(7)),
            CtcForcedAligner.align(arrayOf(frame(7)), emptyList()),
            CtcForcedAligner.align(arrayOf(frame(7), doubleArrayOf(0.0)), listOf(7)),
            CtcForcedAligner.align(arrayOf(frame(7)), listOf(0)),
            CtcForcedAligner.align(arrayOf(frame(7)), listOf(32))
        )
        assertTrue(invalid.all { !it.feasible && it.spans.isEmpty() })
    }

    @Test fun absentScoresDoNotFabricateWordsOrRewriteLrc() {
        val original = LrcLyricsParser.parse("[00:02.00]Hello, MUSIC!\n[00:04.00]Look again.")
        val line = original.lines.first()
        assertNull(LocalCtcWords.alignDocument(original, 6500L, vocabulary) { _, _, _ -> null })
        assertEquals("Hello, MUSIC!", line.text)
        assertEquals(2_000L, line.timeMs)
        assertTrue(line.syllables.isEmpty())
    }

    @Test fun scriptsWithoutSupportedPhoneticsAreNotApproximated() {
        for (text in listOf("こんにちは", "测试", "mixed世界", "ümlaut", "[Instrumental]"))
            assertFalse(LocalCtcWords.eligible(text), text)
        assertTrue(LocalCtcWords.eligible("Hello, music!"))
    }
}
