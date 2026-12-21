package melox.ui.screens

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import melox.ui.desktop.DesktopLocalPlaylistMove
import melox.ui.desktop.desktopLocalPlaylistMoves
import melox.provider.local.LocalProvider
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import melox.ui.input.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import melox.ui.navigation.profilePlaylistBackTarget
import melox.ui.navigation.profilePlaylistSearchFocusListener
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.zIndex
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import kotlin.math.roundToInt
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import melox.account.NeteaseSessionStore
import melox.library.findScopedPlaylistLocation
import melox.library.playlistTrackIdentity
import melox.library.playlistTrackOccurrences
import melox.library.PlaylistLocation
import melox.library.NeteaseLibraryCache
import melox.library.NeteaseLibraryClient
import melox.library.NeteasePlaylistDetail
import melox.library.NeteasePlaylistSummary
import melox.model.SearchSong
import melox.music.provider.MeloXLegacyUiBridge
import melox.music.provider.MeloXMusicProviders
import melox.music.provider.PlaylistCapability
import melox.music.provider.loadAllPlaylistTracks
import melox.network.NeteaseMusicOperationsClient
import melox.network.NeteaseSearchClient
import melox.playback.PlaybackCommands
import melox.ui.glass.meloXLiquidButton
import melox.ui.glass.rememberMeloXLiquidInteraction
import melox.ui.foundation.MeloXSymbol
import melox.ui.foundation.MeloXSymbolIcon
import melox.ui.theme.MeloXColors
import java.io.IOException



