package melox.ui.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import melox.download.MeloXDownloadStore
import melox.download.MeloXDownloadedSong
import melox.settings.MeloXAppLanguage
import melox.ui.navigation.MeloXBackHandler

internal class DownloadedCollectionsState(val groupScroll: LazyListState) {
    var kind by mutableStateOf(DownloadedCollectionKind.Album)
    var parentFilter by mutableStateOf("")
    var childFilter by mutableStateOf("")
    var selection by mutableStateOf<DownloadedCollectionKey?>(null)
    var revealUnavailable by mutableStateOf(false)
    var childScroll = LazyListState()
        private set

    fun choose(kind: DownloadedCollectionKind) {
        if (kind != this.kind) {
            this.kind = kind
            parentFilter = ""
            childFilter = ""
            selection = null
            revealUnavailable = false
        }
    }

    fun open(key: DownloadedCollectionKey) {
        childScroll = LazyListState()
        childFilter = ""
        selection = key
        revealUnavailable = false
    }
}

@Composable
internal fun rememberDownloadedCollectionsState(): DownloadedCollectionsState {
    val groupScroll = rememberLazyListState()
    return remember(groupScroll) { DownloadedCollectionsState(groupScroll) }
}

/** Both this page and its completed-row locator read only the current on-device index. */
@Composable
internal fun DesktopDownloadedCollections(
    store: MeloXDownloadStore,
    state: DownloadedCollectionsState,
    onClose: () -> Unit,
    onReveal: (DownloadedCollectionTarget) -> Boolean,
) {
    val index = store.localIndexState
    val records = store.downloads.toList()
    val permitIndex = !index.loading && index.issue == null
    // Bind rendered metadata to the current app-index snapshot, never show an older result after the input changes.
    var prepared by remember { mutableStateOf<Pair<List<MeloXDownloadedSong>, Map<DownloadedCollectionKind, List<DownloadedCollection>>>?>(null) }
    LaunchedEffect(records, permitIndex) {
        if (!permitIndex) {
            prepared = null
        } else {
            prepared = records to withContext(Dispatchers.Default) { indexedDownloadedCollections(records) }
        }
    }
    val data = prepared?.takeIf { permitIndex && it.first === records }?.second
    val kind = state.kind
    val parentFilter = state.parentFilter
    val childFilter = state.childFilter
    val selection = state.selection
    val groups = data?.get(kind).orEmpty()
    val detail = groups.firstOrNull { it.key == selection }

    val back: () -> Unit = {
        state.revealUnavailable = false
        if (selection != null) {
            state.selection = null
            state.childFilter = ""
        } else onClose()
    }
    MeloXBackHandler(enabled = true, priority = 2, onBack = back)
    LaunchedEffect(permitIndex, data, selection) {
        if ((!permitIndex || data != null) && detail == null) {
            state.selection = null
            state.childFilter = ""
        }
    }
    val filterRequest = remember(groups, parentFilter) { CollectionFilterRequest(groups, parentFilter) }
    var filtered by remember { mutableStateOf<Pair<CollectionFilterRequest, List<FilteredDownloadedCollection>>?>(null) }
    LaunchedEffect(filterRequest) {
        filtered = filterRequest to withContext(Dispatchers.Default) {
            filterDownloadedCollections(filterRequest.groups, filterRequest.query)
        }
    }
    val matching = filtered?.takeIf { it.first === filterRequest }?.second
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).testTag("downloaded-collections"),
    ) {
        TextButton(back, Modifier.padding(horizontal = 12.dp).testTag("downloaded-collections-back")) {
            Text(downloadedCollectionsText(if (detail != null) "collections" else "downloads"))
        }
        if (state.revealUnavailable) DownloadedCollectionMessage("record_unavailable", "downloaded-collection-record-unavailable")
        if (detail == null) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                Text(downloadedCollectionsText("collections"), Modifier.semantics { heading() },
                    fontSize = 28.sp, fontWeight = FontWeight.Bold)
                Text(downloadedCollectionsText("scope"), Modifier.padding(top = 7.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (permitIndex && !index.complete) Text(downloadedCollectionsText("incomplete"),
                    Modifier.padding(top = 6.dp).testTag("downloaded-collections-partial"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    DownloadedCollectionKind.entries.forEach { type ->
                        TextButton(
                            onClick = { state.choose(type) },
                            modifier = Modifier.weight(1f).testTag("downloaded-collection-kind:${type.name}").semantics {
                                if (kind == type) stateDescription = downloadedCollectionsText("selected")
                            },
                        ) {
                            Text(downloadedCollectionsText(type.name), maxLines = 2,
                                fontWeight = if (kind == type) FontWeight.Bold else FontWeight.Normal)
                        }
                    }
                }
                DownloadedCollectionSearch(parentFilter, { state.parentFilter = it }, "downloaded-collections-filter")
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("downloaded-collection-results"),
                state = state.groupScroll, contentPadding = PaddingValues(top = 8.dp, bottom = 145.dp)) {
                when {
                    index.loading || (permitIndex && (data == null || matching == null)) -> item("loading") {
                        CircularProgressIndicator(Modifier.padding(20.dp).testTag("downloaded-collections-loading"))
                    }
                    !permitIndex -> item("unavailable") {
                        DownloadedCollectionMessage("unavailable", "downloaded-collections-unavailable")
                    }
                    matching.isNullOrEmpty() -> item("empty") {
                        DownloadedCollectionMessage(if (parentFilter.isBlank()) "empty_groups" else "no_matches",
                            "downloaded-collections-empty")
                    }
                    else -> itemsIndexed(matching, key = { _, item -> item.collection.key }) { index, item ->
                        DownloadedCollectionRow(item.collection.title, item.collection.subtitle, item.visibleCount, "downloaded-collection:$index") {
                            state.open(item.collection.key)
                        }
                        HorizontalDivider(Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        } else {
            val narrowed = remember(detail, parentFilter) { matchingDownloadedTracks(detail, parentFilter) }
            val visible = remember(narrowed, childFilter) {
                val term = childFilter.trim()
                if (term.isEmpty()) narrowed else narrowed.filter { track ->
                    track.title.contains(term, true) || track.artist.contains(term, true) || track.album.contains(term, true)
                }
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).testTag("downloaded-collection-detail")) {
                Text(detail.title, Modifier.semantics { heading() }, fontSize = 26.sp, fontWeight = FontWeight.Bold,
                    maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text(downloadedCollectionsText("scope"), Modifier.padding(vertical = 7.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                DownloadedCollectionSearch(childFilter, { state.childFilter = it }, "downloaded-collection-track-filter")
            }
            androidx.compose.runtime.key(detail.key) {
                LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("downloaded-collection-tracks"),
                    state = state.childScroll, contentPadding = PaddingValues(top = 8.dp, bottom = 145.dp)) {
                    if (visible.isEmpty()) item("empty") {
                        DownloadedCollectionMessage("no_matches", "downloaded-collection-track-empty")
                    }
                    itemsIndexed(visible, key = { _, item -> item.key.id }) { index, item ->
                        DownloadedCollectionRow(
                            item.title.ifEmpty { downloadedCollectionsText("unnamed") },
                            listOf(item.artist, item.album).filter(String::isNotBlank).joinToString(" · "),
                            null, "downloaded-collection-track:$index",
                            action = item.target?.let { target ->
                                {
                                    TextButton(onClick = { state.revealUnavailable = !onReveal(target) },
                                        modifier = Modifier.testTag("downloaded-collection-show-in-downloads:${target.key.id}")) {
                                        Text(downloadedCollectionsText("show_in_downloads"))
                                    }
                                }
                            }, open = null,
                        )
                        HorizontalDivider(Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }
    }
}

private class CollectionFilterRequest(val groups: List<DownloadedCollection>, val query: String)

@Composable
private fun DownloadedCollectionSearch(value: String, change: (String) -> Unit, tag: String) {
    OutlinedTextField(value, { change(it.take(256)) },
        modifier = Modifier.fillMaxWidth().testTag(tag),
        label = { Text(downloadedCollectionsText("filter")) },
        singleLine = true,
        trailingIcon = if (value.isNotEmpty()) ({
            TextButton({ change("") }, Modifier.testTag("$tag:clear")) { Text(downloadedCollectionsText("clear")) }
        }) else null,
    )
}

@Composable
private fun DownloadedCollectionMessage(text: String, tag: String) {
    Text(downloadedCollectionsText(text), Modifier.padding(20.dp).testTag(tag),
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun DownloadedCollectionRow(
    title: String, subtitle: String, count: Int?, tag: String,
    action: (@Composable () -> Unit)? = null, open: (() -> Unit)?,
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).testTag(tag)
        .then(if (open != null) Modifier.clickable(role = Role.Button, onClick = open) else Modifier)
        .padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        action?.invoke()
        if (count != null) {
            Text(downloadedCollectionsText("tracks").replace("%d", count.toString()), Modifier.padding(start = 10.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            melox.ui.foundation.MeloXSymbolIcon(melox.ui.foundation.MeloXSymbol.ChevronRight,
                Modifier.padding(start = 8.dp), size = 14, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

internal fun downloadedCollectionsText(key: String): String {
    val language = MeloXAppLanguage.locale
    val variant = when {
        language.language == "zh" && (language.script == "Hant" || language.country in setOf("TW", "HK", "MO")) -> 2
        language.language == "zh" -> 1
        language.language == "ja" -> 3
        language.language == "tr" -> 4
        else -> 0
    }
    return checkNotNull(downloadedCollectionsLabels[key]) { key }[variant]
}

private val downloadedCollectionsLabels = mapOf(
    "collections" to listOf("Downloaded collections", "下载合集", "下載合集", "ダウンロードしたコレクション", "İndirilen koleksiyonlar"),
    "downloads" to listOf("Downloads", "下载", "下載", "ダウンロード", "İndirilenler"),
    "scope" to listOf("Browse completed NetEase downloads in this app’s local index. Other sources stay in Downloads.",
        "仅浏览本应用本地索引中已完成的网易云音乐下载。其他音源仍可在「下载」中查看。",
        "僅瀏覽本應用本機索引中已完成的網易雲音樂下載。其他音源仍可在「下載」中查看。",
        "このアプリのローカルインデックスにある NetEase のダウンロード完了分を表示します。他のソースは「ダウンロード」にあります。",
        "Bu uygulamanın yerel dizinindeki tamamlanmış NetEase indirmelerine göz atın. Diğer kaynaklar İndirilenler'de kalır."),
    "incomplete" to listOf("The local index may be incomplete. Only indexed entries are shown.",
        "本地索引可能不完整，仅显示已索引的记录。", "本機索引可能不完整，僅顯示已索引的記錄。",
        "ローカルインデックスが不完全な可能性があります。インデックス済みの項目のみ表示します。",
        "Yerel dizin eksik olabilir. Yalnızca dizinlenen girdiler gösteriliyor."),
    "unavailable" to listOf("The local index could not be read. Return to Downloads for its current status.",
        "无法读取本地索引。请返回「下载」查看当前状态。", "無法讀取本機索引。請返回「下載」查看目前狀態。",
        "ローカルインデックスを読み込めません。「ダウンロード」で状態を確認してください。",
        "Yerel dizin okunamadı. Durumu görmek için İndirilenler'e dönün."),
    "Album" to listOf("Albums", "专辑", "專輯", "アルバム", "Albümler"),
    "Artist" to listOf("Artists", "艺人", "藝人", "アーティスト", "Sanatçılar"),
    "Playlist" to listOf("Playlists", "歌单", "歌單", "プレイリスト", "Çalma listeleri"),
    "filter" to listOf("Filter downloads", "筛选下载", "篩選下載", "ダウンロードを絞り込む", "İndirmeleri filtrele"),
    "clear" to listOf("Clear", "清除", "清除", "クリア", "Temizle"),
    "selected" to listOf("Selected", "已选中", "已選取", "選択中", "Seçili"),
    "empty_groups" to listOf("No indexed downloads in this category.", "此分类暂无已索引的下载记录。",
        "此分類尚無已索引的下載記錄。", "この分類にインデックス済みのダウンロードはありません。", "Bu kategoride dizinlenmiş indirme yok."),
    "no_matches" to listOf("No matching indexed downloads.", "没有匹配的已索引下载记录。", "沒有符合的已索引下載記錄。",
        "一致するインデックス済みダウンロードはありません。", "Eşleşen dizinlenmiş indirme yok."),
    "unnamed" to listOf("Unnamed track", "未命名曲目", "未命名曲目", "名前のない曲", "Adsız parça"),
    "show_in_downloads" to listOf("Show in Downloads", "在下载中查看", "在下載中查看", "ダウンロードで表示", "İndirilenlerde göster"),
    "back_to_collection" to listOf("Back to collection", "返回合集", "返回合集", "コレクションに戻る", "Koleksiyona dön"),
    "show_all_downloads" to listOf("Show all downloads", "查看全部下载", "查看全部下載", "すべてのダウンロードを表示", "Tüm indirmeleri göster"),
    "located_record" to listOf("Showing the completed download from this collection.", "正在查看合集中的这条已完成下载。",
        "正在查看合集中的這筆已完成下載。", "コレクション内のダウンロード完了項目を表示しています。", "Bu koleksiyondaki tamamlanmış indirme gösteriliyor."),
    "record_unavailable" to listOf("This completed record could not be found in the current local index.",
        "当前本地索引找不到这条已完成下载。", "目前本機索引找不到這筆已完成下載。",
        "現在のローカルインデックスに、このダウンロード完了項目が見つかりません。", "Bu tamamlanmış indirme güncel yerel dizinde bulunamadı."),
    "tracks" to listOf("%d tracks", "%d 首", "%d 首", "%d 曲", "%d parça"),
)
