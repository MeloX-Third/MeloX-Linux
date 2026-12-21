package melox.ui.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import melox.account.NeteaseSessionStore
import melox.download.MeloXDownloadStore
import melox.download.MeloXProviderDownloadStore
import melox.model.SearchSong
import melox.music.provider.MeloXLegacyUiBridge
import melox.network.MeloXCloudSong
import melox.playback.PlaybackCommands
import melox.ui.theme.MeloXDesktopTextFontFamily
import melox.ui.legal.pinnedString
import melox.ui.screens.DesktopCloudPageFooter
import melox.ui.screens.DesktopCloudSession
import melox.ui.screens.DesktopCloudActionError
import melox.ui.screens.DesktopCloudDeleteDialog
import melox.ui.screens.desktopCloudProgressLabel
import melox.ui.screens.isDesktopCloudComplete
import melox.network.MeloXCloudUploadProgress
import melox.ui.screens.SearchDesktopCloudPages
import melox.ui.screens.cloudQuotaLabel
import melox.ui.screens.desktopCloudEmptyLabel
import melox.ui.screens.desktopCloudSession

// Locating a completed record is read-only, even when its cached song has an HTTPS cover.
private val LocalLibraryRowArtwork = staticCompositionLocalOf { true }

/** DesktopLibraryView song/cloud/download sections. Every row is the Mac track row. */
@Composable
internal fun DesktopLibrarySongs(titleKey: String, songs: List<SearchSong>, loading: Boolean = false, error: String? = null,
    onRetry: () -> Unit = {}, onLogin: (() -> Unit)? = null, headerActions: @Composable RowScope.() -> Unit = {},
    preamble: LazyListScope.() -> Unit = {}, rowActions: (@Composable (SearchSong) -> Unit)? = null, tag: String,
    emptyContent: (@Composable () -> Unit)? = null, footer: LazyListScope.() -> Unit = {},
    cloudEntryId: ((Int) -> Long)? = null, indexedRowActions: (@Composable (Int) -> Unit)? = null) {
    val scroll = rememberLazyListState()
    val showsArtwork = LocalLibraryRowArtwork.current
    val queue by PlaybackCommands.queue.collectAsState()
    val playback by melox.player.AudioPlayer.state.collectAsState()
    val current = queue.songs.getOrNull(queue.index)?.id
    var selected by remember { mutableStateOf<SearchSong?>(null) }
    var anchor by remember { mutableStateOf<IntOffset?>(null) }
    CompositionLocalProvider(LocalTextStyle provides androidx.compose.ui.text.TextStyle(fontFamily = MeloXDesktopTextFontFamily, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface)) {
        LazyColumn(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).desktopPromotedDragScroll(scroll).testTag(tag), state = scroll,
            contentPadding = PaddingValues(horizontal = 34.dp, vertical = 28.dp)) {
            item("title") {
                Row(Modifier.fillMaxWidth().padding(bottom = 22.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(desktopString(titleKey), Modifier.weight(1f), fontSize = 32.sp, fontWeight = FontWeight.Bold)
                    headerActions()
                }
            }
            preamble()
            when {
                loading && songs.isEmpty() -> item("loading") { Box(Modifier.fillMaxWidth().height(340.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) } }
                songs.isEmpty() -> item("empty") {
                    Column(Modifier.fillMaxWidth().heightIn(min = 340.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically)) {
                        if (emptyContent != null && onLogin == null && error == null) {
                            emptyContent()
                        } else {
                            Text(desktopString(if (onLogin == null) "ui.desktop.library.empty" else "ui.desktop.library.sign_in_title"), fontSize = 22.sp, fontWeight = FontWeight.Bold)
                            Text(error ?: desktopString(if (onLogin == null) "ui.desktop.library.empty.message" else "ui.desktop.library.sign_in_message"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (onLogin != null) DesktopDialogButton("ui.common.login", prominent = true, onClick = onLogin)
                            else if (error != null) DesktopDialogButton("ui.common.retry", onClick = onRetry)
                        }
                    }
                }
                else -> {
                    if (error != null) item("error") { Text(error, color = MaterialTheme.colorScheme.error); DesktopDialogButton("ui.common.retry", onClick = onRetry) }
                    itemsIndexed(songs, key = { index, song -> cloudEntryId?.invoke(index) ?: song.providerTrack?.id?.toString() ?: song.id.toString() }) { index, song ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) { DesktopCollectionTrackRow(index + 1, song, song.id == current, playback.isPlaying, false,
                                { PlaybackCommands.playQueue(songs, song.id) }, { anchor = it; selected = song }, showsArtwork = showsArtwork) }
                            rowActions?.invoke(song)
                            indexedRowActions?.invoke(index)
                        }
                        Spacer(Modifier.height(2.dp))
                    }
                }
            }
            footer()
            item("clearance") { Spacer(Modifier.height(70.dp)) }
        }
    }
    selected?.let { MeloXDesktopSongMenu(it, { selected = null }, anchor) }
}

