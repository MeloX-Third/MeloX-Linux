package melox.ui.screens

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import melox.library.NeteasePlaylistSummary
import kotlin.test.Test

internal val fixtureAccount = RemovalAccount(userId = 92L, revision = 94L)
internal fun fixtureRow(id: Long, name: String, owner: Long?, saved: Boolean?, type: Int?) =
    NeteasePlaylistSummary(id, name, null, 3, if (owner == fixtureAccount.userId) "Fixture owner" else "Fixture third party",
        creatorUserId = owner, subscribed = saved, specialType = type)
internal val fixtureSystem = fixtureRow(481, "Protected fixture", fixtureAccount.userId, false, 5)
internal val fixtureOwn = fixtureRow(482, "Harbor Draft", fixtureAccount.userId, false, 0)
internal val fixtureSaved = fixtureRow(483, "Saved Garden", 95, true, 0)
internal val fixtureSpecial = fixtureRow(484, "Special Fixture", fixtureAccount.userId, false, 7)
internal val fixtureAmbiguous = fixtureRow(485, "Unknown Owner", null, true, 0)

internal class OfflinePlaylistGateway(
    var active: RemovalAccount? = fixtureAccount,
    var catalog: PlaylistRemovalCatalog = PlaylistRemovalCatalog(listOf(fixtureSystem, fixtureOwn, fixtureSaved, fixtureSpecial, fixtureAmbiguous)),
    var failWrite: Boolean = false,
    var delayRead: CompletableDeferred<Unit>? = null,
) : PlaylistRemovalGateway {
    var reads = 0
    var onWrite: ((PlaylistRemovalConsent) -> Unit)? = null
    val writes = mutableListOf<Pair<LibraryPlaylistAction, Long>>()
    override fun account() = active
    override suspend fun read(account: RemovalAccount): PlaylistRemovalCatalog {
        check(active == account)
        reads++
        delayRead?.await()
        return catalog
    }
    private fun apply(consent: PlaylistRemovalConsent, action: LibraryPlaylistAction) {
        check(consent.account == active)
        writes += action to consent.playlistId
        if (failWrite) error("synthetic failure marker; no retry")
        catalog = catalog.copy(rows = catalog.rows.filterNot { it.id == consent.playlistId })
        onWrite?.invoke(consent)
    }
    override suspend fun deleteOwned(consent: PlaylistRemovalConsent) = apply(consent, LibraryPlaylistAction.DeleteOwned)
    override suspend fun unsaveSubscribed(consent: PlaylistRemovalConsent) = apply(consent, LibraryPlaylistAction.UnsaveSubscribed)
}

class NeteasePlaylistRemovalInputTest {
    @Test fun confirmedLibraryChangesRespectConsentAndStayWithTheSameAccount() { runPlaylistRemovalProof() }
}

fun main() { runPlaylistRemovalProof() }

