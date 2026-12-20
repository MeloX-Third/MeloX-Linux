package melox.ui.screens

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import melox.MeloXBuildConfig
import melox.ui.desktop.desktopPlatformString

class DesktopSponsorRowsTest {
    @Test fun currentCreditsReachBothEndsInSourceOrder() {
        for (tag in listOf("en-US", "zh-CN", "zh-TW", "ja-JP", "tr")) {
            val rows = aboutSponsorRows(Locale.forLanguageTag(tag))
            assertEquals(7, rows.size)
            assertEquals(rows.size, rows.distinct().size)
            assertTrue(rows.first().first.contains("26d40"))
            assertEquals("清风与黑糖C" to "CNY 18", rows.last())
            assertTrue(rows.all { it.first.isNotBlank() && it.second.isNotBlank() })
        }
        assertEquals(aboutSponsorRows(Locale.US), aboutSponsorRows(Locale.forLanguageTag("tr")))
        assertEquals("人民幣 12.24", aboutSponsorRows(Locale.TAIWAN)[5].second)
        assertEquals("12.24 元", aboutSponsorRows(Locale.JAPAN)[5].second)
    }

    @Test fun precompiledDesktopAboutStillResolvesTheNoArgumentEntry() {
        val method = Class.forName("melox.ui.screens.AboutSponsorsKt").getDeclaredMethod("aboutSponsorRows")
        assertEquals(aboutSponsorRows(melox.settings.MeloXAppLanguage.locale), method.invoke(null))
    }

    @Test fun previouslyCompiledKotlinCallerResolvesDefaultArgumentBridge() {
        val api = Class.forName("melox.ui.screens.AboutSponsorsKt")
        val bridge = api.getDeclaredMethod("aboutSponsorRows\$default", Locale::class.java, Integer.TYPE, Any::class.java)
        assertEquals(aboutSponsorRows(), bridge.invoke(null, null, 1, null))
        assertEquals(aboutSponsorRows(Locale.JAPAN), bridge.invoke(null, Locale.JAPAN, 0, null))
    }

    @Test fun platformIdentityComesFromArtifactNotRunningJVM() {
        val platform = MeloXBuildConfig.DESKTOP_PLATFORM
        assertTrue(desktopPlatformString("about_developer").contains(platform.projectName))
        assertTrue(desktopPlatformString("unavailable").contains(platform.name))
    }
}
