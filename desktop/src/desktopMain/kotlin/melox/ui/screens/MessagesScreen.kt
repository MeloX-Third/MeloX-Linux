package melox.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import melox.account.NeteaseSessionStore
import melox.network.MeloXMessageContact
import melox.network.MeloXPrivateMessage
import melox.ui.foundation.MeloXIosListRow
import melox.ui.foundation.MeloXIosTopBar
import melox.ui.foundation.MeloXSymbol
import melox.ui.foundation.MeloXSymbolIcon
import melox.ui.desktop.MessageContactPicker
import melox.ui.desktop.messageContactsForOwner
import melox.ui.legal.pinnedString
import melox.ui.glass.MeloXGlassTextField
import melox.ui.theme.MeloXColors
import melox.settings.MeloXSettingsRuntime

@Composable
fun MessagesScreen(onBack: (() -> Unit)? = null, onLogin: (() -> Unit)? = null) {
    if (MeloXSettingsRuntime.desktopLayoutEnabled) {
        melox.ui.desktop.MeloXDesktopMessages(onLogin ?: { onBack?.invoke() ?: Unit })
        return
    }
    val revision by NeteaseSessionStore.revision.collectAsState()
    androidx.compose.runtime.key(revision) { CompactSessionMessages(revision,onBack,onLogin) }
}

@Composable
private fun CompactSessionMessages(revision: Long, onBack: (() -> Unit)?, onLogin: (() -> Unit)?) {
    val binding = remember(revision) { melox.account.NeteaseMessageSession.capture(revision) }
    val loggedIn = remember(revision) { NeteaseSessionStore.containsMusicU(NeteaseSessionStore.readCookie()) }
    val ops = melox.ui.desktop.rememberMessageGateway(binding)
    var contacts by remember { mutableStateOf<List<MeloXMessageContact>>(emptyList()) }
    var selected by remember { mutableStateOf<MeloXMessageContact?>(null) }
    var loading by remember { mutableStateOf(loggedIn) }
    var error by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var composing by remember { mutableStateOf(false) }
    LaunchedEffect(revision, reload) {
        if (!loggedIn) return@LaunchedEffect
        error = false
        loading = true
        try {
            binding.requireCurrent()
            val (owner, rows) = ops.inbox(desktop = true)
            coroutineContext.ensureActive()
            binding.requireCurrent()
            contacts = messageContactsForOwner(owner, rows)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            coroutineContext.ensureActive()
            binding.requireCurrent()
            error = true
        } finally { loading = false }
    }
    fun refresh() {
        if (!loading) { loading = true; reload++ }
    }
    val open = selected

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().background(MeloXColors.pageBackground()).padding(top = 18.dp)) {
        MeloXIosTopBar(title = pinnedString("desktop_messages_inbox_title"), onBack = onBack) {
            if (loggedIn && open == null) {
                CompactMessageAction(MeloXSymbol.Person, pinnedString("desktop_messages_new_private"),
                    "compact-messages-compose", enabled = true) { composing = true }
                CompactMessageAction(MeloXSymbol.Refresh, pinnedString("desktop_messages_refresh"),
                    "compact-messages-refresh", enabled = !loading, onClick = ::refresh)
            }
        }
        if (error && contacts.isNotEmpty()) {
            Text(pinnedString("desktop_messages_inbox_failed"), Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                .testTag("compact-messages-retained-error"), color = MaterialTheme.colorScheme.error)
        }
        when {
            !loggedIn -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(melox.ui.desktop.desktopString("ui.desktop.messages.login_message"), color = MeloXColors.pageOnSurfaceVariant())
                    if (onLogin != null) melox.ui.desktop.DesktopDialogButton("ui.common.login", prominent = true, onClick = onLogin)
                }
            }
            loading && contacts.isEmpty() -> Box(Modifier.fillMaxSize().testTag("compact-messages-loading"), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            error && contacts.isEmpty() -> Column(Modifier.fillMaxSize().padding(20.dp),
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(pinnedString("desktop_messages_inbox_failed"), color = MaterialTheme.colorScheme.error)
                TextButton(onClick = ::refresh, modifier = Modifier.testTag("compact-messages-retry")) {
                    Text(pinnedString("desktop_messages_retry"))
                }
            }
            contacts.isEmpty() -> Box(Modifier.fillMaxSize().testTag("compact-messages-empty"), contentAlignment = Alignment.Center) {
                Text(pinnedString("desktop_messages_no_conversations"), color = MeloXColors.pageOnSurfaceVariant())
            }
            else -> LazyColumn(contentPadding = PaddingValues(bottom = 140.dp)) {
                items(contacts, key = { it.id }) { contact ->
                    MeloXIosListRow(
                        modifier = Modifier.testTag("compact-message-contact:${contact.id}"),
                        title = contact.name,
                        subtitle = contact.latestMessage ?: contact.signature,
                        leadingIcon = MeloXSymbol.Person,
                        onClick = { selected = contact },
                    )
                }
            }
        }
    }
    melox.ui.navigation.MeloXDetailOverlay(open, { selected = null }) { contact -> androidx.compose.runtime.key(contact.id) { MessageThread(contact, binding, ops, onBack = { selected = null }) } }
    }
    if (composing) MessageContactPicker(binding, ops, { composing = false }) { contact ->
        composing = false
        selected = contact
    }
}

