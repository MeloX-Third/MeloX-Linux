package melox.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import melox.autosync.LocalEnglishAutoSync
import melox.lyrics.LyricsDocument
import melox.music.model.MusicSource
import melox.music.model.MusicTrack
import melox.playback.PlaybackCommands
import melox.player.AudioPlayer
import melox.ui.desktop.desktopString

private const val textPrefix = "ui.local_autosync."

@Composable
internal fun DesktopLocalAutoSyncSettings() {
    val pack by LocalEnglishAutoSync.approvedPack.collectAsState()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp).testTag("settings-local-autosync")) {
        Text(desktopString(textPrefix + "title"), style = MaterialTheme.typography.titleMedium)
        Text(desktopString(textPrefix + "description"), style = MaterialTheme.typography.bodySmall)
        Text(desktopString(textPrefix + when { busy -> "validating"; failed -> "bad_pack"; pack != null -> "ready"; else -> "no_pack" }),
            Modifier.testTag("local-autosync-model-status"), style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton(enabled = !busy, modifier = Modifier.testTag("local-autosync-select-pack"), onClick = {
                if (!busy) {
                    busy = true
                    failed = false
                    scope.launch {
                        try {
                            // No download, no lookup, and no initial user folder probing by this feature.
                            val folder: File = chooseExportFolder(null, desktopString(textPrefix + "pick")) ?: return@launch
                            val checked = LocalEnglishAutoSync.verifySelectedFolder(folder.toPath())
                            ensureActive()
                            if (checked == null) failed = true else LocalEnglishAutoSync.approve(checked)
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { failed = true }
                        finally { busy = false }
                    }
                }
            }) { Text(desktopString(textPrefix + "pick")) }
            if (pack != null) {
                TextButton(enabled = !busy, modifier = Modifier.testTag("local-autosync-clear-pack"), onClick = {
                    failed = false
                    LocalEnglishAutoSync.approve(null)
                }) { Text(desktopString(textPrefix + "clear")) }
            }
        }
    }
}

private class LocalAutoSyncPane {
    var job: Job? = null
    var running by mutableStateOf(false)
    var result by mutableStateOf<LocalEnglishAutoSync.Result?>(null)
}

@Composable
internal fun DesktopLocalAutoSyncLyrics(
    track: MusicTrack, original: LyricsDocument?, interactive: Boolean, modifier: Modifier,
    content: @Composable (Modifier) -> Unit,
) {
    val pack by LocalEnglishAutoSync.approvedPack.collectAsState()
    val chosenPack = pack
    // Never display controls for a remote/unknown item or merely opening settings without a verified model.
    if (!interactive || chosenPack == null || track.id.source != MusicSource.Local ||
        original == null || !LocalEnglishAutoSync.eligible(track, original)
    ) { content(modifier); return }
    val audioTrack by AudioPlayer.currentTrack.collectAsState()
    val snapshot by PlaybackCommands.queue.collectAsState()
    val occurrence = snapshot.entryIds.getOrNull(snapshot.index)
    if (audioTrack?.id != track.id || occurrence == null) { content(modifier); return }

    val holder = remember(track, original, chosenPack, occurrence) { LocalAutoSyncPane() }
    val request = androidx.compose.runtime.key(holder) { rememberCoroutineScope() }
    val result = holder.result
    Column(modifier.fillMaxSize()) {
        Surface(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 2.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                val status = when {
                    holder.running -> "running"
                    result?.document != null -> "estimated"
                    result?.failure == LocalEnglishAutoSync.Failure.ModelUnavailable -> "bad_pack"
                    result?.failure == LocalEnglishAutoSync.Failure.Unsupported -> "unsupported"
                    result != null -> "no_result"
                    else -> "local_only"
                }
                Text(desktopString(textPrefix + status), Modifier.weight(1f).testTag("local-autosync-status"),
                    style = MaterialTheme.typography.bodySmall)
                TextButton(modifier = Modifier.testTag("local-autosync-align"), onClick = {
                    if (holder.running) {
                        holder.job?.cancel()
                    } else if (result?.document != null) {
                        holder.result = null
                    } else {
                        holder.running = true
                        holder.result = null
                        holder.job = request.launch {
                            try {
                                val aligned = LocalEnglishAutoSync.align(track, original, chosenPack)
                                ensureActive()
                                val latest = PlaybackCommands.queue.value
                                if (AudioPlayer.currentTrack.value?.id == track.id &&
                                    latest.entryIds.getOrNull(latest.index) == occurrence &&
                                    LocalEnglishAutoSync.approvedPack.value === chosenPack
                                ) holder.result = aligned
                            } finally { holder.running = false }
                        }
                    }
                }) { Text(desktopString(textPrefix + if (holder.running) "cancel" else if (result?.document != null) "original" else "start")) }
            }
        }
        CompositionLocalProvider(LocalSharedLyricDocument provides (result?.document ?: LocalSharedLyricDocument.current)) {
            content(Modifier.weight(1f).fillMaxWidth())
        }
    }
}
