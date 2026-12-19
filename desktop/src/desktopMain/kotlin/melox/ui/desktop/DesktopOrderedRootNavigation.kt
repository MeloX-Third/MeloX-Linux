package melox.ui.desktop

import melox.ui.navigation.AppTab

internal data class DesktopRootEntry(val tab: AppTab, val rowId: String, val labelKey: String?)

/** Root policy belongs to the app. Search, the account area and the pinned Settings shortcut are separate. */
internal fun desktopSidebarRootEntries(tabs: List<AppTab>): List<DesktopRootEntry> {
    val visible = tabs.distinct().filter { it != AppTab.Search }
    return visible.mapNotNull { tab ->
        when (tab) {
            AppTab.Home -> DesktopRootEntry(tab, "Home", "ui.navigation.home")
            AppTab.Explore -> DesktopRootEntry(tab, "Explore", "ui.navigation.explore")
            AppTab.Library -> DesktopRootEntry(tab, "Library", "ui.navigation.library")
            AppTab.Podcasts -> DesktopRootEntry(tab, "Radio", "ui.navigation.podcasts")
            AppTab.Downloads -> DesktopRootEntry(tab, "RootDownloads", "ui.navigation.downloads")
            AppTab.Cloud -> DesktopRootEntry(tab, "RootCloud", "ui.navigation.cloud")
            // The pinned shortcut already occupies the default last slot.
            AppTab.Settings -> if (visible.lastOrNull() == tab) null
                else DesktopRootEntry(tab, "RootSettings", null)
            AppTab.Search -> null
        }
    }
}

/** Match Android's root Back destination without briefly selecting a hidden Home. */
internal fun desktopRootBackTab(visibleTabs: List<AppTab>): AppTab =
    if (AppTab.Home in visibleTabs) AppTab.Home else visibleTabs.firstOrNull() ?: AppTab.Settings
