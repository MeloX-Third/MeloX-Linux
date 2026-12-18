package melox.ui.screens

import androidx.compose.runtime.*
import kotlinx.coroutines.*
import java.io.File
import java.net.URI
import java.util.concurrent.atomic.AtomicReference
import javax.swing.JFileChooser
import javax.swing.SwingUtilities
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import melox.download.*
import melox.model.SearchSong
import melox.platform.meloXDataDir
import melox.settings.MeloXSettingsPreferences
import melox.ui.desktop.desktopString

/** Every batch requires an explicit folder choice. The last good folder is a picker hint only. */
@Composable
internal fun rememberDownloadExporter(
    providerStore: MeloXProviderDownloadStore = MeloXProviderDownloadStore.get(),
    onMessage: (String) -> Unit,
): (List<SearchSong>) -> Unit {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    val latestMessage by rememberUpdatedState(onMessage)
    return export@{ songs ->
        if (busy || songs.isEmpty()) return@export
        val selection = songs.toList()
        busy = true
        scope.launch {
            try {
                val previous = MeloXSettingsPreferences.string("desktop_last_export_folder").takeIf(String::isNotBlank)?.let(::File)
                val folder = chooseExportFolder(previous?.takeIf(File::isDirectory),desktopString("ui.downloads.export.choose")) ?: return@launch
                val files = selection.map { song ->
                    val provider = song.providerTrack?.let { providerStore.localPlaybackUri(it.id) }
                    val file = provider?.let { runCatching { File(URI(it)) }.getOrNull() }
                        ?: song.neteaseSongId?.let { MeloXDownloadStore.instance().localPlaybackString(it) }?.let(::File)
                    DesktopExportItem(song.name, file)
                }
                val result = withContext(Dispatchers.IO) {
                    val context = coroutineContext
                    DesktopDownloadExport.copy(files, folder, File(meloXDataDir())) { context.ensureActive() }
                }
                if (result.copied > 0) MeloXSettingsPreferences.setString("desktop_last_export_folder", result.folder.path)
                latestMessage(melox.ui.desktop.desktopFormat("ui.downloads.export.result", result.copied, result.requested, result.folder.path))
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: Exception) { latestMessage(desktopString("ui.downloads.export.failed")) }
              finally { busy = false }
        }
    }
}

internal suspend fun chooseExportFolder(initial: File?, title: String): File? = suspendCancellableCoroutine { continuation ->
    val picker = AtomicReference<JFileChooser?>()
    continuation.invokeOnCancellation { SwingUtilities.invokeLater { picker.get()?.cancelSelection() } }
    SwingUtilities.invokeLater {
        if (!continuation.isActive) return@invokeLater
        try {
            val dialog = JFileChooser(initial).apply {
                dialogTitle = title
                fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
                isMultiSelectionEnabled = false
                isAcceptAllFileFilterUsed = false
            }
            picker.set(dialog)
            if (!continuation.isActive) return@invokeLater
            val result = dialog.showOpenDialog(java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow)
            if (continuation.isActive) continuation.resume(dialog.selectedFile.takeIf { result == JFileChooser.APPROVE_OPTION })
        } catch (e: Exception) { if (continuation.isActive) continuation.resumeWithException(e) }
    }
}
