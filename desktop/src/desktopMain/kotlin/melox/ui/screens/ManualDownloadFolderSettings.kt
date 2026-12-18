package melox.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import melox.download.DesktopManualDownloadFolder
import melox.download.ProviderManualFolderOutcome
import melox.ui.desktop.desktopFormat
import melox.ui.desktop.desktopString
import java.io.File

@Composable
internal fun ManualDownloadFolderSettings() {
    val folders=remember { DesktopManualDownloadFolder() }
    val scope=rememberCoroutineScope()
    var path by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try { path=withContext(Dispatchers.IO) { folders.selected()?.path } }
        catch(e:CancellationException) { throw e }
        catch(_:Exception) { error=true }
    }
    SettingsGlassGroup {
        Column(Modifier.fillMaxWidth().padding(16.dp).testTag("storage-manual-download-folder"),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text(desktopString("ui.storage.manualFolder.title"), style=MaterialTheme.typography.titleSmall)
            Text(path ?: desktopString("ui.storage.manualFolder.default"),Modifier.testTag("storage-manual-download-folder-path"))
            Text(desktopString("ui.storage.manualFolder.description"), style=MaterialTheme.typography.bodySmall)
            if(error) Text(desktopString("ui.storage.manualFolder.error"),color=MaterialTheme.colorScheme.error)
            if(!busy) {
                SettingsActionButton(desktopString("ui.storage.manualFolder.choose"),Modifier.testTag("storage-manual-download-folder-choose")) {
                    busy=true
                    scope.launch {
                        try {
                            val previous=path?.let(::File)?.takeIf(File::isDirectory)
                            val pick=chooseExportFolder(previous,desktopString("ui.storage.manualFolder.choose")) ?: return@launch
                            path=withContext(Dispatchers.IO) { folders.set(pick); folders.selected()?.path }
                            error=false
                        } catch(e:CancellationException) { throw e }
                        catch(_:Exception) { error=true }
                        finally { busy=false }
                    }
                }
                if(path!=null || error) SettingsActionButton(desktopString("ui.storage.manualFolder.clear"),Modifier.testTag("storage-manual-download-folder-clear")) {
                    busy=true
                    scope.launch {
                        try { withContext(Dispatchers.IO) { folders.clear() }; path=null; error=false }
                        catch(e:CancellationException) { throw e }
                        catch(_:Exception) { error=true }
                        finally { busy=false }
                    }
                }
            }
        }
    }
}


@Composable
internal fun ProviderManualFolderFeedback(outcome:ProviderManualFolderOutcome) {
    val message=when(outcome.status) {
        ProviderManualFolderOutcome.Status.Saved -> desktopFormat("ui.storage.manualFolder.saved",outcome.title,outcome.fileName.orEmpty())
        ProviderManualFolderOutcome.Status.Unavailable -> desktopFormat("ui.storage.manualFolder.fallback",outcome.title)
        ProviderManualFolderOutcome.Status.PrivateOnly -> desktopFormat("ui.storage.manualFolder.privateOnly",outcome.title)
    }
    Text(message,Modifier.testTag("provider-manual-folder-feedback"),style=MaterialTheme.typography.bodySmall)
}
