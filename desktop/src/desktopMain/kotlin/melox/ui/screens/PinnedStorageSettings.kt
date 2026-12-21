package melox.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import melox.audio.MusicQuality
import melox.download.MeloXDownloadStore
import melox.platform.*
import melox.settings.MeloXSettingsPreferences
import melox.ui.foundation.*
import melox.ui.legal.pinnedString
import java.io.File

private data class StorageUsage(val downloads: Long = 0, val network: Long = 0, val playback: Long = 0,
    val temporary: Long = 0, val local: Long = 0, val total: Long = 0, val available: Long = 0,
    val unavailableDownloads: Boolean = false) {
    val managed get() = downloads + network + playback + temporary + local
    val reclaimable get() = network + playback + temporary
}

internal fun settingsFormatBytes(bytes: Long) = when {
    bytes >= 1024L * 1024 * 1024 -> "%.2f GB".format(bytes / 1073741824.0)
    bytes >= 1024L * 1024 -> "%.1f MB".format(bytes / 1048576.0)
    bytes >= 1024L -> "%.1f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}

private fun File.treeBytes(): Long {
    val root = toPath().toAbsolutePath().normalize()
    // Existing class-specific counts. Avoid redirected parents, and prune directory junctions as
    // well as symlinks: some providers may report junctions as directories even without FOLLOW_LINKS.
    if (!DesktopDownloadedAudioUsage.isOwnedDirectory(requireNotNull(root.parent))) return 0L
    if (!java.nio.file.Files.exists(root, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return 0L
    var bytes = 0L
    java.nio.file.Files.walkFileTree(root, object : java.nio.file.SimpleFileVisitor<java.nio.file.Path>() {
        override fun preVisitDirectory(dir: java.nio.file.Path, attrs: java.nio.file.attribute.BasicFileAttributes) =
            if (attrs.isSymbolicLink || dir.toRealPath() != dir) java.nio.file.FileVisitResult.SKIP_SUBTREE
            else java.nio.file.FileVisitResult.CONTINUE

        override fun visitFile(file: java.nio.file.Path, attrs: java.nio.file.attribute.BasicFileAttributes): java.nio.file.FileVisitResult {
            if (attrs.isRegularFile && !attrs.isSymbolicLink) bytes += attrs.size()
            return java.nio.file.FileVisitResult.CONTINUE
        }
    })
    return bytes
}

@Composable
internal fun PinnedStorageSettings() {
    val downloads = remember { MeloXDownloadStore.instance() }
    val data = remember { File(meloXDataDir()) }
    val cache = remember(data) { File(data, "cache") }
    var usage by remember { mutableStateOf(StorageUsage()) }
    var loading by remember { mutableStateOf(true) }
    var message by remember { mutableStateOf<String?>(null) }
    var temporaryResult by remember { mutableStateOf<String?>(null) }
    var clearingTemporary by remember { mutableStateOf(false) }
    var confirmation by remember { mutableStateOf<String?>(null) }
    var autoCache by remember { mutableStateOf(getPreferences("melox_downloads").getBoolean("downloads_auto_cache", false)) }
    var threshold by remember { mutableIntStateOf(getPreferences("melox_downloads").getInt("downloads_auto_cache_threshold", 3)) }
    var quality by remember { mutableStateOf(getPreferences("melox_downloads").getString("downloads_auto_cache_quality", "Standard") ?: "Standard") }
    val scope = rememberCoroutineScope()
    var refreshRequest by remember { mutableStateOf(0L) }
    fun requestRefresh() { refreshRequest++ }
    // Snapshot the live legacy records on the UI thread; provider completion is read
    // from its committed local index on entry and explicit refresh, without starting its jobs.
    val legacyAudioEntries = downloads.downloads.map { DesktopDownloadedAudioUsage.native(it.song.id, it.fileName) }
    LaunchedEffect(legacyAudioEntries, refreshRequest) {
        loading = true
        try {
            usage = withContext(Dispatchers.IO) {
                val audio = DesktopDownloadedAudioUsage.measureCompleted(data.toPath(), legacyAudioEntries)
                StorageUsage(audio.bytes, listOf("melox_http", "image_cache", "coil3_disk_cache").sumOf { File(cache, it).treeBytes() },
                    File(cache, "melox_media").treeBytes(), File(cache, "automix_analysis").treeBytes(),
                    listOf("automix_analysis_index.json", "automix_analysis", "netease_library_cache").sumOf { File(data, it).treeBytes() },
                    data.totalSpace, data.usableSpace, audio.unavailable > 0 || audio.providerIndexUnreadable)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            message = failure.message
        } finally {
            if (currentCoroutineContext().isActive) loading = false
        }
    }
    DesktopNetworkUsageSettings()
    Spacer(Modifier.height(12.dp))
    SettingsGlassGroup {
        Column(Modifier.padding(20.dp).testTag("storage-summary"), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            MeloXSymbolIcon(MeloXSymbol.Drive, size = 30)
            Text(pinnedString("settings_storage_managed"), color = MaterialTheme.colorScheme.onSurface.copy(alpha = .55f))
            Text(if (loading) pinnedString("settings_storage_calculating") else settingsFormatBytes(usage.managed), fontSize = 34.sp, fontWeight = FontWeight.Bold)
            val used = (usage.total - usage.available).coerceAtLeast(0)
            LinearProgressIndicator(progress = { if (usage.total > 0) (used.toFloat() / usage.total).coerceIn(0f, 1f) else 0f },
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape))
            Text(pinnedString("settings_storage_device", settingsFormatBytes(used), settingsFormatBytes(usage.available)), fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .50f))
            Text(pinnedString("settings_storage_reclaimable", settingsFormatBytes(usage.reclaimable)), fontSize = 12.sp)
            SettingsActionButton(pinnedString("settings_messages_refresh"), Modifier.testTag("storage-refresh"), enabled = !loading) {
                requestRefresh()
            }
        }
    }
    Spacer(Modifier.height(18.dp)); StorageSectionTitle("settings_storage_items"); Spacer(Modifier.height(8.dp))
    SettingsGlassGroup {
        listOf("downloads" to usage.downloads, "network" to usage.network, "playback" to usage.playback, "temporary" to usage.temporary, "local" to usage.local)
            .forEachIndexed { index, (title, bytes) -> MeloXIosListRow(title = pinnedString("settings_storage_$title"),
                detail = if (loading) pinnedString("settings_storage_calculating") else settingsFormatBytes(bytes),
                subtitle = if (title == "downloads") pinnedString("settings_storage_downloads_measured_scope") else null,
                modifier = Modifier.testTag("storage-item-$title"),
                leadingIcon = if (title == "downloads") MeloXSymbol.Download else MeloXSymbol.Drive, showTopSeparator = index > 0, showChevron = false) }
    }
    if (!loading && usage.unavailableDownloads) {
        Text(pinnedString("settings_storage_downloads_measure_incomplete"),
            Modifier.padding(horizontal = 16.dp, vertical = 6.dp).testTag("storage-downloads-incomplete"),
            fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
    }
    Spacer(Modifier.height(18.dp)); StorageSectionTitle("settings_storage_cleanup"); Spacer(Modifier.height(8.dp))
    SettingsGlassGroup {
        listOf("all", "network", "playback").forEachIndexed { index, key ->
            MeloXIosListRow(title = pinnedString("settings_storage_clear_$key"), leadingIcon = MeloXSymbol.Drive, showTopSeparator = index > 0,
                modifier = Modifier.testTag("storage-clear-$key"), onClick = { confirmation = key })
        }
    }
    Spacer(Modifier.height(18.dp))
    ManualDownloadFolderSettings()
    Spacer(Modifier.height(18.dp))
    SettingsGlassGroup {
        SettingsToggleRow("settings_storage_download_lyrics", "download_lyrics", true)
        SettingsExternalToggleRow(pinnedString("settings_storage_auto_cache"), autoCache, "downloads_auto_cache") {
            autoCache = it; getPreferences("melox_downloads").putBoolean("downloads_auto_cache", it)
            MeloXSettingsPreferences.setBoolean("downloads_auto_cache", it)
        }
    }
    if (autoCache) {
        SettingsGlassGroup {
            SettingsChoice("settings_storage_threshold", "downloads_auto_cache_threshold", threshold,
                listOf(2, 3, 5, 8, 10).map { it to pinnedString("settings_storage_plays", it) }) {
                threshold = it; getPreferences("melox_downloads").putInt("downloads_auto_cache_threshold", it)
                MeloXSettingsPreferences.setInt("downloads_auto_cache_threshold", it)
            }
        }
        StorageSectionTitle("settings_storage_auto_quality"); Spacer(Modifier.height(8.dp))
        SettingsGlassGroup {
            MusicQuality.entries.forEach { entry -> SettingsChoiceRow(qualityTitle(entry), quality == entry.name, "auto-cache-quality-${entry.name}") {
                quality = entry.name; getPreferences("melox_downloads").putString("downloads_auto_cache_quality", entry.name)
                MeloXSettingsPreferences.setString("downloads_auto_cache_quality", entry.name)
            } }
        }
        Spacer(Modifier.height(10.dp))
        SettingsActionButton(pinnedString("settings_storage_reset_stats")) { downloads.resetAutomaticCacheHistory() }
    }
    Spacer(Modifier.height(10.dp))
    if (downloads.activeDownloads.isNotEmpty()) {
        StorageSectionTitle("settings_storage_downloading")
        SettingsGlassGroup { downloads.activeDownloads.values.forEach { active ->
            MeloXIosListRow(title = active.song.name, subtitle = active.fractionCompleted?.let {
                pinnedString("settings_storage_download_progress", (it * 100).toInt(), qualityTitle(active.quality))
            } ?: qualityTitle(active.quality), showChevron = false, trailingContent = {
                Text(melox.ui.desktop.desktopPlatformString("download-pause"), Modifier.testTag("storage-download-pause:${active.song.id}").clickable {
                    downloads.pause(active.song.id)
                }.padding(8.dp), color = MaterialTheme.colorScheme.primary)
                Text(pinnedString("settings_storage_cancel"), Modifier.clickable { downloads.cancel(active.song.id) }.padding(8.dp), color = MaterialTheme.colorScheme.error)
            })
        } }
    }
    if (downloads.pausedDownloads.isNotEmpty()) {
        Spacer(Modifier.height(10.dp))
        SettingsGlassGroup { downloads.pausedDownloads.values.toList().forEach { paused ->
            MeloXIosListRow(title = paused.song.name,
                subtitle = melox.ui.desktop.desktopPlatformString("download-paused-note"),
                showChevron = false, trailingContent = {
                    Text(melox.ui.desktop.desktopPlatformString("download-resume"), Modifier.testTag("storage-download-resume:${paused.song.id}").clickable {
                        downloads.resume(paused.song.id)
                    }.padding(8.dp), color = MaterialTheme.colorScheme.primary)
                    Text(pinnedString("settings_storage_cancel"), Modifier.testTag("storage-download-cancel:${paused.song.id}").clickable {
                        downloads.cancel(paused.song.id)
                    }.padding(8.dp), color = MaterialTheme.colorScheme.error)
                })
        } }
    }
    if (downloads.downloads.isNotEmpty()) {
        Spacer(Modifier.height(12.dp)); SettingsDangerButton(pinnedString("settings_storage_delete_all")) { downloads.removeAll() }
    }
    (downloads.errorMessage ?: message)?.let { Text(it, Modifier.padding(top = 10.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.primary) }
    Spacer(Modifier.height(14.dp))
    SettingsActionButton(pinnedString("settings_storage_repair"), Modifier.testTag("storage-repair")) {
        downloads.repairStorage { result -> message = result.fold(onSuccess = {
            pinnedString("settings_storage_repair_done", it.missingRecordsRemoved, it.orphanFilesRemoved, settingsFormatBytes(it.recoveredBytes))
        }, onFailure = { it.message ?: pinnedString("settings_storage_repair_failed") }); requestRefresh() }
    }
    Spacer(Modifier.height(10.dp))
    SettingsActionButton(pinnedString("settings_storage_clear_temp"), Modifier.testTag("storage-clear-temp"),
        enabled = !clearingTemporary) { confirmation = "temp" }
    temporaryResult?.let { text ->
        Text(text, Modifier.padding(top = 8.dp).testTag("storage-temp-result"), fontSize = 12.sp)
    }
    confirmation?.let { action ->
        SettingsConfirmation(pinnedString("settings_storage_confirm_${action}_title"), pinnedString("settings_storage_confirm_${action}_body"), onDismiss = { confirmation = null }) {
            confirmation = null
            scope.launch {
                if (action == "temp") {
                    clearingTemporary = true
                    temporaryResult = null
                    try {
                        val result = withContext(Dispatchers.IO) { DesktopTemporaryCacheCleanup.clear(data.toPath()) }
                        temporaryResult = pinnedString(if (result.skipped) "settings_storage_temporary_skipped" else "settings_storage_cleared")
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        temporaryResult = pinnedString("settings_storage_temporary_skipped")
                    } finally {
                        clearingTemporary = false
                    }
                    requestRefresh()
                    return@launch
                }
                runCatching { withContext(Dispatchers.IO) {
                    if (action in listOf("all", "network")) {
                        melox.lyrics.MeloXLyricsLoad.shared.clearMemoryCache()
                        melox.network.MeloXHttpClient.clearCache()
                        melox.ui.artwork.MeloXArtworkMemoryCache.clear()
                        melox.ui.player.ArtworkDynamicPaletteProvider.clearMemoryCache()
                    }
                    if (action in listOf("all", "playback")) melox.playback.MeloXMediaCache.clear()
                } }.onSuccess { message = pinnedString("settings_storage_cleared") }.onFailure { message = it.message }
                requestRefresh()
            }
        }
    }
}

@Composable
private fun StorageSectionTitle(key: String) {
    Text(pinnedString(key), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .48f))
}
