package melox.ui.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import melox.account.NeteaseSessionStore
import melox.network.MeloXWikiSection
import melox.network.NeteaseMusicOperationsClient
import melox.ui.legal.pinnedString

/** Use Linux's existing read-only operation and its normal account/access boundary. */
internal suspend fun loadDesktopSongWiki(id: Long): List<MeloXWikiSection> {
    require(id > 0L)
    return NeteaseMusicOperationsClient({ NeteaseSessionStore.readCookie() }).songWiki(id)
}

/** Application-layer seam for local UI fixtures; no new transport or credentials. */
internal val LocalDesktopSongWikiLoader = staticCompositionLocalOf<suspend (Long) -> List<MeloXWikiSection>> {
    ::loadDesktopSongWiki
}

private sealed interface DesktopSongWikiState {
    data object Loading : DesktopSongWikiState
    data object Error : DesktopSongWikiState
    data object Empty : DesktopSongWikiState
    data class Content(val sections: List<MeloXWikiSection>) : DesktopSongWikiState
}

@Composable
internal fun DesktopSongWikiDialog(songId: Long, songName: String, onDismiss: () -> Unit) {
    if (songId <= 0L) return
    val loader = LocalDesktopSongWikiLoader.current
    val accountRevision by NeteaseSessionStore.revision.collectAsState()
    var retry by remember(songId, accountRevision) { mutableIntStateOf(0) }
    var page by remember(songId, accountRevision, retry, loader) { mutableStateOf<DesktopSongWikiState>(DesktopSongWikiState.Loading) }
    LaunchedEffect(songId, accountRevision, retry, loader) {
        try {
            val sections = loader(songId)
            currentCoroutineContext().ensureActive()
            page = if (sections.isEmpty()) DesktopSongWikiState.Empty else DesktopSongWikiState.Content(sections)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            page = DesktopSongWikiState.Error
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 560.dp).fillMaxWidth(.9f).testTag("desktop-song-wiki"),
            shape = RoundedCornerShape(10.dp)) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(pinnedString("desktop_song_wiki_title"), fontSize = 17.sp, fontWeight = FontWeight.Bold)
                if (songName.isNotBlank()) Text(songName, color = MaterialTheme.colorScheme.onSurfaceVariant)
                when (val current = page) {
                    DesktopSongWikiState.Loading -> Box(
                        Modifier.fillMaxWidth().height(134.dp).testTag("desktop-song-wiki-loading"),
                        contentAlignment = Alignment.Center,
                    ) { CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp) }
                    DesktopSongWikiState.Error -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(pinnedString("desktop_song_wiki_failed"), Modifier.testTag("desktop-song-wiki-error"),
                            color = MaterialTheme.colorScheme.error)
                        TextButton({ retry++ }, Modifier.testTag("desktop-song-wiki-retry")) {
                            Text(pinnedString("desktop_song_wiki_retry"))
                        }
                    }
                    DesktopSongWikiState.Empty -> Text(pinnedString("desktop_song_wiki_empty"), Modifier.testTag("desktop-song-wiki-empty"))
                    is DesktopSongWikiState.Content -> LazyColumn(
                        Modifier.fillMaxWidth().heightIn(max = 420.dp).testTag("desktop-song-wiki-content"),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        items(current.sections) { section ->
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(section.title, fontWeight = FontWeight.Bold)
                                SelectionContainer { Text(section.lines.joinToString("\n"), fontSize = 13.sp) }
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onDismiss, Modifier.testTag("desktop-song-wiki-close")) {
                        Text(pinnedString("desktop_song_wiki_close"))
                    }
                }
            }
        }
    }
}
