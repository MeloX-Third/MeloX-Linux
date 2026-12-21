package melox.ui.screens

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import melox.lyrics.*
import melox.music.model.MusicTrack
import melox.playback.PlaybackCommands
import melox.player.AudioPlayer
import melox.settings.MeloXLyricAnnotationDisplayMode
import melox.settings.MeloXSettingsRuntime
import melox.settings.MeloXPlayerBackgroundMode
import melox.settings.MeloXLyricsRenderingQuality
import melox.ui.player.ArtworkDynamicPaletteProvider
import melox.ui.glass.meloXLiquidButton
import melox.ui.glass.LocalMeloXLayerBackdrop
import androidx.compose.ui.graphics.toArgb
import melox.network.MeloXHttpClient
import okhttp3.Request
import melox.ui.navigation.MeloXBackHandler
import androidx.compose.foundation.focusable
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.platform.LocalFocusManager
import melox.settings.MeloXAppLanguage
import java.awt.Toolkit
import java.awt.EventQueue
import java.awt.datatransfer.StringSelection
import java.io.File
import javax.swing.JFileChooser
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// Only a line index and timestamp survive a modal close. Completion itself is deliberately
// not observable by Compose: finishing focus must not replace a focused modifier chain.
internal class LyricRowReturn(val index: Int, val timeMs: Long, private val started: Long = System.nanoTime()) {
    var finished = false
    fun pending(): Boolean = !finished && System.nanoTime() - started < 2_500_000_000L
}

private fun lyricRowActionName(): String = MeloXAppLanguage.locale.let {
    when (it.language) {
        "zh" -> if (it.script == "Hant" || it.country in setOf("TW", "HK", "MO")) "歌詞操作" else "歌词操作"
        "ja" -> "歌詞の操作"
        "tr" -> "Şarkı sözü işlemleri"
        else -> "Lyric actions"
    }
}

internal class MeloXPlayerLyricsState(val track: MusicTrack) {
    var document by mutableStateOf<LyricsDocument?>(null)
    var loading by mutableStateOf(true)
    var error by mutableStateOf<String?>(null)
    var shareSnapshot by mutableStateOf<VisibleLyricShare?>(null)
        private set

    var lyricRowReturn by mutableStateOf<LyricRowReturn?>(null)
        private set

    fun shareVisible(lines: List<LyricLine>, selectedLine: Int) {
        if (shareSnapshot != null) return
        lyricRowReturn?.finished = true
        shareSnapshot = VisibleLyricShare.capture(track.id, lines, selectedLine)
    }

    fun dismissShare(snapshot: VisibleLyricShare? = shareSnapshot, restoreFocus: Boolean = false) {
        if (shareSnapshot !== snapshot) return
        if (snapshot == null) {
            if (!restoreFocus) lyricRowReturn?.finished = true
            return
        }
        shareSnapshot = null
        lyricRowReturn = if (restoreFocus) {
            snapshot.lines.getOrNull(snapshot.initialIndex)?.let {
                LyricRowReturn(snapshot.initialIndex, it.timeMs)
            }
        } else null
    }
}

internal val LocalMeloXPlayerLyrics = staticCompositionLocalOf<MeloXPlayerLyricsState?> { null }
internal val MeloXLyricTimeMsKey = SemanticsPropertyKey<Long>("MeloXLyricTimeMs")
internal val MeloXLyricBrowsingKey = SemanticsPropertyKey<Boolean>("MeloXLyricBrowsing")
internal val MeloXLyricWordLinesKey = SemanticsPropertyKey<Int>("MeloXLyricWordLines")
internal val MeloXLyricDocumentKey = SemanticsPropertyKey<String>("MeloXLyricDocument")

/** Keep the source press indication without Desktop's persistent mouse-hover fill. */
private class LyricTouchInteractionSource : MutableInteractionSource {
    private val delegate = MutableInteractionSource()
    override val interactions = delegate.interactions
    override suspend fun emit(interaction: Interaction) {
        if (interaction !is HoverInteraction) delegate.emit(interaction)
    }
    override fun tryEmit(interaction: Interaction): Boolean =
        interaction is HoverInteraction || delegate.tryEmit(interaction)
}

