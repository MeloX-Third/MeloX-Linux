package melox.ui.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import melox.account.NeteaseSessionStore
import melox.library.NeteaseLibraryFavoriteView
import melox.library.NeteaseLibrarySnapshot
import melox.library.NeteasePlaylistSummary
import melox.model.SearchSong

internal data class WideLibraryOwner(val userId: Long, val revision: Long)

internal fun verifiedWideLibraryOwner(cookie: String, revision: Long): WideLibraryOwner? =
    NeteaseSessionStore.knownLibraryUserId(cookie, revision)?.let { WideLibraryOwner(it, revision) }

internal fun requireWideLibraryOwner(owner: WideLibraryOwner, cookie: String) {
    if (verifiedWideLibraryOwner(cookie, owner.revision) != owner) throw CancellationException("Library account changed")
}

/** Latest in-process view for the one verified session, not an archive of other accounts. */
internal class WideLibraryMemory {
    private var owner: WideLibraryOwner? = null
    private var favorites: NeteaseLibraryFavoriteView? = null
    private var playlists: List<NeteasePlaylistSummary>? = null
    private val removedPlaylists = linkedSetOf<Long>()

    @Synchronized fun bind(next: WideLibraryOwner?) {
        if (owner == next) return
        owner = next
        favorites = null
        playlists = null
        removedPlaylists.clear()
    }

    @Synchronized fun favorites(forOwner: WideLibraryOwner): NeteaseLibraryFavoriteView? =
        favorites.takeIf { owner == forOwner }

    @Synchronized fun playlists(forOwner: WideLibraryOwner): List<NeteasePlaylistSummary>? =
        playlists.takeIf { owner == forOwner }

    @Synchronized fun recordFavorites(forOwner: WideLibraryOwner, value: NeteaseLibraryFavoriteView) {
        if (owner == forOwner) favorites = value
    }

    @Synchronized fun recordPlaylists(forOwner: WideLibraryOwner, value: List<NeteasePlaylistSummary>): List<NeteasePlaylistSummary> {
        if (owner != forOwner) throw CancellationException("Library account changed")
        // A provider response which has not yet reflected our successful mutation must not
        // resurrect the item on retry. A different verified session starts a new catalog.
        return filterPlaylists(forOwner, value).also { playlists = it }
    }

    @Synchronized fun filterPlaylists(forOwner: WideLibraryOwner, value: List<NeteasePlaylistSummary>) =
        if (owner != forOwner) emptyList()
        else value.filter { it.id > 0 && it.id !in removedPlaylists }.distinctBy(NeteasePlaylistSummary::id)

    @Synchronized fun confirmRemoval(forOwner: WideLibraryOwner, playlistId: Long) {
        if (owner == forOwner && playlistId > 0) {
            removedPlaylists += playlistId
            playlists = playlists?.filterNot { it.id == playlistId }
        }
    }
}

internal val recentWideLibrary = WideLibraryMemory()

internal fun NeteaseLibrarySnapshot.savedWideFavorites(): NeteaseLibraryFavoriteView {
    val byId = likedSongs.filter { it.id > 0 }.distinctBy(SearchSong::id).associateBy(SearchSong::id)
    val ordered = favoriteOrderedIds?.filter { it > 0 }?.distinct()
    return NeteaseLibraryFavoriteView(ordered?.mapNotNull(byId::get) ?: byId.values.toList(), ordered, likedPlaylistId)
}

internal fun retainWideFavoriteOrder(
    latest: NeteaseLibraryFavoriteView,
    prior: NeteaseLibraryFavoriteView?,
): NeteaseLibraryFavoriteView {
    val newById = latest.songs.filter { it.id > 0 }.distinctBy(SearchSong::id).associateBy(SearchSong::id)
    val samePlaylist = prior?.takeIf { latest.playlistId != null && it.playlistId == latest.playlistId }
    // Only a verified new membership is allowed to reuse metadata for IDs absent from the
    // fresh details response. If the order source is unavailable, display fresh membership only.
    val verified = latest.verifiedOrder?.filter { it > 0 }?.distinct()
    if (verified != null) {
        val savedById = samePlaylist?.songs.orEmpty().associateBy(SearchSong::id)
        return latest.copy(songs = verified.mapNotNull { newById[it] ?: savedById[it] }, verifiedOrder = verified)
    }
    val savedOrder = samePlaylist?.verifiedOrder.orEmpty()
    val displayed = (savedOrder + newById.keys).distinct().mapNotNull(newById::get)
    return latest.copy(songs = displayed)
}

/** Deliberately read-only: no cached artwork URLs, network callbacks, playback, or write controls. */
@Composable
internal fun DesktopCachedNeteaseLibrary(
    section: String,
    title: String,
    names: List<Pair<String, String>>,
    refreshing: Boolean,
    onRetry: () -> Unit,
) {
    val scroll = androidx.compose.foundation.lazy.rememberLazyListState()
    LazyColumn(
        state = scroll,
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .desktopPromotedDragScroll(scroll).testTag("desktop-library:$section"),
        contentPadding = PaddingValues(horizontal = 34.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item("header") {
            Column(Modifier.padding(bottom = 10.dp)) {
                Text(desktopString(title), fontSize = 32.sp, fontWeight = FontWeight.Bold)
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        desktopString(if (refreshing) "ui.desktop.library.offline_refreshing" else "ui.desktop.library.offline_read_only"),
                        Modifier.weight(1f).testTag("desktop-library-offline-status")
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    DesktopDialogButton("ui.common.retry", !refreshing, "desktop-library-offline-retry", onClick = onRetry)
                }
            }
        }
        if (names.isEmpty()) item("saved-empty") {
            Text(desktopString("ui.desktop.library.offline_empty"), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        itemsIndexed(names) { index, (name, subtitle) ->
            Column(Modifier.fillMaxWidth().padding(vertical = 5.dp).testTag("desktop-library-offline-row:$index")) {
                Text(name, fontWeight = FontWeight.Medium)
                if (subtitle.isNotBlank()) Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
