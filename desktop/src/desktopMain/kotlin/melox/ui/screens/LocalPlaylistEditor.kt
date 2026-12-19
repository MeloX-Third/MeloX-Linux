package melox.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import melox.music.model.MusicPlaylistSummary
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import melox.provider.local.LocalProvider
import melox.ui.desktop.desktopString
import melox.ui.glass.MeloXGlassDialog

/** Provider-id equality does not coerce a plugin/built-in ID into a local playlist. */
internal fun localPlaylistEditTarget(opened: MusicPlaylistSummary?, loaded: MusicPlaylistSummary?): MusicPlaylistSummary? {
    val id = opened?.id ?: return null
    return loaded?.takeIf { it.id == id && id == MusicResourceId(MusicSource.Local, id.value) }
}

internal enum class LocalPlaylistEditAction(val label: String, val tag: String) {
    Rename("ui.local_playlists.rename", "local-playlist-rename"),
    Delete("ui.playlists.delete.action", "local-playlist-delete"),
}

internal class LocalPlaylistEditorState {
    var editing by mutableStateOf<LocalPlaylistEditAction?>(null)
        private set
    var draft by mutableStateOf("")
    var busy by mutableStateOf(false)
    var failure by mutableStateOf(false)

    fun open(action: LocalPlaylistEditAction, playlist: MusicPlaylistSummary) {
        if (busy) return
        draft = playlist.title
        failure = false
        editing = action
    }

    fun close() {
        editing = null
        draft = ""
        failure = false
    }
}

@Composable
internal fun rememberLocalPlaylistEditor(playlist: MusicPlaylistSummary?) =
    remember(playlist?.id) { LocalPlaylistEditorState() }

@Composable
internal fun LocalPlaylistEditMenu(
    state: LocalPlaylistEditorState,
    playlist: MusicPlaylistSummary,
    inDropdown: Boolean,
    closeMenu: () -> Unit,
) {
    LocalPlaylistEditAction.entries.forEach { action ->
        val startEdit = { closeMenu(); state.open(action, playlist) }
        if (inDropdown) DropdownMenuItem({ Text(desktopString(action.label)) }, startEdit,
            enabled = !state.busy, modifier = Modifier.testTag(action.tag))
        else TextButton(startEdit, enabled = !state.busy, modifier = Modifier.testTag(action.tag)) {
            Text(desktopString(action.label))
        }
    }
}

@Composable
internal fun LocalPlaylistEditDialog(
    state: LocalPlaylistEditorState,
    playlist: MusicPlaylistSummary?,
    onRenamed: () -> Unit,
    onDeleted: () -> Unit,
) {
    // Keep the Dialog composition intact on dismiss for its ordinary exit transition.
    val action = state.editing
    val rename = action == LocalPlaylistEditAction.Rename
    val scope = rememberCoroutineScope()
    MeloXGlassDialog(action != null && playlist != null, onDismiss = { if (!state.busy) state.close() },
        modifier = Modifier.testTag("local-playlist-editor")) {
        if (playlist == null || action == null) return@MeloXGlassDialog
        Text(desktopString(if (rename) "ui.local_playlists.rename" else "ui.playlists.delete.title"),
            fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
        if (rename) {
            OutlinedTextField(state.draft, { state.draft = it.take(512); state.failure = false },
                Modifier.fillMaxWidth().testTag("local-playlist-name"), singleLine = true, enabled = !state.busy,
                label = { Text(desktopString("ui.playlists.create.name")) })
        } else {
            Text(playlist.title, fontWeight = FontWeight.SemiBold)
            Text(desktopString("ui.local_playlists.delete_message"))
        }
        if (state.failure) Text(desktopString("ui.local_playlists.update_failed"),
            color = MaterialTheme.colorScheme.error)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton({ state.close() }, enabled = !state.busy, modifier = Modifier.testTag("local-playlist-edit-cancel")) {
                Text(desktopString("ui.common.cancel"))
            }
            TextButton({
                val name = state.draft.trim()
                if (state.busy || (rename && (name.isBlank() || name == playlist.title))) return@TextButton
                state.busy = true
                state.failure = false
                scope.launch {
                    try {
                        val local = LocalProvider()
                        if (rename) local.renamePlaylist(playlist, name) else local.deletePlaylist(playlist)
                        state.close()
                        if (rename) onRenamed() else onDeleted()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        state.failure = true
                    } finally {
                        state.busy = false
                    }
                }
            }, enabled = !state.busy && (!rename || (state.draft.isNotBlank() && state.draft.trim() != playlist.title)),
                modifier = Modifier.testTag("local-playlist-edit-confirm")) {
                Text(desktopString(if (rename) "ui.common.ok" else "ui.playlists.delete.action"),
                    color = if (rename || state.busy) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
            }
        }
    }
}
