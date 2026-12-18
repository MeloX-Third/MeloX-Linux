package melox.search

import org.junit.Assert.*
import org.junit.Test

class DesktopSearchCopyTest {
    private fun copy(id: String?, name: String? = null, aggregate: Boolean = false, library: Boolean = false) =
        desktopSearchCopy(id, name, aggregate, library) { it }

    @Test fun localDescribesIndexedLibraryWithoutNetEaseLinkOrRemoteLibraryToggle() {
        val local = copy("local", "本地音乐", library = true)
        assertEquals("ui.search.scope.local", local.catalogLabel)
        assertEquals("ui.search.prompt.local", local.promptKey)
        assertEquals("ui.desktop.search.hint.local", local.idleKey)
        assertEquals("ui.desktop.search.no_match.local", local.emptyKey)
        assertFalse(local.libraryAvailable)
        assertFalse(local.librarySelected)
    }

    @Test fun directNetEaseCatalogCanHintAtLinks() {
        val netease = copy("netease")
        assertEquals("ui.common.netease_cloud_music", netease.catalogLabel)
        assertEquals("ui.search.prompt", netease.promptKey)
        assertEquals("ui.desktop.search.hint.netease", netease.idleKey)
        assertTrue(netease.libraryAvailable)
        assertFalse(netease.librarySelected)
    }

    @Test fun actualLibraryModeOverridesCatalogAndDoesNotAdvertiseLinkOrGlobalSearch() {
        val library = copy("netease", aggregate = true, library = true)
        assertEquals("ui.search.scope.aggregate", library.catalogLabel)
        assertEquals("ui.search.prompt.library", library.promptKey)
        assertEquals("ui.desktop.search.hint.library", library.idleKey)
        assertEquals("ui.desktop.search.no_match.library", library.emptyKey)
        assertTrue(library.librarySelected)
    }

    @Test fun aggregationOverridesDefaultCatalogRegardlessOfProvider() {
        for (source in listOf("netease", "local", "spotify", null)) {
            val aggregate = copy(source, aggregate = true)
            assertEquals("ui.search.scope.aggregate", aggregate.catalogLabel)
            assertEquals("ui.search.prompt.aggregate", aggregate.promptKey)
            assertEquals("ui.desktop.search.hint.aggregate", aggregate.idleKey)
            assertEquals("ui.desktop.search.no_match.aggregate", aggregate.emptyKey)
            assertFalse(aggregate.librarySelected)
        }
    }

    @Test fun serviceAndPluginRemainNamedAndDoNotClaimUnsupportedNetEaseFeatures() {
        for ((source, name, expected) in listOf(
            Triple("qq_music", "QQ 音乐", "ui.search.scope.qq"),
            Triple("spotify", "Spotify", "Spotify"),
            Triple(null, "My Music Plugin", "My Music Plugin"),
            Triple(null, "", "ui.search.scope.provider"),
        )) {
            val provider = copy(source, name, library = true)
            assertEquals(expected, provider.catalogLabel)
            assertEquals("ui.search.prompt.generic", provider.promptKey)
            assertEquals("ui.desktop.search.hint.provider", provider.idleKey)
            assertEquals("ui.desktop.search.no_match.provider", provider.emptyKey)
            assertFalse(provider.libraryAvailable)
            assertFalse(provider.librarySelected)
        }
    }
}
