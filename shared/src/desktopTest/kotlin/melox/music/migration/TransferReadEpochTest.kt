package melox.music.migration

import kotlinx.coroutines.*
import melox.music.model.*
import melox.music.provider.*
import melox.provider.jellyfin.JellyfinSessionStore
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.test.*

class TransferReadEpochTest {
    private val sources = setOf("slow", "fast")

    @Test fun validSourceAndAccountCanPublish() {
        val gate = TransferReadEpoch<String>()
        val ticket = gate.begin("slow", 17)
        assertTrue(gate.canPublish(ticket, "slow", sources, 17))
    }

    @Test fun selectingNewSourceRejectsOldSuccessAndKeepsNew() = runBlocking {
        val gate = TransferReadEpoch<String>()
        val ready = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val former = gate.begin("slow", 1)
        val late = async {
            ready.complete(Unit)
            finish.await() // fake uncooperative provider may finish after a new selection exists
            gate.canPublish(former, "fast", sources, 1)
        }
        ready.await()
        val current = gate.begin("fast", 1)
        finish.complete(Unit)
        assertFalse(late.await())
        assertTrue(gate.canPublish(current, "fast", sources, 1))
    }

    @Test fun deselectRemoveLogoutAndBackToSameSourceAllInvalidateOldPreview() {
        val gate = TransferReadEpoch<String>()
        val ticket = gate.begin("slow", 1)
        assertFalse(gate.canPublish(ticket, null, sources, 1))
        assertFalse(gate.canPublish(ticket, "slow", setOf("fast"), 1))
        assertFalse(gate.canPublish(ticket, "slow", sources, 2))
        gate.invalidate()
        val revisit = gate.begin("slow", 1)
        assertFalse(gate.canPublish(ticket, "slow", sources, 1))
        assertTrue(gate.canPublish(revisit, "slow", sources, 1))
    }

    @Test fun serviceDiscardsStalePageAndDoesNotReadAnotherAfterSessionRevision() = runBlocking {
        val source = MusicSource.Jellyfin
        val release = CompletableDeferred<kotlin.coroutines.Continuation<MusicPage<MusicPlaylistSummary>>>()
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val fake = object : MusicProvider, UserLibraryCapability, PlaylistCapability {
            override val source = source
            override val displayName = "Offline Jellyfin fixture"
            override val capabilities = setOf(MusicCapability.Library, MusicCapability.Playlists)
            override suspend fun accountSummary(): MusicAccountSummary? = null
            override suspend fun userPlaylists(page: Int, pageSize: Int): MusicPage<MusicPlaylistSummary> {
                check(page == 1)
                calls.incrementAndGet()
                return suspendCoroutine { release.complete(it) }
            }
            override suspend fun playlistDetail(playlist: MusicPlaylistSummary, page: Int, pageSize: Int): MusicPlaylistDetail =
                error("Should only attempt playlist list")
        }
        val transfer = DesktopPlaylistTransfer(registry = MusicProviderRegistry(listOf(fake)))
        val read = async { transfer.lists(source) }
        val sessionPage = withTimeout(4_000) { release.await() }
        // Synthetic, isolated configuration only: there is no actual account or request.
        JellyfinSessionStore.clear()
        sessionPage.resume(MusicPage(
            items = listOf(MusicPlaylistSummary(MusicResourceId(source, "old-list"), "Old list")),
            page = 1, pageSize = 50, total = 51,
        ))
        assertFailsWith<CancellationException> { read.await() }
        assertEquals(1, calls.get())
    }
}