/** Owned above the page layers, so loading/upgrades survive Artwork↔Lyrics↔Queue. */
@Composable
internal fun rememberMeloXPlayerLyrics(track: MusicTrack): MeloXPlayerLyricsState {
    val preference = melox.lyrics.requestedLyricPreference()
    // A new request owns new display state, including when language changes after 30s.
    // Cancelled loads/upgrades can only hold the retired state, never the new language's state.
    val lyricCacheRevision by MeloXLyricsLoad.shared.revision.collectAsState()
    val state = remember(track, preference, lyricCacheRevision, MeloXSettingsRuntime.automaticLyricSelectionEnabled,
        MeloXSettingsRuntime.lyricStrongBindingEnabled, MeloXSettingsRuntime.bilibiliLyricAudioAlignmentEnabled) {
        MeloXPlayerLyricsState(track)
    }
    LaunchedEffect(state) {
        state.loading = true
        state.error = null
        try {
            MeloXLyricsLoad.shared.observe(track, preference = preference).collect { document ->
                if (state.document == null || AudioPlayer.positionMs.value <= MeloXLyricsLoad.AmllUpgradeWindowMs) {
                    state.document = document
                }
                state.loading = false
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            state.error = error.message ?: "歌词加载失败"
        } finally {
            state.loading = false
        }
    }
    return state
}

@Composable
internal fun LyricsPage(
    track: MusicTrack,
    sourceColor: Color,
    interactive: Boolean = true,
    interfaceHidden: Boolean = false,
    onInterfaceInteraction: () -> Unit = {},
    onInterfaceVisibilityChange: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val owner = LocalMeloXPlayerLyrics.current?.takeIf { it.track.id == track.id } ?: rememberMeloXPlayerLyrics(track)
    CompositionLocalProvider(LocalMeloXPlayerLyrics provides owner) {
        VisibleSharedLyrics(track, owner, interactive, modifier) { inner ->
            DesktopLocalAutoSyncLyrics(track, owner.document, interactive, inner) { surface ->
                LyricsPageContent(track, sourceColor, interactive, interfaceHidden, onInterfaceInteraction, onInterfaceVisibilityChange, surface)
            }
        }
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun LyricsPageContent(
    track: MusicTrack,
    sourceColor: Color,
    interactive: Boolean = true,
    interfaceHidden: Boolean = false,
    onInterfaceInteraction: () -> Unit = {},
    onInterfaceVisibilityChange: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val surface = LocalMeloXLyricSurface.current
    if (MeloXSettingsRuntime.lyricsStyle != melox.settings.MeloXLyricsStyle.AppleMusic) {
        MeloXAlternativeLyricsPanel(track, modifier, onInterfaceInteraction, interactive)
        return
    }
    val state = LocalMeloXPlayerLyrics.current ?: rememberMeloXPlayerLyrics(track)
    val displayDocument = LocalSharedLyricDocument.current ?: state.document
    displayDocument?.takeIf { it.isUnsynchronized }?.let { plain ->
        key(track.id) { MeloXUnsynchronizedLyrics(plain, surface.foreground, interactive, modifier) }
        return
    }
    val playback by AudioPlayer.state.collectAsState()
    val renderedPosition = remember(track.id) { mutableLongStateOf(AudioPlayer.positionMs.value) }
    var anchorPosition by remember(track.id) { mutableLongStateOf(AudioPlayer.positionMs.value) }
    var anchorNanos by remember(track.id) { mutableLongStateOf(System.nanoTime()) }
    LaunchedEffect(track.id) {
        AudioPlayer.positionMs.collect {
            anchorPosition = it
            anchorNanos = System.nanoTime()
            renderedPosition.longValue = it
        }
    }
    val quality = MeloXSettingsRuntime.lyricRenderingQuality
    val refreshRate = min(MeloXSettingsRuntime.lyricRefreshRate, if (quality == MeloXLyricsRenderingQuality.Low) 30 else 60)
    LaunchedEffect(track.id, interactive, playback.isPlaying, refreshRate) {
        if (!interactive || !playback.isPlaying) return@LaunchedEffect
        var lastFrame = 0L
        val minimumNanos = 1_000_000_000L / refreshRate.coerceIn(30, 120)
        while (true) {
            val frame = withFrameNanos { it }
            if (lastFrame != 0L && frame - lastFrame < minimumNanos) continue
            lastFrame = frame
            renderedPosition.longValue = anchorPosition + (System.nanoTime() - anchorNanos) / 1_000_000L
        }
    }
    val bracketBacking = MeloXSettingsRuntime.qqBracketBackingVocals
    val pseudoTiming = MeloXSettingsRuntime.lyricPseudoTimingEnabled
    val document = remember(displayDocument, bracketBacking, pseudoTiming) {
        displayDocument?.let { source ->
            val display = if (bracketBacking) source.withParenthesizedBackingVocals() else source
            if (pseudoTiming) display.withPseudoTiming() else display
        }
    }
    val lines = document?.lines.orEmpty()
    val wordByWord = MeloXSettingsRuntime.lyricWordByWordEnabled
    val usesWordTiming = wordByWord && lines.any { it.syllables.isNotEmpty() }
    val lyricAdvance = effectiveBilibiliLyricAdvance(MeloXSettingsRuntime.lyricAdvanceMs, rememberBilibiliLyricOffset(track))
    val timedAdvance = if (track.id.source == melox.music.model.MusicSource.Bilibili || MeloXSettingsRuntime.lyricAdvanceAppliesToWordByWord) lyricAdvance else 0L
    val lineAdvance = if (usesWordTiming) timedAdvance else lyricAdvance
    val interludes = remember(lines) { MeloXLyricPresentation.interludes(lines) }
    val interludeByIndex = remember(interludes) { interludes.associateBy { it.followingLyricIndex } }
    val countdownEnabled = MeloXSettingsRuntime.lyricInterludeCountdownEnabled
    val activeInterlude by remember(interludes, countdownEnabled) { derivedStateOf {
        if (countdownEnabled) interludes.firstOrNull {
            renderedPosition.longValue >= it.startTimeMs && renderedPosition.longValue < it.followingLyricTimeMs
        } else null
    } }
    val active by remember(document, lineAdvance, countdownEnabled) { derivedStateOf {
        activeInterlude?.followingLyricIndex ?: document?.highlightedIndex(renderedPosition.longValue + lineAdvance,
            LyricHighlightStrategy.FirstSyllableOrLineStart) ?: -1
    } }
    val colorLead = MeloXSettingsRuntime.lyricFocusColorLeadMs
    val colorActive by remember(document, lineAdvance, colorLead) { derivedStateOf {
        document?.highlightedIndex(renderedPosition.longValue + lineAdvance + colorLead,
            LyricHighlightStrategy.FirstSyllableOrLineStart) ?: -1
    } }
    val activeTimedLines by remember(document, timedAdvance) { derivedStateOf {
        document?.let { LyricTimelineProcessor.activeTimedLineIndexes(it, renderedPosition.longValue + timedAdvance) }.orEmpty()
    } }
    val timeProvider = remember(track.id, timedAdvance) { { renderedPosition.longValue + timedAdvance } }
    val listState = key(track.id) { rememberLazyListState() }
    val rowHeights = remember(document) { mutableStateMapOf<Int, Int>() }
    var browsing by remember(track.id) { mutableStateOf(false) }
    var interactionGeneration by remember(track.id) { mutableIntStateOf(0) }
    var scrollHideDistance by remember(track.id) { mutableFloatStateOf(0f) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val latestInteract = rememberUpdatedState(onInterfaceInteraction)
    val latestVisibility = rememberUpdatedState(onInterfaceVisibilityChange)
    val latestHidden = rememberUpdatedState(interfaceHidden)
    val hideThresholdPx = with(density) { MeloXSettingsRuntime.lyricScrollHideThresholdDp.dp.toPx() }
    val latestThreshold = rememberUpdatedState(hideThresholdPx)
    val userScroll = remember(track.id) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || abs(available.y) < .01f) return Offset.Zero
                browsing = true
                interactionGeneration += 1
                if (available.y > 0f) {
                    scrollHideDistance = 0f
                    latestInteract.value()
                    latestVisibility.value(true)
                } else {
                    if (!latestHidden.value) latestInteract.value()
                    scrollHideDistance += -available.y
                    if (scrollHideDistance >= latestThreshold.value) {
                        scrollHideDistance = 0f
                        if (!latestHidden.value) latestVisibility.value(false)
                    }
                }
                return Offset.Zero
            }
        }
    }
    LaunchedEffect(browsing, interactionGeneration, MeloXSettingsRuntime.lyricFollowDelayMs) {
        if (!browsing) return@LaunchedEffect
        delay(MeloXSettingsRuntime.lyricFollowDelayMs.toLong())
        browsing = false
    }

    BoxWithConstraints(modifier.fillMaxSize().testTag("player-lyrics").semantics {
        this[MeloXLyricBrowsingKey] = browsing
        this[MeloXLyricWordLinesKey] = lines.count { it.syllables.isNotEmpty() }
        this[MeloXLyricDocumentKey] = document?.let {
            "${it.source}:${it.quality};lines=${it.lines.size};pseudoTimingAllowed=${it.pseudoTimingAllowed};pseudoTimingEnabled=${MeloXSettingsRuntime.lyricPseudoTimingEnabled}"
        } ?: "loading"
    }) {
        val fontScale = surface.fontScale ?: MeloXSettingsRuntime.lyricFontScale
        val focusPosition = surface.focusPosition ?: MeloXSettingsRuntime.lyricFocusPosition
        val viewportPx = constraints.maxHeight.toFloat()
        val topPadding = maxHeight * focusPosition
        val bottomPadding = maxOf(maxHeight * (1f - focusPosition), 40.dp)
        val romanSize = max(34f * fontScale * MeloXSettingsRuntime.lyricRomanizationFontScale, 13f)
        val translationSize = max(34f * fontScale * MeloXSettingsRuntime.lyricTranslationFontScale, 13f)
        val estimatedStride = with(density) {
            ((40.8f * fontScale + romanSize * 1.2f + translationSize * 1.2f).sp.toPx() +
                (8f + 28f * MeloXSettingsRuntime.lyricSpacingScale).dp.toPx()).coerceAtLeast(1f)
        }
        val target = activeTimedLines.minOrNull() ?: active
        val cascade = rememberMeloXLyricCascade(document, listState, rowHeights, target, browsing,
            interactive, viewportPx, focusPosition, fontScale)
        when {
            state.loading && displayDocument == null -> CircularProgressIndicator(
                color = surface.foreground.copy(alpha = .9f), modifier = Modifier.align(Alignment.Center))
            state.error != null && displayDocument == null -> Text(state.error.orEmpty(),
                color = surface.foreground.copy(alpha = .52f), fontSize = 15.sp, modifier = Modifier.align(Alignment.Center).padding(24.dp))
            lines.isEmpty() -> Text("暂无歌词", color = surface.foreground.copy(alpha = .42f), fontSize = 18.sp,
                modifier = Modifier.align(Alignment.Center))
            else -> Layout(modifier = Modifier.fillMaxSize().clipToBounds(), content = {
              LazyColumn(state = listState, modifier = Modifier.fillMaxSize().nestedScroll(userScroll), userScrollEnabled = interactive) {
                item(key = "lyrics-top-padding") { Spacer(Modifier.height(topPadding)) }
                itemsIndexed(lines, key = { index, line -> "${track.id}:${line.timeMs}:$index" }) { index, line ->
                    val (beforeLead, afterLead) = remember(line) {
                        line.accompaniment.map { LyricVocalCue.build(it, line) }.partition { it.startsBeforeLead }
                    }
                    val leadReady by remember(line, timeProvider) {
                        val onset = line.authoredVocalOnsetMs()
                        derivedStateOf { line.accompaniment.isEmpty() || timeProvider() >= onset }
                    }
                    val activeAtOwnTime = index in activeTimedLines
                    val exactLeadWindow = remember(line) {
                        line.accompaniment.isNotEmpty() && line.syllables.any {
                            it.text.isNotBlank() && it.startTimeMs >= 0L && it.endTimeMs > it.startTimeMs
                        }
                    }
                    val focused = leadReady && activeInterlude == null &&
                        if (exactLeadWindow || activeTimedLines.isNotEmpty()) activeAtOwnTime else index == colorActive
                    val focus by animateFloatAsState(if (focused) 1f else 0f,
                        tween(if (MeloXSettingsRuntime.lyricReduceMotion) 0 else 120,
                            easing = Easing { MeloXLyricPresentation.smoothStep(it) }), label = "lyric-focus-$index")
                    val scaleProgress by animateFloatAsState(if (index == target && leadReady && (!exactLeadWindow || activeAtOwnTime)) 1f else 0f,
                        tween(if (MeloXSettingsRuntime.lyricReduceMotion) 0 else MeloXSettingsRuntime.lyricScaleBounceDurationMs,
                            easing = Easing { MeloXLyricPresentation.springFraction(it,
                                if (MeloXSettingsRuntime.lyricScaleBounceEnabled) MeloXSettingsRuntime.lyricScaleBounce else 0f) }),
                        label = "lyric-scale-$index")
                    val distance = if (browsing) {
                        val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index + 1 }
                        abs((item?.offset?.toFloat() ?: viewportPx * focusPosition) + (rowHeights[index] ?: 0) * .5f - viewportPx * focusPosition)
                    } else abs(index - cascade.focusIndex.coerceAtLeast(0)) * estimatedStride
                    val opacity = lyricDistanceOpacity(distance, estimatedStride, MeloXSettingsRuntime.lyricDimAmount, focus) *
                        lyricEmphasis(focus, MeloXSettingsRuntime.lyricDimAmount)
                    val distanceScale = if (interfaceHidden) MeloXSettingsRuntime.lyricHiddenInterfaceBlurScale else MeloXSettingsRuntime.lyricDistanceBlurScale
                    val blur = lyricDistanceBlur(distance, estimatedStride, .8f * distanceScale * MeloXSettingsRuntime.lyricBlurStrength, focus)
                    val focusBlur = ((if (index == cascade.focusIndex - 1) 2.4f else 0f) + (if (index == cascade.focusIndex + 1) .7f else 0f)) *
                        .8f * MeloXSettingsRuntime.lyricBlurStrength * (1f - focus)
                    val flipped = line.agent?.alignment == LyricAgentAlignment.Flipped
                    val textAlign = if (flipped) TextAlign.End else TextAlign.Start
                    val showRoman = MeloXSettingsRuntime.showLyricRomanization && !line.romanization.isNullOrBlank()
                    val visibleRoman = MeloXLyricPresentation.annotationVisible(MeloXSettingsRuntime.showLyricRomanization,
                        line.romanization, MeloXSettingsRuntime.lyricRomanizationDisplayMode, focused)
                    val showTranslation = MeloXSettingsRuntime.showLyricTranslation && !line.translation.isNullOrBlank()
                    val visibleTranslation = MeloXLyricPresentation.annotationVisible(MeloXSettingsRuntime.showLyricTranslation,
                        line.translation, MeloXSettingsRuntime.lyricTranslationDisplayMode, focused)
                    val effectiveBlur = max(blur, focusBlur).let { if (!surface.allowsBlur) 0f else when (quality) {
                        MeloXLyricsRenderingQuality.Low -> 0f
                        MeloXLyricsRenderingQuality.Balanced -> it * .55f
                        MeloXLyricsRenderingQuality.High -> it
                    } }
                    val rowAlpha = Modifier.graphicsLayer { alpha = opacity.coerceIn(0f, 1f) }
                    val followingAlpha = lyricDistanceOpacity(estimatedStride, estimatedStride, MeloXSettingsRuntime.lyricDimAmount, 0f) *
                        lyricEmphasis(0f, MeloXSettingsRuntime.lyricDimAmount)
                    val unplayedAlpha = (followingAlpha / opacity.coerceAtLeast(.001f)).coerceIn(0f, 1f)
                    val interlude = interludeByIndex[index]?.takeIf { countdownEnabled }
                    if (interlude != null) MeloXLyricInterludeCountdown(interlude, { renderedPosition.longValue },
                        MeloXSettingsRuntime.lyricReduceMotion, Modifier.padding(bottom = 8.dp).graphicsLayer {
                            translationY = cascade.offset(index)
                            alpha = opacity.coerceIn(0f, 1f)
                        })
                    val acceptsInput = interactive && state.shareSnapshot == null
                    val canTap = acceptsInput && MeloXSettingsRuntime.lyricTapSeekEnabled
                    val canShare = acceptsInput && MeloXSettingsRuntime.lyricLongPressShareEnabled
                    val rowFocus = remember { FocusRequester() }
                    var keyboardFocused by remember { mutableStateOf(false) }
                    var activationHeld by remember { mutableStateOf(false) }
                    val restore = state.lyricRowReturn?.takeIf { it.index == index && it.timeMs == line.timeMs }
                    LaunchedEffect(restore, acceptsInput) {
                        if (restore == null || !acceptsInput) return@LaunchedEffect
                        var stableSince: Long? = null
                        while (restore.pending()) {
                            val now = withFrameNanos { System.nanoTime() }
                            if (!restore.pending()) break
                            if (!keyboardFocused) {
                                // The user may scroll while dismissing. Never move the list
                                // just to focus a lyric that is no longer actually visible.
                                if (listState.layoutInfo.visibleItemsInfo.none { it.index == index + 1 }) break
                                stableSince = null
                                runCatching { rowFocus.requestFocus() }
                            } else {
                                val first = stableSince ?: now.also { stableSince = it }
                                if (now - first >= 300_000_000L) restore.finished = true
                            }
                        }
                    }
                    val openActions = { if (canShare) { onInterfaceInteraction(); state.shareVisible(lines, index) } }
                    val seek = { if (canTap) { onInterfaceInteraction(); PlaybackCommands.playerController()?.seekTo(line.timeMs) } }
                    val rightClick = if (!canShare) Modifier else Modifier.onPointerEvent(
                        PointerEventType.Press, PointerEventPass.Initial
                    ) { event ->
                        if (event.button == PointerButton.Secondary && event.changes.any { !it.isConsumed }) {
                            event.changes.forEach { it.consume() }
                            openActions()
                        }
                    }
                    Column(Modifier.fillMaxWidth().testTag("lyric-line-$index").focusRequester(rowFocus)
                        .onFocusChanged {
                            keyboardFocused = it.isFocused
                            if (!it.isFocused) activationHeld = false
                        }
                        .onPreviewKeyEvent { event ->
                            if (!keyboardFocused || !acceptsInput) return@onPreviewKeyEvent false
                            if (event.type == KeyEventType.KeyDown) restore?.finished = true
                            val code = event.key.nativeKeyCode
                            when {
                                canShare && (code == java.awt.event.KeyEvent.VK_CONTEXT_MENU ||
                                    (code == java.awt.event.KeyEvent.VK_F10 && event.isShiftPressed)) -> {
                                    if (event.type == KeyEventType.KeyDown) openActions()
                                    true
                                }
                                canTap && (code == java.awt.event.KeyEvent.VK_ENTER || code == java.awt.event.KeyEvent.VK_SPACE) -> {
                                    if (event.type == KeyEventType.KeyDown && !activationHeld) {
                                        activationHeld = true
                                        seek()
                                    } else if (event.type == KeyEventType.KeyUp) activationHeld = false
                                    true
                                }
                                else -> false
                            }
                        }
                        .then(rightClick)
                        .semantics {
                            this[MeloXLyricTimeMsKey] = line.timeMs
                            selected = focused}.onSizeChanged { if (it.height > 0) rowHeights[index] = it.height }
                        .graphicsLayer {
                            translationY = cascade.offset(index)
                            val scale = 1f + (MeloXSettingsRuntime.lyricFocusScale - 1f) * max(scaleProgress, focus)
                            scaleX = scale; scaleY = scale
                            transformOrigin = TransformOrigin(if (flipped) 1f else 0f, 0f)
                        }
                        .focusable(enabled = canTap || canShare)
                        .focusProperties { canFocus = false }
                        .combinedClickable(enabled = canTap || canShare,
                            interactionSource = remember { LyricTouchInteractionSource() },
                            indication = androidx.compose.foundation.LocalIndication.current,
                            onClick = seek,
                            onLongClickLabel = if (canShare) lyricRowActionName() else null,
                            onLongClick = if (canShare) openActions else null)
                        .then(if (keyboardFocused) Modifier.border(1.dp, surface.foreground.copy(alpha = .85f),
                            RoundedCornerShape(8.dp)) else Modifier)
                        .padding(horizontal = surface.horizontalInset.dp),
                        horizontalAlignment = if (flipped) Alignment.End else Alignment.Start) {
                        beforeLead.forEach {
                            MeloXTimedAccompaniment(it, timeProvider, fontScale, MeloXSettingsRuntime.lyricReduceMotion,
                                quality, effectiveBlur, isPlaybackLine = index == active)
                        }
                        val timed = line.syllables.isNotEmpty() && wordByWord && (focus > .001f || activeAtOwnTime)
                        if (visibleRoman) {
                            MeloXRubyLyricText(line, timeProvider, timed, fontScale, quality, effectiveBlur,
                                Modifier.fillMaxWidth().then(rowAlpha))
                        } else {
                            MeloXGlyphLyricText(line, timeProvider, timed, fontScale, MeloXSettingsRuntime.lyricReduceMotion,
                                if (activeAtOwnTime) 1f else focus, unplayedAlpha,
                                renderingQuality = quality, softBlurDp = effectiveBlur,
                                modifier = Modifier.fillMaxWidth().then(rowAlpha))
                        }
                        afterLead.forEach {
                            MeloXTimedAccompaniment(it, timeProvider, fontScale, MeloXSettingsRuntime.lyricReduceMotion,
                                quality, effectiveBlur, isPlaybackLine = index == active)
                        }
                        if (showRoman && !visibleRoman) {
                            Spacer(Modifier.height(with(density) { (romanSize * 1.2f).sp.toDp() } + 4.dp))
                        }
                        if (showTranslation && !visibleTranslation) {
                            // Keep focus-only annotations from moving the line anchors.
                            Spacer(Modifier.height(with(density) { (translationSize * 1.2f).sp.toDp() } + 4.dp))
                        }
                        if (visibleTranslation) {
                            Text(line.translation.orEmpty(), fontSize = translationSize.sp, lineHeight = (translationSize * 1.2f).sp,
                                fontWeight = MeloXSettingsRuntime.lyricFontWeight.composeWeight, textAlign = textAlign,
                                color = surface.foreground.copy(alpha = MeloXSettingsRuntime.lyricTranslationOpacity),
                                fontFamily = meloXLyricFontFamily(),
                                modifier = Modifier.fillMaxWidth().testTag("lyric-translation-$index").then(rowAlpha).graphicsLayer {
                                    val radius = effectiveBlur.dp.toPx()
                                    renderEffect = if (radius > .05f) BlurEffect(radius, radius) else null
                                }.padding(top = 4.dp))
                        }
                    }
                    if (index != lines.lastIndex) Spacer(Modifier.height((surface.paragraphSpacing ?: (28f * MeloXSettingsRuntime.lyricSpacingScale)).dp))
                }
                item(key = "lyrics-bottom-padding") { Spacer(Modifier.height(bottomPadding + with(density) { (estimatedStride * 4f).toDp() })) }
              }
            }) { measurables, constraints ->
                val height = (constraints.maxHeight.toLong() + (estimatedStride * 4f).roundToInt()).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                val list = measurables.single().measure(constraints.copy(minHeight = height, maxHeight = height))
                layout(constraints.maxWidth, constraints.maxHeight) { list.placeRelative(0, 0) }
            }
        }
        if (interactive && interfaceHidden) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(279.dp).testTag("lyrics-reveal-controls")
            .zIndex(100f).clickable(interactionSource = remember { MutableInteractionSource() },
                indication = null, onClick = onInterfaceInteraction))
    }
}

