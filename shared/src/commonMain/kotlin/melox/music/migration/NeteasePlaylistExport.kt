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
            .map { TransferTrack(it.id.value, it.title, it.artists.firstOrNull()?.name.orEmpty(), it.durationMs, it.isrc) }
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

sealed interface ExportBatchInput {
    val name: String
    val key: String
    val source: String
    data class Local(val list: LocalPlaylist) : ExportBatchInput {
        override val name get() = list.name
        override val key get() = "local:"+list.id
        override val source get() = "本地"
    }
    data class Jellyfin(val pick: JellyfinExportChoice) : ExportBatchInput {
        override val name get() = pick.list.title
        override val key get() = "jellyfin:"+pick.list.id.value
        override val source get() = "Jellyfin"
    }
}
data class ExportBatchItem(val source: String, val name: String, val preview: ExportPreview?)
data class ExportBatchPreview(val operation: String, val identity: String, val items: List<ExportBatchItem>) {
    val ready = items.count { it.preview?.uniqueSongIds?.isNotEmpty() == true }
}
enum class ExportBatchState { NotStarted, NotMatched, PreviewFailed, Writing, Stopped, Unknown, Done }
data class ExportBatchLine(
    val source: String, val name: String, val operation: String?, val state: ExportBatchState,
    val confirmed: Int, val total: Int, val listId: Long? = null,
)
data class ExportBatchReceipt(val operation: String, val lines: List<ExportBatchLine>)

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
    fun lastBatchReceipt(): ExportBatchReceipt? = synchronized(lock) {
        val raw=prefs.getString("lastBatch",null) ?: return@synchronized null
        val j=JSONObject(raw); val rows=j.getJSONArray("rows")
        ExportBatchReceipt(j.getString("batch"),List(rows.length()){ i ->
            val row=rows.getJSONObject(i)
            ExportBatchLine(row.getString("source"),row.getString("name"),row.optString("op").takeIf(String::isNotEmpty),
                ExportBatchState.valueOf(row.getString("state")),row.getInt("confirmed"),row.getInt("total"),
                row.optLong("list").takeIf{it>0})
        })
    }
    private fun ExportBatchReceipt.encode() = JSONObject().put("batch",operation).put("rows",org.json.JSONArray().apply {
        lines.forEach { row -> put(JSONObject().put("source",row.source).put("name",row.name)
            .put("op",row.operation.orEmpty()).put("state",row.state.name).put("confirmed",row.confirmed)
            .put("total",row.total).put("list",row.listId ?: 0L)) }
    }).toString()
    private fun remember(r: ExportReceipt,batch: String? = null) = synchronized(lock) {
        val receipt = JSONObject().put("op",r.operation).put("phase",r.phase.name).put("list",r.listId ?: 0L)
            .put("confirmed",r.confirmed).put("total",r.total).toString()
        val changes=mutableMapOf("last" to receipt,"seen:"+r.operation to "1")
        if(batch != null) {
            val group=checkNotNull(lastBatchReceipt());check(group.operation==batch)
            val phase=when(r.phase) {
                ExportPhase.Creating,ExportPhase.Adding -> ExportBatchState.Writing
                ExportPhase.Stopped -> ExportBatchState.Stopped
                ExportPhase.Unknown -> ExportBatchState.Unknown
                ExportPhase.Done -> ExportBatchState.Done
            }
            changes["lastBatch"]=group.copy(lines=group.lines.map { row ->
                if(row.operation==r.operation) row.copy(state=phase,confirmed=r.confirmed,listId=r.listId) else row
            }).encode()
        }
        prefs.putValues(changes); r
    }
    fun acknowledge(receipt: ExportReceipt) = synchronized(lock) {
        check(active.isEmpty() && lastReceipt()==receipt)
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
        // One read per submitted query, but recording-code and duration decisions remain per occurrence.
        val catalog=mutableMapOf<Pair<String,String>,List<TransferTrack>>()
        val entries=tracks.map { t ->
            currentCoroutineContext().ensureActive(); checkSessions()
            if (t !in cache) {
                cache[t] = if(t.title.isBlank() || t.artist.isBlank()) null else {
                    val candidates=catalog.getOrPut(t.title to t.artist) {
                        remote.find(t.title,t.artist).filter { (it.key.toLongOrNull() ?: 0L)>0 }
                    }
                    LocalPlaylistTransfer.preview("match",listOf(t),candidates).rows.single().local
                }
            }
            TransferRow(t,cache[t])
        }
        checkSessions()
        return ExportPreview(id,LocalTransferPlan(UUID.randomUUID().toString(),name,entries),binding)
    }

    suspend fun previewBatch(choices: List<ExportBatchInput>): ExportBatchPreview = withContext(Dispatchers.IO) {
        require(choices.size in 1..20 && choices.map {it.key}.distinct().size==choices.size)
        val account=remote.identity()
        val rows=choices.map { choice ->
            ensureActive()
            check(remote.identity()==account) { "网易云账号已变更" }
            val plan=try {
                when(choice) {
                    is ExportBatchInput.Local -> preview(choice.list)
                    is ExportBatchInput.Jellyfin -> preview(choice.pick)
                }
            } catch(e: CancellationException) { throw e }
              catch(_: Exception) { null }
            check(remote.identity()==account && (plan==null || plan.identity==account)) { "网易云账号已变更" }
            ExportBatchItem(choice.source,choice.name,plan)
        }
        ExportBatchPreview(UUID.randomUUID().toString(),account,rows)
    }

    private fun ensureAccount(p: ExportPreview) {
        check(remote.identity()==p.identity); p.sourceBinding?.let(jellyfin::verify)
    }
    private fun checkAvailable() {
        val previous=lastReceipt()
        check(previous==null || !needsReview(previous)) { "请先核对上次提交" }
        check(active.isEmpty()) { "已有迁移正在提交" }
    }

    suspend fun submit(p: ExportPreview, stop: AtomicBoolean): ExportReceipt = withContext(Dispatchers.IO) {
        ensureActive(); require(p.uniqueSongIds.isNotEmpty()); ensureAccount(p)
        val op=p.plan.operationId
        synchronized(lock) {
            checkAvailable()
            check(!prefs.contains("seen:"+op)) { "不能重放同一预览" }
            active.add(op)
        }
        try { write(p,stop,null) } finally { synchronized(lock) { active.remove(op) } }
    }

    /** Reserve every eligible child before the first remote call; old batches and their children never resume. */
    suspend fun submitBatch(
        batch: ExportBatchPreview, stop: AtomicBoolean, onProgress: suspend (ExportBatchReceipt) -> Unit = {},
    ): ExportBatchReceipt = withContext(Dispatchers.IO) {
        ensureActive()
        val inputs=batch.items.mapNotNull { it.preview?.takeIf { t -> t.uniqueSongIds.isNotEmpty() } }
        val ids=inputs.map {it.plan.operationId}
        require(ids.isNotEmpty() && ids.distinct().size==ids.size && batch.operation !in ids)
        check(remote.identity()==batch.identity && inputs.all { it.identity==batch.identity })
        inputs.forEach(::ensureAccount)
        val initial=ExportBatchReceipt(batch.operation,batch.items.map {
            val p=it.preview
            val phase=when {
                p==null -> ExportBatchState.PreviewFailed
                p.uniqueSongIds.isEmpty() -> ExportBatchState.NotMatched
                else -> ExportBatchState.NotStarted
            }
            ExportBatchLine(it.source,it.name,p?.plan?.operationId,phase,0,p?.uniqueSongIds?.size ?: 0)
        })
        synchronized(lock) {
            checkAvailable()
            val seen=(ids+batch.operation).map {"seen:"+it}
            check(seen.none(prefs::contains)) { "不能重放同一批次或其中的旧预览" }
            prefs.putValues(seen.associateWith {"1"} + ("lastBatch" to initial.encode()))
            active.add(batch.operation)
        }
        try {
            onProgress(initial)
            for (p in inputs) {
                ensureActive()
                if(stop.get() || runCatching { ensureAccount(p) }.isFailure) break
                val r=write(p,stop,batch.operation)
                onProgress(checkNotNull(lastBatchReceipt()))
                if(r.phase!=ExportPhase.Done) break
            }
            checkNotNull(lastBatchReceipt())
        } finally { synchronized(lock) { active.remove(batch.operation) } }
    }

    private suspend fun write(p: ExportPreview, stop: AtomicBoolean, batch:String?): ExportReceipt {
        val ids=p.uniqueSongIds
        // Failure to persist before a request is fatal. There is no write or retry without a receipt.
        var r=remember(ExportReceipt(p.plan.operationId,ExportPhase.Creating,null,0,ids.size),batch)
        try {
            if(stop.get()) return remember(r.copy(phase=ExportPhase.Stopped),batch)
            currentCoroutineContext().ensureActive(); ensureAccount(p)
            r=remember(r.copy(listId=remote.createPrivate(p.plan.name,p.identity).also { check(it>0) },phase=ExportPhase.Adding),batch)
            for (song in ids) {
                currentCoroutineContext().ensureActive()
                if (stop.get() || runCatching { ensureAccount(p) }.isFailure)
                    return remember(r.copy(phase=ExportPhase.Stopped),batch)
                remote.appendOnce(requireNotNull(r.listId),song,p.identity)
                r=remember(r.copy(confirmed=r.confirmed+1),batch)
            }
            return remember(r.copy(phase=ExportPhase.Done),batch)
        } catch(e: CancellationException) {
            remember(r.copy(phase=ExportPhase.Unknown),batch); throw e
        } catch (_: Exception) {
            return remember(r.copy(phase=ExportPhase.Unknown),batch)
        }
    }
}
