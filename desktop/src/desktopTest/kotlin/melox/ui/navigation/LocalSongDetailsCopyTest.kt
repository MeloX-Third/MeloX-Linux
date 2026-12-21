package melox.ui.navigation

import melox.music.model.MusicAlbumRef
import melox.music.model.MusicArtistRef
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import melox.music.model.MusicTrack
import melox.music.model.ProviderTrackMetadata
import melox.music.provider.MeloXLegacyUiBridge
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LocalSongDetailsCopyTest {
    private fun track(title: String, vararg artists: String, source: MusicSource = MusicSource.Local) =
        MeloXLegacyUiBridge.track(MusicTrack(
            id = MusicResourceId(source, "private-file-key-012"),
            title = title,
            artists = artists.map { MusicArtistRef(name = it) },
            album = MusicAlbumRef(name = "excluded album", artworkUrl = "file:///home/fixture/cover.jpg"),
            providerMetadata = ProviderTrackMetadata.Local("file:///home/fixture/private.wav", "secret-index-key"),
        ))

    @Test fun onlyDisplaysTitleAndArtists() {
        assertEquals("Fixture Song · AC/DC / 艺术家",
            localSongDetailsCopyText(track("Fixture Song", "AC/DC", "艺术家", "AC/DC")))
    }

    @Test fun stripsControlAndDirectionOverridesWithoutDiscardingRtlText() {
        assertEquals("أغنية جديدة · هنرمند",
            localSongDetailsCopyText(track(" أغنية\r\n\u202eجديدة ", "هنرمند\t")))
    }

    @Test fun dropsPathsUrlsAndCredentialShapedTagsRatherThanTruncatingThem() {
        val bad = listOf(
            "/home/fixture/private.wav", "C:\\Users\\fixture\\private.wav", "\\\\host\\fixture\\private.wav",
            "~/Music/private.wav", "../player/private.wav", "library/private.FLAC",
            "source: file:///home/fixture/private.wav", "source: https://fixture.invalid/private",
            "authorization: Bearer fixture-token", "release / (api_key=fixture-token)", "Cookie: fixture-value",
            "x".repeat(241),
        )
        bad.forEach { value ->
            assertEquals("Fixture Song", localSongDetailsCopyText(track("Fixture Song", value)), value)
            assertNull(localSongDetailsCopyText(track(value, value)), value)
        }
    }

    @Test fun separateFromPublicProviderTransport() {
        val local = track("Fixture Song")
        val publicTrack = track("Public Song", source = MusicSource.Spotify)
        assertNull(songShareUrl(local))
        assertNull(localSongDetailsCopyText(publicTrack))
        assertEquals("https://open.spotify.com/track/private-file-key-012", songShareUrl(publicTrack))
    }
}
