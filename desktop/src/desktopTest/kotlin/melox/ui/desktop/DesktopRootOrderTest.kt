package melox.ui.desktop

import kotlin.test.*
import melox.music.model.MusicSource
import melox.platform.getPreferences
import melox.settings.DesktopPageAppearance
import melox.settings.DesktopPageAppearancePreference
import melox.settings.MeloXContentLayout
import melox.settings.MeloXSettingsPreferences
import melox.settings.MeloXSettingsRuntime
import melox.ui.navigation.AppTab

class DesktopRootOrderTest {
    @Test fun backPrefersVisibleHomeAndOtherwiseUsesFirstConfiguredRoot() {
        assertEquals(AppTab.Home, desktopRootBackTab(listOf(AppTab.Downloads, AppTab.Home, AppTab.Settings)))
        assertEquals(AppTab.Downloads, desktopRootBackTab(listOf(AppTab.Downloads, AppTab.Library, AppTab.Settings)))
        assertEquals(AppTab.Settings, desktopRootBackTab(listOf(AppTab.Settings)))
        assertEquals(AppTab.Settings, desktopRootBackTab(emptyList()))
    }

    @Test fun sidebarReplaysConfiguredRootOrderWithoutDuplicateQuickSearchOrLastSettings() {
        val tabs=listOf(AppTab.Search,AppTab.Downloads,AppTab.Settings,AppTab.Library,AppTab.Downloads)
        assertEquals(listOf("RootDownloads","RootSettings","Library"),desktopSidebarRootEntries(tabs).map{it.rowId})
        assertEquals(listOf(AppTab.Library,AppTab.Downloads),desktopSidebarRootEntries(listOf(AppTab.Library,
            AppTab.Downloads,AppTab.Settings)).map{it.tab})
        assertTrue(desktopSidebarRootEntries(listOf(AppTab.Settings)).isEmpty()) // fixed footer remains available
    }
    private inline fun withExactPreferences(vararg keys: String, block: () -> Unit) {
        val saved = getPreferences("melox_app_settings")
        val original = keys.associateWith { saved.getString(it, null) }
        try {
            block()
        } finally {
            // A missing setting is different from an explicit selection. Null removes the key.
            saved.putValues(original)
            DesktopPageAppearancePreference.reload()
            MeloXSettingsRuntime.initialize(force = true)
        }
    }

    @Test fun explicitLaunchChoiceReplacesPriorRememberedRoot() = withExactPreferences(
        "general_default_tab", "general_last_tab", "general_remember_tab",
    ) {
        MeloXSettingsPreferences.setBoolean("general_remember_tab", true)
        MeloXSettingsPreferences.setString("general_last_tab", "Cloud")
        assertEquals("Cloud", MeloXContentLayout.startupTab())
        MeloXContentLayout.chooseStartupTab("Library")
        assertEquals("Library", MeloXContentLayout.startupTab())
        assertEquals("Library", MeloXSettingsPreferences.string("general_last_tab", ""))
        MeloXSettingsPreferences.setBoolean("general_remember_tab", false)
        MeloXSettingsPreferences.setString("general_last_tab", "Downloads")
        assertEquals("Library", MeloXContentLayout.startupTab())
        assertFailsWith<IllegalArgumentException> { MeloXContentLayout.chooseStartupTab("Search") }
    }

    @Test fun prefilteredModulePlacementAndSourceArePreserved() = withExactPreferences(
        "tab_order", "tab_home", "tab_library", "tab_explore", "page_appearance",
        "feature_downloads", "placement_downloads_tab", "feature_podcasts", "placement_podcasts_tab",
        "feature_cloud_music", "placement_cloud_tab",
    ) {
        val settings = MeloXSettingsPreferences
        settings.setString("tab_order", "Cloud,Downloads,Podcasts,Explore,Home,Library,Settings")
        settings.setBoolean("feature_downloads", true)
        settings.setBoolean("placement_downloads_tab", true)
        settings.setBoolean("feature_podcasts", true)
        settings.setBoolean("placement_podcasts_tab", false)
        settings.setBoolean("feature_cloud_music", true)
        settings.setBoolean("placement_cloud_tab", true)
        settings.setBoolean("tab_library", true)
        settings.setBoolean("tab_explore", true)
        DesktopPageAppearancePreference.select(DesktopPageAppearance.MeloX)
        val stored = getPreferences("melox_app_settings")
        fun roots(source: MusicSource) =
            desktopSidebarRootEntries(MeloXContentLayout.visibleTabs(source).map(AppTab::valueOf)).map { it.tab }

        stored.remove("tab_home")
        settings.initializeCritical()
        assertFalse(stored.contains("tab_home"))
        assertEquals(listOf(AppTab.Downloads, AppTab.Library), roots(MusicSource.Local), "Missing choice must not opt into Local Home")
        assertEquals(listOf(AppTab.Cloud, AppTab.Downloads, AppTab.Explore, AppTab.Home, AppTab.Library), roots(MusicSource.Netease))

        settings.setBoolean("tab_home", true)
        assertEquals(listOf(AppTab.Downloads, AppTab.Home, AppTab.Library), roots(MusicSource.Local))
        DesktopPageAppearancePreference.select(DesktopPageAppearance.Sonify)
        settings.initializeCritical()
        assertEquals(listOf(AppTab.Downloads, AppTab.Home, AppTab.Library), roots(MusicSource.Local), "Explicit choice survives appearance and reload")
        assertEquals(listOf(AppTab.Library), roots(MusicSource.Bilibili))
        assertTrue(MeloXContentLayout.rootPageAvailable(MusicSource.Netease, "Podcasts"))
        settings.setBoolean("placement_podcasts_tab", true)
        assertEquals(AppTab.Podcasts, roots(MusicSource.Netease)[2])

        settings.setBoolean("tab_home", false)
        assertEquals(listOf(AppTab.Downloads, AppTab.Library), roots(MusicSource.Local))
        assertFalse(AppTab.Home in roots(MusicSource.Netease), "Explicitly hidden Home stays hidden")
    }
}
