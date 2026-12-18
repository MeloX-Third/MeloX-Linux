package melox.music.migration

import kotlinx.coroutines.*
import melox.account.NeteaseSessionStore
import melox.network.NeteaseMusicOperationsClient
import melox.provider.netease.NeteaseProvider
import melox.music.model.TrackAvailability
import melox.platform.MeloXPreferences
import melox.platform.getPreferences
import melox.provider.local.LocalMusicRepository
import melox.provider.local.LocalPlaylist
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Constructors and preview must never write to the account. Implementations return only acknowledgments. */
interface PrivatePlaylistDestination {
    fun identity(): String
    suspend fun find(title: String, artist: String): List<TransferTrack>
    suspend fun createPrivate(name: String, identity: String): Long
    suspend fun appendOnce(playlist: Long, song: Long, identity: String)
}

internal class NeteasePrivateDestination(
    private val currentCookie: () -> String = NeteaseSessionStore::readCookie,
    private val client: okhttp3.OkHttpClient = melox.network.MeloXHttpClient.shared,
) : PrivatePlaylistDestination {
    private fun cookie() = currentCookie().also {
        check(NeteaseSessionStore.containsMusicU(it)) { "请先登录网易云音乐" }
    }
    private fun tag(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        .joinToString("") { "%02x".format(it) }
    override fun identity() = tag(cookie())
    override suspend fun find(title: String, artist: String) =
        NeteaseProvider(cookieProvider = ::cookie, httpClient = client).searchSongs("$title $artist", pageSize = 20).items
            .filter { it.availability == TrackAvailability.Playable || it.availability == TrackAvailability.Unknown }
            .map { TransferTrack(it.id.value, it.title, it.artists.firstOrNull()?.name.orEmpty(), it.durationMs) }
    private fun mutations(session: String): NeteaseMusicOperationsClient {
        // Each request rechecks the account session against the one reviewed. Never log or persist the cookie.
        val transport = client.newBuilder()
            .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false)
            .addInterceptor { chain ->
                val original = chain.request()
                val body = original.body
                if (body == null) chain.proceed(original) else {
                    val once = object : okhttp3.RequestBody() {
                        override fun contentType() = body.contentType()
                        override fun contentLength() = body.contentLength()
                        override fun writeTo(sink: okio.BufferedSink) = body.writeTo(sink)
                        override fun isOneShot() = true
                    }
                    chain.proceed(original.newBuilder().method(original.method, once).build())
                }
            }.build()
        return NeteaseMusicOperationsClient({ cookie().also { check(tag(it)==session) { "账号已变更" } } }, transport)
    }
    override suspend fun createPrivate(name: String, identity: String): Long =
        mutations(identity).createPlaylist(name, privatePlaylist = true).id
    override suspend fun appendOnce(playlist: Long, song: Long, identity: String) =
        mutations(identity).addSongToPlaylistOnce(song, playlist)
}

data class ExportPreview(val identity: String, val plan: LocalTransferPlan, val sourceBinding: String? = null) {
    val uniqueSongIds = plan.rows.mapNotNull { it.local?.key?.toLongOrNull()?.takeIf { id -> id > 0L } }.distinct()
}
enum class ExportPhase { Creating, Adding, Stopped, Unknown, Done }
data class ExportReceipt(val operation: String, val phase: ExportPhase, val listId: Long?, val confirmed: Int, val total: Int) {
    val unresolved get() = phase != ExportPhase.Done
}

