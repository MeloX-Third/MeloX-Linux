package melox.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import melox.download.MeloXDownloadStore
import melox.download.MeloXLocalDownloadIndexIssue
import melox.ui.legal.pinnedString

@Composable
internal fun NativeDownloadIndexFeedback(store: MeloXDownloadStore) {
    val status = store.localIndexState
    if (status.complete) return
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("native-download-index-feedback"),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (status.loading) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text(pinnedString("desktop_native_index_loading"))
            }
        } else {
            when (status.issue) {
                MeloXLocalDownloadIndexIssue.MissingIndex -> Text(pinnedString("desktop_native_index_missing"),
                    Modifier.testTag("native-download-index-missing"), color = MaterialTheme.colorScheme.error)
                MeloXLocalDownloadIndexIssue.UnreadableIndex -> Text(pinnedString("desktop_native_index_unreadable"),
                    Modifier.testTag("native-download-index-unreadable"), color = MaterialTheme.colorScheme.error)
                null -> Unit
            }
            if (status.unavailableFiles > 0) Text(pinnedString("desktop_native_index_unavailable", status.unavailableFiles),
                Modifier.testTag("native-download-index-unavailable"), color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (status.skippedRecords > 0) Text(pinnedString("desktop_native_index_invalid_rows", status.skippedRecords),
                Modifier.testTag("native-download-index-invalid-rows"), color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = store::reloadLocalIndex, modifier = Modifier.testTag("native-download-index-retry")) {
                Text(pinnedString("desktop_native_index_retry"))
            }
        }
    }
}
