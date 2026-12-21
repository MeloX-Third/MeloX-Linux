package melox.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import melox.music.model.MusicSource
import melox.music.model.MusicTrack
import melox.playback.ProviderPlaybackCommands
import melox.provider.local.LocalProvider
import melox.recommendation.LocalRecommendationStore
import melox.ui.desktop.desktopString
import melox.ui.legal.pinnedString

@Composable
internal fun MeloXStandardLocalHome() {
    val index = LocalSonifyHomeIndex.current
    var catalogue by remember(index) { mutableStateOf<List<MusicTrack>?>(null) }
    var unavailable by remember(index) { mutableStateOf(false) }
    var retry by remember(index) { mutableStateOf(0) }
    LaunchedEffect(index, retry) {
        try {
            catalogue = (index?.invoke() ?: withContext(Dispatchers.IO) {
                LocalProvider().aggregationTracks(page = 1, pageSize = 1_000).items
            }).filter { it.id.source == MusicSource.Local }.distinctBy { it.id }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            unavailable = true
            catalogue = emptyList()
        }
    }
    val library = catalogue.orEmpty()
    val recommendationStore = LocalRecommendationStore
    val revision by recommendationStore.personalizationRevision.collectAsState()
    val permit = remember(revision) { recommendationStore.openHomeRecommendations() }
    var ranked by remember(permit, library) { mutableStateOf<List<MusicTrack>>(emptyList()) }
    LaunchedEffect(permit, library) {
        if (permit != null && library.isNotEmpty()) {
            val result = withContext(Dispatchers.IO) { permit.rank(library).take(5) }
            if (permit.isCurrent()) ranked = result
        }
    }
    val fixturePlay = LocalSonifyFixturePlay.current
    LazyColumn(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).testTag("melox-local-home"),
        contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        item("title") {
            Column(Modifier.padding(bottom = 12.dp)) {
                Text(desktopString("ui.navigation.home"), style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
                Text(pinnedString("desktop_standard_home_local_library"), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (permit?.isCurrent() == true && ranked.isNotEmpty()) item("recommended") {
            MeloXStandardLocalRecommendations(ranked) { permit.isCurrent() }
        }
        if (catalogue == null) item("loading") { CircularProgressIndicator() }
        else if (library.isEmpty()) item("empty") {
            val key = if (unavailable) "desktop_sonify_home_unavailable" else "desktop_sonify_home_empty"
            Text(pinnedString(key), color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (unavailable) TextButton(onClick = {
                unavailable = false
                catalogue = null
                retry++
            }) { Text(pinnedString("desktop_sonify_home_retry")) }
        } else {
            item("library") { Text(desktopString("ui.navigation.library"), style = MaterialTheme.typography.titleLarge) }
            items(library, key = { "local:" + it.id.value }) { track ->
                MeloXLocalHomeTrack(track) {
                    if (fixturePlay != null) fixturePlay(track)
                    else ProviderPlaybackCommands.playQueue(library, track.id)
                }
            }
        }
    }
}

internal data class MeloXHomeSavedRecommendations(
    val tracks: List<MusicTrack>,
    val isCurrent: () -> Boolean,
)

@Composable
internal fun meloXStandardSavedRecommendations(accountEpoch: Long): MeloXHomeSavedRecommendations {
    val store = LocalRecommendationStore
    val revision by store.personalizationRevision.collectAsState()
    // Do not repopulate a mounted provider Home from a previous account's
    // in-flight read. Re-entering Home starts a new explicit view.
    val arrivalEpoch = remember { accountEpoch }
    val permit = remember(accountEpoch, revision) {
        if (arrivalEpoch == accountEpoch) store.openHomeRecommendations() else null
    }
    val activeEpoch by rememberUpdatedState(accountEpoch)
    var tracks by remember(accountEpoch, permit) { mutableStateOf<List<MusicTrack>>(emptyList()) }
    LaunchedEffect(accountEpoch, permit) {
        if (permit != null) {
            val saved = withContext(Dispatchers.IO) {
                permit.savedTracks().filter { it.id.source == MusicSource.Local }.distinctBy { it.id }.take(5)
            }
            if (activeEpoch == accountEpoch && permit.isCurrent()) tracks = saved
        }
    }
    val isCurrent = { activeEpoch == accountEpoch && permit?.isCurrent() == true }
    return MeloXHomeSavedRecommendations(if (isCurrent()) tracks else emptyList(), isCurrent)
}

@Composable
internal fun MeloXStandardLocalRecommendations(tracks: List<MusicTrack>, isCurrent: () -> Boolean) {
    val fixturePlay = LocalSonifyFixturePlay.current
    Column(Modifier.testTag("desktop-home-local-recommendations")) {
        Text(pinnedString("desktop_standard_home_personal_local"), style = MaterialTheme.typography.titleLarge)
        for (track in tracks) MeloXLocalHomeTrack(track) {
            if (isCurrent()) {
                if (fixturePlay != null) fixturePlay(track)
                else ProviderPlaybackCommands.playQueue(tracks, track.id)
            }
        }
    }
}

@Composable
private fun MeloXLocalHomeTrack(track: MusicTrack, onClick: () -> Unit) {
    TextButton(onClick, Modifier.fillMaxWidth().testTag("melox-local-home-track:${track.id.value}"),
        contentPadding = ButtonDefaults.TextButtonContentPadding) {
        Column(Modifier.fillMaxWidth()) {
            Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurface)
            if (track.artistText.isNotBlank()) Text(track.artistText, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
