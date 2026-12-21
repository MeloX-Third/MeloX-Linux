package melox.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import melox.music.migration.*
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
    val scope=rememberCoroutineScope()
    var local by remember { mutableStateOf(emptyList<ExportBatchInput.Local>()) }
    var cloud by remember { mutableStateOf(emptyList<ExportBatchInput.Jellyfin>()) }
    var chosen by remember { mutableStateOf(emptyList<ExportBatchInput>()) }
    var localPage by remember { mutableIntStateOf(0) }
    var cloudPage by remember { mutableIntStateOf(0) }
    var preview by remember { mutableStateOf<ExportBatchPreview?>(null) }
    var details by remember { mutableIntStateOf(0) }
    var page by remember { mutableIntStateOf(0) }
    var receipt by remember { mutableStateOf<ExportReceipt?>(null) }
    var result by remember { mutableStateOf<ExportBatchReceipt?>(null) }
    var resultPage by remember { mutableIntStateOf(0) }
    var review by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    var stop by remember { mutableStateOf(AtomicBoolean(false)) }
    var message by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    var consumed by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(refresh) {
        try {
            withContext(Dispatchers.IO) { Triple(service.lists(),service.lastReceipt(),service.lastBatchReceipt()) }.let { (items,last,batch) ->
                local=items.map { ExportBatchInput.Local(it) }; receipt=last; result=batch
                review=last?.let(service::needsReview) ?: false
            }
        } catch(e: CancellationException) { throw e }
          catch(_: Exception) { review=true; message="无法读取迁移记录。为避免重复写入，暂不提交。" }
    }
    fun beginRead(status:String, read:suspend ()->Unit) {
        if(busy || saving || review) return
        busy=true; message=status
        job=scope.launch {
            try { read() }
            catch(e:CancellationException) { throw e }
            catch(_:Exception) { message="未能读取。请确认来源及目标的登录状态、网络连接和歌单总数，再重新预览。" }
            finally { busy=false }
        }
    }
    fun toggle(input:ExportBatchInput) {
        chosen=if(chosen.any {it.key==input.key}) chosen.filterNot {it.key==input.key}
            else if(chosen.size<20) chosen+input else chosen
    }
    DisposableEffect(Unit) { onDispose { stop.set(true) } }
    Column(Modifier.fillMaxWidth().testTag("transfer-export"),verticalArrangement=Arrangement.spacedBy(6.dp)) {
        Text("本地或 Jellyfin 歌单 → 网易云私密歌单")
        Text("预览只把曲名和首位艺人发送到网易云搜索，不发送文件、Jellyfin 地址或账号。确认后才逐张创建，每张单独去重。")
        if(result==null) receipt?.let { r ->
            Text("上次提交：已确认 ${r.confirmed}/${r.total} 首" +
                (r.listId?.let { "，歌单 ID：$it" } ?: "，未取得歌单 ID") + "。")
        }
        if(review) {
            val id=receipt?.listId?.let { "（歌单 ID：$it）" }.orEmpty()
            Text("有一张歌单尚待核实$id。成功的不会回滚，未开始的不自动恢复；请先到网易云核实，不要重复创建。")
            receipt?.let { r ->
                TextButton(enabled=!saving,onClick={
                    busy=true
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { service.acknowledge(r) }
                            review=false; preview=null; chosen=emptyList(); refresh++
                            message="仅解锁新预览，旧批次不会重放。"
                        } catch(e:CancellationException) { throw e }
                          catch(_:Exception) { message="此提交仍在进行或收据已变化，无法解锁。" }
                        finally { busy=false }
                    }
                }) { Text("我已在网易云核实，允许新的预览") }
            }
        }
        result?.let { batch ->
            Text("最近批次：${batch.lines.count {it.state==ExportBatchState.Done}}/${batch.lines.size} 张已完成。")
            batch.lines.drop(resultPage*5).take(5).forEach { line ->
                val status=when(line.state) {
                    ExportBatchState.NotStarted -> "未开始"
                    ExportBatchState.NotMatched -> "无匹配"
                    ExportBatchState.PreviewFailed -> "预览失败"
                    ExportBatchState.Writing -> if(saving) "正在处理" else "结果待核实"
                    ExportBatchState.Stopped -> "已停止，需核实"
                    ExportBatchState.Unknown -> "结果不确定"
                    ExportBatchState.Done -> "已完成"
                }
                val id=line.listId?.let { " · ID $it" }.orEmpty()
                Text("${line.source} · ${line.name}：$status，${line.confirmed}/${line.total} 首$id")
            }
            if(batch.lines.size>5) TransferPager(resultPage,batch.lines.size,5){resultPage=it}
        }
        if(preview==null && !review) {
            Text("已选 ${chosen.size}/20 张，可混选本地和 Jellyfin。")
            if(local.isEmpty()) Text("没有本地歌单，也可读取 Jellyfin。")
            local.drop(localPage*8).take(8).forEach { row ->
                ExportChoiceRow(row,chosen.any {it.key==row.key},!busy && !saving,::toggle)
            }
            if(local.size>8) TransferPager(localPage,local.size,8){localPage=it}
            TextButton(enabled=!busy && !saving,onClick={
                beginRead("正在读取 Jellyfin 歌单列表…") {
                    chosen=chosen.filterNot {it is ExportBatchInput.Jellyfin}
                    cloud=emptyList(); cloudPage=0; cloud=service.jellyfinLists().map { ExportBatchInput.Jellyfin(it) }
                    message=if(cloud.isEmpty()) "Jellyfin 没有可读取的歌单。" else ""
                }
            },modifier=Modifier.testTag("transfer-export-jellyfin")) { Text("读取 Jellyfin 歌单（只读）") }
            cloud.drop(cloudPage*8).take(8).forEach { row ->
                ExportChoiceRow(row,chosen.any {it.key==row.key},!busy && !saving,::toggle)
            }
            if(cloud.size>8) TransferPager(cloudPage,cloud.size,8){cloudPage=it}
            Button(enabled=chosen.isNotEmpty() && !busy && !saving,onClick={
                val inputs=chosen.toList()
                beginRead("正在预览 ${inputs.size} 张歌单…") {
                    preview=service.previewBatch(inputs); details=0; page=0; message=""
                }
            },modifier=Modifier.testTag("transfer-export-preview-batch")) { Text("预览已选 ${chosen.size} 张歌单") }
        }
        if(busy && !review) TextButton(onClick={job?.cancel(); message="已取消预览，未提交。" }) { Text("取消读取／预览") }
        preview?.let { batch ->
            Text("待核对：${batch.ready}/${batch.items.size} 张可提交。预览失败、无匹配的不会创建。")
            batch.items[details].let { row ->
                Text("${row.source} · ${row.name}")
                if(batch.items.size>1) TransferPager(details,batch.items.size,1){details=it;page=0}
                val p=row.preview
                if(p==null) Text("预览失败，不写入。") else {
                    Text("共 ${p.plan.rows.size} 项，可添加 ${p.uniqueSongIds.size} 首（已去重），${p.plan.rows.size-p.plan.matched} 项未匹配。")
                    p.plan.rows.drop(page*5).take(5).forEach { item ->
                        Text((item.local?.let { "已匹配：${it.title}" } ?: "未匹配")+" · "+item.original.title+" / "+item.original.artist)
                    }
                    if(p.plan.rows.size>5) TransferPager(page,p.plan.rows.size,5){page=it}
                }
            }
            if(saving) TextButton(onClick={stop.set(true); message="将于当前请求完成后停止。"}) { Text("停止后续写入") }
            else {
                Button(enabled=batch.ready>0 && !busy && !review && consumed!=batch.operation && result?.operation!=batch.operation,onClick={
                    if(saving) return@Button
                    saving=true; consumed=batch.operation; stop=AtomicBoolean(false); resultPage=0
                    message="正在提交。停止会保留已提交部分。"
                    scope.launch {
                        try {
                            result=service.submitBatch(batch,stop) { progress -> withContext(Dispatchers.Main) { result=progress } }
                            message=if (result?.lines?.count {it.state==ExportBatchState.Done}==batch.ready) "批次完成；未匹配保留在预览中。"
                                else "已停止处理后续歌单；请逐张检查结果。"
                        } catch(e:CancellationException) { throw e }
                          catch(_:Exception) { message="未能继续。请核实结果或重新登录后新建预览。" }
                        finally { saving=false; refresh++ }
                    }
                },modifier=Modifier.testTag("transfer-export-confirm")) { Text("确认在网易云新建 ${batch.ready} 张私密歌单") }
                if(consumed==batch.operation || result?.operation==batch.operation) {
                    TextButton(enabled=!review,onClick={preview=null;chosen=emptyList();message=""}) { Text("清空选择，开始新批次") }
                } else TextButton(onClick={preview=null;message="已取消，未提交。"}) { Text("返回选择，不写入") }
            }
        }
        if(message.isNotEmpty()) Text(message)
    }
}

@Composable
private fun ExportChoiceRow(row:ExportBatchInput,selected:Boolean,enabled:Boolean,toggle:(ExportBatchInput)->Unit) {
    Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
        Checkbox(checked=selected,enabled=enabled,onCheckedChange={toggle(row)},modifier=Modifier.testTag("export-pick-"+row.key))
        TextButton(enabled=enabled,onClick={toggle(row)}) { Text("${row.source} · ${row.name}") }
    }
}
