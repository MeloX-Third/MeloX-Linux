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
import melox.model.SearchSong
import melox.music.model.MusicResourceId

data class DesktopPlaylistLocation(
    val playlistIdentity: String,
    val allTracks: List<SearchSong>,
    val currentTrack: MusicResourceId?,
    val clearFilter: () -> Unit,
)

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
