package melox.lyrics

import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import kotlin.test.*

class VisibleLyricShareTest {
    private val resource = MusicResourceId(MusicSource.Local,"synthetic-lyric-share")
    private val lines = listOf(
        LyricLine(1000,text="Visible zero",translation="Not original zero"),
        LyricLine(2000,text="Visible one",translation="Not original one"),
        LyricLine(3000,text="Visible two"),
    )

    @Test fun capturedRowsStayAssociatedWithThePressedTrackAndIndex() {
        val mutableShown = lines.toMutableList()
        val snapshot = assertNotNull(VisibleLyricShare.capture(resource,mutableShown,1))
        mutableShown[1] = LyricLine(2000,text="Later replacement")
        mutableShown.clear()
        assertEquals(resource,snapshot.trackId)
        assertEquals(1,snapshot.initialIndex)
        assertEquals("Visible one",snapshot.lines[snapshot.initialIndex].text)
        assertEquals(lines,snapshot.lines)
    }

    @Test fun copySortsSelectedRowsAndUsesOnlyOriginalTextPlusExistingAttribution() {
        val snapshot = assertNotNull(VisibleLyricShare.capture(resource,lines,1))
        assertEquals("Visible zero\nVisible two\n——《Fixture track》 · Fixture artist",
            snapshot.originalText(linkedSetOf(2,0),"Fixture track","Fixture artist"))
        assertEquals(listOf(lines[0],lines[2]),snapshot.selectedLines(linkedSetOf(2,0,999,-1)))
        assertEquals("Visible one\n——《Fixture track》 · Fixture artist",
            snapshot.originalText(setOf(1),"Fixture track","Fixture artist"))
    }

    @Test fun missingGestureRowAndEmptySelectionCannotProduceClipboardText() {
        assertNull(VisibleLyricShare.capture(resource,emptyList(),0))
        assertNull(VisibleLyricShare.capture(resource,lines,lines.size))
        assertNull(VisibleLyricShare.capture(resource,lines,-1))
        val snapshot = assertNotNull(VisibleLyricShare.capture(resource,lines,2))
        assertNull(snapshot.originalText(emptySet(),"Fixture track","Fixture artist"))
        assertNull(snapshot.originalText(setOf(-1,99),"Fixture track","Fixture artist"))
    }
}
