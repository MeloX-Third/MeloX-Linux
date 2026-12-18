package melox.ui.desktop

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay
import melox.playback.MeloXSleepTimer

/** Shared timer UI: reopening any row menu reads the process timer, not this song's lifetime. */
@Composable
internal fun MeloXSleepTimerRows(
    onDismiss: () -> Unit,
    actionRow: @Composable (String, String, () -> Unit) -> Unit,
) {
    val end by MeloXSleepTimer.endEpochMs.collectAsState()
    val observed by produceState(System.currentTimeMillis(), end) {
        if (end > 0L) while (true) {
            val current = System.currentTimeMillis()
            value = current
            if (current >= end) break
            // Refresh at the next displayed-minute boundary; also recover after clock adjustments.
            delay(((end - current - 1L) % 60_000L + 1L).coerceIn(1L, 15_000L))
        }
    }
    if (end > observed) {
        val minutes = (end - observed - 1L) / 60_000L + 1L
        val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(end))
        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            Text(desktopFormat("ui.sleep.remaining", minutes), Modifier.testTag("sleep-remaining"), color = MaterialTheme.colorScheme.onSurface)
            Text(desktopFormat("ui.sleep.end", time), Modifier.testTag("sleep-deadline"), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    for (minutes in listOf(15, 30, 45, 60, 90)) {
        actionRow(desktopFormat("ui.sleep.minutes", minutes), minutes.toString()) { MeloXSleepTimer.set(minutes); onDismiss() }
    }
    if (end > observed) actionRow(desktopString("ui.sleep.cancel"), "cancel") { MeloXSleepTimer.cancel(); onDismiss() }
}
