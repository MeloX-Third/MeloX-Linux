package melox.ui.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import melox.music.model.MusicResourceId
import melox.music.model.MusicTrack
import melox.playback.ProviderPlaybackCommands
import melox.settings.MeloXAppLanguage
import melox.ui.foundation.MeloXSymbol

/** Only the three new device-indexed song surfaces; existing online and playlist detail paths stay unchanged. */
@Composable
internal fun SonifyLocalSongs(
    title: String,
    tracks: List<MusicTrack>,
    empty: String,
    onBack: (() -> Unit)? = null,
    onRefresh: (() -> Unit)? = null,
) {
    var keyword by rememberSaveable { mutableStateOf("") }
    var order by rememberSaveable { mutableStateOf(SonifyLocalTrackSort.Default.name) }
    var descending by rememberSaveable { mutableStateOf(false) }
    var orderMenu by remember { mutableStateOf(false) }
    val mode = SonifyLocalTrackSort.entries.firstOrNull { it.name == order } ?: SonifyLocalTrackSort.Default
    val locale = MeloXAppLanguage.locale
    val query = remember(tracks, keyword, mode, descending, locale) {
        SonifyLocalTrackQuery(tracks, keyword, mode, descending, locale)
    }
    var finished by remember { mutableStateOf<Pair<SonifyLocalTrackQuery, List<MusicTrack>>?>(null) }
    LaunchedEffect(query) {
        val result = withContext(Dispatchers.Default) { sonifyVisibleLocalTracks(query) }
        finished = query to result
    }
    // As soon as an input changes, neither an older asynchronous result nor its controls can play.
    val visible = finished?.takeIf { it.first === query }?.second
    fun play(picked: MusicResourceId? = null, shuffle: Boolean = false) {
        val shown = finished ?: return
        val liveMode = SonifyLocalTrackSort.entries.firstOrNull { it.name == order } ?: SonifyLocalTrackSort.Default
        if (shown.first !== query || shown.first.text != keyword || shown.first.sort != liveMode ||
            shown.first.descending != descending) return
        sonifyLocalPlayback(shown.second, picked, shuffle)?.let { queue ->
            ProviderPlaybackCommands.playQueue(queue.tracks, queue.first)
        }
    }
    LazyColumn(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).testTag("sonify-local-tracks"),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 150.dp)) {
        item("title") { SonifyLibraryTitle(title, onBack, onRefresh) }
        item("search-and-order") {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 2.dp)) {
                OutlinedTextField(
                    value = keyword, onValueChange = { keyword = it }, singleLine = true,
                    label = { Text(sonifyText("song_search"), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.fillMaxWidth().testTag("sonify-local-search"),
                    trailingIcon = if (keyword.isNotEmpty()) ({
                        TextButton({ keyword = "" }, Modifier.testTag("sonify-local-search-clear")) {
                            Text(sonifyText("clear_search"), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }) else null,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(Modifier.weight(1f)) {
                        TextButton({ orderMenu = true }, Modifier.testTag("sonify-local-sort").semantics {
                            stateDescription = sonifyText(mode.labelKey())
                        }) {
                            Text(sonifyText(mode.labelKey()), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        DropdownMenu(expanded = orderMenu, onDismissRequest = { orderMenu = false }) {
                            SonifyLocalTrackSort.entries.forEach { option ->
                                DropdownMenuItem(
                                    text = { Text(sonifyText(option.labelKey())) },
                                    onClick = { order = option.name; orderMenu = false },
                                    modifier = Modifier.testTag("sonify-local-sort:${option.name}"),
                                )
                            }
                        }
                    }
                    TextButton({ descending = !descending }, Modifier.weight(1f).testTag("sonify-local-direction")) {
                        Text(sonifyText(if (descending) "sort_desc" else "sort_asc"), maxLines = 2)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton({ play() }, Modifier.weight(1f).testTag("sonify-local-play-all"), enabled = !visible.isNullOrEmpty()) {
                        Text(sonifyText("play_all"), maxLines = 2)
                    }
                    TextButton({ play(shuffle = true) }, Modifier.weight(1f).testTag("sonify-local-shuffle"), enabled = !visible.isNullOrEmpty()) {
                        Text(sonifyText("play_shuffle"), maxLines = 2)
                    }
                }
            }
        }
        when {
            visible == null -> item("matching") { CircularProgressIndicator(Modifier.padding(18.dp).testTag("sonify-local-matching")) }
            visible.isEmpty() -> item("empty") {
                Text(if (tracks.isEmpty()) empty else sonifyText("song_no_matches"), Modifier.padding(18.dp).testTag("sonify-local-no-matches"))
            }
            else -> itemsIndexed(visible, key = { _, track -> track.id.value }) { index, track ->
                SonifyLibraryRow(track.title, track.artists.joinToString(" / ") { it.name },
                    MeloXSymbol.MusicNote, "sonify-local-track:$index", disclose = false) { play(track.id) }
                SonifyLibraryDivider()
            }
        }
    }
}

private fun SonifyLocalTrackSort.labelKey(): String = when (this) {
    SonifyLocalTrackSort.Default -> "sort_default"
    SonifyLocalTrackSort.Name -> "sort_name"
    SonifyLocalTrackSort.Artist -> "sort_artist"
    SonifyLocalTrackSort.Duration -> "sort_duration"
}
