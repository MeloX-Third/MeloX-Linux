package melox.ui.screens

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import melox.library.NeteasePlaylistSummary

internal enum class LibraryPlaylistAction(val key: String) { DeleteOwned("delete"), UnsaveSubscribed("unsave") }

internal data class RemovalAccount(val userId: Long, val revision: Long)

internal data class PlaylistRemovalConsent(
    val account: RemovalAccount,
    val playlistId: Long,
    val displayedName: String,
    val creatorId: Long,
    val creatorName: String,
    val systemPlaylistId: Long,
    val action: LibraryPlaylistAction,
)

internal data class PlaylistRemovalCatalog(val rows: List<NeteasePlaylistSummary>, val knownSystemPlaylistId: Long? = null) {
    private val byId = rows.groupBy(NeteasePlaylistSummary::id)
    private val markedSystem = rows.singleOrNull { it.specialType == 5 }

    private fun ambiguous(c: Char) = c.isISOControl() || c in '\u202A'..'\u202E' || c in '\u2066'..'\u2069'

    fun actionFor(account: RemovalAccount?, id: Long): PlaylistRemovalConsent? {
        account ?: return null
        if (account.userId <= 0 || id <= 0) return null
        // The legacy renderer uses a first-row fallback for the liked songs pane.
        // Do not treat that fallback or a missing specialType as proof for deletion.
        val system = markedSystem ?: return null
        if (system.id <= 0 || system.creatorUserId != account.userId ||
            (knownSystemPlaylistId != null && knownSystemPlaylistId != system.id) ||
            byId[system.id]?.size != 1 || system.id == id) return null
        val row = byId[id]?.singleOrNull() ?: return null
        val creator = row.creatorUserId?.takeIf { it > 0 } ?: return null
        if (row.specialType != 0 || row.providerPlaylist != null ||
            row.name.isBlank() || row.name.length > 180 || row.name.any(::ambiguous) ||
            row.creatorName.length > 180 || row.creatorName.any(::ambiguous)) return null
        val action = when {
            creator == account.userId && row.subscribed != true -> LibraryPlaylistAction.DeleteOwned
            creator != account.userId && row.subscribed == true -> LibraryPlaylistAction.UnsaveSubscribed
            else -> return null
        }
        return PlaylistRemovalConsent(account, id, row.name, creator, row.creatorName, system.id, action)
    }
}

internal class PlaylistRemovalAccountChanged : IllegalStateException()

internal interface PlaylistRemovalGateway {
    fun account(): RemovalAccount?
    suspend fun read(account: RemovalAccount): PlaylistRemovalCatalog
    suspend fun deleteOwned(consent: PlaylistRemovalConsent)
    suspend fun unsaveSubscribed(consent: PlaylistRemovalConsent)
}

/** One user confirmation. Re-read only the typed library list, and never revise what this person agreed to. */
internal class PlaylistRemovalAttempt(val consent: PlaylistRemovalConsent) {
    enum class Phase { Ready, Checking, Sending, Cancelled, Changed, Failed, Applied }
    private val steps = MutableStateFlow(Phase.Ready)
    val phase = steps.asStateFlow()

    fun cancel(): Boolean {
        while (true) {
            val prior = steps.value
            // Once dispatched, there is no claim the outside operation can be undone.
            if (prior == Phase.Sending || prior == Phase.Applied) return false
            if (steps.compareAndSet(prior, Phase.Cancelled)) return true
        }
    }

    suspend fun confirm(gateway: PlaylistRemovalGateway) {
        // Multiple keyboard/mouse confirmations share this latch, not separate jobs or writes.
        if (!steps.compareAndSet(Phase.Ready, Phase.Checking)) return
        val coroutine = currentCoroutineContext()
        fun sameAccount() = gateway.account() == consent.account
        try {
            coroutine.ensureActive()
            if (!sameAccount()) {
                steps.compareAndSet(Phase.Checking, Phase.Changed)
                return
            }
            val fresh = gateway.read(consent.account)
            coroutine.ensureActive()
            if (!sameAccount() || fresh.actionFor(consent.account, consent.playlistId) != consent) {
                steps.compareAndSet(Phase.Checking, Phase.Changed)
                return
            }
            coroutine.ensureActive()
            if (!steps.compareAndSet(Phase.Checking, Phase.Sending)) return
            if (!sameAccount()) { steps.compareAndSet(Phase.Sending, Phase.Changed); return }
            when (consent.action) {
                LibraryPlaylistAction.DeleteOwned -> gateway.deleteOwned(consent)
                LibraryPlaylistAction.UnsaveSubscribed -> gateway.unsaveSubscribed(consent)
            }
            coroutine.ensureActive()
            if (sameAccount()) steps.compareAndSet(Phase.Sending, Phase.Applied)
            else steps.compareAndSet(Phase.Sending, Phase.Changed)
        } catch (cancelled: CancellationException) {
            // Before dispatch a cancelled coroutine is not allowed to cross the write latch.
            steps.compareAndSet(Phase.Checking, Phase.Cancelled)
            steps.compareAndSet(Phase.Sending, Phase.Changed)
            throw cancelled
        } catch (_: PlaylistRemovalAccountChanged) {
            steps.compareAndSet(Phase.Checking, Phase.Changed)
            steps.compareAndSet(Phase.Sending, Phase.Changed)
        } catch (_: Exception) {
            // Do not echo service error payloads, and do not auto-retry an uncertain write.
            steps.compareAndSet(Phase.Checking, Phase.Failed)
            steps.compareAndSet(Phase.Sending, Phase.Failed)
        }
    }
}
