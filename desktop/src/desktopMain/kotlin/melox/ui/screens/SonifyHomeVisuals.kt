package melox.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.abs
import melox.ui.legal.pinnedString

/** Borrowed pixels. The production path owns this bitmap inside the existing artwork lease. */
internal val LocalSonifyFixturePlay = staticCompositionLocalOf<((melox.music.model.MusicTrack) -> Unit)?> { null }
internal val LocalSonifyFixtureArtwork = staticCompositionLocalOf<((String?) -> ImageBitmap?)?> { null }

internal fun sonifyPageRanges(count: Int): List<IntRange> =
    (0 until count.coerceAtLeast(0)).chunked(4).map { it.first()..it.last() }

internal fun sonifyPageKeys(anchors: List<Any>): List<Pair<Any, Int>> {
    val occurrences = mutableMapOf<Any, Int>()
    return anchors.map { anchor ->
        val seen = occurrences[anchor] ?: 0
        occurrences[anchor] = seen + 1
        anchor to seen
    }
}

internal fun sonifyPageTarget(key: Key, current: Int, count: Int, rtl: Boolean): Int? {
    if (count <= 0) return null
    return when (key) {
        Key.DirectionLeft -> current + if (rtl) 1 else -1
        Key.DirectionRight -> current + if (rtl) -1 else 1
        Key.MoveHome -> 0
        Key.MoveEnd -> count - 1
        else -> return null
    }.coerceIn(0, count - 1)
}

/** The same already-decoded cover produces a bounded dark, blurred-color title band. */
internal fun sonifyCoverMask(source: ImageBitmap): ImageBitmap {
    val size = 32
    val bitmap = ImageBitmap(size, size)
    val canvas = Canvas(bitmap)
    val bounds = Rect(0f, 0f, size.toFloat(), size.toFloat())
    canvas.drawRect(bounds, Paint().apply { color = Color(0xff16151a) })
    canvas.drawImageRect(source, srcSize = IntSize(source.width, source.height), dstSize = IntSize(size, size),
        paint = Paint().apply {
            filterQuality = FilterQuality.Medium
            colorFilter = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(3f) })
        })
    // Explicitly opaque, independent of source alpha. White captions stay legible even over white cover art.
    canvas.drawRect(bounds, Paint().apply { color = Color.Black.copy(alpha = .68f) })
    return bitmap
}

@Composable
internal fun SonifyHeroCover(
    artwork: String?, fallback: Color, modifier: Modifier, caption: @Composable () -> Unit,
) {
    val artworkFixture = LocalSonifyFixtureArtwork.current
    val render: @Composable (ImageBitmap?, Modifier) -> Unit = { bitmap, coverModifier ->
        val mask = remember(bitmap) { bitmap?.let(::sonifyCoverMask) }
        DisposableEffect(mask) {
            onDispose { mask?.asSkiaBitmap()?.close() }
        }
        if (bitmap != null) {
            Image(BitmapPainter(bitmap), contentDescription = null, modifier = coverModifier, contentScale = ContentScale.Crop)
        } else Box(coverModifier.background(fallback))
        Box(Modifier.fillMaxWidth().background(Color(0xff19181e))) {
            if (mask != null) Image(BitmapPainter(mask), contentDescription = null,
                modifier = Modifier.matchParentSize().testTag("sonify-caption-mask"), contentScale = ContentScale.FillBounds)
            caption()
        }
    }
    if (artworkFixture == null) MeloXSonifyDecodedArtwork(artwork, fallback, modifier, render)
    else render(artworkFixture(artwork), modifier)
}

/** Compose Desktop mouse drag uses discrete one-page snap, not track activation. */
private fun Modifier.sonifyMouseSnap(canStep: Boolean, onStep: (Int) -> Unit): Modifier = composed {
    val allowStep by rememberUpdatedState(canStep)
    val step by rememberUpdatedState(onStep)
    pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (down.type != PointerType.Mouse) return@awaitEachGesture
            val slop = viewConfiguration.touchSlop
            val threshold = maxOf(48.dp.toPx(), slop * 2f)
            var claimed = false
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.count { it.pressed } > 1) break
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                val delta = change.position - down.position
                if (!claimed && abs(delta.y) > slop && abs(delta.y) >= abs(delta.x)) break
                if (!claimed && abs(delta.x) > slop && abs(delta.x) > abs(delta.y) * 1.20f) claimed = true
                if (claimed) change.consume()
                if (!change.pressed) {
                    if (claimed && allowStep && abs(delta.x) >= threshold) step(if (delta.x < 0) 1 else -1)
                    break
                }
            }
        }
    }
}

@Composable
internal fun SonifyHomePages(
    state: PagerState,
    tag: String,
    reduceMotion: Boolean,
    pageSize: PageSize = PageSize.Fill,
    pageSpacing: androidx.compose.ui.unit.Dp = 12.dp,
    trailingSpace: androidx.compose.ui.unit.Dp = 0.dp,
    pageKey: (Int) -> Any,
    page: @Composable (Int) -> Unit,
) {
    if (state.pageCount == 0) return
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    fun open(index: Int) {
        if (index !in 0 until state.pageCount || index == state.currentPage) return
        scope.launch {
            if (reduceMotion) state.scrollToPage(index) else state.animateScrollToPage(index)
        }
    }
    val modifier = if (state.pageCount > 1) Modifier.onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) false
        else sonifyPageTarget(event.key, state.currentPage, state.pageCount, rtl)?.let { open(it); true } ?: false
    }.focusRequester(focus).focusable() else Modifier
    Column(modifier.fillMaxWidth().testTag(tag)) {
        HorizontalPager(state = state, pageSize = pageSize, pageSpacing = pageSpacing,
            contentPadding = PaddingValues(end = trailingSpace),
            userScrollEnabled = !reduceMotion && state.pageCount > 1,
            beyondViewportPageCount = 0,
            key = pageKey, modifier = Modifier.fillMaxWidth().sonifyMouseSnap(!reduceMotion && state.pageCount > 1) { direction ->
                open(state.currentPage + if (rtl) -direction else direction)
            }, pageContent = { page(it) })
        if (state.pageCount > 1) {
            Row(Modifier.align(Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                val previous = pinnedString("desktop_sonify_previous_page")
                val next = pinnedString("desktop_sonify_next_page")
                TextButton(onClick = { focus.requestFocus(); open(state.currentPage - 1) }, enabled = state.currentPage > 0,
                    modifier = Modifier.testTag("$tag-prev").semantics { contentDescription = previous }) {
                    Text(if (rtl) "›" else "‹")
                }
                Text("${state.currentPage + 1} / ${state.pageCount}", Modifier.testTag("$tag-indicator"))
                TextButton(onClick = { focus.requestFocus(); open(state.currentPage + 1) }, enabled = state.currentPage < state.pageCount - 1,
                    modifier = Modifier.testTag("$tag-next").semantics { contentDescription = next }) {
                    Text(if (rtl) "‹" else "›")
                }
            }
        }
    }
}

@Composable
internal fun SonifySongCover(url: String?, fallback: Color, modifier: Modifier) {
    val fixture = LocalSonifyFixtureArtwork.current
    if (fixture == null) MeloXBrowseArtworkImage(url, fallback, modifier)
    else {
        val bitmap = fixture(url)
        if (bitmap == null) Box(modifier.background(fallback))
        else Image(BitmapPainter(bitmap), contentDescription = null, modifier = modifier, contentScale = ContentScale.Crop)
    }
}
