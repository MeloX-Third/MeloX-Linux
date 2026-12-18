package melox.music.migration

import kotlin.test.*
import kotlinx.coroutines.*
import melox.music.model.*
import melox.music.provider.*
import melox.platform.getPreferences
import melox.provider.local.*

class LocalPlaylistTransferTest {
    private val title = "同一首歌"
    private fun row(key: String, duration: Long?, artist: String = "歌手", name: String = title) =
        TransferTrack(key, name, artist, duration)

    @Test fun exactNormalizedTitleArtistDurationAndTies() {
        val candidates = listOf(row("near",121000),row("far",127000),row("other",120000,"其他"))
        fun keys(vararg from: TransferTrack) = LocalPlaylistTransfer.preview("Test",from.toList(),candidates)
            .rows.map { it.local?.key }
        assertEquals(listOf("near",null,null,"near"),keys(row("a",120000),row("b",116000),row("c",120000,""),row("a",120000)))
        assertNull(LocalPlaylistTransfer.preview("Test",listOf(row("a",null)),candidates).rows.single().local)
        assertNull(LocalPlaylistTransfer.preview("Test",listOf(row("a",120000)),listOf(row("x",119000),row("y",121000))).rows.single().local)
        assertEquals("x",LocalPlaylistTransfer.preview("Test",listOf(row("a",120000,name="Ｓｏｎｇ！")),listOf(row("x",123000,name="song"))).rows.single().local?.key)
    }

    @Test fun previewIsReadOnlyAndCancelledReadNeverWrites() = runBlocking<Unit> {
        val prefs = getPreferences("playlist_transfer_test_" + java.util.UUID.randomUUID())
        val local = LocalMusicRepository(prefs)
        val source = MusicSource.Jellyfin
        val list = MusicPlaylistSummary(MusicResourceId(source,"list"),"synthetic")
        val remote = object : MusicProvider, PlaylistCapability, UserLibraryCapability {
            override val source = MusicSource.Jellyfin
            override val displayName = "fake"
            override val capabilities = setOf(MusicCapability.Library, MusicCapability.Playlists)
            var suspendRead = false
            val started = CompletableDeferred<Unit>()
            override suspend fun accountSummary(): MusicAccountSummary? = null
            override suspend fun userPlaylists(page:Int,pageSize:Int) = MusicPage(listOf(list),1,pageSize,1)
            override suspend fun playlistDetail(playlist:MusicPlaylistSummary,page:Int,pageSize:Int):MusicPlaylistDetail {
                if (suspendRead) { started.complete(Unit); awaitCancellation() }
                val songs = listOf("matched","unmatched","matched").map { name ->
                    MusicTrack(MusicResourceId(source,name),name,listOf(MusicArtistRef(name="A")),durationMs=100000)
                }
                return MusicPlaylistDetail(list,songs,3)
            }
        }
        val transfer = DesktopPlaylistTransfer(MusicProviderRegistry(listOf(remote)),local)
        try {
            local.replaceTracks(listOf(LocalTrackRecord("fixture","file:///not-opened.wav","fixture.wav","matched","A","",100000,"audio/wav",1,1)))
            val selected = transfer.lists(source).single()
            remote.suspendRead = true
            val cancelled = launch { transfer.preview(source, selected) }
            remote.started.await(); cancelled.cancelAndJoin()
            assertTrue(local.playlists().isEmpty())
            remote.suspendRead = false
            val plan = transfer.preview(source, selected)
            assertEquals(listOf("fixture",null,"fixture"),plan.rows.map { it.local?.key }); assertTrue(local.playlists().isEmpty())
            transfer.confirm(plan); transfer.confirm(plan)
            assertEquals(listOf("fixture","fixture"),local.playlists().single().trackKeys)
            local.savePlaylist(local.playlists().single().copy(name="user edit"))
            assertFailsWith<IllegalStateException> { transfer.confirm(plan) }
            assertEquals("user edit",local.playlists().single().name)
            val stale = transfer.preview(source, selected)
            local.replaceTracks(emptyList())
            assertFailsWith<IllegalStateException> { transfer.confirm(stale) }
            assertEquals(1,local.playlists().size)
        } finally { prefs.clear() }
    }
}