private fun runPlaylistRemovalProof() = runBlocking {
    fun ok(name: String, passed: Boolean) { check(passed) { name }; println("PASS " + name) }
    val original = OfflinePlaylistGateway().catalog
    val ownConsent = checkNotNull(original.actionFor(fixtureAccount, fixtureOwn.id))
    val savedConsent = checkNotNull(original.actionFor(fixtureAccount, fixtureSaved.id))
    ok("explicit owner/delete and non-owner/favorite map to distinct actions and exact names",
        ownConsent.action == LibraryPlaylistAction.DeleteOwned && savedConsent.action == LibraryPlaylistAction.UnsaveSubscribed &&
        ownConsent.displayedName == fixtureOwn.name && savedConsent.displayedName == fixtureSaved.name)
    ok("signed out, invalid account, system, special, unknown owner are disabled",
        original.actionFor(null, fixtureOwn.id) == null && original.actionFor(RemovalAccount(0, 4), fixtureOwn.id) == null &&
        listOf(0L, fixtureSystem.id, fixtureSpecial.id, fixtureAmbiguous.id).all { original.actionFor(fixtureAccount, it) == null })
    ok("an explicitly un/subscribed non-owner is not guessed; missing type or contradictory own/saved denied",
        listOf(fixtureSaved.copy(subscribed = false), fixtureSaved.copy(subscribed = null), fixtureSaved.copy(specialType = null),
            fixtureSaved.copy(name = "\u202eevil"), fixtureOwn.copy(subscribed = true)).all { uncertain ->
            PlaylistRemovalCatalog(listOf(fixtureSystem, uncertain)).actionFor(fixtureAccount, uncertain.id) == null
        })
    ok("unknown or mismatched system identity and duplicate target rows are fail-closed",
        PlaylistRemovalCatalog(listOf(fixtureOwn)).actionFor(fixtureAccount, fixtureOwn.id) == null &&
        original.copy(knownSystemPlaylistId = 12345).actionFor(fixtureAccount, fixtureOwn.id) == null &&
        original.copy(rows = original.rows + fixtureOwn).actionFor(fixtureAccount, fixtureOwn.id) == null &&
        original.copy(rows = original.rows + fixtureSystem.copy(id = 489)).actionFor(fixtureAccount, fixtureOwn.id) == null)
    for (consent in listOf(ownConsent, savedConsent)) {
        val g = OfflinePlaylistGateway()
        val p = PlaylistRemovalAttempt(consent)
        p.confirm(g); p.confirm(g)
        ok("only the confirmed " + consent.action + " is invoked exactly once; no retry or second approval",
            g.reads == 1 && g.writes == listOf(consent.action to consent.playlistId) &&
                p.phase.value == PlaylistRemovalAttempt.Phase.Applied && !p.cancel())
    }
    val variants = listOf<Pair<String, (NeteasePlaylistSummary) -> NeteasePlaylistSummary>>(
        "target rename" to { it.copy(name = "Renamed while checking") },
        "action flip" to { it.copy(creatorUserId = 95, subscribed = true) },
        "new creator with same action" to { it.copy(creatorUserId = 96) },
        "special now" to { it.copy(specialType = 5) },
    )
    for ((i,pair) in variants.withIndex()) {
        val (label, transform) = pair
        val consent = if(i == 2) savedConsent else ownConsent
        val g = OfflinePlaylistGateway(catalog = original.copy(rows = original.rows.map { row ->
            if (row.id == consent.playlistId) transform(row) else row
        }))
        val p = PlaylistRemovalAttempt(consent)
        p.confirm(g)
        ok("fresh " + label + " blocks write and requires new review", g.reads == 1 && g.writes.isEmpty() &&
            p.phase.value == PlaylistRemovalAttempt.Phase.Changed)
    }
    val vanished = OfflinePlaylistGateway(catalog = original.copy(rows = original.rows.filterNot { it.id == ownConsent.playlistId }))
    val removed = PlaylistRemovalAttempt(ownConsent)
    removed.confirm(vanished)
    ok("missing target in fresh list blocks write", vanished.reads==1 && vanished.writes.isEmpty() &&
        removed.phase.value == PlaylistRemovalAttempt.Phase.Changed)

    val signedOut = OfflinePlaylistGateway(active = null)
    PlaylistRemovalAttempt(ownConsent).confirm(signedOut)
    ok("no list read and no write after logout before confirmation", signedOut.reads == 0 && signedOut.writes.isEmpty())

    val cancelledFirst = OfflinePlaylistGateway()
    val ready = PlaylistRemovalAttempt(ownConsent)
    check(ready.cancel()); ready.confirm(cancelledFirst)
    ok("Cancel before confirmation sends neither read nor write", cancelledFirst.reads == 0 && cancelledFirst.writes.isEmpty())

    val delayed = OfflinePlaylistGateway(delayRead = CompletableDeferred())
    val delayedAttempt = PlaylistRemovalAttempt(ownConsent)
    val task = launch(start = CoroutineStart.UNDISPATCHED) { delayedAttempt.confirm(delayed) }
    check(delayed.reads == 1 && delayed.writes.isEmpty())
    delayedAttempt.confirm(delayed)
    check(delayedAttempt.cancel())
    delayed.delayRead!!.complete(Unit); task.join()
    ok("Cancel during delayed revalidation and rapid repeated confirm send no write", delayed.writes.isEmpty() && delayed.reads == 1)

    val switched = OfflinePlaylistGateway(delayRead = CompletableDeferred())
    val request = PlaylistRemovalAttempt(savedConsent)
    val switching = async(start = CoroutineStart.UNDISPATCHED) { request.confirm(switched) }
    switched.active = fixtureAccount.copy(revision = fixtureAccount.revision + 1)
    switched.delayRead!!.complete(Unit); switching.await()
    ok("same user ID with a new account generation during revalidation sends no write",
        switched.writes.isEmpty() && request.phase.value == PlaylistRemovalAttempt.Phase.Changed)

    val disposed = OfflinePlaylistGateway(delayRead = CompletableDeferred())
    val scoped = PlaylistRemovalAttempt(ownConsent)
    launch(start = CoroutineStart.UNDISPATCHED) { scoped.confirm(disposed) }.cancelAndJoin()
    ok("navigation disposal cancels pending read before any write", disposed.writes.isEmpty() &&
        scoped.phase.value == PlaylistRemovalAttempt.Phase.Cancelled)

    val failure = OfflinePlaylistGateway(failWrite = true)
    val failed = PlaylistRemovalAttempt(ownConsent)
    failed.confirm(failure); failed.confirm(failure)
    ok("uncertain high-level outcome performs no automatic retry", failure.reads == 1 &&
        failure.writes == listOf(ownConsent.action to ownConsent.playlistId) && failed.phase.value == PlaylistRemovalAttempt.Phase.Failed)
}