/** Write-ahead receipt: never replay an uncertain write, not even after a restart. No auth or track metadata stored. */
class NeteasePlaylistExport(
    private val remote: PrivatePlaylistDestination = NeteasePrivateDestination(),
    private val files: LocalMusicRepository = LocalMusicRepository(),
    private val prefs: MeloXPreferences = getPreferences("melox_playlist_export_receipt"),
    private val jellyfin: JellyfinExportSource = JellyfinExportSource(),
) {
    private companion object { val lock = Any(); val active = mutableSetOf<String>() }
    fun lists() = files.playlists()
    fun lastReceipt(): ExportReceipt? = synchronized(lock) {
        val raw = prefs.getString("last", null) ?: return@synchronized null
        val j = JSONObject(raw)
        ExportReceipt(j.getString("op"),ExportPhase.valueOf(j.getString("phase")),j.optLong("list",0L).takeIf { it>0 },
            j.getInt("confirmed"),j.getInt("total"))
    }
    private fun remember(r: ExportReceipt) = synchronized(lock) {
        val receipt = JSONObject().put("op",r.operation).put("phase",r.phase.name).put("list",r.listId ?: 0L)
            .put("confirmed",r.confirmed).put("total",r.total).toString()
        prefs.putValues(mapOf("last" to receipt, "seen:"+r.operation to "1")); r
    }
    fun acknowledge(receipt: ExportReceipt) = synchronized(lock) {
        check(receipt.operation !in active && lastReceipt()==receipt)
        // Retain the operation ID even after acknowledgment: replaying this old preview remains impossible.
        prefs.putString("ack",receipt.operation)
    }
    fun needsReview(r: ExportReceipt) = r.unresolved && prefs.getString("ack",null)!=r.operation

    suspend fun preview(list: LocalPlaylist): ExportPreview = withContext(Dispatchers.IO) {
        val id = remote.identity()
        val current = files.playlists().singleOrNull { it.id == list.id } ?: error("本地歌单已移除")
        require(current == list) { "本地歌单已修改" }
        val index = files.tracks().associateBy { it.fileKey }
        val source = current.trackKeys.map { key -> index[key]?.let { item ->
            TransferTrack(key,item.title,item.artist.substringBefore(" / "),item.durationMs)
        } ?: TransferTrack(key,"本地条目已移除","",null) }
        match(current.name,source,id,null)
    }

    suspend fun jellyfinLists() = jellyfin.lists()

    suspend fun preview(choice: JellyfinExportChoice): ExportPreview = withContext(Dispatchers.IO) {
        val id=remote.identity()
        val tracks=jellyfin.tracks(choice)
        match(choice.list.title,tracks,id,choice.sourceBinding)
    }

    private suspend fun match(name:String, tracks:List<TransferTrack>, id:String, binding:String?): ExportPreview {
        fun checkSessions() { check(id==remote.identity()) { "网易云账号已变更" }; binding?.let(jellyfin::verify) }
        val cache=mutableMapOf<TransferTrack,TransferTrack?>()
        val entries=tracks.map { t ->
            currentCoroutineContext().ensureActive(); checkSessions()
            if (t !in cache) {
                cache[t] = if(t.title.isBlank() || t.artist.isBlank()) null else {
                    val candidates=remote.find(t.title,t.artist).filter { (it.key.toLongOrNull() ?: 0L)>0 }
                    LocalPlaylistTransfer.preview("match",listOf(t),candidates).rows.single().local
                }
            }
            TransferRow(t,cache[t])
        }
        checkSessions()
        return ExportPreview(id,LocalTransferPlan(UUID.randomUUID().toString(),name,entries),binding)
    }

    suspend fun submit(p: ExportPreview, stop: AtomicBoolean): ExportReceipt = withContext(Dispatchers.IO) {
        ensureActive()
        val ids=p.uniqueSongIds
        require(ids.isNotEmpty())
        check(remote.identity()==p.identity); p.sourceBinding?.let(jellyfin::verify)
        var r=ExportReceipt(p.plan.operationId,ExportPhase.Creating,null,0,ids.size)
        synchronized(lock) {
            val previous=lastReceipt()
            check(!prefs.contains("seen:"+r.operation) && (previous == null || !needsReview(previous))) { "请先核对上次提交，不能重放同一预览" }
            check(active.isEmpty()) { "已有迁移正在提交" }
            remember(r); active.add(r.operation)
        }
        try {
            if (stop.get()) return@withContext remember(r.copy(phase=ExportPhase.Stopped))
            r=remember(r.copy(listId=remote.createPrivate(p.plan.name,p.identity).also { check(it>0) },phase=ExportPhase.Adding))
            for (song in ids) {
                ensureActive()
                if (stop.get() || remote.identity()!=p.identity) return@withContext remember(r.copy(phase=ExportPhase.Stopped))
                if (p.sourceBinding != null && runCatching { jellyfin.verify(p.sourceBinding) }.isFailure)
                    return@withContext remember(r.copy(phase=ExportPhase.Stopped))
                remote.appendOnce(requireNotNull(r.listId),song,p.identity)
                r=remember(r.copy(confirmed=r.confirmed+1))
            }
            remember(r.copy(phase=ExportPhase.Done))
        } catch(e: CancellationException) {
            remember(r.copy(phase=ExportPhase.Unknown)); throw e
        } catch (_: Exception) {
            // May have succeeded despite a missing acknowledgement; do not retry or delete the destination.
            remember(r.copy(phase=ExportPhase.Unknown))
        } finally { synchronized(lock) { active.remove(r.operation) } }
    }
}
