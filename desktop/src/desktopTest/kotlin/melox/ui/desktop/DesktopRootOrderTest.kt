package melox.ui.desktop

import kotlin.test.*
import melox.music.model.MusicSource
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
    @Test fun explicitLaunchChoiceReplacesPriorRememberedRoot() {
        val runtime=MeloXSettingsRuntime
        val previousDefault=runtime.defaultTab
        val previousLast=MeloXSettingsPreferences.string("general_last_tab",previousDefault)
        val previousRemember=runtime.rememberLastTab
        try {
            MeloXSettingsPreferences.setBoolean("general_remember_tab",true)
            MeloXSettingsPreferences.setString("general_last_tab","Cloud")
            assertEquals("Cloud",MeloXContentLayout.startupTab())
            MeloXContentLayout.chooseStartupTab("Library")
            assertEquals("Library",MeloXContentLayout.startupTab())
            assertEquals("Library",MeloXSettingsPreferences.string("general_last_tab",""))
            MeloXSettingsPreferences.setBoolean("general_remember_tab",false)
            MeloXSettingsPreferences.setString("general_last_tab","Downloads")
            assertEquals("Library",MeloXContentLayout.startupTab())
            assertFailsWith<IllegalArgumentException> { MeloXContentLayout.chooseStartupTab("Search") }
        } finally {
            MeloXSettingsPreferences.setString("general_default_tab",previousDefault)
            MeloXSettingsPreferences.setString("general_last_tab",previousLast)
            MeloXSettingsPreferences.setBoolean("general_remember_tab",previousRemember)
        }
    }

    @Test fun prefilteredModulePlacementAndSourceArePreserved() {
        val runtime=MeloXSettingsRuntime
        val previousOrder=runtime.tabOrder
        val old=listOf(runtime.downloadsEnabled,runtime.downloadsTabPlacement,runtime.podcastsEnabled,runtime.podcastsTabPlacement,
            runtime.cloudMusicEnabled,runtime.cloudTabPlacement,runtime.libraryTabEnabled,runtime.homeTabEnabled,runtime.exploreTabEnabled)
        try {
            MeloXSettingsPreferences.setString("tab_order","Cloud,Downloads,Podcasts,Explore,Home,Library,Settings")
            MeloXSettingsPreferences.setBoolean("feature_downloads",true); MeloXSettingsPreferences.setBoolean("placement_downloads_tab",true)
            MeloXSettingsPreferences.setBoolean("feature_podcasts",true); MeloXSettingsPreferences.setBoolean("placement_podcasts_tab",false)
            MeloXSettingsPreferences.setBoolean("feature_cloud_music",true); MeloXSettingsPreferences.setBoolean("placement_cloud_tab",true)
            MeloXSettingsPreferences.setBoolean("tab_library",true); MeloXSettingsPreferences.setBoolean("tab_home",true); MeloXSettingsPreferences.setBoolean("tab_explore",true)
            fun roots(source:MusicSource)=desktopSidebarRootEntries(MeloXContentLayout.visibleTabs(source).map(AppTab::valueOf)).map{it.tab}
            assertEquals(listOf(AppTab.Cloud,AppTab.Downloads,AppTab.Explore,AppTab.Home,AppTab.Library),roots(MusicSource.Netease))
            assertEquals(listOf(AppTab.Downloads,AppTab.Library),roots(MusicSource.Local))
            assertEquals(listOf(AppTab.Library),roots(MusicSource.Bilibili))
            assertTrue(MeloXContentLayout.rootPageAvailable(MusicSource.Netease,"Podcasts"))
            MeloXSettingsPreferences.setBoolean("placement_podcasts_tab",true)
            assertEquals(AppTab.Podcasts,roots(MusicSource.Netease)[2])
        } finally {
            MeloXSettingsPreferences.setString("tab_order",previousOrder.joinToString(","))
            MeloXSettingsPreferences.setBoolean("feature_downloads",old[0]);MeloXSettingsPreferences.setBoolean("placement_downloads_tab",old[1])
            MeloXSettingsPreferences.setBoolean("feature_podcasts",old[2]);MeloXSettingsPreferences.setBoolean("placement_podcasts_tab",old[3])
            MeloXSettingsPreferences.setBoolean("feature_cloud_music",old[4]);MeloXSettingsPreferences.setBoolean("placement_cloud_tab",old[5])
            MeloXSettingsPreferences.setBoolean("tab_library",old[6]);MeloXSettingsPreferences.setBoolean("tab_home",old[7]);MeloXSettingsPreferences.setBoolean("tab_explore",old[8])
        }
    }
}
