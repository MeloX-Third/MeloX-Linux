package melox.music.migration

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import melox.music.model.MusicPlaylistSummary
import melox.music.model.MusicSource
import melox.music.provider.MusicProviderRegistry
import melox.provider.jellyfin.JellyfinProvider
import melox.provider.jellyfin.JellyfinSession
import melox.provider.jellyfin.JellyfinSessionStore
import okhttp3.OkHttpClient
import java.security.MessageDigest

data class JellyfinExportChoice(val sourceBinding: String, val list: MusicPlaylistSummary)

/** Read-only adapter. Neither source server credentials, paths, IDs nor artwork are sent to the destination. */
class JellyfinExportSource(
    private val session: () -> JellyfinSession = JellyfinSessionStore::read,
    private val http: OkHttpClient = melox.network.MeloXHttpClient.shared,
) {
    private fun bind(s: JellyfinSession): String {
        check(s.isLoggedIn) { "请先登录 Jellyfin" }
        val digest = MessageDigest.getInstance("SHA-256")
        for (v in listOf(s.baseUrl,s.serverId,s.userId,s.accessToken)) {
            val bytes=v.toByteArray(Charsets.UTF_8)
            digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array()); digest.update(bytes)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
    fun verify(binding: String) { check(bind(session()) == binding) { "Jellyfin 账号或服务器已变更" } }
    private fun reader(binding: String): DesktopPlaylistTransfer {
        val source=JellyfinProvider({session().also { check(bind(it)==binding) { "Jellyfin 账号或服务器已变更" } }},http)
        return DesktopPlaylistTransfer(MusicProviderRegistry(listOf(source)))
    }
    suspend fun lists(): List<JellyfinExportChoice> = withContext(Dispatchers.IO) {
        val binding=bind(session())
        reader(binding).lists(MusicSource.Jellyfin).map { JellyfinExportChoice(binding,it) }.also { verify(binding) }
    }
    suspend fun tracks(choice: JellyfinExportChoice): List<TransferTrack> = withContext(Dispatchers.IO) {
        check(choice.list.id.source==MusicSource.Jellyfin); verify(choice.sourceBinding)
        reader(choice.sourceBinding).readTracks(MusicSource.Jellyfin,choice.list).also { rows ->
            verify(choice.sourceBinding)
            // Some older readers represent a missing ChildCount as zero; page total checks still run.
            choice.list.trackCount?.takeIf { it>0 }?.let { check(rows.size==it) { "歌单数量变化，请重新读取" } }
        }
    }
}
