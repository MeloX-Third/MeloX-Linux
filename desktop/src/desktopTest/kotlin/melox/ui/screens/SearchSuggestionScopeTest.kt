package melox.ui.screens

import melox.music.model.MusicSource
import kotlin.test.*

class SearchSuggestionScopeTest {
    @Test fun onlyDirectNetEaseCatalogCanAutocomplete() {
        assertEquals("synthetic phrase", desktopSuggestionPrefix(" synthetic phrase ", MusicSource.Netease, true, false, false))
        for (source in listOf(MusicSource.Local, MusicSource.Spotify, null))
            assertNull(desktopSuggestionPrefix("synthetic phrase", source, true, false, false))
        assertNull(desktopSuggestionPrefix("synthetic phrase", MusicSource.Netease, true, true, false))
        assertNull(desktopSuggestionPrefix("synthetic phrase", MusicSource.Netease, true, false, true))
        assertNull(desktopSuggestionPrefix("synthetic phrase", MusicSource.Netease, false, false, false))
    }
    @Test fun blankLinksAndControlTextStayOutOfOptionalAutocomplete() {
        for (input in listOf("", " ", "x", "line\nbreak", "https://example.invalid/path", "Look at www.example.invalid",
            "file:///tmp/synthetic", "spotify:track:synthetic", "z".repeat(121))) {
            assertNull(desktopSuggestionPrefix(input, MusicSource.Netease, true, false, false), input)
        }
        assertEquals("夜曲", desktopSuggestionPrefix("夜曲", MusicSource.Netease, true, false, false))
    }
}
