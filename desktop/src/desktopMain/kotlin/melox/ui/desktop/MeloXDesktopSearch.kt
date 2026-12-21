package melox.ui.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import melox.ui.input.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import melox.model.SearchSong
import melox.music.model.MusicTrack
import melox.music.provider.MeloXLegacyUiBridge
import melox.network.MeloXSearchKind
import melox.network.MeloXSearchMediaItem
import melox.playback.PlaybackCommands
import melox.search.DesktopSearchCopy
import androidx.compose.ui.text.style.TextOverflow
import melox.ui.foundation.MeloXSymbol
import melox.ui.foundation.MeloXSymbolIcon
import melox.ui.theme.MeloXDesktopTextFontFamily
import melox.ui.screens.MeloXBrowseArtworkImage
import kotlin.math.floor

/**
 * Presentation for DesktopSearchView. Data loading and detail routes stay in
 * SearchScreen; this file owns only the Mac toolbar, scope/kind pickers and
 * the track-row/media-grid bodies.
 */
@Composable
internal fun MeloXDesktopSearchScaffold(
    query: String,
    onQuery: (String) -> Unit,
    onSubmit: () -> Unit,
    suggestions: List<String>,
    onSuggestion: (String) -> Unit,
    searchCopy: DesktopSearchCopy,
    onScope: (Boolean) -> Unit,
    kinds: List<MeloXSearchKind>,
    kind: MeloXSearchKind,
    onKind: (MeloXSearchKind) -> Unit,
    loading: Boolean,
    error: String?,
    searched: Boolean,
    songs: List<SearchSong>,
    providerSongs: List<MusicTrack>,
    media: List<MeloXSearchMediaItem>,
    onPlaySong: (SearchSong) -> Unit,
    onPlayProvider: (MusicTrack) -> Unit,
    onOpenMedia: (MeloXSearchMediaItem) -> Unit,
    onSongMenu: (SearchSong, IntOffset?) -> Unit,
    onRetry: () -> Unit,
    sourceFailures: List<String> = emptyList(),
    providerMedia: List<DesktopSearchProviderMedia> = emptyList(),
    onOpenProviderMedia: (melox.music.model.MusicResourceId) -> Unit = {},
    localSearchPager: (@Composable () -> Unit)? = null,
    sourcePicker: (@Composable () -> Unit)? = null,
    idleHistory: (@Composable () -> Unit)? = null,
) {
    CompositionLocalProvider(LocalTextStyle provides androidx.compose.ui.text.TextStyle(fontFamily = MeloXDesktopTextFontFamily,
        fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface)) {
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).testTag("desktop-search")) {
            Row(Modifier.fillMaxWidth().testTag("desktop-search-toolbar").padding(horizontal = 34.dp, vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.weight(1f))
                DesktopSearchField(query, onQuery, onSubmit, suggestions, onSuggestion, desktopString(searchCopy.promptKey))
                Spacer(Modifier.weight(1f))
                // A sole catalog scope is not a choice. The active-source picker below already names it.
                if (searchCopy.libraryAvailable) DesktopSearchScope(searchCopy, onScope)
            }
            HorizontalDivider(thickness = .5.dp)
            if (sourcePicker != null) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 34.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.weight(1f)) { sourcePicker() }
                }
                HorizontalDivider(thickness = .5.dp)
            }
            if (sourceFailures.isNotEmpty()) Text(sourceFailures.joinToString("；"),
                modifier = Modifier.fillMaxWidth().testTag("desktop-search-source-failures").padding(horizontal = 34.dp, vertical = 8.dp),
                color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
            if (query.isNotEmpty()) {
                DesktopSearchKindPicker(kinds, kind, onKind)
                HorizontalDivider(thickness = .5.dp)
            }
            localSearchPager?.invoke()
            Box(Modifier.weight(1f)) {
                when {
                    error != null -> DesktopSearchUnavailable(desktopString("ui.desktop.search.failed"), error, onRetry)
                    loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    }
                    !searched && kind == MeloXSearchKind.Users && query.isNotBlank() -> DesktopSearchUnavailable(
                        desktopPeopleLabel(), desktopPeopleSubmitHint(),
                    )
                    !searched && idleHistory != null -> idleHistory()
                    !searched -> DesktopSearchUnavailable(desktopString("ui.desktop.search.empty.title"),
                        desktopString(searchCopy.idleKey))
                    kind == MeloXSearchKind.Songs && (songs.isNotEmpty() || providerSongs.isNotEmpty()) -> {
                        if (songs.isNotEmpty()) DesktopSearchSongs(songs, onPlaySong, onSongMenu)
                        else DesktopSearchProviderSongs(providerSongs, onPlayProvider, onSongMenu)
                    }
                    providerMedia.isNotEmpty() -> DesktopSearchProviderMediaGrid(providerMedia, kind, onOpenProviderMedia)
                    songs.isEmpty() && providerSongs.isEmpty() && media.isEmpty() -> DesktopSearchUnavailable(
                        desktopString("ui.desktop.search.no_match.title"), desktopString(searchCopy.emptyKey))
                    else -> DesktopSearchMediaGrid(media, kind, onOpenMedia)
                }
            }
        }
    }
}

