package melox.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import melox.network.DesktopNetworkUsage
import melox.network.DesktopTrafficCategory
import melox.network.DesktopTrafficSnapshot
import melox.ui.glass.MeloXGlassDialog
import melox.ui.legal.pinnedString

/** Reachable in both desktop layouts through the real Storage settings page. */
@Composable
internal fun DesktopNetworkUsageSettings() {
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().testTag("storage-network-usage-section")) {
        SettingsActionButton(pinnedString(if (expanded) "desktop_traffic_hide" else "desktop_traffic_open"),
            Modifier.testTag("storage-network-usage-toggle")) { expanded = !expanded }
        if (expanded) DesktopNetworkUsagePanel()
    }
}

@Composable
private fun DesktopNetworkUsagePanel() {
    var stats by remember { mutableStateOf<DesktopTrafficSnapshot?>(null) }
    var busy by remember { mutableStateOf(true) }
    var confirm by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    val coroutine = rememberCoroutineScope()
    suspend fun refresh(clear: Boolean = false) {
        busy = true
        status = null
        try {
            stats = withContext(Dispatchers.IO) {
                if (clear) DesktopNetworkUsage.reset() else DesktopNetworkUsage.snapshot()
            }
            if (clear) status = "desktop_traffic_cleared"
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            status = if (clear) "desktop_traffic_clear_failed" else "desktop_traffic_read_failed"
        } finally { busy = false }
    }
    LaunchedEffect(Unit) { refresh() }
    Spacer(Modifier.height(8.dp))
    SettingsGlassGroup {
        Column(Modifier.fillMaxWidth().padding(16.dp).testTag("desktop-network-usage-panel")) {
            Text(pinnedString("desktop_traffic_open"), style = MaterialTheme.typography.titleMedium)
            Text(pinnedString("desktop_traffic_limits"), Modifier.padding(top = 4.dp, bottom = 12.dp)
                .testTag("desktop-network-usage-limit"), fontSize = 12.sp, lineHeight = 17.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            val snapshot = stats
            if (snapshot != null) {
                TrafficRow(pinnedString("desktop_traffic_total"), settingsFormatBytes(snapshot.todaySum),
                    settingsFormatBytes(snapshot.totalSum), "total", heading = true)
                DesktopTrafficCategory.entries.forEach { category ->
                    val unavailable = pinnedString("desktop_traffic_unavailable")
                    TrafficRow(
                        pinnedString("desktop_traffic_${category.key}"),
                        if (category.measured) settingsFormatBytes(snapshot.today[category] ?: 0L) else unavailable,
                        if (category.measured) settingsFormatBytes(snapshot.total[category] ?: 0L) else unavailable,
                        category.key,
                    )
                }
            } else if (busy) {
                Text(pinnedString("settings_storage_calculating"))
            }
            status?.let { Text(pinnedString(it), Modifier.padding(top = 8.dp).testTag("desktop-network-usage-status"),
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp) }
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 9.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsActionButton(pinnedString("desktop_traffic_refresh"), Modifier.weight(1f).testTag("desktop-network-usage-refresh"),
            enabled = !busy) { busy = true; coroutine.launch { refresh() } }
        SettingsActionButton(pinnedString("desktop_traffic_clear"), Modifier.weight(1f).testTag("desktop-network-usage-ask-clear"),
            enabled = !busy && stats != null) { confirm = true }
    }
    if (confirm) MeloXGlassDialog(true, onDismiss = { confirm = false },
        modifier = Modifier.testTag("desktop-network-usage-clear-dialog")) {
        Text(pinnedString("desktop_traffic_clear"), style = MaterialTheme.typography.titleMedium)
        Text(pinnedString("desktop_traffic_clear_explanation"), Modifier.padding(vertical = 8.dp),
            fontSize = 13.sp, lineHeight = 18.sp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsActionButton(pinnedString("action_cancel"), Modifier.weight(1f)) { confirm = false }
            SettingsActionButton(pinnedString("desktop_traffic_clear"), Modifier.weight(1f).testTag("desktop-network-usage-confirm-clear")) {
                confirm = false
                busy = true
                coroutine.launch { refresh(clear = true) }
            }
        }
    }
}

@Composable
private fun TrafficRow(title: String, today: String, total: String, tag: String, heading: Boolean = false) {
    if (heading) Row(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        Spacer(Modifier.weight(1f))
        Text(pinnedString("desktop_traffic_today"), Modifier.weight(1f), fontSize = 12.sp)
        Text(pinnedString("desktop_traffic_all_time"), Modifier.weight(1f), fontSize = 12.sp)
    }
    val weight = if (heading) FontWeight.SemiBold else FontWeight.Normal
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).testTag("desktop-network-usage-row:$tag"),
        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(title, Modifier.weight(1f), fontSize = 13.sp, fontWeight = weight)
        Text(today, Modifier.weight(1f).testTag("desktop-network-usage-today:$tag"), fontSize = 13.sp, fontWeight = weight)
        Text(total, Modifier.weight(1f).testTag("desktop-network-usage-total:$tag"), fontSize = 13.sp, fontWeight = weight)
    }
}
