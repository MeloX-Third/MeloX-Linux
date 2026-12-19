package melox.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import javax.swing.JFileChooser
import javax.swing.SwingUtilities
import javax.swing.filechooser.FileNameExtensionFilter
import melox.account.NeteaseSessionStore
import melox.network.MeloXCloudPage
import melox.network.MeloXCloudSong
import melox.network.MeloXCloudUploadProgress
import melox.ui.legal.pinnedString
import melox.network.NeteaseUniversalSearchClient
import melox.playback.PlaybackCommands
import melox.ui.foundation.MeloXGlassDialog
import melox.ui.foundation.MeloXIosTopBar
import melox.ui.glass.MeloXGlassButton
import melox.ui.glass.MeloXGlassButtonStyle
import melox.ui.glass.MeloXGlassTextField
import melox.ui.navigation.MeloXNavState
import melox.ui.theme.MeloXColors

@Composable
fun CloudScreen(
    navState: MeloXNavState,
    modifier: Modifier = Modifier,
    embedded: Boolean = false,
) {
    if (melox.settings.MeloXSettingsRuntime.desktopLayoutEnabled) {
        melox.ui.desktop.MeloXDesktopCloud { navState.navigateTo(melox.ui.navigation.Route.Login) }
        return
    }
    val revision by NeteaseSessionStore.revision.collectAsState()
    val cookie = remember(revision) { NeteaseSessionStore.readCookie() }
    key(revision, cookie) {
        val session = remember(cookie) { desktopCloudSession(cookie) }
        ClassicCloudContent(session, { navState.navigateTo(melox.ui.navigation.Route.Login) }, modifier, embedded)
    }
}

internal class DesktopCloudSession(
    val signedIn: Boolean,
    val library: DesktopCloudLibrary,
    val upload: suspend (java.io.File, (MeloXCloudUploadProgress) -> Unit) -> Unit,
    val delete: suspend (Long) -> Unit,
    val chooseAudio: suspend () -> java.io.File? = ::chooseCloudAudioFile,
)

internal fun desktopCloudSession(cookie: String): DesktopCloudSession {
    val client = NeteaseUniversalSearchClient(cookieProvider = { cookie })
    return DesktopCloudSession(NeteaseSessionStore.containsMusicU(cookie), DesktopCloudLibrary(read = client::cloudSongs),
        { file, report -> client.uploadCloudSong(file, report) }, { id -> client.deleteCloudSong(id) })
}