@Composable
private fun DesktopSearchField(value: String, onChange: (String) -> Unit, onSubmit: () -> Unit,
    suggestions: List<String>, onSuggestion: (String) -> Unit, placeholder: String) {
    var focused by remember { mutableStateOf(false) }
    var suggestionsDismissed by remember(value) { mutableStateOf(false) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    Box {
        Row(Modifier.width(332.dp).height(36.dp).clip(CircleShape)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = .07f)).padding(horizontal = 13.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MeloXSymbolIcon(MeloXSymbol.Search, size = 13, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .55f))
            BasicTextField(value, onChange, singleLine = true,
                modifier = Modifier.weight(1f).testTag("search-query").onFocusChanged { focused = it.isFocused },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
                textStyle = LocalTextStyle.current,
                decorationBox = { inner -> Box { if (value.isEmpty()) Text(placeholder, Modifier.testTag("desktop-search-placeholder"),
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = .42f), fontSize = 13.sp); inner() } })
        }
        if (focused && !suggestionsDismissed && suggestions.isNotEmpty()) {
            androidx.compose.ui.window.Popup(alignment = Alignment.TopStart,
                offset = IntOffset(0, with(density) { 40.dp.roundToPx() }),
                onDismissRequest = { suggestionsDismissed = true },
                properties = androidx.compose.ui.window.PopupProperties(focusable = false)) {
                Surface(Modifier.width(332.dp).testTag("desktop-search-suggestions"), shape = RoundedCornerShape(8.dp),
                    shadowElevation = 6.dp, border = androidx.compose.foundation.BorderStroke(.5.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = .18f))) {
                    Column(Modifier.heightIn(max = 260.dp).desktopVerticalScroll().padding(vertical = 4.dp)) {
                        suggestions.forEachIndexed { index, suggestion ->
                            Row(Modifier.fillMaxWidth().heightIn(min = 26.dp).testTag("desktop-search-suggestion:$index")
                                .clickable { suggestionsDismissed = true; onSuggestion(suggestion) }
                                .padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                MeloXSymbolIcon(MeloXSymbol.Search, size = 11, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .5f))
                                Text(suggestion, fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DesktopSearchScope(copy: DesktopSearchCopy, onScope: (Boolean) -> Unit) {
    Row(Modifier.width(236.dp).height(26.dp).clip(RoundedCornerShape(6.dp))
        .background(MaterialTheme.colorScheme.onSurface.copy(alpha = .07f)).padding(2.dp)) {
        val catalog = false to copy.catalogLabel
        val scopes = if (copy.libraryAvailable) listOf(catalog, true to desktopString("ui.navigation.library")) else listOf(catalog)
        scopes.forEach { (value, label) ->
            Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(4.dp))
                .background(if (value == copy.librarySelected) MaterialTheme.colorScheme.surface else Color.Transparent)
                .clickable { onScope(value) }.testTag("desktop-search-scope:${if (value) "library" else "catalog"}")
                .padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
                Text(label, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun DesktopSearchKindPicker(kinds: List<MeloXSearchKind>, selected: MeloXSearchKind, onKind: (MeloXSearchKind) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 34.dp, vertical = 16.dp)) {
        Row(Modifier.widthIn(max = 520.dp).fillMaxWidth().height(26.dp).clip(RoundedCornerShape(6.dp))
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = .06f)).padding(2.dp)) {
            kinds.forEach { kind ->
                Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(4.dp))
                    .background(if (kind == selected) MaterialTheme.colorScheme.surface else Color.Transparent)
                    .clickable { onKind(kind) }.testTag("search-kind-${kind.name.lowercase()}"), contentAlignment = Alignment.Center) {
                    Text(if (kind == MeloXSearchKind.Users) desktopPeopleLabel()
                        else desktopString("ui.search.kind.${kind.name.lowercase()}"), fontSize = 12.sp, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun DesktopSearchSongs(songs: List<SearchSong>, onPlay: (SearchSong) -> Unit, onMenu: (SearchSong, IntOffset?) -> Unit) {
    val scroll = rememberLazyListState()
    val queue by PlaybackCommands.queue.collectAsState()
    val playback by melox.player.AudioPlayer.state.collectAsState()
    LazyColumn(Modifier.fillMaxSize().desktopPromotedDragScroll(scroll), state = scroll,
        contentPadding = PaddingValues(horizontal = 34.dp, vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        itemsIndexed(songs, key = { _, it -> it.id }) { index, song ->
            DesktopCollectionTrackRow(index + 1, song, queue.songs.getOrNull(queue.index)?.id == song.id,
                playback.isPlaying, false, { onPlay(song) }, { onMenu(song, it) }, showsArtwork = true)
        }
    }
}

@Composable
private fun DesktopSearchProviderSongs(tracks: List<MusicTrack>, onPlay: (MusicTrack) -> Unit, onSongMenu: (SearchSong, IntOffset?) -> Unit) {
    val scroll = rememberLazyListState()
    LazyColumn(Modifier.fillMaxSize().desktopPromotedDragScroll(scroll), state = scroll,
        contentPadding = PaddingValues(horizontal = 34.dp, vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        itemsIndexed(tracks, key = { _, it -> "${it.id.source.storageValue}:${it.id.value}" }) { index, track ->
            DesktopCollectionTrackRow(index + 1, MeloXLegacyUiBridge.track(track), false, false, false,
                { onPlay(track) }, onMore = { anchor -> onSongMenu(MeloXLegacyUiBridge.track(track), anchor) }, showsArtwork = true)
        }
    }
}

@Composable
private fun DesktopSearchProviderMediaGrid(items: List<DesktopSearchProviderMedia>, kind: MeloXSearchKind, onOpen: (melox.music.model.MusicResourceId) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 34.dp, vertical = 24.dp)) {
        val count = floor((maxWidth.value + 20) / 150).toInt().coerceAtLeast(1)
        val width = ((maxWidth.value - (count - 1) * 20) / count).coerceAtMost(210f).dp
        val scroll = rememberLazyListState()
        LazyColumn(Modifier.fillMaxSize().desktopPromotedDragScroll(scroll).testTag("desktop-search-provider-media-scroll"),
            state = scroll, verticalArrangement = Arrangement.spacedBy(24.dp)) {
            itemsIndexed(items.withIndex().toList().chunked(count), key = { _, row -> row.first().value.id }) { _, row ->
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    row.forEach { (index, item) ->
                        DesktopHomeMediaCard(item.title, item.subtitle, item.artworkUrl, width,
                            "desktop-search-provider-result:${item.id}", item.trackCount,
                            onOpen = { onOpen(item.id) }, isCircular = kind == MeloXSearchKind.Artists)
                    }
                }
            }
        }
    }
}

internal data class DesktopSearchProviderMedia(val id: melox.music.model.MusicResourceId, val title: String,
    val subtitle: String, val artworkUrl: String?, val trackCount: Long = 0)

@Composable
private fun DesktopSearchMediaGrid(items: List<MeloXSearchMediaItem>, kind: MeloXSearchKind, onOpen: (MeloXSearchMediaItem) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 34.dp, vertical = 24.dp)) {
        val count = floor((maxWidth.value + 20) / 150).toInt().coerceAtLeast(1)
        val width = ((maxWidth.value - (count - 1) * 20) / count).coerceAtMost(210f).dp
        val scroll = rememberLazyListState()
        LazyColumn(Modifier.fillMaxSize().desktopPromotedDragScroll(scroll).testTag("desktop-search-media-scroll"),
            state = scroll, verticalArrangement = Arrangement.spacedBy(24.dp)) {
            itemsIndexed(items.chunked(count), key = { _, row -> "${row.first().kind}:${row.first().id}" }) { _, row ->
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    row.forEach { item ->
                        if (item.kind == MeloXSearchKind.Users) {
                            DesktopSearchUserCard(item, width) { onOpen(item) }
                        } else DesktopHomeMediaCard(item.title, item.subtitle, item.artworkUrl, width,
                            "desktop-search-result:${item.kind.name}:${item.id}", item.trackCount.toLong(),
                            onOpen = { onOpen(item) }, isCircular = kind == MeloXSearchKind.Artists)
                    }
                }
            }
        }
    }
}

@Composable
private fun DesktopSearchUserCard(item: MeloXSearchMediaItem, width: Dp, onOpen: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(10.dp)
    var focused by remember(item.id) { mutableStateOf(false) }
    Column(Modifier.width(width).clip(shape)
        .testTag("desktop-search-result:Users:${item.id}").onFocusChanged { focused = it.isFocused }
        .border(1.dp, if (focused) colors.primary else Color.Transparent, shape)
        .clickable(role = Role.Button, onClick = onOpen).padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        MeloXBrowseArtworkImage(item.artworkUrl, colors.surfaceVariant,
            Modifier.fillMaxWidth().aspectRatio(1f).clip(CircleShape))
        Text(item.title, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (item.subtitle.isNotEmpty()) Text(item.subtitle, fontSize = 12.sp, color = colors.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private fun desktopPeopleLabel(): String = melox.settings.MeloXAppLanguage.locale.let { locale ->
    when (locale.language) {
        "zh" -> if (locale.script == "Hant" || locale.country in setOf("TW", "HK", "MO")) "使用者" else "用户"
        "ja" -> "ユーザー"
        "tr" -> "Kullanıcılar"
        else -> "Users"
    }
}

private fun desktopPeopleSubmitHint(): String = melox.settings.MeloXAppLanguage.locale.let { locale ->
    when (locale.language) {
        "zh" -> if (locale.script == "Hant" || locale.country in setOf("TW", "HK", "MO"))
            "按 Enter 搜尋網易雲音樂使用者。" else "按 Enter 搜索网易云音乐用户。"
        "ja" -> "Enter キーで NetEase Cloud Music のユーザーを検索します。"
        "tr" -> "NetEase Cloud Music kullanıcılarını aramak için Enter tuşuna basın."
        else -> "Press Enter to search NetEase Cloud Music users."
    }
}

@Composable
private fun DesktopSearchUnavailable(title: String, message: String, onRetry: (() -> Unit)? = null) {
    Column(Modifier.fillMaxSize().padding(34.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically)) {
        MeloXSymbolIcon(MeloXSymbol.Search, size = 42, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .38f))
        Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text(message, Modifier.testTag("desktop-search-state-message"), color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (onRetry != null) DesktopDialogButton("ui.common.retry", onClick = onRetry)
    }
}
