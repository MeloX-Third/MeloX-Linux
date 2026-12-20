package melox.ui

import kotlin.test.*

class DesktopFrameSamplerTest {
    @Test fun waitForSixStrictlyIncreasingIntervals() {
        val sampler = DesktopFrameSampler()
        assertNull(sampler.frame(10))
        assertNull(sampler.frame(10))
        assertNull(sampler.frame(9))
        for (i in 1..5) assertNull(sampler.frame(10 + i * 20_000_000L))
        val result = assertNotNull(sampler.frame(120_000_010L))
        assertEquals(50.0, result.estimatedFps, 0.0001)
        assertEquals(20.0, result.averageMs)
        assertEquals(20.0, result.maximumMs)
    }
    @Test fun oldSpikeExpiresAfterNinetyFrameWindow() {
        val sampler = DesktopFrameSampler()
        var now = 0L; sampler.frame(now)
        var last: DesktopFrameSample? = null
        for (i in 1..96) {
            now += if (i == 1) 80_000_000 else 10_000_000
            sampler.frame(now)?.let { last = it }
            if (i == 90) assertEquals(80.0, assertNotNull(last).maximumMs)
        }
        assertEquals(10.0, assertNotNull(last).maximumMs)
        assertEquals(100.0, assertNotNull(last).estimatedFps, 0.0001)
        assertNull(DesktopFrameSampler().frame(now)) // a fresh on-screen session never inherits old readings
    }
}
