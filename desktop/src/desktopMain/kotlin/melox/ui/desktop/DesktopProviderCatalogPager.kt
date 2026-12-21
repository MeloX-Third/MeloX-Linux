package melox.ui.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import melox.ui.legal.pinnedString

/** A direct source controls hasMore; never invent a total from the number of displayed rows. */
@Composable
internal fun DesktopProviderCatalogPager(page: Int, more: Boolean, busy: Boolean, retry: Boolean,
    onRetry: () -> Unit, onPage: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag("desktop-provider-page"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = { onPage(page - 1) }, enabled = !busy && page > 1,
            modifier = Modifier.testTag("desktop-provider-page-previous")) { Text(pinnedString("search_previous_page")) }
        Text(pinnedString("search_page_number", page))
        if (retry) TextButton(onClick = onRetry, enabled = !busy,
            modifier = Modifier.testTag("desktop-provider-page-retry")) { Text(pinnedString("account_retry")) }
        TextButton(onClick = { onPage(page + 1) }, enabled = !busy && more && !retry,
            modifier = Modifier.testTag("desktop-provider-page-next")) { Text(pinnedString("search_next_page")) }
    }
}