// Equations are copied from pinned MeloXIOSLyricsPanel, not tuned from screenshots.
private fun lyricDistanceBlur(distance: Float, stride: Float, intensity: Float, focus: Float): Float =
    min(max(distance / stride - 1.35f, 0f) * 3.1f, 10f) * intensity * (1f - focus.coerceIn(0f, 1f))

private fun lyricDistanceOpacity(distance: Float, stride: Float, dim: Float, focus: Float): Float {
    val lineDistance = distance / stride
    val base = when {
        lineDistance <= 1f -> 1f - lineDistance * .44f
        lineDistance <= 2f -> .56f - (lineDistance - 1f) * .22f
        else -> max(.12f, .34f - (lineDistance - 2f) * .07f)
    }
    val opacity = 1f - (1f - base) * dim
    return opacity + (1f - opacity) * focus.coerceIn(0f, 1f)
}

private fun lyricEmphasis(focus: Float, dim: Float): Float {
    val unfocused = 1f - (1f - .52f) * dim
    return unfocused + (1f - unfocused) * focus.coerceIn(0f, 1f)
}

@Composable
internal fun MeloXLyricShareHost(track: MusicTrack, sourceColor: Color, owner: MeloXPlayerLyricsState) {
    val snapshot = owner.shareSnapshot?.takeIf { it.trackId == track.id } ?: return
    val modalFocus = LocalFocusManager.current
    key(snapshot) {
        MeloXLyricSharePanel(track, sourceColor, snapshot) {
            if (owner.shareSnapshot === snapshot) {
                modalFocus.clearFocus(force = true)
                owner.dismissShare(snapshot, restoreFocus = true)
            }
        }
    }
}