@Composable
private fun CompactMessageAction(symbol: MeloXSymbol, label: String, tag: String, enabled: Boolean, onClick: () -> Unit) {
    Box(Modifier.size(44.dp).testTag(tag).semantics { contentDescription = label }
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        MeloXSymbolIcon(symbol, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun MessageThread(contact: MeloXMessageContact, binding: melox.account.NeteaseMessageSession, ops: melox.ui.desktop.DesktopMessageGateway, onBack: () -> Unit, desktop: Boolean = false) {
    val scope = rememberCoroutineScope()
    var history by remember(contact.id) { mutableStateOf<List<MeloXPrivateMessage>>(emptyList()) }
    var draft by remember(contact.id) { mutableStateOf("") }
    var sending by remember(contact.id) { mutableStateOf(false) }
    var error by remember(contact.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(contact.id) {
        runCatching { ops.history(contact.id) }
            .onSuccess { binding.requireCurrent(); history = it }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; error = it.message ?: "会话加载失败" }
    }
    Column(Modifier.fillMaxSize().background(MeloXColors.pageBackground()).padding(top = if (desktop) 0.dp else 18.dp)) {
        MeloXIosTopBar(title = contact.name, onBack = onBack)
        error?.let {
            Text(it, color = MeloXColors.Error, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = if (desktop) 34.dp else 20.dp, vertical = 12.dp)) {
            items(history, key = { it.id }) { message ->
                Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.CenterStart) {
                    Text(
                        message.text.ifBlank { message.resource?.title.orEmpty() },
                        color = MeloXColors.pageOnSurface(),
                        fontSize = if (desktop) 13.5.sp else 15.sp,
                        modifier = Modifier.background(androidx.compose.material3.MaterialTheme.colorScheme.surface, androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = if (desktop) 34.dp else 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            MeloXGlassTextField(
                value = draft,
                onValueChange = { draft = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("发送私信", color = MeloXColors.pageOnSurfaceVariant()) },
            )
            Text(
                "发送",
                color = MeloXColors.Primary,
                modifier = Modifier.padding(start = 12.dp).clickable(enabled = draft.isNotBlank() && !sending) {
                    val text = draft.trim()
                    if (text.isBlank() || sending) return@clickable
                    sending = true
                    scope.launch {
                        try {
                            binding.requireCurrent()
                            ops.send(text, contact.id)
                            binding.requireCurrent()
                            draft = ""
                            error = null
                            try { history = ops.history(contact.id).also { binding.requireCurrent() } }
                            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                            catch (_: Exception) { error = "消息已发送，会话暂未刷新" }
                        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                        catch (failure: Exception) { error = failure.message ?: "发送失败" }
                        finally { sending = false }
                    }
                },
            )
        }
    }
}
