package melox.ui.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.awaitCancellation
import melox.model.SearchSong
import melox.network.MeloXPodcast
import melox.network.MeloXPodcastProgram
import melox.network.browseThumbnailUrl
import melox.provider.jellyfin.JellyfinArtworkAccess
import melox.provider.jellyfin.JellyfinSession
import melox.ui.artwork.MeloXArtworkMemoryCache
import melox.ui.artwork.artworkSizeBucket
import melox.ui.foundation.MeloXSymbol
import melox.ui.foundation.MeloXSymbolIcon

/** Resolve a navigation target only from the catalog/series that is already visible. */
internal fun desktopPodcastEpisodeShow(episode: MeloXPodcastProgram, loaded: List<MeloXPodcast>): MeloXPodcast? =
    episode.radioId.takeIf { it > 0 }?.let { expected -> loaded.firstOrNull { it.id == expected } }

@Composable
internal fun DesktopPodcastEpisodeRow(
    index: Int, program: MeloXPodcastProgram, current: Boolean, playing: Boolean,
    onPlayRow: (SearchSong) -> Unit, onMore: (SearchSong, IntOffset) -> Unit, onDetails: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().testTag("desktop-podcast-episode-row:${program.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.weight(1f)) {
            val song = program.playbackSong
            if (song != null) {
                DesktopCollectionTrackRow(index, song, current, playing, false,
                    { onPlayRow(song) }, { onMore(song, it) }, showsArtwork = true)
            } else {
                Column(Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.Center) {
                    Text(program.name, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(program.radioName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        DesktopIconButton(
            MeloXSymbol.Info, "desktop-podcast-episode-open:${program.id}",
            desktopFormat("ui.desktop.podcasts.episode_details_named", program.name),
            MaterialTheme.colorScheme.onSurface, width = 36, onClick = onDetails,
        )
    }
}

/** No client, account or detail loader. A missing show/description/cover does not trigger a request. */
@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun DesktopPodcastEpisodeDialog(
    episode: MeloXPodcastProgram, onDismiss: () -> Unit,
    onPlay: (SearchSong) -> Unit, onShow: (() -> Unit)?,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val maxDialogHeight = (maxHeight - 28.dp).coerceAtLeast(140.dp)
            Surface(
                Modifier.widthIn(max = 552.dp).fillMaxWidth(.93f).heightIn(max = maxDialogHeight)
                    .testTag("desktop-podcast-episode-dialog:${episode.id}"),
                shape = RoundedCornerShape(12.dp),
                tonalElevation = 4.dp,
            ) {
                Column(
                    Modifier.verticalScroll(rememberScrollState()).padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Text(desktopString("ui.desktop.podcasts.episode_details"), style = MaterialTheme.typography.labelLarge)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        val cover = rememberDesktopPodcastCachedCover(episode.playbackSong?.artworkUrl ?: episode.artworkUrl)
                        if (cover != null) {
                            Image(cover, null, Modifier.size(72.dp).clip(RoundedCornerShape(9.dp)).testTag("desktop-podcast-episode-cover"),
                                contentScale = ContentScale.Crop)
                        } else {
                            Surface(Modifier.size(72.dp).testTag("desktop-podcast-episode-cover-placeholder"),
                                shape = RoundedCornerShape(9.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                                Box(contentAlignment = Alignment.Center) { MeloXSymbolIcon(MeloXSymbol.Podcast, size = 22) }
                            }
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(episode.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                            Text(episode.radioName, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (episode.durationMs > 0L) {
                                val seconds = episode.durationMs / 1_000L
                                val time = "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
                                Text(time, modifier = Modifier.testTag("desktop-podcast-episode-duration"),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    episode.description?.trim()?.takeIf(String::isNotEmpty)?.let {
                        Text(it, Modifier.testTag("desktop-podcast-episode-description"), style = MaterialTheme.typography.bodyMedium)
                    }
                    if (episode.playbackSong == null) {
                        Text(desktopString("ui.desktop.podcasts.episode_unavailable"),
                            Modifier.testTag("desktop-podcast-episode-unavailable"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        DesktopDialogButton("ui.common.back", tag = "desktop-podcast-episode-back", onClick = onDismiss)
                        if (onShow != null) DesktopDialogButton("ui.desktop.podcasts.episode_open_show",
                            tag = "desktop-podcast-episode-show", onClick = onShow)
                        episode.playbackSong?.let { song ->
                            DesktopDialogButton("ui.common.play", tag = "desktop-podcast-episode-play", prominent = true) { onPlay(song) }
                        }
                    }
                }
            }
        }
    }
}

/** The 42dp row already decoded this exact browse key. Enlarge that memory lease, not the request. */
@Composable
private fun rememberDesktopPodcastCachedCover(url: String?): ImageBitmap? {
    val rowPx = with(LocalDensity.current) { 42.dp.roundToPx() }
    val bucket = artworkSizeBucket(rowPx)
    val key = remember(url, rowPx, bucket) {
        url?.takeIf(String::isNotBlank)?.let { original ->
            JellyfinArtworkAccess.cacheKey(original, JellyfinSession()) + "#crop=${bucket}x$bucket" +
                (browseThumbnailUrl(original, rowPx)?.let { "#thumb=$it" } ?: "")
        }
    }
    var image by remember(key) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(key) {
        val lease = key?.let(MeloXArtworkMemoryCache::acquire) ?: return@LaunchedEffect
        try {
            image = lease.value
            awaitCancellation()
        } finally {
            lease.close()
        }
    }
    return image
}
