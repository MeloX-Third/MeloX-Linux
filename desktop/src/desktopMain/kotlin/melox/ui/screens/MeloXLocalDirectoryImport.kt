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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import melox.provider.local.LocalDirectoryScanIncomplete
import melox.provider.local.LocalMediaScanner

private enum class DirectoryImportStatus { Idle, Reading, Incomplete, Failed }

/** The ordinary local songs screen starts no directory import without picker approval. */
@Composable
internal fun MeloXLocalDirectoryImportAction(onComplete: () -> Unit) {
    val scope = rememberCoroutineScope()
    val complete by rememberUpdatedState(onComplete)
    var status by remember { mutableStateOf(DirectoryImportStatus.Idle) }
    TextButton(
        onClick = {
            status = DirectoryImportStatus.Reading
            scope.launch {
                try {
                    val folder = chooseExportFolder(null, "选择本地音乐文件夹") ?: return@launch
                    LocalMediaScanner().importSelectedDirectory(folder)
                    complete()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: LocalDirectoryScanIncomplete) {
                    status = DirectoryImportStatus.Incomplete
                } catch (_: Exception) {
                    status = DirectoryImportStatus.Failed
                } finally {
                    if (status == DirectoryImportStatus.Reading) status = DirectoryImportStatus.Idle
                }
            }
        },
        modifier = Modifier.testTag("local-songs-import-directory").semantics { liveRegion = LiveRegionMode.Polite },
        enabled = status != DirectoryImportStatus.Reading,
    ) {
        Text(when (status) {
            DirectoryImportStatus.Idle -> "导入文件夹"
            DirectoryImportStatus.Reading -> "正在读取…"
            DirectoryImportStatus.Incomplete -> "读取不完整，曲库未更新 · 重试"
            DirectoryImportStatus.Failed -> "读取失败 · 重试"
        })
    }
}