@Composable
private fun MeloXLyricSharePanel(track: MusicTrack, sourceColor: Color, snapshot: VisibleLyricShare, onDismiss: () -> Unit) {
    val lines = snapshot.lines
    var selected by remember(snapshot) { mutableStateOf(setOf(snapshot.initialIndex)) }
    var status by remember { mutableStateOf<String?>(null) }
    var generating by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val cancelFocus = remember(snapshot) { FocusRequester() }
    val lastFocus = remember(snapshot) { FocusRequester() }
    var cancelFocused by remember(snapshot) { mutableStateOf(false) }
    var lastFocused by remember(snapshot) { mutableStateOf(false) }
    val lastEnabled = selected.isNotEmpty() && !generating
    val focusColor = MaterialTheme.colorScheme.primary
    // Android presents a modal Dialog. Keep this in-player desktop surface,
    // but never allow its keyboard traversal to activate the obscured player.
    LaunchedEffect(cancelFocus) { cancelFocus.requestFocus() }
    MeloXBackHandler(enabled = true, priority = 100, onBack = onDismiss)
    // A source Dialog has its own opaque scene. Its controls must not sample
    // the root tab's layer after lifting this panel into the player host.
    CompositionLocalProvider(LocalMeloXLayerBackdrop provides null) {
    Column(Modifier.fillMaxSize().testTag("lyric-share").zIndex(200f)
        .focusProperties { onExit = { cancelFocusChange() } }.focusGroup()
        .background(MaterialTheme.colorScheme.background)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("取消", color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("lyric-share-cancel").focusRequester(cancelFocus)
                    .onFocusChanged { cancelFocused = it.isFocused }
                    .onPreviewKeyEvent { event ->
                        event.key == Key.Tab && event.type == KeyEventType.KeyDown && event.isShiftPressed &&
                            lastEnabled && lastFocus.requestFocus()
                    }
                    .border(2.dp, if (cancelFocused) focusColor else Color.Transparent, RoundedCornerShape(8.dp))
                    .clickable(role = Role.Button, onClick = onDismiss).padding(8.dp))
            Text("分享歌词", Modifier.weight(1f), fontSize = 18.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            Text("全选", color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("lyric-share-select-all").clickable { selected = lines.indices.toSet() }.padding(8.dp))
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            MeloXPlaybackArtworkImage(track.nativeCoverId(), track.artworkUrl, sourceColor, Modifier.size(72.dp).clip(RoundedCornerShape(12.dp)))
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text(track.artistText, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onBackground.copy(alpha = .58f))
                Text("已选择 ${selected.size} 行 · 无字符数量限制", fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = .48f), modifier = Modifier.padding(top = 4.dp))
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            itemsIndexed(lines) { index, line ->
                val chosen = index in selected
                val radius = when {
                    !chosen -> 14.dp
                    index - 1 !in selected && index + 1 in selected -> 14.dp
                    index - 1 in selected && index + 1 !in selected -> 14.dp
                    else -> 5.dp
                }
                Box(Modifier.fillMaxWidth().testTag("lyric-share-row-$index")
                    .semantics { this.selected = chosen }.clip(RoundedCornerShape(radius))
                    .background(if (chosen) MaterialTheme.colorScheme.primary.copy(alpha = .18f) else MaterialTheme.colorScheme.surface)
                    .clickable { selected = if (chosen) selected - index else selected + index }
                    .padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Text(line.text, color = MaterialTheme.colorScheme.onSurface, fontFamily = meloXLyricFontFamily(), fontSize = 17.sp, lineHeight = 23.sp,
                        fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Normal)
                }
            }
        }
        status?.let { Text(it, fontSize = 12.sp,
            modifier = Modifier.testTag("lyric-share-status").padding(horizontal = 20.dp, vertical = 4.dp)) }
        Row(Modifier.fillMaxWidth().padding(18.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ShareAction("复制原文", selected.isNotEmpty() && !generating, Modifier.weight(1f).testTag("lyric-share-copy")) {
                val text = snapshot.originalText(selected, track.title, track.artistText) ?: return@ShareAction
                runCatching { Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null) }
                    .onSuccess { status = "歌词文本已复制，可粘贴分享" }.onFailure { status = it.message ?: "复制失败" }
            }
            ShareAction(if (generating) "生成中…" else "生成图片", lastEnabled, Modifier.weight(1f).testTag("lyric-share-image")
                .focusRequester(lastFocus).onFocusChanged { lastFocused = it.isFocused }
                .onPreviewKeyEvent { event ->
                    event.key == Key.Tab && event.type == KeyEventType.KeyDown && !event.isShiftPressed &&
                        cancelFocus.requestFocus()
                }
                .border(2.dp, if (lastFocused) focusColor else Color.Transparent, RoundedCornerShape(25.dp))) {
                val chosen = snapshot.selectedLines(selected)
                generating = true
                scope.launch {
                    try {
                        val destination = chooseLyricShareImageDestination("${track.title.replace(Regex("[\\/:*?\"<>|]"), "_")}-歌词.png")
                        if (destination != null) {
                            withContext(Dispatchers.IO) { saveLyricShareImage(track, chosen, destination) }
                            status = "歌词图片已保存"
                        }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (error: Exception) { status = error.message ?: "歌词图片生成失败" }
                    finally { generating = false }
                }
            }
        }
    }
}
}

