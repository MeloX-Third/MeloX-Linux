package melox.ui.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

@Composable
internal fun DesktopLocalCatalogPager(visible:Int,total:Int,onMore:()->Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal=34.dp).testTag("desktop-local-catalog-pager"),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        Text(desktopFormat("ui.desktop.search.local.loaded",visible,total))
        if(visible<total) TextButton(onClick=onMore,modifier=Modifier.testTag("desktop-local-catalog-more")) {
            Text(desktopString("ui.desktop.search.local.more"))
        }
    }
}
