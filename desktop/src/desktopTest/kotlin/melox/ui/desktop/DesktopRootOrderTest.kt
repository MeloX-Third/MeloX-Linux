package melox.ui.desktop

import kotlin.test.*
import melox.music.model.MusicSource
import melox.settings.MeloXContentLayout
import melox.settings.MeloXSettingsPreferences
import melox.settings.MeloXSettingsRuntime
import melox.ui.navigation.AppTab

class DesktopRootOrderTest {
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
            runtime.downloadsEnabled=true; runtime.downloadsTabPlacement=true
            runtime.podcastsEnabled=true; runtime.podcastsTabPlacement=false
            runtime.cloudMusicEnabled=true; runtime.cloudTabPlacement=true
            runtime.libraryTabEnabled=true; runtime.homeTabEnabled=true; runtime.exploreTabEnabled=true
            fun roots(source:MusicSource)=desktopSidebarRootEntries(MeloXContentLayout.visibleTabs(source).map(AppTab::valueOf)).map{it.tab}
            assertEquals(listOf(AppTab.Cloud,AppTab.Downloads,AppTab.Explore,AppTab.Home,AppTab.Library),roots(MusicSource.Netease))
            assertEquals(listOf(AppTab.Downloads,AppTab.Library),roots(MusicSource.Local))
            assertEquals(listOf(AppTab.Library),roots(MusicSource.Bilibili))
            assertTrue(MeloXContentLayout.rootPageAvailable(MusicSource.Netease,"Podcasts"))
            runtime.podcastsTabPlacement=true
            assertEquals(AppTab.Podcasts,roots(MusicSource.Netease)[2])
        } finally {
            MeloXSettingsPreferences.setString("tab_order",previousOrder.joinToString(","))
            runtime.downloadsEnabled=old[0];runtime.downloadsTabPlacement=old[1]
            runtime.podcastsEnabled=old[2];runtime.podcastsTabPlacement=old[3]
            runtime.cloudMusicEnabled=old[4];runtime.cloudTabPlacement=old[5]
            runtime.libraryTabEnabled=old[6];runtime.homeTabEnabled=old[7];runtime.exploreTabEnabled=old[8]
        }
    }
}
