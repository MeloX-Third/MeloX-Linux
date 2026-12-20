package melox.ui.desktop

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import melox.library.PlaylistLocation
import melox.library.PlaylistTrackOccurrence
import melox.library.findScopedPlaylistLocation
import melox.model.SearchSong
import melox.music.model.MusicResourceId
import java.util.Locale

data class DesktopPlaylistLocation @JvmOverloads constructor(
    val playlistIdentity: String,
    val allTracks: List<SearchSong>,
    val currentTrack: MusicResourceId?,
    val clearFilter: () -> Unit,
    val activeOccurrence: PlaylistTrackOccurrence? = null,
    val allOccurrences: List<PlaylistTrackOccurrence?> = emptyList(),
    val visibleOccurrences: List<PlaylistTrackOccurrence?> = emptyList(),
    val localPlaylistIdentity: MusicResourceId? = null,
) {
    fun resolve(visible: List<SearchSong>): PlaylistLocation = findScopedPlaylistLocation(
        currentTrack, allTracks, visible, localPlaylistIdentity, activeOccurrence, allOccurrences, visibleOccurrences,
    )
}

/** Snapshot the occurrence as well as the song; the same song can advance to a different queue entry. */
internal data class PlaylistLocationRequest(val playlistIdentity: String, val track: MusicResourceId, val occurrence: PlaylistTrackOccurrence?)

internal fun playlistOccurrenceUnavailableText(locale: Locale): String = when (locale.language) {
    "zh" -> if (locale.country in setOf("TW", "HK", "MO") || locale.script == "Hant")
        "無法確認正在播放的是歌單中的哪一筆。" else "无法确认正在播放的是歌单中的哪一项。"
    "ja" -> "再生中の曲がプレイリストのどの項目かを確認できません。"
    "tr" -> "Çalınan parçanın çalma listesindeki hangi kayıt olduğu belirlenemedi."
    else -> "The playing entry could not be identified in this playlist."
}

/** Native desktop tap detection; commit a double only after the third click had a chance. */
@Composable
internal fun Modifier.playlistTitleGestures(onLocate: () -> Unit, onTop: () -> Unit): Modifier {
    val locate by rememberUpdatedState(onLocate)
    val top by rememberUpdatedState(onTop)
    return pointerInput(Unit) {
        val timeout = viewConfiguration.doubleTapTimeoutMillis
        coroutineScope {
            var count = 0
            var dispatch: Job? = null
            detectTapGestures(onTap = {
                dispatch?.cancel()
                count += 1
                if (count == 3) {
                    count = 0
                    top()
                } else {
                    dispatch = launch {
                        delay(timeout)
                        val action = count
                        count = 0
                        if (action == 2) locate()
                    }
                }
            })
        }
    }
}