@Composable
internal fun ClassicCloudContent(
    session: DesktopCloudSession,
    onLogin: () -> Unit,
    modifier: Modifier = Modifier,
    embedded: Boolean = false,
) {
    val scope = rememberCoroutineScope()
    val library = session.library
    val state = library.current
    var query by remember { mutableStateOf("") }
    var actionError by remember { mutableStateOf<DesktopCloudActionError?>(null) }
    var pendingDelete by remember { mutableStateOf<MeloXCloudSong?>(null) }
    var uploading by remember { mutableStateOf(false) }
    var uploadProgress by remember { mutableStateOf<MeloXCloudUploadProgress?>(null) }
    var uploadJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    LaunchedEffect(library) { if (session.signedIn) library.refresh() }
    val searching = query.isNotBlank()
    val displayed = state.matches(query)
    if (session.signedIn) SearchDesktopCloudPages(library, searching)
    pendingDelete?.let { target ->
        MeloXGlassDialog(visible = true, onDismiss = { pendingDelete = null }, title = pinnedString("desktop_cloud_action_delete_title")) {
            Text(pinnedString("desktop_cloud_action_delete_prompt", target.song.name), color = MeloXColors.pageOnSurfaceVariant())
            Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MeloXGlassButton(onClick = { pendingDelete = null }, modifier = Modifier.weight(1f), style = MeloXGlassButtonStyle.Plain) { Text(pinnedString("desktop_cloud_action_cancel")) }
                MeloXGlassButton(
                    onClick = {
                        pendingDelete = null
                        scope.launch {
                            try {
                                session.delete(target.id)
                                library.refresh()
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (failure: Exception) { actionError = DesktopCloudActionError.Delete }
                        }
                    },
                    modifier = Modifier.weight(1f),
                    style = MeloXGlassButtonStyle.Destructive,
                ) { Text(pinnedString("desktop_cloud_action_delete")) }
            }
        }
    }

    val actions: @Composable () -> Unit = {
            Text(pinnedString(if (uploading) "desktop_cloud_action_uploading" else "desktop_cloud_action_upload"), color = MeloXColors.Primary,
                modifier = Modifier.testTag("cloud-upload").clickable(enabled = session.signedIn && !uploading) {
                    uploadJob = scope.launch {
                        uploading = true; actionError = null; uploadProgress = null
                        try {
                            val selected = session.chooseAudio() ?: return@launch
                            val owner = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
                            session.upload(selected) { stage -> scope.launch { if (owner?.isActive == true && uploadProgress?.isDesktopCloudComplete() != true) uploadProgress = stage } }
                            uploadProgress = melox.network.MeloXCloudUploadProgress("上传完成", selected.length(), selected.length())
                            library.refresh()
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (failure: Exception) { actionError = DesktopCloudActionError.Upload }
                        finally { uploading = false }
                    }
                }.padding(10.dp))
            Text(pinnedString("desktop_cloud_refresh"), color = MeloXColors.Primary, modifier = Modifier.testTag("cloud-refresh")
                .clickable(enabled = session.signedIn && !state.initial && !uploading) {
                    actionError = null
                    scope.launch { library.refresh() }
                }.padding(10.dp))
    }
    Column(modifier.fillMaxSize().background(MeloXColors.pageBackground()).padding(top = if (embedded) 0.dp else 18.dp)) {
        if (embedded) Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) { actions() }
        else MeloXIosTopBar(title = pinnedString("desktop_cloud_action_title"), actions = { actions() })
        if (!session.signedIn) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(pinnedString("desktop_cloud_sign_in"))
                    OutlinedButton(onClick = onLogin, modifier = Modifier.testTag("cloud-login")) {
                        Text(pinnedString("desktop_cloud_login"))
                    }
                }
            }
            return@Column
        }
        MeloXGlassTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text(pinnedString("desktop_cloud_search"), color = MeloXColors.pageOnSurfaceVariant()) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp).testTag("cloud-search"),
        )
        state.quota?.let { page ->
            Text(cloudQuotaLabel(page), Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                color = MeloXColors.pageOnSurfaceVariant(), fontSize = 13.sp)
        }
        if (uploading || uploadProgress?.isDesktopCloudComplete() == true) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp).testTag("cloud-upload-status"),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (uploading) CircularProgressIndicator(Modifier.size(18.dp), color = MeloXColors.Primary, strokeWidth = 2.dp)
                val stage = uploadProgress
                Text(stage?.desktopCloudProgressLabel() ?: pinnedString("desktop_cloud_action_choose"), modifier = Modifier.weight(1f),
                    color = MeloXColors.pageOnSurfaceVariant(), fontSize = 12.sp)
                if (uploading) Text(pinnedString("desktop_cloud_action_cancel"), color = MeloXColors.Primary, modifier = Modifier.testTag("cloud-upload-cancel")
                    .clickable { uploadJob?.cancel(); uploadProgress = null }.padding(10.dp))
            }
        }
        actionError?.let { Text(pinnedString(it.labelKey), color = MeloXColors.Error,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp).testTag("cloud-action-error")) }
        if (state.initialFailed) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(pinnedString("desktop_cloud_load_failed"),
                    Modifier.weight(1f).testTag("cloud-error"), color = MeloXColors.Error)
                OutlinedButton(onClick = { scope.launch { library.refresh() } }, modifier = Modifier.testTag("cloud-retry")) {
                    Text(pinnedString("desktop_cloud_retry"))
                }
            }
        }
        when {
            state.initial && state.songs.isEmpty() -> Box(Modifier.fillMaxSize().testTag("cloud-initial-loading"),
                contentAlignment = Alignment.Center) { CircularProgressIndicator(color = MeloXColors.Primary) }
            else -> LazyColumn(Modifier.testTag("cloud-classic-list"), contentPadding = PaddingValues(bottom = 140.dp)) {
                if (displayed.isEmpty() && !state.initialFailed) item("empty") {
                    Box(Modifier.fillMaxWidth().padding(22.dp), contentAlignment = Alignment.Center) {
                        Text(desktopCloudEmptyLabel(state, searching), Modifier.testTag("cloud-empty"))
                    }
                }
                items(displayed, key = { it.id }) { item ->
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            PlaybackCommands.playQueue(displayed.map { it.song }, item.song.id)
                        }.padding(horizontal = 20.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MeloXBrowseArtworkImage(item.song.artworkUrl, MeloXColors.SurfaceVariant, Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)))
                        Column(Modifier.padding(start = 12.dp).weight(1f)) {
                            Text(item.song.name, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MeloXColors.pageOnSurface(), fontWeight = FontWeight.Medium)
                            Text(item.song.artists, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MeloXColors.pageOnSurfaceVariant(), fontSize = 13.sp)
                        }
                        Text(pinnedString("desktop_cloud_action_delete"), color = MeloXColors.Error, modifier = Modifier.clickable { pendingDelete = item })
                    }
                }
                if (!state.initialFailed) item("cloud-tail") {
                    DesktopCloudPageFooter(library, searching) { scope.launch { library.append(retry = true) } }
                }
            }
        }
    }
}

