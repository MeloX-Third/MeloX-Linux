package melox.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopShellLayoutTest {
    @Test fun newProfilesUseAutomaticOnBothPlatformLegacyDefaults() {
        for (legacyDefault in listOf(false, true)) {
            assertEquals(DesktopShellLayoutMode.Automatic, DesktopShellLayoutPreference.resolve(null, null, false, legacyDefault))
        }
    }

    @Test fun compatibilityPreservesTheHistoricDefaultsOfCompletedProfiles() {
        assertEquals(DesktopShellLayoutMode.Wide, DesktopShellLayoutPreference.resolve(null, null, true, true))
        assertEquals(DesktopShellLayoutMode.Compact, DesktopShellLayoutPreference.resolve(null, null, true, false))
    }

    @Test fun explicitSelectionsHavePriorityAndStayCompatibleWithOldSettings() {
        assertEquals(DesktopShellLayoutMode.Compact, DesktopShellLayoutPreference.resolve(null, "false", false, true))
        assertEquals(DesktopShellLayoutMode.Wide, DesktopShellLayoutPreference.resolve(null, "true", true, false))
        assertEquals(DesktopShellLayoutMode.Automatic,
            DesktopShellLayoutPreference.resolve("Automatic", "true", true, true))
        assertEquals(DesktopShellLayoutMode.Compact,
            DesktopShellLayoutPreference.resolve("Compact", "true", true, true))
        assertNull(DesktopShellLayoutPreference.selectedValues(DesktopShellLayoutMode.Automatic)[DesktopShellLayoutPreference.LEGACY_KEY])
        for (mode in listOf(DesktopShellLayoutMode.Wide, DesktopShellLayoutMode.Compact)) {
            val entry = DesktopShellLayoutPreference.selectedValues(mode)
            assertEquals(mode, DesktopShellLayoutPreference.resolve(entry[DesktopShellLayoutPreference.MODE_KEY],
                entry[DesktopShellLayoutPreference.LEGACY_KEY], true, mode != DesktopShellLayoutMode.Wide))
        }
    }

    @Test fun completionOfFirstUseRetainsAutomaticAndDoesNotMarkAnExplicitSelection() {
        val new = DesktopShellLayoutPreference.completionValues(null, null)
        assertEquals("true", new["onboarding_completed"])
        assertEquals("Automatic", new[DesktopShellLayoutPreference.MODE_KEY])
        assertFalse(DesktopShellLayoutPreference.LEGACY_KEY in new)
        assertFalse("page_appearance" in new)
        assertFalse("legal_consent_at" in new)
        val explicit = DesktopShellLayoutPreference.completionValues(null, "false")
        assertEquals(mapOf("onboarding_completed" to "true"), explicit)
        assertEquals(DesktopShellLayoutMode.Automatic,
            DesktopShellLayoutPreference.resolve(new[DesktopShellLayoutPreference.MODE_KEY], null, true, false))
    }

    @Test fun switchNeedsWindowWidthAndHeightAndRetainsItsSideWithinTheBand() {
        val between = DesktopShellSize(960f, 525f)
        assertFalse(DesktopShellGeometry.automaticIsWide(between, false))
        assertTrue(DesktopShellGeometry.automaticIsWide(between, true))
        assertTrue(DesktopShellGeometry.automaticIsWide(DesktopShellSize(980f, 540f), false))
        assertFalse(DesktopShellGeometry.automaticIsWide(DesktopShellSize(939f, 550f), true))
        assertFalse(DesktopShellGeometry.automaticIsWide(DesktopShellSize(980f, 509f), true))
        assertFalse(DesktopShellGeometry.automaticIsWide(DesktopShellSize(1200f, 539f), false))
        assertTrue(DesktopShellGeometry.automaticIsWide(DesktopShellSize(Float.NaN, 800f), true))
        assertFalse(DesktopShellGeometry.automaticIsWide(DesktopShellSize(0f, 800f), false))
    }

    @Test fun firstAutomaticWindowFitsItsWorkAreaWithoutForcingExplicitSizes() {
        assertEquals(DesktopShellSize(1280f, 800f),
            DesktopShellGeometry.initialSize(DesktopShellLayoutMode.Automatic, DesktopShellSize(1440f, 1040f)))
        assertEquals(DesktopShellSize(427f, 580f),
            DesktopShellGeometry.initialSize(DesktopShellLayoutMode.Automatic, DesktopShellSize(850f, 580f)))
        assertEquals(DesktopShellSize(1000f, 560f),
            DesktopShellGeometry.initialSize(DesktopShellLayoutMode.Automatic, DesktopShellSize(1000f, 560f)))
        assertEquals(DesktopShellSize(427f, 924f),
            DesktopShellGeometry.initialSize(DesktopShellLayoutMode.Compact, DesktopShellSize(1400f, 900f)))
        assertEquals(DesktopShellSize(1280f, 800f),
            DesktopShellGeometry.initialSize(DesktopShellLayoutMode.Wide, DesktopShellSize(850f, 580f)))
    }
}
