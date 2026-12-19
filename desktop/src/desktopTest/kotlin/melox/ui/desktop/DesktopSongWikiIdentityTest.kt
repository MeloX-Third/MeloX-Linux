package melox.ui.desktop

import kotlinx.coroutines.runBlocking
import melox.model.SearchSong
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import melox.music.model.MusicTrack
import kotlin.test.*

class DesktopSongWikiIdentityTest {
    @Test fun typedProviderIdAndNotTheNumericEnvelopeControlsVisibility() {
        fun song(source: MusicSource, value: String): SearchSong {
            val track = MusicTrack(MusicResourceId(source, value), "Synthetic", emptyList())
            return SearchSong(999, "Synthetic", "", "", null, providerTrack = track)
        }
        assertEquals(701L, song(MusicSource.Netease, "701").neteaseSongId)
        for (source in listOf(MusicSource.Local, MusicSource.QQMusic, MusicSource.Jellyfin))
            assertNull(song(source, "701").neteaseSongId)
        assertNull(song(MusicSource.Netease, "0").neteaseSongId)
        assertNull(song(MusicSource.Netease, "-701").neteaseSongId)
        assertNull(song(MusicSource.Netease, "not-numeric").neteaseSongId)
        assertEquals(701L, SearchSong(701, "Legacy NetEase", "", "", null).neteaseSongId)
        assertNull(SearchSong(0, "Invalid legacy ID", "", "", null).neteaseSongId)
    }

    @Test fun nonpositiveIdsFailBeforeReadingProviderState() = runBlocking {
        assertFailsWith<IllegalArgumentException> { loadDesktopSongWiki(0L) }
        assertFailsWith<IllegalArgumentException> { loadDesktopSongWiki(-701L) }
        Unit
    }
}
