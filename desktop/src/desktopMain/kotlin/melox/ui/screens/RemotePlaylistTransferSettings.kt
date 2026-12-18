package melox.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import melox.music.migration.*
import melox.provider.local.LocalPlaylist
import java.util.concurrent.atomic.AtomicBoolean

@Composable
internal fun PlaylistTransferHub(exportService: () -> NeteasePlaylistExport = { NeteasePlaylistExport() }, localPane: @Composable () -> Unit) {
    var export by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row {
            TextButton(onClick = { export=false }) { Text(if (!export) "✓ 复制到本地" else "复制到本地") }
            TextButton(onClick = { export=true }, modifier=Modifier.testTag("transfer-open-export")) { Text(if (export) "✓ 复制到网易云" else "复制到网易云") }
        }
        if (export) {
            val service = remember { exportService() }
            NeteaseExportContent(service)
        } else localPane()
    }
}

@Composable
internal fun NeteaseExportContent(service: NeteasePlaylistExport) {
    val scope = rememberCoroutineScope()
    var lists by remember { mutableStateOf(emptyList<LocalPlaylist>()) }
    var cloud by remember { mutableStateOf(emptyList<JellyfinExportChoice>()) }
    var cloudPage by remember { mutableIntStateOf(0) }
    var listPage by remember { mutableIntStateOf(0) }
    var plan by remember { mutableStateOf<ExportPreview?>(null) }
    var receipt by remember { mutableStateOf<ExportReceipt?>(null) }
    var review by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    var stop by remember { mutableStateOf(AtomicBoolean(false)) }
    var message by remember { mutableStateOf("") }
    var page by remember { mutableIntStateOf(0) }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(refresh) {
        try {
            val (items,last)=withContext(Dispatchers.IO) { service.lists() to service.lastReceipt() }
            lists=items; receipt=last; review=last?.let(service::needsReview) ?: false
            if (items.isEmpty() && !review) message="未找到本地歌单，请先在音乐库创建。"
        } catch (_: Exception) { review=true; message="无法读取迁移记录。为避免重复写入，暂不提交。" }
    }
    fun beginRead(status:String, read:suspend ()->Unit) {
        if (busy || saving || review) return
        busy=true; plan=null; page=0; message=status
        job=scope.launch {
            try { read() }
            catch(e:CancellationException){ throw e }
            catch(_:Exception){ message="未能读取。请确认来源及目标的登录状态、网络连接和歌单总数，再重新预览。" }
            finally { busy=false }
        }
    }
    DisposableEffect(Unit) { onDispose { stop.set(true) } }
    Column(Modifier.fillMaxWidth().testTag("transfer-export"),verticalArrangement=Arrangement.spacedBy(6.dp)) {
        Text("本地或 Jellyfin 歌单 → 网易云私密歌单")
        Text("预览会把曲名和首位艺人发送到网易云搜索，不发送文件；只有点击确认才会创建私密歌单。同一首网易云歌曲只添加一次。")
        receipt?.let { r ->
            Text("上次提交：已确认 ${r.confirmed}/${r.total} 首" +
                (r.listId?.let { "，歌单 ID：$it" } ?: "，未取得歌单 ID") + "。")
            if (review) {
                Text("操作已停止或结果尚不确定。请到网易云核实，已成功的不会回滚；不要重复创建。")
                TextButton(enabled=!saving,onClick={
                    runCatching { service.acknowledge(r) }.onSuccess { review=false; plan=null; refresh++ }
                        .onFailure { message="此提交仍在进行，无法解锁。" }
                }) { Text("我已在网易云核实，允许新的预览") }
            }
        }
        if (!review) {
            lists.drop(listPage*8).take(8).forEach { list ->
                TextButton(enabled=!busy && !saving,onClick={
                    beginRead("正在搜索，请稍候…") { plan=service.preview(list); message="" }
                }) { Text("搜索匹配并预览："+list.name) }
            }
            if (lists.size>8) TransferPager(listPage,lists.size,8){listPage=it}
            TextButton(enabled=!busy && !saving, onClick={
                beginRead("正在读取 Jellyfin 歌单列表…") {
                    cloud=emptyList(); cloudPage=0; cloud=service.jellyfinLists()
                    message=if(cloud.isEmpty()) "Jellyfin 没有可读取的歌单。" else ""
                }
            },modifier=Modifier.testTag("transfer-export-jellyfin")) { Text("读取 Jellyfin 歌单（只读）") }
            if (cloud.isNotEmpty()) {
                Text("选择后将整张歌单的曲名和首位艺人发给网易云搜索，不发送 Jellyfin 地址、账号或文件。")
                cloud.drop(cloudPage*8).take(8).forEach { choice ->
                    TextButton(enabled=!busy && !saving,onClick={
                        beginRead("正在读取和匹配…") { plan=service.preview(choice); message="" }
                    }) { Text("预览 Jellyfin："+choice.list.title) }
                }
                if(cloud.size>8) TransferPager(cloudPage,cloud.size,8){cloudPage=it}
            }
        }
        if (busy) TextButton(onClick={job?.cancel(); plan=null; message="已取消预览，未提交。" }) {Text("取消预览")}
        plan?.let { p ->
            Text("${p.plan.name}：共 ${p.plan.rows.size} 项，可添加 ${p.uniqueSongIds.size} 首（已去重），${p.plan.rows.size-p.plan.matched} 项未匹配。")
            p.plan.rows.drop(page*10).take(10).forEach { row ->
                Text((row.local?.let { "已匹配：${it.title}" } ?: "未匹配")+" · "+row.original.title+" / "+row.original.artist)
            }
            if(p.plan.rows.size>10) TransferPager(page,p.plan.rows.size,10) {page=it}
            Button(enabled=p.uniqueSongIds.isNotEmpty() && !busy && !saving && !review && receipt?.operation!=p.plan.operationId,
                onClick={
                    if (saving) return@Button
                    saving=true; message="正在写入；停止会保留已提交部分。"; stop=AtomicBoolean(false)
                    scope.launch {
                        try { receipt=service.submit(p,stop); review=receipt?.let(service::needsReview) ?: false
                            message=if (receipt?.phase==ExportPhase.Done) "网易云已确认。未匹配的行保留在本页。" else "已停止。请核实网易云内的结果。" }
                        catch (e:CancellationException) { throw e }
                        catch (_:Exception) { message="未能继续。请核实上次记录或重新登录。"; refresh++ }
                        finally { saving=false }
                    }
                },modifier=Modifier.testTag("transfer-export-confirm")) {Text("确认在网易云新建私密歌单并添加 ${p.uniqueSongIds.size} 首")}
            if(saving) TextButton(onClick={stop.set(true);message="将于当前请求完成后停止。"}) {Text("停止后续写入")}
            else if(receipt?.operation!=p.plan.operationId) TextButton(onClick={plan=null;message="已取消，未提交。"}) {Text("取消，不写入")}
        }
        if(message.isNotEmpty()) Text(message)
    }
}