@Composable
internal fun MeloXDesktopDownloads(providerOverride: MeloXProviderDownloadStore? = null) {
    val store = remember { MeloXDownloadStore.instance() }
    val collectionState = rememberDownloadedCollectionsState()
    var browsingCollections by remember { mutableStateOf(false) }
    var focusedTarget by remember { mutableStateOf<DownloadedCollectionTarget?>(null) }
    fun returnToCollection() {
        focusedTarget = null
        browsingCollections = true
    }
    if (browsingCollections) {
        DesktopDownloadedCollections(store, collectionState, onClose = { browsingCollections = false }, onReveal = { target ->
            if (resolveDownloadedCollectionTarget(store.localIndexState, store.downloads, target) == null) false
            else {
                focusedTarget = target
                browsingCollections = false
                true
            }
        })
        return
    }
    val localIndex = store.localIndexState
    val providers = providerOverride ?: remember { MeloXProviderDownloadStore.get() }
    val focus = focusedTarget
    val located = focus?.let { resolveDownloadedCollectionTarget(localIndex, store.downloads, it) }
    val songs = if (focus == null) store.downloadedSongs + providers.downloads.map { MeloXLegacyUiBridge.track(it.track) }
        else listOfNotNull(located?.song)
    melox.ui.navigation.MeloXBackHandler(enabled = focus != null, priority = 2, onBack = ::returnToCollection)
    var exportMessage by remember(focus) { mutableStateOf<String?>(null) }
    val exportSongs = melox.ui.screens.rememberDownloadExporter(providers) { exportMessage = it }
    var deleting by remember(focus) { mutableStateOf<SearchSong?>(null) }
    var unavailable by remember(focus) { mutableStateOf(false) }
    fun stillAvailable(song: SearchSong): Boolean {
        if (focus == null) return true
        val latest = resolveDownloadedCollectionTarget(store.localIndexState, store.downloads, focus)?.song
        val valid = latest === song
        if (!valid) unavailable = true
        return valid
    }
    CompositionLocalProvider(LocalLibraryRowArtwork provides (focus == null)) {
      key(focus) {
        DesktopLibrarySongs("ui.navigation.downloads", songs,
        tag = if (focus == null) "desktop-downloads" else "desktop-downloads-focused",
        headerActions = {
            if (focus == null) DesktopDialogButton("ui.common.play_all", songs.isNotEmpty(), "desktop-downloads-play") {
                songs.firstOrNull()?.let { PlaybackCommands.playQueue(songs, it.id) }
            }
        }, preamble = preamble@{
        if (focus != null) {
            item("downloaded-collection-located") {
                Column(Modifier.fillMaxWidth().padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    DesktopSettingsButton(downloadedCollectionsText("back_to_collection"),
                        Modifier.testTag("downloads-return-to-collection"), onClick = ::returnToCollection)
                    DesktopSettingsButton(downloadedCollectionsText("show_all_downloads"),
                        Modifier.testTag("downloads-show-all")) { focusedTarget = null }
                    if (located != null) Text(downloadedCollectionsText("located_record"),
                        Modifier.testTag("downloaded-collection-located"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            return@preamble
        }
        item("downloaded-collections-entry") {
            DesktopSettingsButton(downloadedCollectionsText("collections"),
                Modifier.testTag("desktop-downloaded-collections")) { browsingCollections = true }
        }
        if (!localIndex.complete) item("native-index-feedback") { melox.ui.screens.NativeDownloadIndexFeedback(store) }
        providers.manualFolderOutcome?.let { outcome -> item("provider-manual-folder-feedback") {
            melox.ui.screens.ProviderManualFolderFeedback(outcome)
        } }

        providers.activeTracks.forEach { active -> item("provider-download-active:${active.id}") {
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(active.title)
                    val pending = melox.ui.legal.pinnedString("desktop_compact_transfer_active")
                    Text(providers.progressFor(active.id)?.detail(pending) ?: pending,
                        modifier = Modifier.testTag("desktop-provider-download-progress:${active.id}"),
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                DesktopDialogButton("ui.common.cancel",tag="desktop-provider-download-cancel:${active.id}") { providers.remove(active.id) }
            }
        } }
        providers.downloadErrors.values.toList().forEach { failed -> item("provider-download-error:${failed.id}") {
            Row(Modifier.fillMaxWidth().padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(failed.title)
                    Text(desktopString("ui.storage.manualFolder.providerFailed"),fontSize=12.sp,
                        color=MaterialTheme.colorScheme.error)
                }
                DesktopDialogButton("ui.common.retry",tag="desktop-provider-download-retry:${failed.id}") { providers.retry(failed.id) }
                DesktopDialogButton("ui.downloads.delete",tag="desktop-provider-download-dismiss:${failed.id}") { providers.remove(failed.id) }
            }
        } }

        if (store.activeDownloads.isNotEmpty()) {
            item("active-title") { Text(desktopString("ui.common.download"), fontSize = 20.sp, fontWeight = FontWeight.Bold) }
            store.activeDownloads.values.toList().forEach { download -> item("active:${download.song.id}") {
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(download.song.name, Modifier.weight(1f))
                    download.fractionCompleted?.let { Text("${(it * 100).toInt()}%") }
                    DesktopSettingsButton(desktopPlatformString("download-pause"), Modifier.testTag("desktop-download-pause:${download.song.id}")) {
                        store.pause(download.song.id)
                    }
                    DesktopDialogButton("ui.common.cancel", tag = "desktop-download-cancel:${download.song.id}") { store.cancel(download.song.id) }
                }
            } }
        }
        store.pausedDownloads.values.toList().forEach { download -> item("paused:${download.song.id}") {
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(download.song.name)
                    Text(desktopPlatformString("download-paused-note"), fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = .6f))
                }
                DesktopSettingsButton(desktopPlatformString("download-resume"), Modifier.testTag("desktop-download-resume:${download.song.id}")) {
                    store.resume(download.song.id)
                }
                DesktopDialogButton("ui.common.cancel", tag = "desktop-download-cancel:${download.song.id}") { store.cancel(download.song.id) }
            }
        } }
        }, emptyContent = when {
            focus != null -> ({ Text(downloadedCollectionsText("record_unavailable"),
                Modifier.testTag("downloaded-collection-record-unavailable")) })
            !localIndex.complete -> ({})
            else -> null
        }, rowActions = { song ->
            DesktopSettingsButton(desktopString("ui.downloads.export.action"), Modifier.testTag("desktop-download-export:${song.id}")) {
                if (stillAvailable(song)) exportSongs(listOf(song))
            }
            DesktopSettingsButton(desktopString("ui.downloads.delete"), Modifier.testTag("desktop-download-remove:${song.id}"), destructive = true) {
                if (stillAvailable(song)) deleting = song
            }
        })
      }
    }
    if (unavailable) DesktopMessageDialog("ui.library.error.title", downloadedCollectionsText("record_unavailable"),
        { unavailable = false })
    exportMessage?.let { DesktopMessageDialog("ui.downloads.export.action", it, { exportMessage = null }) }
    deleting?.let { song -> DesktopMessageDialog("ui.downloads.delete", song.name, { deleting = null }, confirmKey = "ui.downloads.delete", onConfirm = {
        if (stillAvailable(song)) {
            if (focus != null) store.remove(song.id)
            else song.providerTrack?.let { providers.remove(it.id) } ?: store.remove(song.id)
        }
        deleting = null
    }) }
    store.errorMessage?.let { DesktopMessageDialog("ui.library.error.title", it, store::clearError) }
}

