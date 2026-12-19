package melox.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import melox.account.NeteaseSessionStore
import melox.network.MeloXMessageContact
import melox.network.MeloXPrivateMessage
import melox.network.NeteaseMusicOperationsClient
import melox.network.NeteaseSearchClient
import melox.ui.foundation.MeloXIosListRow
import melox.ui.foundation.MeloXIosTopBar
import melox.ui.foundation.MeloXSymbol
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
    var contacts by remember { mutableStateOf<List<MeloXMessageContact>>(emptyList()) }
    var selected by remember { mutableStateOf<MeloXMessageContact?>(null) }
    var loading by remember { mutableStateOf(loggedIn) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(revision) {
        contacts = emptyList(); selected = null; error = null; loading = loggedIn
        if (!loggedIn) return@LaunchedEffect
        runCatching {
            val profile = NeteaseSearchClient(cookieProvider = binding::credentialForRequest).accountProfile()
            NeteaseMusicOperationsClient(cookieProvider = binding::credentialForRequest).messageContacts(profile.userId)
        }.onSuccess { binding.requireCurrent(); contacts = it }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; error = it.message ?: "私信加载失败" }
        loading = false
    }
    val open = selected

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().background(MeloXColors.pageBackground()).padding(top = 18.dp)) {
        MeloXIosTopBar(title = "私信", onBack = onBack)
        when {
            !loggedIn -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(melox.ui.desktop.desktopString("ui.desktop.messages.login_message"), color = MeloXColors.pageOnSurfaceVariant())
                    if (onLogin != null) melox.ui.desktop.DesktopDialogButton("ui.common.login", prominent = true, onClick = onLogin)
                }
            }
            loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = MeloXColors.Primary)
            }
            error != null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(error.orEmpty(), color = MeloXColors.Error)
            }
            contacts.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("没有联系人", color = MeloXColors.pageOnSurfaceVariant())
            }
            else -> LazyColumn(contentPadding = PaddingValues(bottom = 140.dp)) {
                items(contacts, key = { it.id }) { contact ->
                    MeloXIosListRow(
                        title = contact.name,
                        subtitle = contact.latestMessage ?: contact.signature,
                        leadingIcon = MeloXSymbol.Person,
                        onClick = { selected = contact },
                    )
                }
            }
        }
    }
    melox.ui.navigation.MeloXDetailOverlay(open, { selected = null }) { contact -> androidx.compose.runtime.key(contact.id) { MessageThread(contact, binding, onBack = { selected = null }) } }
    }
}

@Composable
private fun MessageThread(contact: MeloXMessageContact, binding: melox.account.NeteaseMessageSession, onBack: () -> Unit, desktop: Boolean = false) {
    val ops = remember(binding) { NeteaseMusicOperationsClient(cookieProvider = binding::credentialForRequest) }
    val scope = rememberCoroutineScope()
    var history by remember(contact.id) { mutableStateOf<List<MeloXPrivateMessage>>(emptyList()) }
    var draft by remember(contact.id) { mutableStateOf("") }
    var sending by remember(contact.id) { mutableStateOf(false) }
    var error by remember(contact.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(contact.id) {
        runCatching { ops.privateMessageHistory(contact.id) }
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
                            ops.sendPrivateText(text, contact.id)
                            binding.requireCurrent()
                            draft = ""
                            error = null
                            try { history = ops.privateMessageHistory(contact.id).also { binding.requireCurrent() } }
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