@Composable
private fun ShareAction(text: String, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Box(modifier.height(50.dp).meloXLiquidButton(RoundedCornerShape(25.dp), enabled = enabled,
        surfaceColor = MaterialTheme.colorScheme.primary.copy(alpha = .12f))
        .clickable(enabled = enabled, onClick = onClick), contentAlignment = Alignment.Center) {
        Text(text, color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = .35f),
            fontWeight = FontWeight.SemiBold)
    }
}

/**
 * A Swing modal pumps a nested EDT event loop. Posting its own event first lets the
 * Compose input coroutine suspend and leave the frame dispatcher before that loop starts.
 */
private suspend fun chooseLyricShareImageDestination(suggestedName: String): File? =
    suspendCancellableCoroutine { continuation ->
        // Only accessed inside EDT events, including the event posted by cancellation.
        var shown: JFileChooser? = null
        continuation.invokeOnCancellation { EventQueue.invokeLater { shown?.cancelSelection() } }
        EventQueue.invokeLater {
            if (continuation.isActive) {
                val result = runCatching {
                    val chooser = JFileChooser().apply { selectedFile = File(suggestedName) }
                    shown = chooser
                    try {
                        if (chooser.showSaveDialog(null) == JFileChooser.APPROVE_OPTION) chooser.selectedFile
                        else null
                    } finally {
                        shown = null
                    }
                }
                continuation.resumeWith(result)
            }
        }
    }

