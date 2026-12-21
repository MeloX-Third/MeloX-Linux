package melox.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.flow.first

/** One visible Back target and, while it owns focus, one live editor in this profile child. */
private class ProfilePlaylistEscapeScope {
    val back = FocusRequester()
    var backPlaced by mutableStateOf(false)
    var activeEditor: Any? = null

    fun editorFocus(token: Any, focused: Boolean) {
        if (focused) activeEditor = token else if (activeEditor === token) activeEditor = null
    }
}

private val LocalProfilePlaylistEscapeScope = staticCompositionLocalOf<ProfilePlaylistEscapeScope?> { null }

@Composable
internal fun ProfilePlaylistKeyboardRoute(playlistId: Long, onBack: () -> Unit, content: @Composable () -> Unit) {
    val route = remember(playlistId) { ProfilePlaylistEscapeScope() }
    val focusManager = LocalFocusManager.current
    MeloXBackHandler(true, priority = 20) {
        if (route.activeEditor != null) {
            // Escape first leaves the editor; the user's filter text is not cleared.
            route.activeEditor = null
            focusManager.clearFocus(force = true)
            if (route.backPlaced) route.back.requestFocus()
        } else onBack()
    }
    LaunchedEffect(route) {
        snapshotFlow { route.backPlaced }.first { it }
        // The preceding profile may have owned focus with a card that just left composition.
        // Claim the existing Back button once, not the window or an additional tab stop.
        if (route.activeEditor == null) route.back.requestFocus()
    }
    CompositionLocalProvider(LocalProfilePlaylistEscapeScope provides route, content = content)
}

@Composable
internal fun Modifier.profilePlaylistBackTarget(label: String? = null): Modifier {
    val route = LocalProfilePlaylistEscapeScope.current ?: return this
    return focusRequester(route.back).onGloballyPositioned { route.backPlaced = it.isAttached }
        .then(if (label == null) Modifier else Modifier.semantics { contentDescription = label })
}

@Composable
internal fun profilePlaylistSearchFocusListener(): ((Boolean) -> Unit)? {
    val route = LocalProfilePlaylistEscapeScope.current ?: return null
    val token = remember(route) { Any() }
    DisposableEffect(route, token) { onDispose { route.editorFocus(token, false) } }
    return remember(route, token) { { focused -> route.editorFocus(token, focused) } }
}