@Composable
internal fun MeloXDesktopCloud(onLogin: () -> Unit) {
    val revision by NeteaseSessionStore.revision.collectAsState()
    val cookie = remember(revision) { NeteaseSessionStore.readCookie() }
    key(revision, cookie) {
        val session = remember(cookie) { desktopCloudSession(cookie) }
        DesktopCloudContent(session, onLogin)
    }
}

@Composable
internal fun DesktopCloudContent(session: DesktopCloudSession, onLogin: () -> Unit) {
    val scope = rememberCoroutineScope()
    val library = session.library
    val state = library.current
    var query by remember { mutableStateOf("") }
    var uploading by remember { mutableStateOf(false) }
    var uploadJob by remember { mutableStateOf<Job?>(null) }
    var status by remember { mutableStateOf<MeloXCloudUploadProgress?>(null) }
    var actionError by remember { mutableStateOf<DesktopCloudActionError?>(null) }
    var deleting by remember { mutableStateOf<MeloXCloudSong?>(null) }
    LaunchedEffect(library) { if (session.signedIn) library.refresh() }
    val searching = query.isNotBlank()
    val displayed = state.matches(query)
    if (session.signedIn) SearchDesktopCloudPages(library, searching)
    val readError = if (state.initialFailed) pinnedString("desktop_cloud_load_failed") else null
    DesktopLibrarySongs("ui.navigation.cloud", displayed.map { it.song }, state.initial && session.signedIn,
        readError, { scope.launch { library.refresh() } }, if (session.signedIn) null else onLogin,
        headerActions = {
            DesktopDialogButton("ui.cloud.upload_music", session.signedIn && !uploading, "cloud-upload") {
                uploading = true; actionError = null; status = null
                uploadJob = scope.launch {
                    try {
                        val selected = session.chooseAudio() ?: return@launch
                        val owner = kotlinx.coroutines.currentCoroutineContext()[Job]
                        session.upload(selected) { progress -> scope.launch {
                            if (owner?.isActive == true && status?.isDesktopCloudComplete() != true) status = progress
                        } }
                        status = MeloXCloudUploadProgress("上传完成", selected.length(), selected.length())
                        library.refresh()
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (failure: Exception) { actionError = DesktopCloudActionError.Upload; status = null }
                    finally { uploading = false; if (status?.isDesktopCloudComplete() != true) status = null }
                }
            }
            DesktopSettingsButton(pinnedString("desktop_cloud_refresh"), Modifier.testTag("cloud-refresh"), enabled = session.signedIn && !state.initial && !uploading) {
                actionError = null
                scope.launch { library.refresh() }
            }
        }, preamble = {
            if (session.signedIn) item("cloud-search") {
                OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp).testTag("cloud-search"),
                    placeholder = { Text(pinnedString("desktop_cloud_search")) })
            }
            state.quota?.let { page -> item("cloud-quota") {
                Text(cloudQuotaLabel(page), Modifier.padding(bottom = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            } }
            actionError?.let { error -> item("cloud-action-error") { Text(pinnedString(error.labelKey), color = MaterialTheme.colorScheme.error) } }
            if (uploading || status?.isDesktopCloudComplete() == true) item("uploading") { Row(Modifier.fillMaxWidth().padding(bottom = 22.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (uploading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text(status?.desktopCloudProgressLabel() ?: pinnedString("desktop_cloud_action_choose"), Modifier.weight(1f))
                if (uploading) DesktopSettingsButton(pinnedString("desktop_cloud_action_cancel"), Modifier.testTag("cloud-upload-cancel")) { uploadJob?.cancel(); status = null }
            } }
        }, tag = "desktop-cloud",
        cloudEntryId = { index -> displayed[index].id },
        indexedRowActions = { index ->
            val item = displayed[index]
            DesktopSettingsButton(desktopString("ui.cloud.delete"), Modifier.testTag("desktop-cloud-remove:${item.song.id}"), destructive = true) {
                deleting = item
            }
        },
        emptyContent = {
            Text(desktopCloudEmptyLabel(state, searching), Modifier.testTag("cloud-empty"), fontSize = 22.sp, fontWeight = FontWeight.Bold)
            DesktopCloudPageFooter(library, searching) { scope.launch { library.append(retry = true) } }
        },
        footer = {
            if (displayed.isNotEmpty() && session.signedIn && !state.initialFailed) item("cloud-tail") {
                DesktopCloudPageFooter(library, searching) { scope.launch { library.append(retry = true) } }
            }
        })
    deleting?.let { item -> DesktopCloudDeleteDialog(item.song.name, { deleting = null }, confirm = {
        deleting = null
        scope.launch {
            try { session.delete(item.id); library.refresh() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { actionError = DesktopCloudActionError.Delete }
        }
    }) }
}