/** MeloXLyricShareImage: same 1080px canvas, artwork, palette, offsets and line budget. */
internal suspend fun saveLyricShareImage(track: MusicTrack, lines: List<LyricLine>, destination: File) {
    require(lines.isNotEmpty()) { "请至少选择一行歌词" }
    val width = LyricShareLayout.width
    val font = java.awt.Font("SansSerif", java.awt.Font.BOLD, 40)
    val metricsImage = java.awt.image.BufferedImage(1, 1, java.awt.image.BufferedImage.TYPE_INT_ARGB)
    val metricsGraphics = metricsImage.createGraphics()
    val layout = try {
        metricsGraphics.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        LyricShareLayout.measure(lines.map { it.text }, font, metricsGraphics.fontRenderContext)
    } finally { metricsGraphics.dispose(); metricsImage.flush() }
    val height = layout.height
    val palette = ArtworkDynamicPaletteProvider.paletteFor(track.artworkUrl)
    val cover = track.artworkUrl?.let { url -> runCatching {
        if (url.startsWith("http")) MeloXHttpClient.shared.newCall(Request.Builder().url(url).build()).execute().use {
            check(it.isSuccessful) { "Artwork HTTP ${it.code}" }
            it.body.byteStream().use(javax.imageio.ImageIO::read)
        } else javax.imageio.ImageIO.read(if (url.startsWith("file:")) File(java.net.URI(url)) else File(url))
    }.getOrNull() }
    val image = java.awt.image.BufferedImage(width, height, java.awt.image.BufferedImage.TYPE_INT_ARGB)
    image.createGraphics().let { graphics ->
        try {
            graphics.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
            graphics.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            graphics.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            when (MeloXSettingsRuntime.playerBackgroundMode) {
                MeloXPlayerBackgroundMode.FlowingLight, MeloXPlayerBackgroundMode.MeiMesh -> {
                    graphics.color = java.awt.Color(palette.average.toArgb(), true)
                    graphics.fillRect(0, 0, width, height)
                    palette.cells.ifEmpty { listOf(palette.average) }.forEachIndexed { index, color ->
                        graphics.color = java.awt.Color((color.toArgb() and 0x00FFFFFF) or (135 shl 24), true)
                        val x = width * ((index % 3) + .5f) / 3f
                        val y = height * ((index / 3) + .5f) / 3f
                        val radius = width * .55f
                        graphics.fill(java.awt.geom.Ellipse2D.Float(x - radius, y - radius, radius * 2, radius * 2))
                    }
                }
                MeloXPlayerBackgroundMode.AppleLyrics -> {
                    graphics.color = java.awt.Color(palette.average.toArgb(), true)
                    graphics.fillRect(0, 0, width, height)
                    if (cover != null) {
                        val expanded = java.awt.image.BufferedImage(width + 360, height + 360, java.awt.image.BufferedImage.TYPE_INT_ARGB)
                        for (y in 0 until expanded.height) for (x in 0 until expanded.width) {
                            expanded.setRGB(x, y, cover.getRGB((x - 180).coerceIn(0, cover.width - 1), (y - 180).coerceIn(0, cover.height - 1)))
                        }
                        val transform = graphics.transform
                        graphics.rotate(Math.toRadians(-12.0), width / 2.0, height / 2.0)
                        graphics.composite = java.awt.AlphaComposite.SrcOver.derive(120f / 255f)
                        graphics.drawImage(expanded, -180, -180, null)
                        graphics.composite = java.awt.AlphaComposite.SrcOver
                        graphics.transform = transform
                    }
                }
                MeloXPlayerBackgroundMode.BlurredArtwork, MeloXPlayerBackgroundMode.CustomImage -> {
                    graphics.color = java.awt.Color(28, 28, 30)
                    graphics.fillRect(0, 0, width, height)
                    val custom = if (MeloXSettingsRuntime.playerBackgroundMode == MeloXPlayerBackgroundMode.CustomImage)
                        runCatching { melox.settings.MeloXCustomBackgroundStore().ownedImage(MeloXSettingsRuntime.customBackgroundPath)?.let(javax.imageio.ImageIO::read) }.getOrNull() else null
                    try { (custom ?: cover)?.let { drawShareCover(graphics, it, 0, 0, width, height, 145) } }
                    finally { custom?.flush() }
                }
            }
            graphics.paint = java.awt.GradientPaint(0f, 0f, java.awt.Color(255, 255, 255, 25),
                0f, height.toFloat(), java.awt.Color(0, 0, 0, 185))
            graphics.fillRect(0, 0, width, height)
            val coverRect = java.awt.geom.RoundRectangle2D.Float(72f, 70f, 220f, 220f, 68f, 68f)
            graphics.color = java.awt.Color(255, 255, 255, 55)
            graphics.fill(coverRect)
            if (cover != null) {
                val clip = graphics.clip
                graphics.clip(coverRect)
                drawShareCover(graphics, cover, 72, 70, 220, 220, 255)
                graphics.clip = clip
            }
            graphics.color = java.awt.Color.WHITE
            graphics.font = java.awt.Font("SansSerif", java.awt.Font.BOLD, 48)
            graphics.drawString(track.title.ifBlank { "正在播放" }.take(24), 340, 155)
            graphics.font = java.awt.Font("SansSerif", java.awt.Font.PLAIN, 31)
            graphics.color = java.awt.Color(255, 255, 255, 180)
            graphics.drawString(track.artistText.take(34), 340, 215)
            graphics.drawString("MeloX Lyrics", 340, 270)
            graphics.font = font
            graphics.color = java.awt.Color.WHITE
            layout.rows.forEach { row -> row.layout?.draw(graphics, 78f, row.baseline) }
        } finally { graphics.dispose() }
    }
    try { writeNewLyricSharePng(image, destination) } finally { image.flush(); cover?.flush() }
}

private fun drawShareCover(graphics: java.awt.Graphics2D, cover: java.awt.image.BufferedImage,
    x: Int, y: Int, width: Int, height: Int, alpha: Int) {
    val scale = maxOf(width.toFloat() / cover.width, height.toFloat() / cover.height)
    val sourceWidth = width / scale
    val sourceHeight = height / scale
    val left = (cover.width - sourceWidth) / 2f
    val top = (cover.height - sourceHeight) / 2f
    graphics.composite = java.awt.AlphaComposite.SrcOver.derive(alpha / 255f)
    graphics.drawImage(cover, x, y, x + width, y + height,
        left.toInt(), top.toInt(), (left + sourceWidth).toInt(), (top + sourceHeight).toInt(), null)
    graphics.composite = java.awt.AlphaComposite.SrcOver
}
