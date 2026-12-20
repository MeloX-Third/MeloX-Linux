package melox.ui.navigation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SonifyPageMotionTest {
    @Test fun referenceShapeAndDuration() {
        val e = SonifyPageMotion.easing
        assertEquals(350, SonifyPageMotion.duration)
        assertEquals(60, SonifyPageMotion.veilDuration)
        assertEquals(0f, e.transform(0f)); assertEquals(1f, e.transform(1f))
        assertEquals(.658297f, e.transform(.25f), .002f)
        assertEquals(.940058f, e.transform(.5f), .002f)
        assertEquals(.99183f, e.transform(.75f), .002f)
        var prev = 0f
        (0..350).forEach { val next=e.transform(it/350f);assertTrue(next in prev..1f);prev=next }
        assertEquals(1f,e.transform(Float.NaN));assertEquals(1f,e.transform(Float.POSITIVE_INFINITY))
    }
    @Test fun pushPopUseDifferentTravelEvenForOddWidths() {
        assertEquals(681, SonifyPageMotion.incomingX(true,681))
        assertEquals(-170,SonifyPageMotion.outgoingX(true,681))
        assertEquals(-170,SonifyPageMotion.incomingX(false,681))
        assertEquals(681, SonifyPageMotion.outgoingX(false,681))
    }
}
