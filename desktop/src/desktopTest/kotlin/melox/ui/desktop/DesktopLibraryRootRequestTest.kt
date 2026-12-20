package melox.ui.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import melox.settings.DesktopPageAppearance

class DesktopLibraryRootRequestTest {
    @Test fun sonifyStartsAtTheHubWithoutReadingAProviderDefault() {
        val selected = DesktopLibraryRootRequest.initial(DesktopPageAppearance.Sonify) {
            error("Sonify must not use an old or new provider's classic default")
        }
        assertNull(selected.page)
        assertEquals(0L, selected.replay)
    }

    @Test fun meloxKeepsTheBuiltinOrPluginDefaultUnchanged() {
        for (existing in listOf("Songs", "Playlists", null)) {
            assertEquals(existing, DesktopLibraryRootRequest.initial(DesktopPageAppearance.MeloX) { existing }.page)
        }
    }

    @Test fun explicitSonifyRoutesKeepTheirPageAndANewRootClickReopensTheHub() {
        val hub = DesktopLibraryRootRequest.initial(DesktopPageAppearance.Sonify) { "Songs" }
        val songs = hub.selectLibrary("Songs", DesktopPageAppearance.Sonify)
        assertEquals("Songs", songs.page)
        assertEquals(hub.replay, songs.replay)
        val back = songs.selectLibrary(null, DesktopPageAppearance.Sonify)
        assertNull(back.page)
        assertEquals(hub.replay + 1, back.selectLibrary(null, DesktopPageAppearance.Sonify).replay)
        val sameShortcut = songs.selectLibrary("Songs", DesktopPageAppearance.Sonify)
        assertEquals("Songs", sameShortcut.page)
        assertEquals(songs.replay + 1, sameShortcut.replay)
    }

    @Test fun classicDoesNotRecreateItsScreenWhenTheSameEntryIsClicked() {
        val current = DesktopLibraryRootRequest.initial(DesktopPageAppearance.MeloX) { "Playlist" }
        assertEquals(current, current.selectLibrary("Playlist", DesktopPageAppearance.MeloX))
    }
}
