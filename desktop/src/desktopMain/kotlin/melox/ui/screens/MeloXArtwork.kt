package melox.ui.screens

import melox.network.openCountedArtwork
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import melox.platform.logDebug
import melox.ui.artwork.rememberMeloXArtworkBitmap

/**
 * Desktop artwork loader. Android uses coil3 AsyncImage; the desktop port
 * fetches the URL on IO and caches decoded ImageBitmaps in memory.
 */
@Composable
fun MeloXArtworkImage(
    url: String?,
    fallbackColor: Color,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    browseThumbnail: Boolean = false,
) = MeloXArtworkImageInternal(url, fallbackColor, modifier, contentDescription, browseThumbnail, null)

@Composable
internal fun MeloXPlaybackArtworkImage(
    nativeCoverId: Long?, url: String?, fallbackColor: Color, modifier: Modifier = Modifier,
    contentDescription: String? = null,
) = MeloXArtworkImageInternal(url, fallbackColor, modifier, contentDescription, false, nativeCoverId)

internal fun melox.music.model.MusicTrack.nativeCoverId(): Long? =
    id.value.toLongOrNull()?.takeIf {
        it > 0 && it.toString() == id.value && id.source == melox.music.model.MusicSource.Netease
    }

internal fun melox.model.SearchSong.nativeCoverId(): Long? =
    providerTrack?.nativeCoverId() ?: id.takeIf { providerTrack == null && it > 0 }

@Composable
private fun MeloXArtworkImageInternal(
    url: String?, fallbackColor: Color, modifier: Modifier, contentDescription: String?,
    browseThumbnail: Boolean, nativeCoverId: Long?,
    decodedContent: (@Composable (ImageBitmap?, Modifier) -> Unit)? = null,
) {
    var measured by remember { mutableStateOf(IntSize.Zero) }
    val viewport = remember(measured) {
        if (measured.width <= 0 || measured.height <= 0) IntSize.Zero else IntSize(
            melox.ui.artwork.artworkSizeBucket(measured.width),
            melox.ui.artwork.artworkSizeBucket(measured.height),
        )
    }
    val sizedModifier = modifier.onSizeChanged { if (measured != it) measured = it }
    val revision by melox.provider.jellyfin.JellyfinSessionStore.revision.collectAsState()
    val session = remember(revision) { melox.provider.jellyfin.JellyfinSessionStore.read() }
    val variant = remember(browseThumbnail, url, measured, session) {
        val original = url
        if (browseThumbnail && !original.isNullOrBlank() && measured.width > 0 && measured.height > 0 &&
            melox.provider.jellyfin.JellyfinArtworkAccess.requestHeaders(original, session).isEmpty())
            melox.network.browseThumbnailUrl(original, maxOf(measured.width, measured.height))
        else null
    }
    val cacheKey = remember(url, session, variant, viewport) { url?.takeIf { it.isNotBlank() && viewport != IntSize.Zero }?.let {
        melox.provider.jellyfin.JellyfinArtworkAccess.cacheKey(it, session) + "#crop=${viewport.width}x${viewport.height}" + (variant?.let { "#thumb=$it" } ?: "")
    } }
    val requestedViewport = viewport
    val downloads = nativeCoverId?.let { melox.download.MeloXDownloadStore.instance() }
    // Reading the index snapshot triggers a repaint after hydration/removal; the backing record
    // lookup itself is O(1), even when the queue has many items.
    val record = downloads?.let { store ->
        if (store.downloads.isNotEmpty()) store.recordFor(requireNotNull(nativeCoverId)) else null
    }?.takeIf { it.artworkFileName != null }
    val offlineKey = record?.takeIf { viewport != IntSize.Zero }?.let {
        "managed-cover:$nativeCoverId:${it.downloadedAt}:${it.byteCount}:${viewport.width}x${viewport.height}"
    }
    // During cold hydration don't start a network artwork request before knowing whether native media exists.
    val combinedKey = if (downloads?.localIndexState?.loading == true) null
        else offlineKey?.let { "$it|${cacheKey.orEmpty()}" } ?: cacheKey
    val bitmap = rememberMeloXArtworkBitmap(combinedKey, cacheAllowed = offlineKey == null) {
        try {
            if (offlineKey != null) {
                val managed = downloads?.readPlaybackArtwork(requireNotNull(nativeCoverId))
                if (managed != null) {
                    val cover = runCatching {
                        melox.ui.artwork.decodeMeloXArtwork(managed, requestedViewport.width, requestedViewport.height)
                    }.getOrNull()
                    if (cover != null) return@rememberMeloXArtworkBitmap cover
                }
            }
            if (url.isNullOrBlank()) return@rememberMeloXArtworkBitmap null
            melox.network.readBrowseArtwork(checkNotNull(url), variant) { candidate ->
                val connection = melox.provider.jellyfin.JellyfinArtworkAccess.openConnection(candidate, session).apply {
                    connectTimeout = 10_000
                    readTimeout = 10_000
                }
                connection.openCountedArtwork().use { melox.ui.artwork.decodeMeloXArtwork(it.readBytes(), requestedViewport.width, requestedViewport.height) }
            }
        } catch (cancelled: java.util.concurrent.CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            logDebug("MeloXArtwork", "artwork load failed")
            null
        }
    }

    if (decodedContent != null) {
        decodedContent(bitmap, sizedModifier)
    } else if (bitmap != null) {
        Image(
            painter = BitmapPainter(bitmap),
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = sizedModifier,
        )
    } else {
        // Loading/failed placeholder: source-tinted gradient (stable surface so
        // the title never detaches from its card — Android parity comment).
        Box(
            modifier = sizedModifier.background(
                Brush.linearGradient(
                    listOf(
                        fallbackColor.copy(alpha = 0.55f),
                        fallbackColor.copy(alpha = 0.25f),
                    )
                )
            ),
        )
    }
}

/** Browse-surface image with Android-compatible CDN thumbnail requests; player artwork stays original. */
@Composable
fun MeloXBrowseArtworkImage(
    url: String?,
    fallbackColor: Color,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) = MeloXArtworkImage(url, fallbackColor, modifier, contentDescription, browseThumbnail = true)

/** Uses the existing single browse decode/lease; the caller must not retain its borrowed pixels. */
@Composable
internal fun MeloXSonifyDecodedArtwork(
    url: String?, fallback: Color, modifier: Modifier,
    content: @Composable (ImageBitmap?, Modifier) -> Unit,
) = MeloXArtworkImageInternal(url, fallback, modifier, null, true, null, content)
