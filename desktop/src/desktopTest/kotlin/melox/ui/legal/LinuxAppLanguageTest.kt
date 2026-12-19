package melox.ui.legal

import java.util.Locale
import melox.platform.getPreferences
import melox.settings.MeloXAppLanguage
import melox.ui.desktop.desktopPlatformString
import melox.ui.desktop.desktopString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class LinuxAppLanguageTest {
    @Test fun officialTurkishResourcesAndDesktopFallback() {
        val original = MeloXAppLanguage.selectedTag
        val host = Locale.getDefault()
        try {
            MeloXAppLanguage.select("tr")
            assertEquals("Uygulama dili", desktopPlatformString("language_title"))
            assertEquals("Bölünmüş ekran modu", pinnedString("settings_split_screen"))
            assertEquals("37 ms", pinnedString("settings_duration_ms", 37))
            assertEquals("Network Usage", pinnedString("desktop_traffic_open"))
            assertEquals("Dolby Atmos", desktopString("ui.settings.audio_quality.dolby"))
            MeloXAppLanguage.initialize()
            assertEquals("tr", MeloXAppLanguage.selectedTag)
            assertEquals(host, Locale.getDefault())
        } finally {
            MeloXAppLanguage.select(original)
        }
    }

    @Test fun existingLanguagesAndInvalidPreferenceUseExistingFallback() {
        val original = MeloXAppLanguage.selectedTag
        val prefs = getPreferences("melox_app_settings")
        try {
            for ((tag, expected) in listOf("en-US" to "Theme", "zh-CN" to "主题", "zh-TW" to "主題", "ja-JP" to "テーマ")) {
                MeloXAppLanguage.select(tag)
                assertEquals(expected, pinnedString("settings_general_theme"))
            }
            MeloXAppLanguage.select("zh-CN")
            assertEquals("杜比全景声", desktopString("ui.settings.audio_quality.dolby"))
            prefs.putString("application_language", "not-a-supported-tag")
            MeloXAppLanguage.initialize()
            assertEquals("system", MeloXAppLanguage.selectedTag)
            assertEquals(Locale.getDefault(), MeloXAppLanguage.locale)
            assertFailsWith<IllegalArgumentException> { MeloXAppLanguage.select("not-a-supported-tag") }
        } finally {
            MeloXAppLanguage.select(original)
        }
    }
}
