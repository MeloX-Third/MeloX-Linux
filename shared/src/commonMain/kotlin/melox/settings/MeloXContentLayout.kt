package melox.settings

import melox.music.model.MusicSource

/** Shared presentation policy for the settings controls and their actual destinations.
 * Preference names and serialized page identities match the pinned Android source.
 */
object MeloXContentLayout {
    val tabs = listOf("Home", "Explore", "Library", "Podcasts", "Downloads", "Cloud", "Settings")
    val homeSections = listOf("QuickActions", "Playlists", "NewSongs")
    private val feedSources = setOf(MusicSource.Netease, MusicSource.QQMusic, MusicSource.Kugou,
        MusicSource.AppleMusic, MusicSource.YouTubeMusic)

    fun visibleTabs(source: MusicSource): List<String> {
        val order = if (source == MusicSource.Bilibili) listOf("Library", "Settings") else MeloXSettingsRuntime.tabOrder
        return order.filter { page ->
            when (page) {
                "Home" -> MeloXSettingsRuntime.homeTabEnabled && (source in feedSources ||
                    (source == MusicSource.Local && (MeloXSettingsRuntime.homeTabExplicitlyEnabled ||
                        (DesktopPageAppearancePreference.current.value == DesktopPageAppearance.Sonify &&
                            melox.recommendation.LocalRecommendationStore.localHomePersonalizationAllowed()))))
                "Explore" -> source in feedSources && MeloXSettingsRuntime.exploreTabEnabled
                "Library" -> MeloXSettingsRuntime.libraryTabEnabled
                "Podcasts" -> source == MusicSource.Netease && MeloXSettingsRuntime.podcastsEnabled && MeloXSettingsRuntime.podcastsTabPlacement
                "Downloads" -> MeloXSettingsRuntime.downloadsEnabled && MeloXSettingsRuntime.downloadsTabPlacement
                "Cloud" -> source == MusicSource.Netease && MeloXSettingsRuntime.cloudMusicEnabled && MeloXSettingsRuntime.cloudTabPlacement
                "Settings" -> true
                else -> false
            }
        }.let { (it + "Settings").distinct() }
    }

    /** A module's shortcut can open its real page without adding it to the dock. */
    fun rootPageAvailable(source: MusicSource, page: String): Boolean = page in visibleTabs(source) || when (page) {
        "Search" -> true
        "Cloud" -> source == MusicSource.Netease && MeloXSettingsRuntime.cloudMusicEnabled
        "Podcasts" -> source == MusicSource.Netease && MeloXSettingsRuntime.podcastsEnabled
        "Downloads" -> MeloXSettingsRuntime.downloadsEnabled
        else -> false
    }

    fun libraryPages(source: MusicSource): List<String> = when (source) {
        MusicSource.Local -> listOf("Songs", "Playlists")
        MusicSource.Spotify, MusicSource.YouTubeMusic -> listOf("Playlists", "Albums", "Artists")
        MusicSource.Bilibili -> listOfNotNull("Playlists", "Downloads".takeIf {
            MeloXSettingsRuntime.downloadsEnabled && MeloXSettingsRuntime.downloadsLibraryPlacement
        })
        MusicSource.Netease -> buildList {
            add("Songs"); add("Playlists")
            if (MeloXSettingsRuntime.podcastsEnabled && MeloXSettingsRuntime.podcastsLibraryPlacement) add("Podcasts")
            if (MeloXSettingsRuntime.cloudMusicEnabled && MeloXSettingsRuntime.cloudLibraryPlacement) add("Cloud")
            if (MeloXSettingsRuntime.listeningHistoryEnabled) add("History")
            if (MeloXSettingsRuntime.downloadsEnabled && MeloXSettingsRuntime.downloadsLibraryPlacement) add("Downloads")
        }
        else -> listOf("Playlists")
    }

    /** Setting an explicit launch tab replaces any remembered tab from a previous session. */
    fun chooseStartupTab(tab: String) {
        require(tab in setOf("Home", "Explore", "Library", "Settings"))
        MeloXSettingsPreferences.setString("general_default_tab", tab)
        MeloXSettingsPreferences.setString("general_last_tab", tab)
    }

    fun startupTab(): String = MeloXSettingsRuntime.defaultTab.let { default ->
        if (MeloXSettingsRuntime.rememberLastTab) MeloXSettingsPreferences.string("general_last_tab", default)
        else default
    }

    fun libraryLastPageKey(source: MusicSource): String = if (source == MusicSource.Netease) {
        "library_last_page"
    } else "library_last_page_${source.storageValue}"

    fun initialLibraryPage(source: MusicSource): String {
        val pages = libraryPages(source)
        val default = MeloXSettingsRuntime.defaultLibraryPage.takeIf { it in pages } ?: pages.first()
        val saved = if (MeloXSettingsRuntime.rememberLibraryPage) {
            MeloXSettingsPreferences.string(libraryLastPageKey(source), default)
        } else default
        return saved.takeIf { it in pages } ?: default
    }

    fun rememberLibraryPage(source: MusicSource, page: String) {
        if (MeloXSettingsRuntime.rememberLibraryPage && page in libraryPages(source)) {
            MeloXSettingsPreferences.setString(libraryLastPageKey(source), page)
        }
    }

    fun visibleHomeSections(): List<String> = MeloXSettingsRuntime.homeSectionOrder.filter {
        when (it) {
            "QuickActions" -> MeloXSettingsRuntime.homeQuickActionsEnabled
            "Playlists" -> MeloXSettingsRuntime.homePlaylistsEnabled
            "NewSongs" -> MeloXSettingsRuntime.homeNewSongsEnabled
            else -> false
        }
    }
}
