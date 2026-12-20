package melox.ui.desktop

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import java.util.Locale
import melox.playback.PlaybackCommands
import melox.playback.PlaybackQueueSnapshot
import melox.settings.MeloXAppLanguage
import melox.ui.foundation.MeloXSymbol
import melox.ui.foundation.MeloXSymbolIcon

internal enum class UpcomingQueueMoveDirection(val step: Int) { Earlier(-1), Later(1) }
internal data class UpcomingQueueMove(val from: Int, val to: Int)

/** Read fresh occurrence IDs, never titles, provider IDs, or a captured visual row index. */
internal fun upcomingQueueMove(
    queue: PlaybackQueueSnapshot,
    entryId: String?,
    direction: UpcomingQueueMoveDirection,
): UpcomingQueueMove? {
    if (entryId.isNullOrBlank() || queue.entryIds.size != queue.songs.size || queue.index !in queue.songs.indices) return null
    val current = queue.entryIds[queue.index]
    if (current.isBlank() || queue.entryIds.indexOf(current) != queue.index || queue.entryIds.lastIndexOf(current) != queue.index) return null
    val from = queue.entryIds.indexOf(entryId)
    val to = from + direction.step
    if (from <= queue.index || queue.entryIds.lastIndexOf(entryId) != from ||
        to <= queue.index || to !in queue.songs.indices
    ) return null
    val destination = queue.entryIds[to]
    if (destination.isBlank() || queue.entryIds.indexOf(destination) != to || queue.entryIds.lastIndexOf(destination) != to) return null
    return UpcomingQueueMove(from, to)
}

private fun queueReorderText(direction: UpcomingQueueMoveDirection?, locale: Locale): String {
    val earlier = direction == UpcomingQueueMoveDirection.Earlier
    return when (locale.language) {
        "zh" -> if (direction == null) if (locale.country in setOf("TW", "HK", "MO") || locale.script == "Hant") "調整播放順序" else "调整播放顺序" else if (earlier) "上移" else "下移"
        "ja" -> if (direction == null) "再生順序を変更" else if (earlier) "前へ移動" else "後ろへ移動"
        "tr" -> if (direction == null) "Çalma sırasını değiştir" else if (earlier) "Yukarı taşı" else "Aşağı taşı"
        else -> if (direction == null) "Reorder upcoming track" else if (earlier) "Move Earlier" else "Move Later"
    }
}

private fun performUpcomingQueueMove(entryId: String?, direction: UpcomingQueueMoveDirection) {
    val fresh = PlaybackCommands.queue.value
    val next = upcomingQueueMove(fresh, entryId, direction)
    val player = PlaybackCommands.playerController()
    if (next != null && player != null && player.currentMediaItemIndex == fresh.index &&
        PlaybackCommands.queue.value === fresh
    ) player.move(next.from, next.to)
}

/** Only an upcoming row or a control inside it can handle its displayed shortcut. */
internal fun Modifier.upcomingQueueShortcuts(entryId: String?, active: Boolean): Modifier =
    onPreviewKeyEvent { event ->
        if (!active || entryId == null || !event.isAltPressed || event.isCtrlPressed ||
            event.isMetaPressed || event.isShiftPressed
        ) return@onPreviewKeyEvent false
        val direction = when (event.key) {
            Key.DirectionUp -> UpcomingQueueMoveDirection.Earlier
            Key.DirectionDown -> UpcomingQueueMoveDirection.Later
            else -> return@onPreviewKeyEvent false
        }
        val queue = PlaybackCommands.queue.value
        val row = queue.entryIds.indexOf(entryId)
        if (queue.index !in queue.songs.indices || row <= queue.index || row !in queue.songs.indices) {
            return@onPreviewKeyEvent false
        }
        if (event.type == KeyEventType.KeyUp) performUpcomingQueueMove(entryId, direction)
        true
    }