@Composable
internal fun DesktopCloudDeleteDialog(track: String, dismiss: () -> Unit, confirm: () -> Unit) {
    androidx.compose.ui.window.Dialog(onDismissRequest = dismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        androidx.compose.material3.Surface(Modifier.fillMaxWidth(.88f).testTag("desktop-cloud-delete-dialog"),
            shape = RoundedCornerShape(10.dp)) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(pinnedString("desktop_cloud_action_delete_title"), fontWeight = FontWeight.Bold)
                Text(pinnedString("desktop_cloud_action_delete_prompt", track))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    androidx.compose.material3.TextButton(onClick = dismiss) { Text(pinnedString("desktop_cloud_action_cancel")) }
                    androidx.compose.material3.TextButton(onClick = confirm) { Text(pinnedString("desktop_cloud_action_delete"), color = MeloXColors.Error) }
                }
            }
        }
    }
}

internal enum class DesktopCloudActionError(val labelKey: String) {
    Upload("desktop_cloud_action_upload_failed"), Delete("desktop_cloud_action_delete_failed")
}

// Adapt old provider progress discriminators only; do not expose raw provider text or use it as UI copy.
internal fun MeloXCloudUploadProgress.isDesktopCloudComplete() = stage == "上传完成"

internal fun MeloXCloudUploadProgress.desktopCloudProgressLabel(): String {
    val key = when (stage) {
        "准备音频" -> "preparation"
        "检查云端文件" -> "checking"
        "上传音频" -> "transfer"
        "登记云盘歌曲" -> "registering"
        "上传完成" -> "complete"
        else -> "generic_progress"
    }
    val percent = if (key == "transfer" && totalBytes > 0) {
        (uploadedBytes.toDouble() / totalBytes.coerceAtLeast(1) * 100).toInt().coerceIn(0, 100)
    } else null
    return pinnedString("desktop_cloud_action_" + key) + if (percent != null) " · $percent%" else ""
}

/** Desktop file chooser on the EDT; disposing/cancelling the screen closes the dialog. */
internal suspend fun chooseCloudAudioFile(): java.io.File? = suspendCancellableCoroutine { continuation ->
    val chooser = java.util.concurrent.atomic.AtomicReference<JFileChooser?>()
    continuation.invokeOnCancellation { SwingUtilities.invokeLater { chooser.get()?.cancelSelection() } }
    SwingUtilities.invokeLater {
        if (!continuation.isActive) return@invokeLater
        try {
            val picker = JFileChooser().apply {
                dialogTitle = pinnedString("desktop_cloud_action_chooser")
                fileSelectionMode = JFileChooser.FILES_ONLY
                fileFilter = FileNameExtensionFilter(pinnedString("desktop_cloud_action_audio"), "mp3", "flac", "m4a", "aac", "wav", "ogg", "opus", "wma")
                isMultiSelectionEnabled = false
            }
            chooser.set(picker)
            if (!continuation.isActive) return@invokeLater
            val result = picker.showOpenDialog(null)
            if (continuation.isActive) continuation.resume(if (result == JFileChooser.APPROVE_OPTION) picker.selectedFile else null)
        } catch (failure: Exception) { if (continuation.isActive) continuation.resumeWithException(failure) }
    }
}

internal fun cloudQuotaLabel(page: MeloXCloudPage): String =
    if (page.maxBytes > 0L) pinnedString("desktop_cloud_quota", formatBytes(page.usedBytes), formatBytes(page.maxBytes), page.totalCount)
    else pinnedString("desktop_cloud_song_count", page.totalCount)

private fun formatBytes(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024) "%.1f GB".format(mb / 1024.0) else "%.0f MB".format(mb)
}
