package melox.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import melox.account.NeteaseSessionStore
import melox.library.NeteaseLibraryClient
import melox.music.model.MusicSource
import melox.music.provider.MusicProviderSelectionStore
import melox.network.NeteaseMusicOperationsClient
import melox.ui.desktop.desktopString

private const val copyPrefix = "ui.library.playlist_removal."

/** Only the already-established high-level catalogue and two account operations are used. */
@Composable
internal fun rememberLibraryPlaylistGateway(
    userId: Long?,
    revision: Long,
    cookie: String,
    visibleInNeteaseLibrary: Boolean,
): PlaylistRemovalGateway {
    val latestAllowed by rememberUpdatedState(visibleInNeteaseLibrary)
    val latestUser by rememberUpdatedState(userId)
    return remember(userId, revision, cookie) {
        object : PlaylistRemovalGateway {
            private val original = userId?.takeIf { it > 0 }?.let { RemovalAccount(it, revision) }

            override fun account(): RemovalAccount? = original?.takeIf {
                latestAllowed && latestUser == it.userId &&
                    MusicProviderSelectionStore.selectedSource() == MusicSource.Netease &&
                    NeteaseSessionStore.revision.value == it.revision &&
                    NeteaseSessionStore.containsMusicU(cookie) && NeteaseSessionStore.readCookie() == cookie
            }

            private fun cookieFor(expected: RemovalAccount): String =
                cookie.takeIf { account() == expected } ?: throw PlaylistRemovalAccountChanged()

            override suspend fun read(account: RemovalAccount): PlaylistRemovalCatalog {
                cookieFor(account)
                return PlaylistRemovalCatalog(NeteaseLibraryClient(cookieProvider = { cookieFor(account) }).userPlaylists(account.userId))
            }

            override suspend fun deleteOwned(consent: PlaylistRemovalConsent) {
                check(consent.action == LibraryPlaylistAction.DeleteOwned)
                cookieFor(consent.account)
                NeteaseMusicOperationsClient(cookieProvider = { cookieFor(consent.account) }).deletePlaylist(consent.playlistId)
            }

            override suspend fun unsaveSubscribed(consent: PlaylistRemovalConsent) {
                check(consent.action == LibraryPlaylistAction.UnsaveSubscribed)
                cookieFor(consent.account)
                NeteaseMusicOperationsClient(cookieProvider = { cookieFor(consent.account) }).setPlaylistSubscribed(consent.playlistId, false)
            }
        }
    }
}

@Composable
internal fun LibraryPlaylistRemovalButton(
    consent: PlaylistRemovalConsent,
    tag: String,
    onRequest: (PlaylistRemovalConsent) -> Unit,
) {
    TextButton(onClick = { onRequest(consent) }, modifier = Modifier.testTag(tag)) {
        Text(desktopString(copyPrefix + consent.action.key),
            color = if (consent.action == LibraryPlaylistAction.DeleteOwned) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.primary)
    }
}

@Composable
internal fun NeteasePlaylistRemovalDialog(
    consent: PlaylistRemovalConsent,
    gateway: PlaylistRemovalGateway,
    onDismiss: () -> Unit,
    onRemoved: () -> Unit,
) {
    val attempt = remember(consent, gateway) { PlaylistRemovalAttempt(consent) }
    val phase by attempt.phase.collectAsState()
    val scope = rememberCoroutineScope()
    val latestRemoval by rememberUpdatedState(onRemoved)
    val title = desktopString(copyPrefix + consent.action.key)
    val sending = phase == PlaylistRemovalAttempt.Phase.Sending
    val done = phase == PlaylistRemovalAttempt.Phase.Changed || phase == PlaylistRemovalAttempt.Phase.Failed
    fun dismiss() { if (attempt.cancel()) onDismiss() }
    LaunchedEffect(attempt, phase) {
        if (phase == PlaylistRemovalAttempt.Phase.Applied && gateway.account() == consent.account) latestRemoval()
    }
    AlertDialog(
        onDismissRequest = ::dismiss,
        modifier = Modifier.testTag("library-playlist-removal-dialog"),
        title = { Text(title) },
        text = {
            Column(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState())) {
                Text(consent.displayedName, style = MaterialTheme.typography.titleMedium)
                if (consent.creatorName.isNotBlank()) Text(consent.creatorName)
                Text(desktopString(copyPrefix + when (phase) {
                    PlaylistRemovalAttempt.Phase.Checking -> "checking"
                    PlaylistRemovalAttempt.Phase.Sending -> "sending"
                    PlaylistRemovalAttempt.Phase.Changed -> "changed"
                    PlaylistRemovalAttempt.Phase.Failed -> "failed"
                    else -> consent.action.key + ".explanation"
                }))
            }
        },
        dismissButton = {
            TextButton(enabled = !sending, modifier = Modifier.testTag("library-remove-cancel"), onClick = ::dismiss) {
                Text(desktopString(copyPrefix + if (done) "close" else "cancel"))
            }
        },
        confirmButton = {
            TextButton(enabled = phase == PlaylistRemovalAttempt.Phase.Ready,
                modifier = Modifier.testTag("library-remove-confirm"),
                onClick = { scope.launch { attempt.confirm(gateway) } }) {
                Text(title, color = if (phase == PlaylistRemovalAttempt.Phase.Ready && consent.action == LibraryPlaylistAction.DeleteOwned)
                    MaterialTheme.colorScheme.error else androidx.compose.ui.graphics.Color.Unspecified)
            }
        },
    )
}