/** Keyboard focus belongs inside this popup once its own tree is actually placed. */
@Composable
internal fun DesktopQueueEntryMenu(
    open: Boolean,
    entryId: String?,
    active: Boolean,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    DropdownMenu(expanded = open && active, onDismissRequest = onDismiss, properties = PopupProperties(focusable = true)) {
        val request = remember(entryId) { FocusRequester() }
        val focus = LocalFocusManager.current
        var placed by remember(entryId, open) { mutableStateOf(false) }
        LaunchedEffect(open, placed) { if (open && placed) request.requestFocus() }
        Column(
            Modifier.focusRequester(request)
                .onPreviewKeyEvent { event ->
                    when {
                        event.key == Key.Escape -> {
                            if (event.type == KeyEventType.KeyUp) onDismiss()
                            true
                        }
                        !event.isAltPressed && !event.isCtrlPressed && !event.isMetaPressed && !event.isShiftPressed &&
                            (event.key == Key.DirectionUp || event.key == Key.DirectionDown) -> {
                            if (event.type == KeyEventType.KeyDown) focus.moveFocus(
                                if (event.key == Key.DirectionUp) FocusDirection.Previous else FocusDirection.Next
                            )
                            true
                        }
                        else -> false
                    }
                }
                .upcomingQueueShortcuts(entryId, active)
                .focusable()
                .onGloballyPositioned { placed = true },
            content = content,
        )
    }
}

/** Standard desktop menu items work with mouse and focused keyboard navigation. */
@Composable
internal fun DesktopQueueReorderItems(
    queue: PlaybackQueueSnapshot,
    entryId: String?,
    enabled: Boolean,
    onDismiss: () -> Unit,
) {
    val locale = MeloXAppLanguage.locale
    for (direction in UpcomingQueueMoveDirection.entries) {
        DropdownMenuItem(
            modifier = Modifier.testTag("desktop-queue-reorder:${direction.name.lowercase()}:$entryId"),
            text = { Text(queueReorderText(direction, locale)) },
            enabled = enabled && upcomingQueueMove(queue, entryId, direction) != null,
            trailingIcon = { Text(if (direction == UpcomingQueueMoveDirection.Earlier) "Alt+↑" else "Alt+↓") },
            onClick = {
                if (enabled) performUpcomingQueueMove(entryId, direction)
                onDismiss()
            },
        )
    }
}

/** A menu owns its own focus while open; keep its triggering row as the host focus anchor. */
@Composable
internal fun DesktopQueueMoreButton(index: Int, label: String, tint: Color, onOpen: () -> Unit) {
    val anchor = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    val outline = if (focused) MaterialTheme.colorScheme.primary else Color.Transparent
    Box(
        Modifier.size(28.dp, 36.dp).clip(CircleShape).border(1.dp, outline, CircleShape)
            .testTag("desktop-queue-menu:$index").semantics { contentDescription = label }
            .focusRequester(anchor).onFocusChanged { focused = it.isFocused }
            .clickable(role = Role.Button) {
                anchor.requestFocus()
                onOpen()
            },
        contentAlignment = Alignment.Center,
    ) { MeloXSymbolIcon(MeloXSymbol.Ellipsis, size = 14, color = tint) }
}

/** The narrow desktop player has no general row menu; expose only the same safe reorder actions. */
@Composable
internal fun DesktopQueueReorderButton(
    queue: PlaybackQueueSnapshot,
    entryId: String?,
    enabled: Boolean,
    tint: Color,
) {
    var open by remember(entryId) { mutableStateOf(false) }
    val label = queueReorderText(null, MeloXAppLanguage.locale)
    val anchor = remember { FocusRequester() }
    Box {
        IconButton(
            onClick = { anchor.requestFocus(); open = true },
            enabled = enabled && UpcomingQueueMoveDirection.entries.any { upcomingQueueMove(queue, entryId, it) != null },
            modifier = Modifier.size(28.dp).focusRequester(anchor).testTag("desktop-queue-reorder-menu:$entryId")
                .semantics { contentDescription = label },
        ) {
            MeloXSymbolIcon(MeloXSymbol.ListBullet, size = 18, color = tint)
        }
        DesktopQueueEntryMenu(open, entryId, enabled, onDismiss = { open = false }) {
            DesktopQueueReorderItems(queue, entryId, enabled) { open = false }
        }
    }
}
