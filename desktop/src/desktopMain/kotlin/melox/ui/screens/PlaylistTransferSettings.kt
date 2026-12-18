package melox.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import melox.music.migration.*

/** Files → playlist transfer. Choosing a source reads only; the preview is never saved automatically. */
@Composable
internal fun <S : Any, P : Any> PlaylistTransferContent(
    sources: List<S>, sourceTitle: (S) -> String, sourceId: (S) -> String, listTitle: (P) -> String,
    load: suspend (S) -> List<P>, prepare: suspend (S, P) -> LocalTransferPlan,
    write: suspend (LocalTransferPlan) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var source by remember { mutableStateOf<S?>(null) }
    var lists by remember { mutableStateOf(emptyList<P>()) }
    var listPage by remember { mutableIntStateOf(0) }
    var preview by remember { mutableStateOf<LocalTransferPlan?>(null) }
    var page by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var finished by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var version by remember { mutableIntStateOf(0) }
    var job by remember { mutableStateOf<Job?>(null) }
    fun runRead(action: suspend () -> Unit) {
        if (busy || saving) return
        val epoch = ++version
        busy = true
        message = ""; preview = null; page = 0; finished = false
        job = scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (version == epoch) message = "读取失败。请确认音源已登录、连接正常后重试。" }
            finally { if (version == epoch) busy = false }
        }
    }
    Column(Modifier.fillMaxWidth().testTag("playlist-transfer"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("将音源歌单复制到本地曲库")
        Text("先在音乐库扫描音乐文件，再选择来源。只匹配已有文件，不下载音乐，也不会修改云端歌单。")
        sources.forEach { choice ->
            TextButton(enabled = !busy && !saving, modifier = Modifier.testTag("transfer-source-"+sourceId(choice)),
                onClick = {
                    source = choice; lists = emptyList(); listPage = 0
                    runRead { lists = load(choice); if (lists.isEmpty()) message = "此来源没有可读取的歌单。" }
                }) { Text(if (choice == source) "✓ "+sourceTitle(choice) else sourceTitle(choice)) }
        }
        if (lists.isNotEmpty()) {
            Text("选择歌单以生成预览")
            lists.drop(listPage * 8).take(8).forEach { playlist ->
                TextButton(enabled = !busy && !saving, onClick = {
                    val selected = source ?: return@TextButton
                    runRead { preview = prepare(selected, playlist) }
                }) { Text(listTitle(playlist)) }
            }
            if (lists.size > 8) TransferPager(listPage, lists.size, 8) { listPage = it }
        }
        if (busy) TextButton(onClick = {
            version++; job?.cancel(); busy = false; preview = null; message = "已取消，未写入。"
        }) { Text("取消读取") }
        preview?.let { plan ->
            Text("${plan.name}：${plan.rows.size} 首；已匹配 ${plan.matched} 首，未匹配 ${plan.rows.size-plan.matched} 首。")
            plan.rows.drop(page * 10).take(10).forEach { row ->
                Text((if (row.local != null) "已匹配 " else "未匹配 ") + row.original.title + " · " + row.original.artist)
            }
            if (plan.rows.size > 10) TransferPager(page, plan.rows.size, 10) { page = it }
            if (!finished) {
                Button(enabled = !busy && !saving && plan.matched > 0, modifier = Modifier.testTag("transfer-confirm"), onClick = {
                    if (saving || finished) return@Button
                    saving = true; message = ""
                    scope.launch {
                        try { write(plan); finished = true; message = "已新建本地歌单；未匹配的曲目仍列在预览中。" }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { message = "未能保存；请检查曲库并重新预览。" }
                        finally { saving = false }
                    }
                }) { Text(if (saving) "正在保存…" else "确认新建本地歌单（${plan.matched} 首）") }
                TextButton(enabled = !saving, modifier = Modifier.testTag("transfer-cancel"), onClick = {
                    preview = null; message = "已取消，未写入。"
                }) { Text("取消，不写入") }
            }
        }
        if (message.isNotEmpty()) Text(message)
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
