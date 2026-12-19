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
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import melox.settings.*
import melox.ui.desktop.desktopString
import melox.ui.legal.pinnedString
import javax.swing.JFileChooser
import javax.swing.SwingUtilities
import javax.swing.filechooser.FileNameExtensionFilter
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Optional isolated fixture inputs; the production picker and bounded owned store remain the defaults. */
internal val LocalPlayerBackgroundPicker = staticCompositionLocalOf<(suspend () -> java.io.File?)?> { null }

@Composable
internal fun PlayerBackgroundChoice() {
    val scope = rememberCoroutineScope()
    val store = remember { MeloXCustomBackgroundStore() }
    val picker = LocalPlayerBackgroundPicker.current
    val r = MeloXSettingsRuntime
    var job by remember { mutableStateOf<Job?>(null) }
    var busy by remember { mutableStateOf(false) }
    // Store keys, not already localized text or a provider/decoder exception.
    var messageKey by remember { mutableStateOf<String?>(null) }

    fun beginImport() {
        if (busy) return
        busy = true
        messageKey = null
        job = scope.launch {
            val pendingOwned = java.util.concurrent.atomic.AtomicReference<java.io.File?>()
            try {
                val selected = (picker ?: ::chooseBackgroundImage).invoke() ?: return@launch
                val imported = withContext(Dispatchers.IO) {
                    store.importImage(selected).also(pendingOwned::set)
                }
                ensureActive()
                val previous = r.customBackgroundPath
                MeloXSettingsPreferences.setString("player_custom_background_path", imported.absolutePath)
                MeloXSettingsPreferences.setString("player_background_mode", MeloXPlayerBackgroundMode.CustomImage.name)
                pendingOwned.set(null)
                withContext(NonCancellable + Dispatchers.IO) { store.discardOwned(previous) }
                messageKey = "ui.player.customImage.updated"
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { messageKey = "ui.player.customImage.error" }
            finally {
                // Prompt cancellation while returning from the I/O dispatcher must not orphan an imported copy.
                pendingOwned.getAndSet(null)?.let { orphan ->
                    withContext(NonCancellable + Dispatchers.IO) { store.discardOwned(orphan.path) }
                }
                busy = false
            }
        }
    }

    SettingsChoice("settings_player_background", "player_background_mode", r.playerBackgroundMode,
        listOf(MeloXPlayerBackgroundMode.FlowingLight to pinnedString("settings_bg_flowing_light"),
            MeloXPlayerBackgroundMode.AppleLyrics to pinnedString("settings_bg_apple_lyrics"),
            MeloXPlayerBackgroundMode.BlurredArtwork to pinnedString("settings_bg_blurred_artwork"),
            MeloXPlayerBackgroundMode.CustomImage to desktopString("ui.player.customImage.option"))) { mode ->
        if (mode == MeloXPlayerBackgroundMode.CustomImage && store.ownedImage(r.customBackgroundPath) == null) {
            // Match the Android route: selecting custom opens the picker, and only a successful import changes the mode.
            beginImport()
        } else {
            if (busy) job?.cancel()
            MeloXSettingsPreferences.setString("player_background_mode", mode.name)
        }
    }

    if (r.playerBackgroundMode == MeloXPlayerBackgroundMode.CustomImage || busy) {
        Text(desktopString("ui.player.customImage.description"), Modifier.padding(vertical = 8.dp))
        Text(if (r.customBackgroundPath.isBlank()) desktopString("ui.player.customImage.empty") else desktopString("ui.player.customImage.saved"),
            Modifier.testTag("custom-background-status"))
        SettingsActionButton(desktopString(if (busy) "ui.player.customImage.busy" else "ui.player.customImage.pick"),
            Modifier.testTag("custom-background-import"), enabled = !busy) { beginImport() }
    }
    if (r.playerBackgroundMode == MeloXPlayerBackgroundMode.CustomImage && r.customBackgroundPath.isNotBlank()) {
        SettingsActionButton(desktopString("ui.player.customImage.clear"), Modifier.testTag("custom-background-clear"), enabled = !busy) {
            val previous = r.customBackgroundPath
            MeloXSettingsPreferences.setString("player_background_mode", MeloXPlayerBackgroundMode.BlurredArtwork.name)
            MeloXSettingsPreferences.setString("player_custom_background_path", "")
            scope.launch(Dispatchers.IO) { store.discardOwned(previous) }
        }
    }
    messageKey?.let { Text(desktopString(it), Modifier.testTag("custom-background-message")) }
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
