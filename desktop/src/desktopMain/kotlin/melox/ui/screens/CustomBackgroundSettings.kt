package melox.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import melox.settings.*
import melox.ui.desktop.desktopString
import javax.swing.JFileChooser
import javax.swing.SwingUtilities
import javax.swing.filechooser.FileNameExtensionFilter
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@Composable
internal fun CustomBackgroundSettings() {
    val scope = rememberCoroutineScope()
    val store = remember { MeloXCustomBackgroundStore() }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    Text(desktopString("ui.player.customImage.description"), Modifier.padding(vertical = 8.dp))
    Text(if (MeloXSettingsRuntime.customBackgroundPath.isBlank()) desktopString("ui.player.customImage.empty") else desktopString("ui.player.customImage.saved"),
        Modifier.testTag("custom-background-status"))
    SettingsActionButton(if (busy) desktopString("ui.player.customImage.busy") else desktopString("ui.player.customImage.pick"), Modifier.testTag("custom-background-import"), enabled = !busy) {
        busy = true; message = null
        scope.launch {
            try {
                val selected = chooseBackgroundImage() ?: return@launch
                val imported = withContext(Dispatchers.IO) { store.importImage(selected) }
                try { ensureActive() } catch (cancelled: CancellationException) {
                    withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { store.discardOwned(imported.path) }
                    throw cancelled
                }
                val previous = MeloXSettingsRuntime.customBackgroundPath
                MeloXSettingsPreferences.setString("player_custom_background_path", imported.absolutePath)
                withContext(Dispatchers.IO) { store.discardOwned(previous) }
                message = desktopString("ui.player.customImage.updated")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { message = failure.message ?: desktopString("ui.player.customImage.error") }
            finally { busy = false }
        }
    }
    if (MeloXSettingsRuntime.customBackgroundPath.isNotBlank()) {
        SettingsActionButton(desktopString("ui.player.customImage.clear"), Modifier.testTag("custom-background-clear"), enabled = !busy) {
            val previous = MeloXSettingsRuntime.customBackgroundPath
            MeloXSettingsPreferences.setString("player_custom_background_path", "")
            MeloXSettingsPreferences.setString("player_background_mode", MeloXPlayerBackgroundMode.BlurredArtwork.name)
            scope.launch(Dispatchers.IO) { store.discardOwned(previous) }
        }
    }
    message?.let { Text(it, Modifier.testTag("custom-background-message")) }
}

private suspend fun chooseBackgroundImage(): java.io.File? = suspendCancellableCoroutine { continuation ->
    val chooser = java.util.concurrent.atomic.AtomicReference<JFileChooser?>()
    continuation.invokeOnCancellation { SwingUtilities.invokeLater { chooser.get()?.cancelSelection() } }
    SwingUtilities.invokeLater {
        if (!continuation.isActive) return@invokeLater
        try {
            val picker = JFileChooser().apply {
                dialogTitle = desktopString("ui.player.customImage.title")
                fileSelectionMode = JFileChooser.FILES_ONLY
                fileFilter = FileNameExtensionFilter(desktopString("ui.player.customImage.filter"), "png", "jpg", "jpeg", "bmp", "gif")
                isMultiSelectionEnabled = false
            }
            chooser.set(picker)
            if (!continuation.isActive) return@invokeLater
            val result = picker.showOpenDialog(null)
            if (continuation.isActive) continuation.resume(if (result == JFileChooser.APPROVE_OPTION) picker.selectedFile else null)
        } catch (failure: Exception) { if (continuation.isActive) continuation.resumeWithException(failure) }
    }
}
