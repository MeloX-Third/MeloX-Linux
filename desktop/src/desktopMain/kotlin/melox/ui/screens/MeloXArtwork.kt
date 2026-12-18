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
    val bitmap = rememberMeloXArtworkBitmap(cacheKey) {
        try {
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

    if (bitmap != null) {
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
