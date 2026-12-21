package melox.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import melox.music.migration.*

@Composable
internal fun DesktopPlaylistImport(transfer: DesktopPlaylistTransfer = remember { DesktopPlaylistTransfer() }) {
    val revisions = transfer.sourceRevisions.mapValues { (_, flow) -> flow.collectAsState().value }
    PlaylistTransferContent(
        transfer.sources, { it.displayName }, { it.storageValue }, { it.title },
        transfer::lists, transfer::previewReview, transfer::confirm,
        observedRevisions = revisions, currentRevision = transfer::sourceRevision,
    )
}

/** Files → playlist transfer. Choosing a source reads only; the preview is never saved automatically. */
@Composable
internal fun <S : Any, P : Any> PlaylistTransferContent(
    sources: List<S>, sourceTitle: (S) -> String, sourceId: (S) -> String, listTitle: (P) -> String,
    load: suspend (S) -> List<P>, prepare: suspend (S, P) -> DesktopTransferReview,
    write: suspend (LocalTransferPlan) -> Unit,
    observedRevisions: Map<S, Long> = emptyMap(),
    currentRevision: (S) -> Long = { observedRevisions[it] ?: 0L },
) {
    val scope = rememberCoroutineScope()
    val liveSources by rememberUpdatedState(sources.toSet())
    val liveRevision by rememberUpdatedState(currentRevision)
    val epoch = remember { TransferReadEpoch<S>() }
    var source by remember { mutableStateOf<S?>(null) }
    var sourceRevision by remember { mutableLongStateOf(0L) }
    var lists by remember { mutableStateOf(emptyList<P>()) }
    var listPage by remember { mutableIntStateOf(0) }
    var preview by remember { mutableStateOf<DesktopTransferReview?>(null) }
    var previewTicket by remember { mutableStateOf<TransferReadEpoch.Ticket<S>?>(null) }
    var page by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var finished by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var job by remember { mutableStateOf<Job?>(null) }

    fun resetPreview() {
        preview = null
        previewTicket = null
        page = 0
        finished = false
    }

    fun invalidateRead() {
        epoch.invalidate()
        job?.cancel()
        job = null
        busy = false
        resetPreview()
    }

    fun canPublish(ticket: TransferReadEpoch.Ticket<S>) =
        epoch.canPublish(ticket, source, liveSources, liveRevision(ticket.source))

    fun <T> runRead(choice: S, action: suspend () -> T, publish: (T, TransferReadEpoch.Ticket<S>) -> Unit) {
        if (saving || choice !in liveSources) return
        invalidateRead()
        val ticket = epoch.begin(choice, sourceRevision)
        busy = true
        message = ""
        job = scope.launch {
            try {
                val result = action()
                ensureActive()
                if (canPublish(ticket)) publish(result, ticket)
            } catch (e: CancellationException) {
                throw e
            } catch (proof: PlaylistReadProofException) {
                if (canPublish(ticket)) message = proof.message.orEmpty()
            } catch (_: Exception) {
                if (canPublish(ticket)) message = "读取失败。请确认音源已登录、连接正常后重试。"
            } finally {
                if (epoch.isCurrent(ticket)) { busy = false; job = null }
            }
        }
    }

    LaunchedEffect(source, sources, source?.let(observedRevisions::get)) {
        val selected = source ?: return@LaunchedEffect
        if (selected !in liveSources || sourceRevision != liveRevision(selected)) {
            invalidateRead()
            source = null
            lists = emptyList()
            listPage = 0
            message = "来源已移除或账号已变更，请重新选择。旧预览已取消。"
        }
    }
    Column(Modifier.fillMaxWidth().testTag("playlist-transfer"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("将音源歌单复制到本地曲库")
        Text("先在音乐库扫描音乐文件，再选择来源。只匹配已有文件，不下载音乐，也不会修改云端歌单。")
        sources.forEach { choice ->
            TextButton(enabled = !saving && (!busy || source != choice), modifier = Modifier.testTag("transfer-source-" + sourceId(choice)),
                onClick = {
                    if (saving || choice !in liveSources || (busy && source == choice)) return@TextButton
                    source = choice
                    sourceRevision = liveRevision(choice)
                    lists = emptyList()
                    listPage = 0
                    runRead(choice, { load(choice) }) { loaded, _ ->
                        lists = loaded
                        if (loaded.isEmpty()) message = "此来源没有可读取的歌单。"
                    }
                }) { Text(if (choice == source) "✓ " + sourceTitle(choice) else sourceTitle(choice)) }
        }
        if (lists.isNotEmpty()) {
            Text("选择歌单以生成预览")
            lists.drop(listPage * 8).take(8).forEach { playlist ->
                TextButton(enabled = !busy && !saving, onClick = {
                    val selected = source ?: return@TextButton
                    if (sourceRevision != liveRevision(selected) || selected !in liveSources) return@TextButton
                    runRead(selected, { prepare(selected, playlist) }) { plan, ticket ->
                        preview = plan
                        previewTicket = ticket
                    }
                }) { Text(listTitle(playlist)) }
            }
            if (lists.size > 8) TransferPager(listPage, lists.size, 8) { listPage = it }
        }
        if (busy) TextButton(onClick = {
            invalidateRead()
            message = "已取消，未写入。"
        }, modifier = Modifier.testTag("transfer-cancel-read")) { Text("取消读取") }
        preview?.let { review ->
            val plan = review.verifiedPlan
            Text("${review.name}：${review.rows.size} 首；已匹配 ${review.matched} 首，未匹配 ${review.rows.size-review.matched} 首。",
                Modifier.testTag("transfer-preview-result"))
            if (plan == null) Text("只读预览：无法确认已读取整张歌单。不能保存这份预览。",
                Modifier.testTag("transfer-preview-unverified"))
            review.rows.drop(page * 10).take(10).forEach { row ->
                Text((if (row.local != null) "已匹配 " else "未匹配 ") + row.original.title + " · " + row.original.artist)
            }
            if (review.rows.size > 10) TransferPager(page, review.rows.size, 10) { page = it }
            if (!finished && plan != null) {
                Button(enabled = !busy && !saving && plan.matched > 0 && previewTicket?.let(::canPublish) == true,
                    modifier = Modifier.testTag("transfer-confirm"), onClick = {
                    val ticket = previewTicket ?: return@Button
                    if (saving || finished || !canPublish(ticket)) return@Button
                    saving = true; message = ""
                    scope.launch {
                        try {
                            if (!canPublish(ticket)) return@launch
                            write(plan)
                            if (canPublish(ticket)) {
                                finished = true
                                message = "已新建本地歌单；未匹配的曲目仍列在预览中。"
                            }
                        }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { if (canPublish(ticket)) message = "未能保存；请检查曲库并重新预览。" }
                        finally { saving = false }
                    }
                }) { Text(if (saving) "正在保存…" else "确认新建本地歌单（${plan.matched} 首）") }
            }
            if (!finished) TextButton(enabled = !saving, modifier = Modifier.testTag("transfer-cancel"), onClick = {
                invalidateRead()
                message = "已取消，未写入。"
            }) { Text("取消，不写入") }
        }
        if (message.isNotEmpty()) Text(message, Modifier.testTag("transfer-read-feedback"))
    }
}

@Composable
internal fun TransferPager(page: Int, size: Int, perPage: Int, select: (Int) -> Unit) {
    Row {
        TextButton(enabled = page > 0, onClick = { select(page-1) }) { Text("上页") }
        Text("${page+1} / ${(size+perPage-1)/perPage}")
        TextButton(enabled = (page+1)*perPage < size, onClick = { select(page+1) }) { Text("下页") }
    }
}
