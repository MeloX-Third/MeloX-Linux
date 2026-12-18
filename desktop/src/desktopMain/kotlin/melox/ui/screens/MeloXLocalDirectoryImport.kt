package melox.ui.screens

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import melox.provider.local.LocalMediaScanner

/** The ordinary local songs screen starts no directory import without picker approval. */
@Composable
internal fun MeloXLocalDirectoryImportAction(onComplete: () -> Unit) {
    val scope = rememberCoroutineScope()
    val complete by rememberUpdatedState(onComplete)
    var scanning by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    TextButton(
        onClick = {
            scanning = true
            failed = false
            scope.launch {
                try {
                    val folder = chooseExportFolder(null, "选择本地音乐文件夹") ?: return@launch
                    LocalMediaScanner().importSelectedDirectory(folder)
                    complete()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failed = true
                } finally {
                    scanning = false
                }
            }
        },
        modifier = Modifier.testTag("local-songs-import-directory"),
        enabled = !scanning,
    ) { Text(if (scanning) "正在读取…" else if (failed) "读取失败 · 重试" else "导入文件夹") }
}
