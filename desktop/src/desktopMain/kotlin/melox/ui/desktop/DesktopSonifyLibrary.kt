package melox.ui.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import melox.model.SearchSong
import melox.music.model.MusicSource
import melox.music.model.MusicTrack
import melox.music.provider.MeloXMusicProviders
import melox.provider.local.LocalProvider
import melox.settings.MeloXAppLanguage
import melox.settings.MeloXContentLayout
import melox.settings.MeloXSettingsRuntime
import melox.ui.foundation.MeloXSymbol
import melox.ui.foundation.MeloXSymbolIcon
import melox.ui.navigation.MeloXBackHandler
import melox.ui.navigation.MeloXDetailOverlay

/** The focused child keeps its real controls and data; omit its alternative tab picker. */
internal val LocalSonifyDedicatedLibraryPage = staticCompositionLocalOf { false }

// Only the current Sonify library page owns this focus handoff. The native
// window, its menu/dialog key handlers and the application Back dispatcher stay unchanged.
internal val LocalSonifyLibraryBackFocus = staticCompositionLocalOf<(() -> Unit)?> { null }

/** Sonify's section/54 dp row structure, above ordinary desktop playback & provider destinations. */
@Composable
internal fun DesktopSonifyLibrary(
    source: MusicSource?,
    sourceLabel: String,
    requestedPage: String?,
    contentEpoch: Any,
    onlinePlaylist: Boolean,
    onlineAlbums: Boolean,
    onlineArtists: Boolean,
    unifiedFavorites: Boolean,
    onLogin: () -> Unit,
    openExisting: @Composable (SonifyLibraryPage, () -> Unit) -> Unit,
) {
    val netease = source == MusicSource.Netease
    val sections = buildList {
        if (unifiedFavorites) add("melox" to listOf(SonifyLibraryPage.UnifiedFavorites))
        val online = buildList {
            if (onlineArtists || netease) add(SonifyLibraryPage.OnlineArtists)
            if (onlinePlaylist || netease) add(SonifyLibraryPage.OnlinePlaylists)
            if (netease) add(SonifyLibraryPage.Daily)
            if (onlineAlbums || netease) add(SonifyLibraryPage.OnlineAlbums)
            if (netease) {
                add(SonifyLibraryPage.OnlineFavorites)
                val pages = MeloXContentLayout.libraryPages(MusicSource.Netease)
                if ("History" in pages) add(SonifyLibraryPage.History)
                if ("Cloud" in pages) add(SonifyLibraryPage.Cloud)
                if ("Podcasts" in pages) add(SonifyLibraryPage.Podcasts)
            }
        }
        if (online.isNotEmpty()) add("online" to online)
        add("local" to buildList {
            addAll(listOf(SonifyLibraryPage.LocalSongs, SonifyLibraryPage.LocalAlbums, SonifyLibraryPage.LocalArtists,
                SonifyLibraryPage.LocalPlaylists, SonifyLibraryPage.LocalFavorites))
            if (MeloXSettingsRuntime.downloadsEnabled && MeloXSettingsRuntime.downloadsLibraryPlacement) {
                add(SonifyLibraryPage.Downloads)
            }
        })
    }
    val available = sections.flatMap { it.second }.toSet()
    var active by remember { mutableStateOf(sonifyLibraryShortcut(requestedPage, source, available)) }
    LaunchedEffect(requestedPage) { active = sonifyLibraryShortcut(requestedPage, source, available) }
    LaunchedEffect(available) { if (active != null && active !in available) active = null }
    // The active legacy detail/dialog owns Back before this enclosing library navigation.
    val back: () -> Unit = {
        active = null
        // The departing Back button will be disposed by the page deck.
        runCatching { melox.ui.navigation.MeloXRootFocus.requester?.requestFocus() }
    }
    MeloXBackHandler(active != null, priority = -5, onBack = back)
    val pages = rememberSaveableStateHolder()
    melox.ui.navigation.DesktopSonifyPageDeck(target = active, modifier = Modifier.fillMaxSize().testTag("sonify-library"),
        forward = { _, next -> next != null }, label = "sonify-library-page") { page ->
        pages.SaveableStateProvider(page?.name ?: "hub") {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                if (page == null) {
                    SonifyLibraryHub(sections, sourceLabel, onOpen = { active = it })
                } else {
                    val backFocus = remember { FocusRequester() }
                    val window = LocalWindowInfo.current
                    val focusBack: () -> Unit = {
                        if (active == page && window.isWindowFocused) {
                            runCatching { backFocus.requestFocus() }
                        }
                    }
                    // The outgoing hub row is disposed by AnimatedContent. Give its
                    // keyboard destination a real control before that can drop focus.
                    LaunchedEffect(page) {
                        withFrameNanos { }
                        focusBack()
                    }
                    Column(Modifier.fillMaxSize().testTag("sonify-library-page:${page.name}")) {
                        Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                            TextButton(back, Modifier.focusRequester(backFocus).testTag("sonify-library-back")) {
                                MeloXSymbolIcon(MeloXSymbol.ChevronLeft, size = 16)
                                Spacer(Modifier.width(6.dp))
                                Text(sonifyText("library"))
                            }
                        }
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            key(contentEpoch.takeUnless { page.name.startsWith("Local") || page == SonifyLibraryPage.Downloads }) {
                              CompositionLocalProvider(
                                  LocalSonifyDedicatedLibraryPage provides true,
                                  LocalSonifyLibraryBackFocus provides focusBack,
                              ) {
                                when (page) {
                                    SonifyLibraryPage.LocalAlbums, SonifyLibraryPage.LocalArtists, SonifyLibraryPage.LocalFavorites ->
                                        SonifyIndexedLocalPage(page)
                                    SonifyLibraryPage.Daily -> SonifyDailyLibraryPage(onLogin)
                                    else -> openExisting(page, back)
                                }
                              }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SonifyLibraryHub(
    sections: List<Pair<String, List<SonifyLibraryPage>>>,
    sourceLabel: String,
    onOpen: (SonifyLibraryPage) -> Unit,
) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(Modifier.widthIn(max = 760.dp).fillMaxWidth().testTag("sonify-library-hub"),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 32.dp, bottom = 150.dp)) {
            item("title") {
                Text(sonifyText("library"), Modifier.padding(bottom = 22.dp).semantics { heading() },
                    fontSize = 34.sp, fontWeight = FontWeight.Bold)
            }
            sections.forEach { (section, entries) ->
                item("header:$section") {
                    Text(sonifyText(section), Modifier.padding(start = 18.dp, top = 16.dp, bottom = 8.dp)
                        .semantics { heading() }, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                itemsIndexed(entries, key = { _, page -> page.name }) { index, page ->
                    SonifyLibraryRow(sonifyText(page.name), sourceLabel.takeIf {
                        section == "online" && index == 0 && it.isNotBlank()
                    }.orEmpty(), page.symbol(), "sonify-library-link:${page.name}", true) { onOpen(page) }
                    if (index != entries.lastIndex) SonifyLibraryDivider()
                }
            }
        }
    }
}

@Composable
internal fun SonifyLibraryDivider() {
    HorizontalDivider(Modifier.padding(start = 54.dp, end = 21.dp), color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
internal fun SonifyLibraryRow(title: String, subtitle: String, symbol: MeloXSymbol, tag: String, disclose: Boolean, open: () -> Unit) {
    val red = if (MaterialTheme.colorScheme.background.luminance() < .4f) Color(0xFFFF6672) else Color(0xFFC92D43)
    Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).testTag(tag).clickable(role = Role.Button, onClick = open)
        .padding(start = 18.dp, end = 21.dp, top = 7.dp, bottom = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        MeloXSymbolIcon(symbol, color = red, size = 21)
        Spacer(Modifier.width(15.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) Text(subtitle, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (disclose) {
            Spacer(Modifier.width(12.dp))
            MeloXSymbolIcon(MeloXSymbol.ChevronRight, color = MaterialTheme.colorScheme.onSurfaceVariant, size = 15)
        }
    }
}

@Composable
private fun SonifyIndexedLocalPage(page: SonifyLibraryPage) {
    var library by remember { mutableStateOf<List<MusicTrack>?>(null) }
    var error by remember { mutableStateOf(false) }
    var group by remember { mutableStateOf<SonifyLocalGroup?>(null) }
    var refresh by remember { mutableStateOf(0) }
    val favorites = page == SonifyLibraryPage.LocalFavorites
    LaunchedEffect(page, refresh) {
        library = null
        group = null
        error = false
        try {
            val local = MeloXMusicProviders.create().require(MusicSource.Local) as LocalProvider
            library = local.indexedLibraryTracks(favoritesOnly = favorites)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = true
        }
    }
    val tracks = library
    val title = sonifyText(page.name)
    when {
        tracks == null -> SonifyLibraryState(title, if (error) sonifyText("read_error") else null,
            if (error) { { refresh++ } } else null)
        favorites -> SonifyLocalSongs(title, tracks, empty = sonifyText("no_favorites"), onRefresh = { refresh++ })
        else -> {
            val kind = if (page == SonifyLibraryPage.LocalAlbums) SonifyLocalGroupKind.Album else SonifyLocalGroupKind.Artist
            var groups by remember(tracks, kind) { mutableStateOf<List<SonifyLocalGroup>?>(null) }
            LaunchedEffect(tracks, kind) {
                groups = withContext(Dispatchers.Default) { sonifyLocalGroups(tracks, kind) }
            }
            val collections = groups
            if (collections == null) SonifyLibraryState(title, null, null)
            else Box(Modifier.fillMaxSize()) {
                DesktopSonifyGroupBrowse(title, kind, collections, onRefresh = { refresh++ }) { index, item ->
                    SonifyLibraryRow(item.title, item.subtitle, page.symbol(), "sonify-local-group:$index", true) { group = item }
                    SonifyLibraryDivider()
                }
                MeloXDetailOverlay(group, { group = null }) { item ->
                    key(item.key) {
                        SonifyLocalSongs(item.title, item.tracks, empty = sonifyText("no_tags"), onBack = { group = null })
                    }
                }
            }
        }
    }
}

@Composable
internal fun SonifyLibraryTitle(title: String, onBack: (() -> Unit)? = null, onRefresh: (() -> Unit)? = null,
                              onPlay: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, bottom = 10.dp)) {
        if (onBack != null) TextButton(onBack, Modifier.testTag("sonify-local-category-back")) { Text(sonifyText("back")) }
        Text(title, Modifier.semantics { heading() }, fontSize = 29.sp, fontWeight = FontWeight.Bold)
        if (onRefresh != null || onPlay != null) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (onPlay != null) TextButton(onPlay, Modifier.testTag("sonify-local-play-all")) { Text(sonifyText("play_all")) }
            if (onRefresh != null) TextButton(onRefresh, Modifier.testTag("sonify-local-refresh")) { Text(sonifyText("refresh")) }
        }
    }
}

@Composable
private fun SonifyLibraryState(title: String, message: String?, retry: (() -> Unit)?) {
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp).testTag("sonify-local-status")) {
        SonifyLibraryTitle(title)
        if (message == null) CircularProgressIndicator(Modifier.padding(18.dp))
        else {
            Text(message, Modifier.padding(18.dp), color = MaterialTheme.colorScheme.error)
            if (retry != null) TextButton(retry) { Text(sonifyText("retry")) }
        }
    }
}

@Composable
private fun SonifyDailyLibraryPage(onLogin: () -> Unit) {
    var reload by remember { mutableStateOf(0) }
    var songs by remember { mutableStateOf<List<SearchSong>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    val session = melox.account.rememberNeteaseSessionStore()
    LaunchedEffect(session.isLoggedIn, reload) {
        error = null
        songs = emptyList()
        loading = session.isLoggedIn
        if (session.isLoggedIn) try {
            error = withContext(Dispatchers.IO) {
                var result = emptyList<SearchSong>()
                val warning = openDesktopDailyRecommendations { result = it }
                result to warning
            }.let { (values, warning) -> songs = values; warning }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = sonifyText("read_error")
        } finally {
            loading = false
        }
    }
    DesktopLibrarySongs("ui.home.action.daily_songs", songs, loading, error, { reload++ },
        if (session.isLoggedIn) null else onLogin, tag = "sonify-daily-songs")
}

private fun SonifyLibraryPage.symbol(): MeloXSymbol = when (this) {
    SonifyLibraryPage.UnifiedFavorites, SonifyLibraryPage.OnlineFavorites, SonifyLibraryPage.LocalFavorites -> MeloXSymbol.Heart
    SonifyLibraryPage.LocalArtists, SonifyLibraryPage.OnlineArtists -> MeloXSymbol.Person
    SonifyLibraryPage.LocalPlaylists, SonifyLibraryPage.OnlinePlaylists -> MeloXSymbol.ListBullet
    SonifyLibraryPage.Daily -> MeloXSymbol.Calendar
    SonifyLibraryPage.Cloud -> MeloXSymbol.Cloud
    SonifyLibraryPage.History -> MeloXSymbol.Clock
    SonifyLibraryPage.Downloads -> MeloXSymbol.Download
    else -> MeloXSymbol.MusicNote
}

internal fun sonifyText(key: String): String {
    val locale = MeloXAppLanguage.locale
    val index = when {
        locale.language == "zh" && (locale.script == "Hant" || locale.country in setOf("TW", "HK", "MO")) -> 2
        locale.language == "zh" -> 1
        locale.language == "ja" -> 3
        locale.language == "tr" -> 4
        else -> 0
    }
    return checkNotNull(sonifyLabels[key]) { key }[index]
}

private val sonifyLabels = mapOf(
    "find_album" to listOf("Find an album or artist credit", "查找专辑或署名艺人", "尋找專輯或署名藝人", "アルバム名・アーティスト名で検索", "Albüm veya sanatçı ara"),
    "find_artist" to listOf("Find an artist", "查找艺人", "尋找藝人", "アーティストを検索", "Sanatçı ara"),
    "group_count" to listOf("Track count", "按曲数", "按曲數", "曲数順", "Parça sayısı"),
    "group_name" to listOf("Name", "按名称", "按名稱", "名前順", "Ad"),
    "group_asc" to listOf("Ascending", "升序", "遞增", "昇順", "Artan"),
    "group_desc" to listOf("Descending", "降序", "遞減", "降順", "Azalan"),
    "group_jump" to listOf("Jump to…", "跳至…", "跳至…", "頭文字へ…", "Harfe git…"),
    "group_no_matches" to listOf("No matching groups.", "没有匹配的分组。", "沒有符合的群組。", "一致するグループはありません。", "Eşleşen grup yok."),
    "song_search" to listOf("Search songs", "搜索歌曲", "搜尋歌曲", "曲を検索", "Şarkı ara"),
    "clear_search" to listOf("Clear", "清除", "清除", "クリア", "Temizle"),
    "song_no_matches" to listOf("No matching songs.", "没有匹配的歌曲。", "沒有符合的歌曲。", "該当する曲がありません。", "Eşleşen şarkı yok."),
    "sort_default" to listOf("Default order", "默认排序", "預設排序", "標準順", "Varsayılan sıra"),
    "sort_name" to listOf("Song name", "按歌名", "按歌名", "曲名", "Şarkı adı"),
    "sort_artist" to listOf("Artist", "按艺人", "按藝人", "アーティスト", "Sanatçı"),
    "sort_duration" to listOf("Duration", "按时长", "按時長", "長さ", "Süre"),
    "sort_asc" to listOf("Ascending", "正序", "正序", "昇順", "Artan"),
    "sort_desc" to listOf("Descending", "倒序", "倒序", "降順", "Azalan"),
    "play_shuffle" to listOf("Shuffle", "随机播放", "隨機播放", "シャッフル", "Karıştır"),
    "library" to listOf("Library", "音乐库", "音樂庫", "ライブラリ", "Arşiv"),
    "melox" to listOf("MeloX", "弥乐", "彌樂", "MeloX", "MeloX"),
    "online" to listOf("Online music", "在线音乐", "線上音樂", "オンライン音楽", "Çevrimiçi müzik"),
    "local" to listOf("On this device", "本机音乐", "本機音樂", "このデバイス内", "Bu cihazda"),
    "UnifiedFavorites" to listOf("MeloX favorites", "弥乐「我喜欢」", "彌樂「我喜歡」", "MeloX のお気に入り", "MeloX favorileri"),
    "OnlineArtists" to listOf("Followed artists", "关注艺人", "關注藝人", "フォロー中のアーティスト", "Takip edilen sanatçılar"),
    "OnlinePlaylists" to listOf("My online playlists", "我的在线歌单", "我的線上歌單", "オンラインプレイリスト", "Çevrimiçi listelerim"),
    "OnlineAlbums" to listOf("Saved albums", "收藏专辑", "收藏專輯", "保存したアルバム", "Kaydedilen albümler"),
    "OnlineFavorites" to listOf("Liked songs", "喜欢的歌曲", "喜歡的歌曲", "お気に入りの曲", "Beğenilen şarkılar"),
    "Daily" to listOf("Daily recommendations", "每日推荐", "每日推薦", "今日のおすすめ", "Günlük öneriler"),
    "History" to listOf("Listening history", "收听历史", "收聽記錄", "再生履歴", "Dinleme geçmişi"),
    "Cloud" to listOf("Cloud drive", "音乐云盘", "音樂雲端硬碟", "クラウドドライブ", "Bulut sürücüsü"),
    "Podcasts" to listOf("Podcasts", "播客", "Podcast", "ポッドキャスト", "Podcast'ler"),
    "LocalSongs" to listOf("Songs", "歌曲", "歌曲", "曲", "Şarkılar"),
    "LocalAlbums" to listOf("Albums", "专辑", "專輯", "アルバム", "Albümler"),
    "LocalArtists" to listOf("Artists", "艺人", "藝人", "アーティスト", "Sanatçılar"),
    "LocalPlaylists" to listOf("Playlists", "歌单", "歌單", "プレイリスト", "Çalma listeleri"),
    "LocalFavorites" to listOf("Local favorites", "本地收藏", "本機收藏", "ローカルのお気に入り", "Yerel favoriler"),
    "Downloads" to listOf("Downloads", "下载", "下載", "ダウンロード", "İndirilenler"),
    "back" to listOf("Back", "返回", "返回", "戻る", "Geri"),
    "retry" to listOf("Retry", "重试", "重試", "再試行", "Yeniden dene"),
    "read_error" to listOf("Unable to read this library.", "无法读取此音乐库。", "無法讀取此音樂庫。", "ライブラリを読み込めません。", "Arşiv okunamadı."),
    "refresh" to listOf("Refresh", "刷新", "重新整理", "更新", "Yenile"),
    "play_all" to listOf("Play all", "播放全部", "播放全部", "すべて再生", "Tümünü çal"),
    "no_tags" to listOf("No matching tags. Import tagged tracks from Songs.", "没有匹配的标签。可在「歌曲」导入带标签的文件。", "沒有符合的標籤。可在「歌曲」匯入帶標籤的檔案。", "タグのある曲がありません。「曲」から読み込んでください。", "Uygun etiket yok. Etiketli parçaları Şarkılar'dan içe aktarın."),
    "no_favorites" to listOf("No local favorites. Like a track from its song menu.", "暂无本地收藏。可在歌曲菜单中添加。", "尚無本機收藏。可從歌曲選單加入。", "ローカルのお気に入りはありません。曲のメニューから追加できます。", "Yerel favori yok. Bir parçayı şarkı menüsünden beğenin."),
)