/**
 * Canonical playlist detail used by Library, Home, Explore, Search and account
 * entry points — exact port of Android MeloXPlaylistDetailScreen
 * (LibraryScreen.kt lines 1536-2012, provider-playlist branch only: desktop
 * has no NetEase album/NetEase-native detail entry from Library).
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun MeloXLibraryPlaylistDetailScreen(
    initialPlaylist: NeteasePlaylistSummary,
    client: NeteaseLibraryClient,
    onBack: () -> Unit,
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope,
    onSongLikeChanged: (SearchSong, Boolean) -> Unit = { _, _ -> },
    providedSongs: List<SearchSong>? = null,
    onProviderPlaylistChanged: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val cache = remember { NeteaseLibraryCache() }
    val accountClient = remember {
        NeteaseSearchClient(cookieProvider = { NeteaseSessionStore.readCookie() })
    }
    val operationsClient = remember {
        NeteaseMusicOperationsClient(cookieProvider = { NeteaseSessionStore.readCookie() })
    }
    val providerPlaylist = initialPlaylist.providerPlaylist
    val providerPlaylistCapability = remember(providerPlaylist?.id?.source) {
        providerPlaylist?.let { backing ->
            MeloXMusicProviders.create().require(backing.id.source) as? PlaylistCapability
        }
    }
    val isProviderPlaylist = providerPlaylist != null
    var detail by remember(initialPlaylist.id) { mutableStateOf<NeteasePlaylistDetail?>(null) }
    var loading by remember(initialPlaylist.id) { mutableStateOf(true) }
    var errorMessage by remember(initialPlaylist.id) { mutableStateOf<String?>(null) }
    var searchQuery by remember(initialPlaylist.id) { mutableStateOf("") }
    var isSaved by remember(initialPlaylist.id) { mutableStateOf<Boolean?>(null) }
    var currentUserId by remember(initialPlaylist.id) { mutableStateOf<Long?>(null) }
    var savingPlaylist by remember(initialPlaylist.id) { mutableStateOf(false) }
    var movingLocalTrack by remember(initialPlaylist.id) { mutableStateOf(false) }
    var palette by remember(initialPlaylist.coverUrl) {
        mutableStateOf(MeloXDetailPalette.LightFallback)
    }
    var sortMode by remember(initialPlaylist.id) { mutableStateOf(MeloXPlaylistSortMode.Original) }
    var actionPage by remember(initialPlaylist.id) { mutableStateOf<String?>(null) }
    var actionMessage by remember(initialPlaylist.id) { mutableStateOf<String?>(null) }
    val sessionRevision by NeteaseSessionStore.revision.collectAsState()

    suspend fun refreshSavedState() {
        isSaved = null
        currentUserId = null
        if (providedSongs != null) return
        if (isProviderPlaylist) {
            isSaved = null
            return
        }
        val cookie = NeteaseSessionStore.readCookie()
        if (!NeteaseSessionStore.containsMusicU(cookie)) {
            isSaved = null
            return
        }
        val revision = NeteaseSessionStore.revision.value
        runCatching {
            val profile = accountClient.accountProfile(cookie)
            val saved = withContext(Dispatchers.IO) {
                client.userPlaylistsBlocking(profile.userId)
            }.any { it.id == initialPlaylist.id }
            profile.userId to saved
        }.onSuccess { (userId, saved) ->
            if (revision == NeteaseSessionStore.revision.value) {
                currentUserId = userId
                isSaved = saved
            }
        }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
    }

    suspend fun refreshPlaylist() {
        if (providedSongs != null) return
        loading = true
        errorMessage = null
        if (providerPlaylist != null) {
            val capability = providerPlaylistCapability
            if (capability == null) {
                errorMessage = "${providerPlaylist.id.source.displayName} 当前不提供歌单详情能力"
                loading = false
                return
            }
            runCatching {
                withContext(Dispatchers.IO) {
                    capability.loadAllPlaylistTracks(providerPlaylist, pageSize = 200)
                }
            }.onSuccess { providerDetail ->
                detail = MeloXLegacyUiBridge.playlistDetail(providerDetail)
            }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; errorMessage = it.message ?: "歌单加载失败" }
        } else {
            runCatching { client.playlistDetail(initialPlaylist.id) }
                .onSuccess {
                    detail = it
                    cache.savePlaylistDetail(initialPlaylist.id, it)
                }
                .onFailure { failure ->
                    if (failure is kotlinx.coroutines.CancellationException) throw failure
                    errorMessage = if (failure is IOException) {
                        failure.message ?: "网络连接失败，请检查网络后重试"
                    } else {
                        failure.message ?: "歌单加载失败"
                    }
                }
        }
        loading = false
    }

    LaunchedEffect(initialPlaylist.id, providerPlaylist?.id) {
        if (providedSongs != null) {
            loading = false
        } else if (providerPlaylist != null) {
            refreshPlaylist()
        } else {
            cache.loadPlaylistDetail(initialPlaylist.id)?.let { detail = it }
            loading = detail == null
            if (NeteaseLibraryCache.beginPlaylistColdStartRefresh(initialPlaylist.id)) {
                refreshPlaylist()
            }
        }
    }

    LaunchedEffect(initialPlaylist.id, isProviderPlaylist, sessionRevision) {
        refreshSavedState()
    }

    val displayed = detail?.summary ?: initialPlaylist
    val songs = providedSongs ?: detail?.songs.orEmpty()
    val ownedPlaylistId = displayed.id.takeIf {
        providedSongs == null && !isProviderPlaylist &&
            displayed.creatorUserId != null && displayed.creatorUserId == currentUserId
    }

    LaunchedEffect(displayed.coverUrl) {
        palette = MeloXDetailPaletteProvider.paletteFor(displayed.coverUrl)
    }

    val foreground = if (palette.prefersDarkAppearance) Color.White else Color.Black
    val secondary = foreground.copy(alpha = 0.48f)
    melox.ui.desktop.MeloXCaptionSurface(palette.background, foreground)
    val slots = remember(songs, sortMode, searchQuery) { compactPlaylistSlots(songs, sortMode, searchQuery) }
    val filteredSongs = remember(songs, slots) { slots.map(songs::get) }
    // Synthetic rankings and other providers do not own this playlist's local membership.
    val local = providerPlaylist?.id?.takeIf {
        providedSongs == null && it == detail?.summary?.providerPlaylist?.id &&
            it == melox.music.model.MusicResourceId(melox.music.model.MusicSource.Local, it.value)
    }
    val tokens = remember(local, songs) { local?.let { playlistTrackOccurrences(it, songs) }.orEmpty() }
    val visibleTokens = remember(slots, tokens) { if (tokens.isEmpty()) emptyList() else slots.map(tokens::get) }
    var pendingLocalRemoval by remember(local) { mutableStateOf<melox.ui.desktop.DesktopLocalPlaylistOccurrenceRemoval?>(null) }
    var committingLocalRemoval by remember(local) { mutableStateOf(false) }
    fun playVisible(index: Int, shuffle: Boolean = false) {
        if (index !in filteredSongs.indices) return
        val order = if (shuffle) filteredSongs.indices.shuffled() else null
        val rows = order?.map(filteredSongs::get) ?: filteredSongs
        if (local != null) {
            val provenance = order?.map(visibleTokens::get) ?: visibleTokens
            PlaybackCommands.playLocalPlaylistQueue(rows, provenance, index)
        } else {
            PlaybackCommands.playQueue(rows, rows[index].id, selectedQueueIndex = index,
                onFailure = { errorMessage = it.message ?: "播放失败" })
        }
    }
    val gridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    val queue by PlaybackCommands.queue.collectAsState()
    val track = queue.songs.getOrNull(queue.index)?.playlistTrackIdentity()
    val occurrence = queue.activePlaylistOccurrence
    var locate by remember(local) { mutableStateOf<melox.ui.desktop.PlaylistLocationRequest?>(null) }
    fun resolve() = findScopedPlaylistLocation(track, songs, filteredSongs, local, occurrence, tokens, visibleTokens)
    fun locateCurrent() {
        if (loading || local == null) return
        when (resolve()) {
            PlaylistLocation.NoTrack -> actionMessage = melox.ui.desktop.desktopString("ui.desktop.playlist.locate.no_current")
            PlaylistLocation.OutsideList -> actionMessage = melox.ui.desktop.desktopString("ui.desktop.playlist.locate.outside")
            PlaylistLocation.ExactOccurrenceUnavailable -> actionMessage = melox.ui.desktop.playlistOccurrenceUnavailableText(melox.settings.MeloXAppLanguage.locale)
            else -> {
                // Clear only if the exact requested occurrence was hidden by this filter.
                val target = track ?: return
                locate = melox.ui.desktop.PlaylistLocationRequest(local.value, target, occurrence)
                if (resolve() == PlaylistLocation.HiddenByFilter) searchQuery = ""
                actionPage = null
                actionMessage = null
            }
        }
    }
    LaunchedEffect(locate, local, track, occurrence, filteredSongs, tokens, slots, loading) {
        val request = locate ?: return@LaunchedEffect
        if (local?.value == request.playlistIdentity && track == request.track && occurrence == request.occurrence && !loading) {
            val row = resolve() as? PlaylistLocation.VisibleRow
            if (row != null) {
                // One full-span hero precedes tracks in either one or two grid columns.
                androidx.compose.runtime.withFrameNanos { }
                gridState.requestScrollToItem(1 + row.rowIndex)
            }
        }
        locate = null
    }

    val hiddenSearch = melox.settings.MeloXSettingsRuntime.playlistSearchBarHidden
    val density = LocalDensity.current
    val searchMax = with(density) { 64.dp.toPx() }
    var searchOffset by remember(initialPlaylist.id, hiddenSearch) { mutableFloatStateOf(if (hiddenSearch) 0f else searchMax) }
    val searchScroll = remember(initialPlaylist.id, searchMax, hiddenSearch) {
        object : NestedScrollConnection {
            var lastEvent = 0L
            var scrolledInGesture = false
            fun resetGesture() {
                val now = System.nanoTime()
                if (now - lastEvent > 200_000_000L) scrolledInGesture = false
                lastEvent = now
            }
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (!hiddenSearch || source != NestedScrollSource.UserInput) return Offset.Zero
                resetGesture()
                if (available.y < 0f && searchOffset > 0f) {
                    val previous = searchOffset
                    searchOffset = (previous + available.y).coerceAtLeast(0f)
                    return Offset(0f, searchOffset - previous)
                }
                return Offset.Zero
            }
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (!hiddenSearch || source != NestedScrollSource.UserInput) return Offset.Zero
                resetGesture()
                if (consumed.y != 0f) scrolledInGesture = true
                if (!scrolledInGesture && available.y > 0f && searchOffset < searchMax) {
                    val previous = searchOffset
                    searchOffset = (previous + available.y * .5f).coerceAtMost(searchMax)
                    return Offset(0f, (searchOffset - previous) * 2f)
                }
                return Offset.Zero
            }
            override suspend fun onPreFling(available: Velocity): Velocity {
                if (!hiddenSearch || searchOffset <= 0f || searchOffset >= searchMax) return Velocity.Zero
                val target = if (searchOffset > searchMax / 2 || available.y > 500f) searchMax else 0f
                animate(searchOffset, target, animationSpec = tween(if (melox.settings.MeloXSettingsRuntime.reduceMotion) 0 else 250)) { value, _ -> searchOffset = value }
                return available
            }
        }
    }
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background),
    ) {
        val twoColumns = melox.settings.MeloXSettingsRuntime.splitScreenEnabled && maxWidth >= 840.dp && maxHeight >= 600.dp
        melox.ui.player.MeloXFlowingLightBackdrop(displayed.coverUrl, isPlaying = false,
            modifier = Modifier.fillMaxSize(), reduceMotion = melox.settings.MeloXSettingsRuntime.reduceMotion)
        Box(Modifier.fillMaxSize().background(if (palette.prefersDarkAppearance) Color.Black.copy(alpha = .26f) else Color.White.copy(alpha = .46f)))
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding().nestedScroll(searchScroll),
        ) {
            Column(Modifier.fillMaxWidth().zIndex(1f)) {
            MeloXLibraryPlaylistToolbar(
                foreground = foreground,
                onBack = onBack,
                onShare = { actionMessage = null; actionPage = "share" },
                showMore = true,
                onMore = { actionMessage = null; actionPage = "more" },
            )
            Box(Modifier.fillMaxWidth().height(with(density) { searchOffset.toDp() }).clipToBounds().testTag("playlist-search-container"),
                contentAlignment = Alignment.BottomCenter) {
            MeloXLibraryPlaylistSearchField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                foreground = foreground,
                 modifier = Modifier.padding(start = 18.dp, end = 18.dp, bottom = 10.dp).height(44.dp),
            )
            }
            }

            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Fixed(if (twoColumns) 2 else 1),
                modifier = Modifier.fillMaxSize().testTag("playlist-tracks").semantics { stateDescription = sortMode.name }.then(if (!hiddenSearch) Modifier.padding(top = 122.dp) else
                    Modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
                        drawContent()
                        val fraction = ((58.dp.toPx() + searchMax - searchOffset) / size.height).coerceIn(0f, 1f)
                        drawRect(Brush.verticalGradient(0f to Color.Transparent, fraction to Color.Black, 1f to Color.Black), blendMode = BlendMode.DstIn)
                    }.layout { measurable, constraints ->
                        val extra = searchMax.roundToInt()
                        val placeable = measurable.measure(constraints.copy(minHeight = constraints.minHeight + extra, maxHeight = constraints.maxHeight + extra))
                        layout(placeable.width, placeable.height - extra) { placeable.place(0, -(searchMax - searchOffset).roundToInt()) }
                    }),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(top = if (hiddenSearch) 122.dp else 0.dp,
                    bottom = MeloXBottomContentClearanceDp + if (hiddenSearch) 64.dp else 0.dp),
            ) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    MeloXStandardPlaylistHero(
                        playlist = displayed,
                        tracks = filteredSongs,
                        foreground = foreground,
                        secondary = secondary,
                         sourceLabel = displayed.providerPlaylist?.id?.source?.displayName
                             ?: providedSongs?.firstOrNull()?.providerTrack?.id?.source?.displayName ?: "网易云音乐",
                        onPlay = { playVisible(0) },
                        onShuffle = { playVisible(0, shuffle = true) },
                        isSaved = isSaved == true,
                         showSaveAction = providedSongs == null && !isProviderPlaylist && isSaved != null && ownedPlaylistId == null,
                        onToggleSaved = {
                            if (providedSongs == null && !isProviderPlaylist && ownedPlaylistId == null && !savingPlaylist) {
                                val desired = isSaved != true
                                val revision = NeteaseSessionStore.revision.value
                                val cookie = NeteaseSessionStore.readCookie()
                                savingPlaylist = true
                                scope.launch {
                                    try {
                                        NeteaseMusicOperationsClient(cookieProvider = { cookie }).setPlaylistSubscribed(displayed.id, desired)
                                        if (revision == NeteaseSessionStore.revision.value) isSaved = desired
                                    } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                                    catch (failure: Exception) {
                                        if (revision == NeteaseSessionStore.revision.value) errorMessage = failure.message ?: "歌单收藏操作失败"
                                    } finally { savingPlaylist = false }
                                }
                            }
                        },
                        sharedTransitionScope = sharedTransitionScope,
                        animatedVisibilityScope = animatedVisibilityScope,
                    )
                }

                when {
                    loading && songs.isEmpty() -> item(span = { GridItemSpan(maxLineSpan) }) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(180.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(color = foreground)
                        }
                    }
                    errorMessage != null && songs.isEmpty() -> item(span = { GridItemSpan(maxLineSpan) }) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(220.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                errorMessage.orEmpty(),
                                color = secondary,
                                textAlign = TextAlign.Center,
                            )
                            Text(
                                "重试",
                                modifier = Modifier
                                    .padding(top = 12.dp)
                                    .clickable {
                                        scope.launch {
                                            refreshPlaylist()
                                        }
                                    }
                                    .padding(8.dp),
                                color = foreground,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    filteredSongs.isEmpty() -> item(span = { GridItemSpan(maxLineSpan) }) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(180.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("暂无歌曲", color = secondary)
                        }
                    }
                    else -> itemsIndexed(
                        items = filteredSongs,
                        key = { index, song -> "${song.providerTrack?.id ?: song.id}:$index" },
                     ) { index, song ->
                        val removal = providerPlaylist?.takeIf { it.id == local && !loading && errorMessage == null }
                            ?.let { target -> visibleTokens.getOrNull(index)?.let { occurrence ->
                                melox.ui.desktop.DesktopLocalPlaylistOccurrenceRemoval(target, occurrence, song.name)
                            } }
                        Column {
                        MeloXPlaylistTrackRow(
                            song = song,
                            index = index,
                            foreground = foreground,
                            onClick = { playVisible(index) },
                            onPlayNext = { PlaybackCommands.playNext(song) },
                            onPlayLast = { PlaybackCommands.addToQueue(song) },
                            onRemoveLocalOccurrence = removal?.let { { pendingLocalRemoval = it } },
                            localMoveOptions = if (!loading && !movingLocalTrack && sortMode == MeloXPlaylistSortMode.Original)
                                desktopLocalPlaylistMoves(providerPlaylist, songs, song, searchQuery) else emptyList(),
                            onLocalMove = { move ->
                                if (!movingLocalTrack && providerPlaylist != null) {
                                    movingLocalTrack = true
                                    scope.launch {
                                        try {
                                            val moved = LocalProvider().moveAdjacentPlaylistTrack(
                                                providerPlaylist, move.itemKey, move.neighborKey, move.upward,
                                            )
                                            check(moved) { DesktopLocalPlaylistMove.failure(java.util.Locale.getDefault()) }
                                            refreshPlaylist()
                                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                            throw cancelled
                                        } catch (failure: Exception) {
                                            errorMessage = failure.message ?: DesktopLocalPlaylistMove.failure(java.util.Locale.getDefault())
                                        } finally {
                                            movingLocalTrack = false
                                        }
                                    }
                                }
                            },
                             endAction = if (song.providerTrack?.id?.source?.let { it != melox.music.model.MusicSource.Netease } == true) null else if (ownedPlaylistId != null) {
                                MeloXSwipeAction("从歌单移除", melox.ui.foundation.MeloXSymbol.Trash, Color(0xFFFF3B30)) {
                                    scope.launch {
                                        runCatching { operationsClient.removeSongFromPlaylist(song.id, ownedPlaylistId) }
                                            .onSuccess { refreshPlaylist() }
                                            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; errorMessage = it.message ?: "移除歌曲失败" }
                                    }
                                }
                             } else {
                                MeloXSwipeAction("添加到资料库", melox.ui.foundation.MeloXSymbol.Heart, Color(0xFFFF3B30)) {
                                    scope.launch {
                                        runCatching { operationsClient.setSongLiked(song.id, true) }
                                            .onSuccess {
                                                currentUserId?.let { userId ->
                                                    scope.launch {
                                                        cache.loadSnapshot(userId)?.let { cached ->
                                                            cache.saveSnapshot(userId, cached.withSongLiked(song, true))
                                                        }
                                                    }
                                                }
                                                onSongLikeChanged(song, true)
                                            }
                                            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; errorMessage = it.message ?: "添加到资料库失败" }
                                    }
                                }
                            },
                        )
                        if (index < filteredSongs.lastIndex) {
                            HorizontalDivider(
                                modifier = Modifier.padding(start = 66.dp, end = 20.dp),
                                thickness = 0.6.dp,
                                color = foreground.copy(alpha = 0.12f),
                            )
                        }
                        }
                    }
                }
            }
        }
        if (songs.isNotEmpty()) errorMessage?.let { message ->
            Text(message, Modifier.align(Alignment.BottomCenter).padding(horizontal = 20.dp, vertical = 146.dp)
                .background(Color.Black.copy(alpha = .85f), RoundedCornerShape(12.dp))
                .testTag("playlist-operation-error").clickable { errorMessage = null }.padding(12.dp), color = Color.White)
        }
    }
    pendingLocalRemoval?.let { request ->
        melox.ui.desktop.DesktopMessageDialog("ui.playlists.remove_song", request.confirmation(),
            onDismiss = { if (!committingLocalRemoval) pendingLocalRemoval = null },
            confirmKey = "ui.playlists.remove_song", enabled = !committingLocalRemoval, onConfirm = {
                if (!committingLocalRemoval) {
                    committingLocalRemoval = true
                    scope.launch {
                        try {
                            request.commit()
                            pendingLocalRemoval = null
                            refreshPlaylist()
                            onProviderPlaylistChanged()
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            pendingLocalRemoval = null
                            errorMessage = failure.message ?: "移除歌曲失败"
                        } finally {
                            committingLocalRemoval = false
                        }
                    }
                }
            })
    }
    val editableLocal = localPlaylistEditTarget(providerPlaylist,
        detail?.summary?.providerPlaylist.takeIf { !loading && errorMessage == null && providedSongs == null })
    val localEditor = rememberLocalPlaylistEditor(providerPlaylist)
    melox.ui.glass.MeloXGlassDialog(actionPage != null, onDismiss = { actionPage = null },
        modifier = Modifier.testTag("playlist-actions-dialog")) {
        Text(displayed.name, fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
        if (actionPage == "share") {
            val text = remember(displayed, songs, providedSongs != null) {
                playlistShareText(displayed, songs, providedSongs != null)
            }
            androidx.compose.foundation.text.selection.SelectionContainer {
                Text(text, Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState()).testTag("playlist-share-text"), fontSize = 13.sp)
            }
            androidx.compose.material3.TextButton(modifier = Modifier.testTag("playlist-copy-share"), onClick = {
                try {
                    java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(java.awt.datatransfer.StringSelection(text), null)
                    actionMessage = "分享内容已复制，可粘贴到其他应用"
                } catch (failure: Exception) { actionMessage = failure.message ?: "无法访问系统剪贴板" }
            }) { Text("复制分享内容") }
        } else {
            Text("${songs.size} 首歌曲 · ${displayed.creatorName}", fontSize = 13.sp)
            displayed.description?.takeIf { it.isNotBlank() }?.let { description ->
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(description, Modifier.heightIn(max = 120.dp).verticalScroll(rememberScrollState()), fontSize = 13.sp)
                }
            }
            if (local != null) androidx.compose.material3.TextButton(
                onClick = ::locateCurrent, enabled = !loading,
                modifier = Modifier.testTag("compact-local-playlist-locate"),
            ) { Text(melox.ui.desktop.desktopString("ui.desktop.playlist.locate")) }
            if (editableLocal != null) LocalPlaylistEditMenu(localEditor, editableLocal, false) { actionPage = null }
            MeloXPlaylistSortMode.entries.forEach { mode ->
                val label = when (mode) {
                    MeloXPlaylistSortMode.Original -> "原始顺序"
                    MeloXPlaylistSortMode.Title -> "按歌曲名称排序"
                    MeloXPlaylistSortMode.Artist -> "按艺人排序"
                    MeloXPlaylistSortMode.Album -> "按专辑排序"
                }
                androidx.compose.material3.TextButton(modifier = Modifier.testTag("playlist-sort:${mode.name}"), onClick = {
                    sortMode = mode
                    actionPage = null
                }) { Text(if (sortMode == mode) "✓ $label" else label) }
            }
            if (providedSongs == null) androidx.compose.material3.TextButton(enabled = !loading,
                modifier = Modifier.testTag("playlist-refresh"), onClick = {
                    actionPage = null
                    scope.launch { refreshPlaylist(); refreshSavedState() }
                }) { Text("刷新歌单") }
        }
        actionMessage?.let { Text(it, Modifier.testTag("playlist-action-message"), fontSize = 13.sp) }
        androidx.compose.material3.TextButton(modifier = Modifier.testTag("playlist-actions-close"),
            onClick = { actionPage = null }) { Text("关闭") }
    }
    LocalPlaylistEditDialog(localEditor, editableLocal,
        onRenamed = { scope.launch { refreshPlaylist() }; onProviderPlaylistChanged() },
        onDeleted = { onProviderPlaylistChanged(); onBack() })
}

@Composable
private fun MeloXLibraryPlaylistToolbar(
    foreground: Color,
    onBack: () -> Unit,
    onShare: () -> Unit,
    showMore: Boolean = true,
    onMore: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(58.dp)
            .padding(horizontal = 18.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        MeloXLibraryGlassCircleButton(
            foreground = foreground,
            size = 44.dp,
            modifier = Modifier.profilePlaylistBackTarget(melox.ui.desktop.desktopString("ui.common.back")),
            onClick = onBack,
        ) {
            MeloXBackGlyph(Modifier.size(22.dp), foreground)
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MeloXLibraryGlassCircleButton(
                foreground = foreground,
                size = 44.dp,
                modifier = Modifier.testTag("playlist-share"),
                onClick = onShare,
            ) {
                MeloXShareGlyph(Modifier.size(22.dp), MeloXRed)
            }
            if (showMore) {
                MeloXLibraryGlassCircleButton(
                    foreground = foreground,
                    size = 44.dp,
                    modifier = Modifier.testTag("playlist-more"),
                    onClick = onMore,
                ) {
                    MeloXSymbolIcon(
                        MeloXSymbol.Ellipsis,
                        size = 17,
                        color = MeloXRed,
                    )
                }
            }
        }
    }
}

@Composable
private fun MeloXLibraryPlaylistSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    foreground: Color,
    modifier: Modifier = Modifier,
) {
    val editorFocus = profilePlaylistSearchFocusListener()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(meloXGlassColor(foreground)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MeloXSearchGlyph(
            modifier = Modifier
                .padding(start = 14.dp)
                .size(20.dp),
            color = foreground,
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 10.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty()) {
                Text(
                    "在歌单中搜索",
                    color = foreground.copy(alpha = 0.46f),
                    fontSize = 17.sp,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(
                    color = foreground,
                    fontSize = 17.sp,
                    fontFamily = melox.ui.theme.MeloXTypography.family,
                ),
                modifier = Modifier.fillMaxWidth().then(if (editorFocus == null) Modifier else
                    Modifier.onFocusChanged { editorFocus(it.isFocused) }),
            )
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun MeloXStandardPlaylistHero(
    playlist: NeteasePlaylistSummary,
    tracks: List<SearchSong>,
    foreground: Color,
    secondary: Color,
    sourceLabel: String,
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
    isSaved: Boolean,
    showSaveAction: Boolean,
    onToggleSaved: () -> Unit,
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val artworkSize = minOf(maxWidth * 0.68f, 300.dp)
        var descriptionExpanded by remember(playlist.id) { mutableStateOf(false) }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 26.dp, bottom = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val sharedArtworkModifier = with(sharedTransitionScope) {
                Modifier.sharedElement(
                    sharedContentState = rememberSharedContentState(
                        key = meloXPlaylistArtworkSharedKey(playlist.id),
                    ),
                    animatedVisibilityScope = animatedVisibilityScope,
                    renderInOverlayDuringTransition = true,
                    zIndexInOverlay = 1f,
                )
            }

            MeloXBrowseArtworkImage(
                url = playlist.coverUrl,
                fallbackColor = MeloXColors.Surface,
                modifier = sharedArtworkModifier
                    .size(artworkSize)
                    .shadow(
                        elevation = 18.dp,
                        shape = RoundedCornerShape(12.dp),
                        clip = false,
                        ambientColor = Color.Black.copy(alpha = 0.18f),
                        spotColor = Color.Black.copy(alpha = 0.18f),
                    )
                    .clip(RoundedCornerShape(12.dp)),
            )

            Text(
                text = playlist.name,
                modifier = Modifier.padding(top = 24.dp, start = 24.dp, end = 24.dp),
                color = foreground,
                fontSize = 22.sp,
                lineHeight = 27.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            Text(
                text = playlist.creatorName.ifBlank { sourceLabel },
                modifier = Modifier.padding(top = 8.dp),
                color = foreground,
                fontSize = 20.sp,
                lineHeight = 24.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Text(
                text = buildString {
                    append("${if (playlist.trackCount > 0) playlist.trackCount else tracks.size} 首歌曲")
                    if (playlist.playCount > 0) append(" · ${meloXCompactPlayCount(playlist.playCount)} 次播放")
                },
                modifier = Modifier.padding(top = 7.dp),
                color = secondary,
                fontSize = 15.sp,
                lineHeight = 19.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )

            Row(
                modifier = Modifier.padding(top = 17.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                MeloXLibraryGlassCircleButton(
                    foreground = foreground,
                    size = 54.dp,
                    enabled = tracks.isNotEmpty(),
                    onClick = onShuffle,
                ) {
                    MeloXShuffleGlyph(Modifier.size(26.dp), foreground)
                }

                val playInteraction = rememberMeloXLiquidInteraction()
                Box(
                    modifier = Modifier
                        .width(140.dp)
                        .height(50.dp)
                        .meloXLiquidButton(
                            shape = RoundedCornerShape(25.dp),
                            enabled = tracks.isNotEmpty(),
                            tint = if (foreground == Color.White) Color.White else Color.Black,
                            surfaceColor = if (foreground == Color.White) {
                                Color.White.copy(alpha = 0.82f)
                            } else {
                                Color.Black.copy(alpha = 0.82f)
                            },
                            lensRadius = 12.dp,
                            refractionHeight = 20.dp,
                            interaction = playInteraction,
                        )
                        .clickable(enabled = tracks.isNotEmpty(), onClick = onPlay),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        MeloXPlayGlyph(
                            Modifier.size(19.dp),
                            if (foreground == Color.White) Color.Black else Color.White,
                        )
                        Text(
                            "播放",
                            color = if (foreground == Color.White) Color.Black else Color.White,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }

                if (showSaveAction) {
                    MeloXLibraryGlassCircleButton(
                        foreground = foreground,
                        size = 54.dp,
                        onClick = onToggleSaved,
                    ) {
                        Text(
                            if (isSaved) "✓" else "+",
                            color = foreground,
                            fontSize = if (isSaved) 24.sp else 34.sp,
                            lineHeight = 34.sp,
                            fontWeight = if (isSaved) FontWeight.SemiBold else FontWeight.Light,
                        )
                    }
                }
            }

            playlist.description
                ?.takeUnless { description ->
                    description.isBlank() || description.equals("null", ignoreCase = true)
                }
                ?.let { description ->
                    Text(
                        text = description,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 20.dp, top = 24.dp)
                            .clickable { descriptionExpanded = !descriptionExpanded },
                        color = secondary,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        maxLines = if (descriptionExpanded) 12 else 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
        }
    }
}

@Composable
private fun MeloXPlaylistTrackRow(
    song: SearchSong,
    index: Int,
    foreground: Color,
    onClick: () -> Unit,
    onPlayNext: () -> Unit,
    onPlayLast: () -> Unit,
    endAction: MeloXSwipeAction?,
    localMoveOptions: List<DesktopLocalPlaylistMove>,
    onLocalMove: (DesktopLocalPlaylistMove) -> Unit,
    onRemoveLocalOccurrence: (() -> Unit)?,
) {
    MeloXSwipeActionRow(
        startActions = listOf(
            MeloXSwipeAction("下一首播放", melox.ui.foundation.MeloXSymbol.NextTrack, Color(0xFF8E5AF7), onPlayNext),
            MeloXSwipeAction("稍后播放", melox.ui.foundation.MeloXSymbol.Queue, Color(0xFFFF9F0A), onPlayLast),
        ),
        endActions = listOfNotNull(endAction),
        onClick = onClick,
        onLongClick = null,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = 11.dp, bottom = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "${index + 1}",
                    modifier = Modifier.width(40.dp),
                    color = foreground.copy(alpha = 0.48f),
                    fontSize = 20.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                )
                Text(
                    text = song.name,
                    modifier = Modifier.weight(1f),
                    color = foreground,
                    fontSize = 17.sp,
                    lineHeight = 22.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (localMoveOptions.isNotEmpty() || onRemoveLocalOccurrence != null) {
                var expanded by remember(song.providerTrack?.id) { mutableStateOf(false) }
                var removeAtMenuOpen by remember(song.providerTrack?.id) { mutableStateOf<(() -> Unit)?>(null) }
                Box {
                    IconButton(
                        onClick = { removeAtMenuOpen = onRemoveLocalOccurrence; expanded = true },
                        modifier = Modifier.testTag(if (localMoveOptions.isEmpty()) "compact-playlist-local-membership" else "compact-playlist-local-reorder").semantics {
                            contentDescription = melox.ui.desktop.desktopString("ui.common.more")
                        },
                    ) {
                        melox.ui.foundation.MeloXSymbolIcon(melox.ui.foundation.MeloXSymbol.Ellipsis, color = foreground, size = 18)
                    }
                    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false; removeAtMenuOpen = null }) {
                        removeAtMenuOpen?.let { remove ->
                            DropdownMenuItem(
                                text = { Text(melox.ui.desktop.desktopString("ui.playlists.remove_song")) },
                                onClick = { expanded = false; removeAtMenuOpen = null; remove() },
                                modifier = Modifier.testTag("compact-local-remove-entry"),
                            )
                        }
                        localMoveOptions.forEach { move ->
                            DropdownMenuItem(
                                text = { Text(move.label(java.util.Locale.getDefault())) },
                                onClick = { expanded = false; onLocalMove(move) },
                                modifier = Modifier.testTag(if (move.upward) "compact-local-move-up" else "compact-local-move-down"),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MeloXLibraryGlassCircleButton(
    foreground: Color,
    size: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    val interaction = rememberMeloXLiquidInteraction()
    Box(
        modifier = modifier
            .size(size)
            .meloXLiquidButton(
                shape = CircleShape,
                enabled = enabled,
                surfaceColor = meloXGlassColor(foreground).copy(alpha = 0.48f),
                lensRadius = 11.dp,
                refractionHeight = 18.dp,
                interaction = interaction,
            )
            .clickable(
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}
