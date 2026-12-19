package melox.music.migration

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertFailsWith

class TransferRecordingMatchTest {
    private val src = TransferTrack("src", "One", "Artist", 200_000, "usabc2000001")
    private fun hit(candidates: List<TransferTrack>, source: TransferTrack=src) =
        LocalPlaylistTransfer.preview("Preview", listOf(source), candidates).rows.single().local?.key
    @Test fun exactMetadataWinsAcrossLanguageAndDuration() {
        val exact=TransferTrack("wanted", "別のタイトル", "Autre", 320_000, "USABC2000001")
        assertEquals("wanted",hit(listOf(src.copy(key="wrong",isrc=null), exact)))
    }
    @Test fun conflictingCodesCannotUseTextButUnidentifiedCan() {
        val different=src.copy(key="other",isrc="USABC2000002")
        assertNull(hit(listOf(different)));assertEquals("fallback",hit(listOf(different,src.copy(key="fallback",isrc=null))))
    }
    @Test fun duplicatesAndAmbiguityAreConservative() {
        val v=src.copy(key="x")
        assertEquals("x",hit(listOf(v,v)));assertNull(hit(listOf(v,v.copy(key="y"))))
        assertNull(hit(listOf(src.copy(key="a",isrc=null),src.copy(key="b",isrc=null))))
    }
    @Test fun blankOrMalformedDoesNotAccidentallyMatchDifferentText() {
        val fake=src.copy(title="Different",isrc="bad");assertNull(hit(listOf(fake),src.copy(isrc="bad")))
        assertNull(hit(listOf(fake.copy(isrc="")),src.copy(isrc="")))
    }
    @Test fun preservesSourceOccurrencesAndInvalidatesModifiedReviewedCatalog() {
        val target=src.copy(key="real",isrc="USABC2000001")
        val p=LocalPlaylistTransfer.preview("Preview",listOf(src,src),listOf(target))
        assertEquals(listOf("real","real"),LocalPlaylistTransfer.confirmedKeys(p,listOf(target)))
        assertFailsWith<IllegalStateException>{LocalPlaylistTransfer.confirmedKeys(p,listOf(target.copy(isrc="USABC2000002")))}
    }
}
