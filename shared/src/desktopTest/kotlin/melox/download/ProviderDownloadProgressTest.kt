package melox.download

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProviderDownloadProgressTest {
    @Test fun knownLengthMeasuresBytesAndClockNotTransferPromisedSize() {
        val sample = ProviderDownloadProgressSampler(40_960, 0)
        assertEquals("0% · 0 B / 40 KB", sample.initial().detail("Preparing"))
        val first = assertNotNull(sample.wrote(8192, 500_000_000))
        assertEquals(20, first.percent)
        assertEquals(16_384L, first.bytesPerSecond)
        assertEquals("20% · 8 KB / 40 KB · 16 KB/s", first.detail("Preparing"))
        assertNull(sample.wrote(10_240, 510_000_000), "throttle spurious repaint")
        assertNull(sample.wrote(8192, 900_000_000), "a repeated report does not imply more bytes")
        assertEquals(50, assertNotNull(sample.wrote(20_480, 1_000_000_000)).percent)
    }
    @Test fun unknownAndZeroLengthNeverMakeUpATotalOrPercent() {
        for (expected in listOf(-1L, 0L)) {
            val sample = ProviderDownloadProgressSampler(expected, 0)
            assertEquals("Preparing", sample.initial().detail("Preparing"))
            val knownBytes = assertNotNull(sample.wrote(2048, 500_000_000))
            assertNull(knownBytes.totalBytes)
            assertNull(knownBytes.percent)
            val text = knownBytes.detail("Preparing")
            assertEquals("2 KB · 4 KB/s", text)
            assertFalse(text.contains("%"))
            assertTrue(text.startsWith("2 KB ·"))
        }
    }
    @Test fun sameTickAndQuickFirstSampleDoNotInventRate() {
        val sample = ProviderDownloadProgressSampler(2048, 30)
        val first = assertNotNull(sample.wrote(1024, 31))
        assertEquals(0L, first.bytesPerSecond)
        assertEquals(50, first.percent)
        assertNull(sample.wrote(2048, 31))
        val final = assertNotNull(sample.wrote(2048, 500_000_000))
        assertEquals(100, final.percent)
        assertTrue(final.bytesPerSecond > 0)
    }

    @Test fun inconsistentContentLengthWithdrawsPercentImmediately() {
        val sample = ProviderDownloadProgressSampler(8192, 0)
        assertEquals(87, assertNotNull(sample.wrote(7168, 500_000_000)).percent)
        val overrun = assertNotNull(sample.wrote(9216, 500_000_010), "invalid total must clear before next rate tick")
        assertNull(overrun.totalBytes)
        assertNull(overrun.percent)
        assertEquals("9 KB", overrun.detail("Preparing"))
        val later = assertNotNull(sample.wrote(12_288, 1_000_000_000))
        assertNull(later.percent, "a disproved total is not restored for this attempt")
        assertEquals(null, ProviderDownloadProgressSampler(-1, 0).initial().percent)
        assertEquals(0, ProviderDownloadProgressSampler(8192, 0).initial().percent)
    }
}
