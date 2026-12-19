package melox.ui.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import melox.account.NeteaseMessageSession
import melox.network.MeloXMessageContact
import melox.network.MeloXPrivateMessage
import melox.network.NeteaseMusicOperationsClient
import melox.network.NeteaseSearchClient

internal interface DesktopMessageGateway {
    suspend fun inbox(desktop: Boolean): Pair<Long, List<MeloXMessageContact>>
    suspend fun history(contactId: Long): List<MeloXPrivateMessage>
    suspend fun send(text: String, contactId: Long)
}

private class CurrentNeteaseMessageGateway(private val binding: NeteaseMessageSession) : DesktopMessageGateway {
    private val account = NeteaseSearchClient(cookieProvider = binding::credentialForRequest)
    private val messages = NeteaseMusicOperationsClient(cookieProvider = binding::credentialForRequest)
    private val owner = CurrentMessageOwner(binding::requireCurrent) { account.accountProfile().userId }

    override suspend fun inbox(desktop: Boolean) = owner.withOwner { id ->
        if (desktop) messages.privateMessageConversations(id, limit = 50)
        else messages.messageContacts(id, limit = 1_000)
    }
    override suspend fun history(contactId: Long): List<MeloXPrivateMessage> {
        binding.requireCurrent()
        return messages.privateMessageHistory(contactId).also { binding.requireCurrent() }
    }
    override suspend fun send(text: String, contactId: Long) {
        binding.requireCurrent()
        messages.sendPrivateText(text, contactId)
        binding.requireCurrent()
    }
}

internal val LocalDesktopMessageGateway = staticCompositionLocalOf<(NeteaseMessageSession) -> DesktopMessageGateway> { ::CurrentNeteaseMessageGateway }
@Composable internal fun rememberMessageGateway(binding: NeteaseMessageSession): DesktopMessageGateway {
    val factory = LocalDesktopMessageGateway.current
    return remember(binding, factory) { factory(binding) }
}

/** Match the Android owner/duplicate exclusion before creating keyed list rows. */
internal fun messageContactsForOwner(owner: Long, contacts: List<MeloXMessageContact>): List<MeloXMessageContact> =
    contacts.asSequence().filter { it.id > 0L && it.id != owner }.distinctBy { it.id }.toList()
