package melox.lyrics

import melox.platform.getPreferences
import melox.settings.MeloXFontPolicy
import melox.settings.MeloXSettingsPreferences
import melox.settings.MeloXSettingsRuntime
import org.junit.Assert.*
import org.junit.Test

class DesktopLyricScopeAndTimingTest {
    @Test fun uiFontAndLyricFontAreIndependentUntilAllIsSelected() {
        assertEquals(MeloXFontPolicy.SCOPE_OFF, MeloXFontPolicy.resolve(null, false))
        assertEquals(MeloXFontPolicy.SCOPE_NON_LYRICS, MeloXFontPolicy.resolve("future-value", true))
        assertFalse(MeloXFontPolicy.usesSystemUiFont(MeloXFontPolicy.SCOPE_OFF))
        assertTrue(MeloXFontPolicy.usesSystemUiFont(MeloXFontPolicy.SCOPE_NON_LYRICS))
        assertFalse(MeloXFontPolicy.usesSystemLyricFont(MeloXFontPolicy.SCOPE_NON_LYRICS))
        assertTrue(MeloXFontPolicy.usesSystemLyricFont(MeloXFontPolicy.SCOPE_ALL))
    }

    @Test fun settingsWriteBothScopeAndLegacyReadingAndKeepAllAcrossReinitialization() {
        val prefs = getPreferences("melox_app_settings")
        val previous = listOf("system_font", "system_font_scope").associateWith { prefs.getString(it, null) }
        try {
            prefs.putValues(mapOf("system_font_scope" to null, "system_font" to "true"))
            MeloXSettingsRuntime.initializeCritical()
            assertEquals(MeloXFontPolicy.SCOPE_NON_LYRICS, MeloXSettingsRuntime.systemFontScope)
            assertTrue(MeloXSettingsRuntime.systemFontEnabled)
            MeloXSettingsPreferences.setString("system_font_scope", MeloXFontPolicy.SCOPE_ALL)
            assertEquals("all", prefs.getString("system_font_scope", null))
            assertTrue(prefs.getBoolean("system_font", false))
            MeloXSettingsRuntime.initialize(force = true)
            assertEquals(MeloXFontPolicy.SCOPE_ALL, MeloXSettingsRuntime.systemFontScope)
            MeloXSettingsPreferences.setBoolean("system_font", false)
            assertEquals(MeloXFontPolicy.SCOPE_OFF, prefs.getString("system_font_scope", null))
            assertFalse(MeloXSettingsRuntime.systemFontEnabled)
        } finally {
            prefs.putValues(previous)
            MeloXSettingsRuntime.initialize(force = true)
        }
    }

    @Test fun overlappingAndRapidCuesDoNotJumpBelowMinimum() {
        val p = MeloXLyricPresentation
        assertEquals(260f, p.followDurationMs(740f, -10f, 260f), 0f)
        assertEquals(260f, p.followDurationMs(740f, 10f, 260f), 0f)
        assertEquals(420f, p.followDurationMs(740f, 420f, 260f), 0f)
        assertEquals(740f, p.followDurationMs(740f, null, 260f), 0f)
        assertEquals(200f, p.followDurationMs(200f, 10f, 500f), 0f)
        assertEquals(.875f, p.scrollEasing(.5f), 0f)
    }

    @Test fun interludeHandlesSeeksAtBothEdgesAndReduceMotionDisablesBreathing() {
        val p = MeloXLyricPresentation
        fun gap(ms: Long) = p.interludeGapProgress(ms, 1_000L, 6_000L, 6_740L, 740L)
        assertEquals(0f, gap(999L), 0f)
        assertEquals(.578125f, gap(1_185L), 0f)
        assertEquals(.875f, gap(1_370L), 0f)
        assertEquals(1f, gap(6_000L), 0f)
        assertEquals(.421875f, gap(6_185L), 0f)
        assertEquals(0f, gap(6_740L), 0f)
        assertEquals(1f, p.interludeGapProgress(6_000L, 1_000L, 6_000L, 6_740L, 0L), 0f)
        assertEquals(.5f, p.interludeDotBrightness(.5f, 1), 0f)
        assertEquals(1.05f, p.interludeBreathingScale(750L, false), .001f)
        assertEquals(1f, p.interludeBreathingScale(750L, true), 0f)
    }
}
