package melox.ui.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import melox.model.SearchSong
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import melox.music.model.MusicTrack
import melox.music.model.ProviderTrackMetadata
import melox.provider.local.LocalProvider
import melox.settings.MeloXAppLanguage
import melox.ui.navigation.IndexedLocalGroup

private val MusicResourceId.isIndexedLocal: Boolean get() = source == MusicSource.Local

/** Null means this is not a Local action. A known Local action with a missing
 * identity must instead open the inert Unavailable view, never another source. */
internal fun SearchSong.indexedLocalGroupTarget(kind: SonifyLocalGroupKind): IndexedLocalGroup? {
    val track = providerTrack ?: return null
    val metadata = track.providerMetadata as? ProviderTrackMetadata.Local
    if (!track.id.isIndexedLocal && metadata == null) return null
    val identity = track.id.takeIf { it.isIndexedLocal && metadata?.fileKey == it.value }
    return IndexedLocalGroup(identity, kind)
}

/** An exact, current source-qualified track selects its existing library group.
 * Never use the menu's title, artist/album text or filesystem path to select it. */
internal fun resolveIndexedLocalGroup(
    tracks: List<MusicTrack>, target: IndexedLocalGroup,
): SonifyLocalGroup? {
    val id = target.trackId?.takeIf { it.isIndexedLocal } ?: return null
    val indexed = tracks.filter { it.id.isIndexedLocal }
    val selected = indexed.singleOrNull { it.id == id } ?: return null
    if ((selected.providerMetadata as? ProviderTrackMetadata.Local)?.fileKey != id.value) return null
    val safe = indexed.map { track ->
        val album = track.album
        val artists = track.artists
        if (album?.id?.isIndexedLocal != false && artists.none { it.id?.isIndexedLocal == false }) track
        else track.copy(album = album?.takeIf { it.id?.isIndexedLocal != false },
            artists = artists.filter { it.id?.isIndexedLocal != false })
    }
    // Some imported metadata can describe multiple artist groups. Do not pick
    // the first one or collapse different artist references by display name.
    return sonifyLocalGroups(safe, target.kind).singleOrNull { group -> group.tracks.any { it.id == id } }
}

@Composable
internal fun IndexedLocalGroupDestination(target: IndexedLocalGroup, onBack: () -> Unit) {
    var loading by remember(target) { mutableStateOf(target.trackId != null) }
    var group by remember(target) { mutableStateOf<SonifyLocalGroup?>(null) }
    val focus = remember(target) { FocusRequester() }
    LaunchedEffect(target) {
        withFrameNanos { }
        runCatching { focus.requestFocus() }
        if (target.trackId == null) return@LaunchedEffect
        try {
            val indexed = LocalProvider().indexedLibraryTracks()
            group = withContext(Dispatchers.Default) { resolveIndexedLocalGroup(indexed, target) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // No index or group: show the local unavailable state without searching elsewhere.
        } finally {
            loading = false
        }
    }
    val current = group
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
        .testTag("indexed-local-group-destination").focusRequester(focus).focusable()) {
        if (current != null) {
            // The same collection detail and Local transport as ordinary Sonify browsing.
            SonifyLocalSongs(current.title, current.tracks, empty = sonifyText("no_tags"), onBack = onBack)
        } else {
            val page = if (target.kind == SonifyLocalGroupKind.Album) "LocalAlbums" else "LocalArtists"
            Column(Modifier.fillMaxSize().padding(20.dp)) {
                SonifyLibraryTitle(sonifyText(page), onBack = onBack)
                if (loading) CircularProgressIndicator(Modifier.padding(horizontal = 18.dp))
                else Text(indexedGroupUnavailable(), Modifier.padding(horizontal = 18.dp)
                    .testTag("indexed-local-group-unavailable"))
            }
        }
    }
}

private fun indexedGroupUnavailable(): String = MeloXAppLanguage.locale.let { locale ->
    when (locale.language) {
        "zh" -> if (locale.script == "Hant" || locale.country in setOf("TW", "HK", "MO"))
            "找不到這首歌在本機曲庫中唯一對應的項目。" else "找不到这首歌在本地曲库里唯一对应的项。"
        "ja" -> "この曲に対応する項目をローカルライブラリ内で特定できません。"
        "tr" -> "Bu parçanın yerel arşivdeki karşılığı belirlenemiyor."
        else -> "Couldn't match this song to one exact entry in your local library."
    }
}
