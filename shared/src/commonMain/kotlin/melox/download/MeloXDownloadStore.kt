package melox.download

import melox.network.DesktopTrafficCategory
import melox.network.trafficCategory
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf

import melox.account.NeteaseSessionStore
import melox.audio.MusicQuality
import melox.audio.NeteaseQualityClient
import melox.audio.NeteasePlaybackSource
import melox.lyrics.LyricLine
import melox.platform.getPreferences
import melox.platform.meloXDataDir
import melox.lyrics.LyricSyllable
import melox.lyrics.LyricAccompaniment
import melox.lyrics.LyricAgent
import melox.lyrics.LyricAgentAlignment
import melox.lyrics.LyricsDocument
import melox.model.SearchSong
import melox.network.NeteaseSearchClient
// TODO: melox.ui.settings.MeloXSettingsPreferences
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

enum class MeloXLocalDownloadIndexIssue { MissingIndex, UnreadableIndex }

data class MeloXLocalDownloadIndexState(
    val loading: Boolean = true,
    val issue: MeloXLocalDownloadIndexIssue? = null,
    val unavailableFiles: Int = 0,
    val skippedRecords: Int = 0,
) {
    val complete: Boolean get() = !loading && issue == null && unavailableFiles == 0 && skippedRecords == 0
}

data class MeloXDownloadPlaylistRef(
    val id: Long,
    val name: String,
    val artworkUrl: String? = null,
)

data class MeloXDownloadedSong(
    val song: SearchSong,
    val quality: MusicQuality,
    val fileName: String,
    val byteCount: Long,
    val bitrate: Int?,
    val format: String?,
    val downloadedAt: Long,
    val artworkFileName: String? = null,
    val lyricsFileName: String? = null,
    val sourcePlaylists: List<MeloXDownloadPlaylistRef> = emptyList(),
    internal val attachmentAudioBytes: Long = byteCount,
)

data class MeloXDownloadedPlaylist(
    val playlist: MeloXDownloadPlaylistRef,
    val songs: List<MeloXDownloadedSong>,
)

data class MeloXStorageRepairResult(
    val missingRecordsRemoved: Int,
    val orphanFilesRemoved: Int,
    val recoveredBytes: Long,
)

data class MeloXActiveDownload(
    val song: SearchSong,
    val quality: MusicQuality,
    val receivedByteCount: Long = 0L,
    val expectedByteCount: Long? = null,
    val bytesPerSecond: Long = 0L,
) {
    val fractionCompleted: Float?
        get() = expectedByteCount?.takeIf { it > 0L }
            ?.let { (receivedByteCount.toDouble() / it.toDouble()).coerceIn(0.0, 1.0).toFloat() }
}

/**
 * Android counterpart of upstream DownloadStore.
 *
 * Audio, artwork and optional lyrics live in app-private storage. Artwork is
 * exposed through FileProvider as a content:// URI so both Coil and Media3's
 * notification bitmap loader can use it without network access.
 */
class MeloXDownloadStore internal constructor(
    private val directory: File = File(meloXDataDir(), "melox_downloads"),
    private val http: OkHttpClient = melox.network.MeloXHttpClient.shared,
    private val folders: DesktopManualDownloadFolder = DesktopManualDownloadFolder(),
    private val sourceLookup: ((Long, MusicQuality) -> NeteasePlaybackSource)? = null,
) {
    private val app = Unit
    private val indexFile = File(directory.apply { mkdirs() }, "index.json")
    private val qualityClient = NeteaseQualityClient(
        cookieProvider = { NeteaseSessionStore.readCookie() },
        httpClient = http,
    )
    private val searchClient = NeteaseSearchClient(
        httpClient = http,
        cookieProvider = { NeteaseSessionStore.readCookie() },
    )
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val storageScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val storageCommands = Channel<StorageCommand>(Channel.UNLIMITED)
    private val transferSlots = Semaphore(3)
    private val jobs = ConcurrentHashMap<Long, Job>()
    private val pausedDestinations = ConcurrentHashMap<Long, DesktopManualDownloadFolder.Selection>()
    private val runningDestinations = ConcurrentHashMap<Long, DesktopManualDownloadFolder.Selection>()
    private val pendingPlaylistRefs = ConcurrentHashMap<Long, MutableList<MeloXDownloadPlaylistRef>>()
    private val downloadsBySongId = ConcurrentHashMap<Long, MeloXDownloadedSong>()

    val downloads = mutableStateListOf<MeloXDownloadedSong>()
    val activeDownloads = mutableStateMapOf<Long, MeloXActiveDownload>()
    val pausedDownloads = mutableStateMapOf<Long, MeloXActiveDownload>()
    var errorMessage by androidx.compose.runtime.mutableStateOf<String?>(null)
        private set

    var localIndexState by androidx.compose.runtime.mutableStateOf(MeloXLocalDownloadIndexState())
        private set
    private var readingLocalIndex = false
    private val firstIndexReady = kotlinx.coroutines.CompletableDeferred<Unit>()

    internal suspend fun awaitLocalPresentationIndex() = firstIndexReady.await()

    init {
        storageScope.launch {
            for (command in storageCommands) applyStorageCommand(command)
        }
        reloadLocalIndex()
    }

    /** Only reread the managed records; this is not storage cleanup or a network retry. */
    fun reloadLocalIndex() {
        scope.launch {
            if (readingLocalIndex) return@launch
            readingLocalIndex = true
            localIndexState = localIndexState.copy(loading = true)
            try {
                val restored = withContext(Dispatchers.IO) { readIndex() }
                restored.records.forEach { record ->
                    if (downloadsBySongId.putIfAbsent(record.song.id, record) == null) downloads += record
                }
                localIndexState = restored.state
            } finally {
                readingLocalIndex = false
                firstIndexReady.complete(Unit)
            }
        }
    }

    val downloadedSongs: List<SearchSong>
        get() = downloads.map { it.song }

    val totalByteCount: Long
        get() = downloads.sumOf { it.byteCount }

    val aggregateDownloadBytesPerSecond: Long
        get() = activeDownloads.values.sumOf { it.bytesPerSecond }

    val downloadedPlaylists: List<MeloXDownloadedPlaylist>
        get() {
            val refs = linkedMapOf<Long, MeloXDownloadPlaylistRef>()
            downloads.forEach { record ->
                record.sourcePlaylists.forEach { ref -> refs.putIfAbsent(ref.id, ref) }
            }
            return refs.values.map { ref ->
                MeloXDownloadedPlaylist(
                    playlist = ref,
                    songs = downloads.filter { record ->
                        record.sourcePlaylists.any { it.id == ref.id }
                    },
                )
            }
        }

    fun contains(songId: Long): Boolean = downloadsBySongId.containsKey(songId)
    fun isDownloading(songId: Long): Boolean = activeDownloads.containsKey(songId)
    fun isPaused(songId: Long): Boolean = pausedDownloads.containsKey(songId)
    fun recordFor(songId: Long): MeloXDownloadedSong? = downloadsBySongId[songId]
    fun downloadedQuality(songId: Long): MusicQuality? = recordFor(songId)?.quality

    /** Counts actual player transitions and starts the same native download pipeline at the configured threshold. */
    fun recordPlayback(songId: Long, title: String = "", artist: String = "") {
        val prefs = getPreferences("melox_downloads")
        if (!prefs.getBoolean("downloads_auto_cache", false)) return
        if (contains(songId) || isDownloading(songId) || isPaused(songId)) return
        val counts = getPreferences("melox_auto_cache_counts")
        val key = songId.toString()
        val count = counts.getInt(key, 0) + 1
        counts.putInt(key, count)
        val threshold = prefs.getInt("downloads_auto_cache_threshold", 3).coerceIn(2, 20)
        if (count < threshold) return
        val song = SearchSong(
            id = songId,
            name = title.ifBlank { "未知歌曲" },
            artists = artist.ifBlank { "未知歌手" },
            album = "",
            artworkUrl = null,
            durationMs = 0L,
        )
        val quality = runCatching {
            MusicQuality.valueOf(prefs.getString("downloads_auto_cache_quality", MusicQuality.Standard.name) ?: MusicQuality.Standard.name)
        }.getOrDefault(MusicQuality.Standard)
        startNetease(song, quality, null, null) // Automatic cache always stays in private storage.
    }

    fun resetAutomaticCacheHistory() {
        getPreferences("melox_auto_cache_counts").clear()
    }

    fun downloadedSongsForPlaylist(playlistId: Long): List<SearchSong> =
        downloadedPlaylists.firstOrNull { it.playlist.id == playlistId }
            ?.songs
            ?.map { it.song }
            .orEmpty()

    fun localArtworkString(songId: Long): String? {
        val record = recordFor(songId) ?: return null
        val fileName = record.artworkFileName ?: return null
        val file = File(directory, fileName)
        return file.takeIf(File::isFile)?.let(::contentStringFor)
    }

    fun localPlaylistArtworkString(playlistId: Long): String? {
        val file = File(directory, playlistArtworkFileName(playlistId))
        return file.takeIf(File::isFile)?.let(::contentStringFor)
    }

    /** Bounded presentation bytes only; never hand an app-private filename to the player/queue model. */
    fun readPlaybackArtwork(songId: Long): ByteArray? =
        readPlaybackAttachment(songId, cover = true)

    fun localLyrics(songId: Long): LyricsDocument? =
        readPlaybackAttachment(songId, cover = false)?.let { bytes ->
            runCatching { decodeLyrics(JSONObject(bytes.toString(Charsets.UTF_8))) }.getOrNull()
        }

    private fun readPlaybackAttachment(songId: Long, cover: Boolean): ByteArray? {
        val record = recordFor(songId)?.takeIf { it.song.neteaseSongId == songId } ?: return null
        val expected = if (cover) "$songId.jpg" else "$songId.lyrics.json"
        if ((if (cover) record.artworkFileName else record.lyricsFileName) != expected) return null
        val audio = matchingDownloadedMedia(directory, record.fileName, songId.toString(),
            record.attachmentAudioBytes, record.downloadedAt) ?: return null
        return readManagedDownloadBytes(directory, expected, if (cover) DownloadArtworkLimit else DownloadLyricsLimit,
            audio, record.downloadedAt)?.takeIf { recordFor(songId) === record }
    }

    fun localPlaybackString(songId: Long): String? {
        val record = recordFor(songId) ?: return null
        val file = File(directory, record.fileName)
        if (!file.isFile) {
            scope.launch { removeMissingRecord(songId) }
            return null
        }
        return file.absolutePath
    }

    fun start(
        song: SearchSong,
        quality: MusicQuality,
        sourcePlaylist: MeloXDownloadPlaylistRef? = null,
    ) {
        val nativeId = song.neteaseSongId
        if (nativeId == null) {
            errorMessage = "当前下载存储仅支持网易云音乐原生曲目"
            return
        }
        val selected = try { folders.selected() } catch (_: Exception) {
            errorMessage = "无法读取自选下载目录，请在存储设置中重新选择。"
            return
        }
        startNetease(song.copy(id = nativeId), quality, sourcePlaylist, selected)
    }

    private fun startNetease(song: SearchSong, quality: MusicQuality, sourcePlaylist: MeloXDownloadPlaylistRef?,
        selected: DesktopManualDownloadFolder.Selection?) {
        sourcePlaylist?.let { rememberPendingPlaylist(song.id, it) }
        val existing = recordFor(song.id)
        if (existing != null) {
            sourcePlaylist?.let { associatePlaylist(existing, it) }
            pendingPlaylistRefs.remove(song.id)
            return
        }
        if (isDownloading(song.id) || jobs.containsKey(song.id)) return

        errorMessage = null
        pausedDownloads.remove(song.id)
        pausedDestinations.remove(song.id)
        if (selected != null) runningDestinations[song.id] = selected
        activeDownloads[song.id] = MeloXActiveDownload(song, quality)
        val entered=java.util.concurrent.atomic.AtomicBoolean(false)
        lateinit var job: Job
        job=scope.launch(start=CoroutineStart.LAZY) {
            entered.set(true)
            try {
                transferSlots.withPermit { download(song, quality, job, selected) }
            } finally {
                withContext(NonCancellable) {
                    activeDownloads.remove(song.id)
                    runningDestinations.remove(song.id)
                    jobs.remove(song.id, job)
                }
            }
        }
        jobs[song.id]=job
        job.invokeOnCompletion {
            if(!entered.get()) {
                activeDownloads.remove(song.id)
                runningDestinations.remove(song.id)
                jobs.remove(song.id, job)
            }
        }
        job.start()
    }

    fun pause(songId: Long) {
        val job = jobs[songId] ?: return
        val active = activeDownloads[songId] ?: return
        pausedDownloads[songId] = active.copy(bytesPerSecond = 0L)
        runningDestinations[songId]?.let { pausedDestinations[songId] = it }
        activeDownloads.remove(songId)
        job.cancel()
    }

    /** Resume starts a new full transfer only after the original owner has cleaned up. */
    fun resume(songId: Long) {
        val paused = pausedDownloads[songId] ?: return
        val previous = jobs[songId]
        scope.launch {
            previous?.join()
            if (pausedDownloads[songId] !== paused) return@launch
            startNetease(paused.song, paused.quality, null, pausedDestinations[songId])
        }
    }

    fun cancel(songId: Long) {
        jobs[songId]?.cancel()
        activeDownloads.remove(songId)
        pausedDownloads.remove(songId)
        pausedDestinations.remove(songId)
        pendingPlaylistRefs.remove(songId)
    }

    fun remove(songId: Long) = removeMany(setOf(songId))

    fun removeMany(songIds: Set<Long>) {
        if (songIds.isEmpty()) return
        songIds.forEach(::cancel)
        val removed = downloads.filter { it.song.id in songIds }
        val fileNames = removed.flatMap { record ->
            listOfNotNull(record.fileName, record.artworkFileName, record.lyricsFileName)
        }.toSet()
        downloads.removeAll { it.song.id in songIds }
        songIds.forEach(downloadsBySongId::remove)
        enqueuePersist(fileNamesToDelete = fileNames, cleanupPlaylistArtwork = true)
    }

    fun removeAll() {
        pausedDownloads.clear()
        pausedDestinations.clear()
        jobs.keys.toList().forEach(::cancel)
        pendingPlaylistRefs.clear()
        downloads.clear()
        downloadsBySongId.clear()
        storageCommands.trySend(StorageCommand.Reset)
    }



    fun repairStorage(onComplete: (Result<MeloXStorageRepairResult>) -> Unit = {}) {
        if (!localIndexState.complete) {
            onComplete(Result.failure(IllegalStateException("本地下载记录不完整。请先在下载页面重新读取，未清理文件。")))
            return
        }
        storageScope.launch {
            val result = runCatching {
                val snapshot = downloadsBySongId.values.toList()
                val valid = snapshot.mapNotNull { record ->
                    val audio = File(directory, record.fileName)
                    record.takeIf { audio.isFile && audio.length() > 0L }
                        ?.copy(byteCount = audio.length())
                }
                val usedNames = valid.flatMap { record ->
                    listOfNotNull(record.fileName, record.artworkFileName, record.lyricsFileName)
                }.toMutableSet().apply {
                    add(indexFile.name)
                    valid.flatMap(MeloXDownloadedSong::sourcePlaylists)
                        .forEach { add(playlistArtworkFileName(it.id)) }
                }
                var orphanCount = 0
                var recoveredBytes = 0L
                directory.listFiles().orEmpty().forEach { file ->
                    if (file.name !in usedNames) {
                        recoveredBytes += file.length()
                        if (file.delete()) orphanCount++
                    }
                }
                writeIndex(valid.sortedByDescending(MeloXDownloadedSong::downloadedAt))
                MeloXStorageRepairResult(
                    missingRecordsRemoved = snapshot.size - valid.size,
                    orphanFilesRemoved = orphanCount,
                    recoveredBytes = recoveredBytes,
                ) to valid.sortedByDescending(MeloXDownloadedSong::downloadedAt)
            }
            withContext(Dispatchers.Main) {
                result.onSuccess { (_, valid) ->
                    downloads.clear()
                    downloads.addAll(valid)
                    downloadsBySongId.clear()
                    valid.forEach { downloadsBySongId[it.song.id] = it }
                }.onFailure { errorMessage = it.message ?: "下载存储修复失败" }
                onComplete(result.map { it.first })
            }
        }
    }

    fun clearError() {
        errorMessage = null
    }



    private suspend fun download(song: SearchSong, quality: MusicQuality, job: Job, selected: DesktopManualDownloadFolder.Selection?) {
        var staging: File? = null
        var promoted: File?=null
        var committed=false
        try {
            val resolvedSong = runCatching {
                if (song.artworkUrl.isNullOrBlank()) searchClient.ensureArtwork(song) else song
            }.getOrDefault(song)
            currentCoroutineContext().ensureActive()
            activeDownloads[song.id] = activeDownloads[song.id]?.copy(song = resolvedSong)
                ?: MeloXActiveDownload(resolvedSong, quality)

            val resolvedSource = withContext(Dispatchers.IO) {
                sourceLookup?.invoke(song.id,quality) ?: qualityClient.downloadSourceBlocking(song.id, quality)
            }
            val downloadUrl = resolvedSource.url.takeIf { value ->
                value.isNotBlank() &&
                    !value.equals("null", ignoreCase = true) &&
                    (value.startsWith("http://", ignoreCase = true) || value.startsWith("https://", ignoreCase = true))
            } ?: throw IOException("《${song.name}》没有返回可用的 HTTP 下载地址")
            val request = Request.Builder()
                .url(downloadUrl)
                .trafficCategory(DesktopTrafficCategory.Download)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124 Mobile Safari/537.36")
                .header("Referer", "https://music.163.com/")
                .build()

            val received = withContext(Dispatchers.IO) {
                val temporary = java.nio.file.Files.createTempFile(directory.toPath(), ".native-${song.id}-", ".part").toFile()
                staging = temporary
                NativeAudioDownload.transfer(http.newCall(request), temporary) { bytes, expected, speed ->
                    withContext(Dispatchers.Main) {
                        if (jobs[song.id] === job) activeDownloads[song.id] =
                            MeloXActiveDownload(resolvedSong, quality, bytes, expected, speed)
                    }
                }
            }
            val source = resolvedSource
            val ext = source.format
                ?.lowercase()
                ?.replace(Regex("[^a-z0-9]"), "")
                ?.takeIf(String::isNotBlank)
                ?: "audio"
            val finalName = "${song.id}.$ext"
            val finalFile = File(directory, finalName)
            withContext(Dispatchers.IO) {
                currentCoroutineContext().ensureActive()
                // Stage and target share the private directory. Never opt into replacing a file.
                java.nio.file.Files.move(checkNotNull(staging).toPath(), finalFile.toPath())
                promoted = finalFile
            }

            val artworkFileName = downloadArtworkIfAvailable(resolvedSong)
            val lyricsFileName = if (getPreferences("melox_downloads").getBoolean("download_lyrics", true)) {
                downloadLyricsIfEnabled(resolvedSong)
            } else {
                null
            }
            val sourcePlaylists = pendingPlaylistRefs[song.id]
                ?.distinctBy { it.id }
                .orEmpty()
            sourcePlaylists.forEach { downloadPlaylistArtworkIfAvailable(it) }

            val record = MeloXDownloadedSong(
                song = resolvedSong,
                quality = source.quality ?: quality,
                fileName = finalName,
                byteCount = finalFile.length(),
                bitrate = source.bitrate,
                format = source.format,
                downloadedAt = System.currentTimeMillis(),
                artworkFileName = artworkFileName,
                lyricsFileName = lyricsFileName,
                sourcePlaylists = sourcePlaylists,
            )
            currentCoroutineContext().ensureActive()
            if (jobs[song.id] !== job) return
            if (selected != null) {
                try {
                    withContext(Dispatchers.IO) {
                        val owner=currentCoroutineContext()
                        folders.publishNative(selected,finalFile,resolvedSong.name,received) { owner.ensureActive() }
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                  catch (_: Exception) {
                    errorMessage = "《${resolvedSong.name}》已保存在 MeloX，未能写入自选目录。请确认目录仍连接、可写且支持安全创建。"
                }
            }
            downloads.removeAll { it.song.id == song.id }
            downloads.add(0, record)
            downloadsBySongId[song.id] = record
            committed = true
            pendingPlaylistRefs.remove(song.id)
            activeDownloads.remove(song.id)
            enqueuePersist()
        } catch (_: CancellationException) {
            // Pause preserves metadata; explicit cancellation drops it.
        } catch (error: Throwable) {
            pendingPlaylistRefs.remove(song.id)
            errorMessage = "《${song.name}》下载失败：${error.message ?: error::class.java.simpleName}"
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                staging?.delete()
                if (!committed) promoted?.delete()
            }
        }
    }

    private fun rememberPendingPlaylist(songId: Long, ref: MeloXDownloadPlaylistRef) {
        pendingPlaylistRefs.compute(songId) { _, current ->
            (current ?: mutableListOf()).apply {
                if (none { it.id == ref.id }) add(ref)
            }
        }
    }

    private fun associatePlaylist(record: MeloXDownloadedSong, ref: MeloXDownloadPlaylistRef) {
        if (record.sourcePlaylists.any { it.id == ref.id }) return
        val index = downloads.indexOf(record)
        if (index < 0) return
        val updated = record.copy(sourcePlaylists = record.sourcePlaylists + ref)
        downloads[index] = updated
        downloadsBySongId[record.song.id] = updated
        enqueuePersist()
        scope.launch { downloadPlaylistArtworkIfAvailable(ref) }
    }

    private suspend fun downloadArtworkIfAvailable(song: SearchSong): String? {
        val url = song.artworkUrl?.takeIf(String::isNotBlank) ?: return null
        val fileName = "${song.id}.jpg"
        return downloadArtwork(url, fileName)
    }

    private suspend fun downloadPlaylistArtworkIfAvailable(ref: MeloXDownloadPlaylistRef): String? {
        val url = ref.artworkUrl?.takeIf(String::isNotBlank) ?: return null
        return downloadArtwork(url, playlistArtworkFileName(ref.id))
    }

    private suspend fun downloadArtwork(url: String, fileName: String): String? {
        val target = File(directory, fileName)
        if (target.isFile && target.length() > 0L) return fileName
        return runCatching {
            withContext(Dispatchers.IO) {
                val request = Request.Builder()
                    .url(url)
                    .trafficCategory(DesktopTrafficCategory.Artwork)
                    .header("User-Agent", "Mozilla/5.0")
                    .build()
                http.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw IOException("封面下载失败：HTTP ${response.code}")
                    val body = response.body ?: throw IOException("封面下载失败：响应体为空")
                    target.outputStream().buffered().use { output ->
                        body.byteStream().use { input -> input.copyTo(output) }
                    }
                }
            }
            fileName.takeIf { target.length() > 0L }
        }.onFailure {
            target.delete()
        }.getOrNull()
    }

    private suspend fun downloadLyricsIfEnabled(song: SearchSong): String? {
        val fileName = "${song.id}.lyrics.json"
        val target = File(directory, fileName)
        return runCatching {
            val document = searchClient.lyrics(song.id)
            if (document.lines.isEmpty()) return@runCatching null
            withContext(Dispatchers.IO) { target.writeText(encodeLyrics(document).toString()) }
            fileName
        }.getOrNull()
    }

    private fun encodeLyrics(document: LyricsDocument): JSONObject = JSONObject().put(
        "lines",
        JSONArray().apply {
            document.lines.forEach { line ->
                put(
                    JSONObject()
                        .put("timeMs", line.timeMs)
                        .put("durationMs", line.durationMs ?: JSONObject.NULL)
                        .put("text", line.text)
                        .put("translation", line.translation ?: "")
                        .put("romanization", line.romanization ?: "")
                        .put("agentId", line.agent?.id ?: "")
                        .put("agentName", line.agent?.name ?: "")
                        .put("agentAlignment", line.agent?.alignment?.name ?: "")
                        .put(
                            "syllables",
                            JSONArray().apply {
                                line.syllables.forEach { syllable ->
                                    put(
                                        JSONObject()
                                            .put("text", syllable.text)
                                            .put("startTimeMs", syllable.startTimeMs)
                                            .put("endTimeMs", syllable.endTimeMs),
                                    )
                                }
                            },
                        )
                        .put(
                            "romanizationSyllables",
                            JSONArray().apply {
                                line.romanizationSyllables.forEach { syllable ->
                                    put(
                                        JSONObject()
                                            .put("text", syllable.text)
                                            .put("startTimeMs", syllable.startTimeMs)
                                            .put("endTimeMs", syllable.endTimeMs),
                                    )
                                }
                            },
                        )
                        .put(
                            "accompaniment",
                            JSONArray().apply {
                                line.accompaniment.forEach { vocal ->
                                    put(
                                        JSONObject()
                                            .put("timeMs", vocal.timeMs)
                                            .put("durationMs", vocal.durationMs ?: JSONObject.NULL)
                                            .put("text", vocal.text)
                                            .put("agentId", vocal.agent?.id ?: "")
                                            .put("agentName", vocal.agent?.name ?: "")
                                            .put("agentAlignment", vocal.agent?.alignment?.name ?: "")
                                            .put("syllables", JSONArray().apply {
                                                vocal.syllables.forEach { syllable ->
                                                    put(JSONObject().put("text", syllable.text).put("startTimeMs", syllable.startTimeMs).put("endTimeMs", syllable.endTimeMs))
                                                }
                                            }),
                                    )
                                }
                            },
                        ),
                )
            }
        },
    )

    private fun decodeLyrics(value: JSONObject): LyricsDocument {
        val array = value.optJSONArray("lines") ?: JSONArray()
        val lines = buildList {
            for (index in 0 until array.length()) {
                val line = array.optJSONObject(index) ?: continue
                val syllablesArray = line.optJSONArray("syllables") ?: JSONArray()
                val syllables = buildList {
                    for (s in 0 until syllablesArray.length()) {
                        val item = syllablesArray.optJSONObject(s) ?: continue
                        add(
                            LyricSyllable(
                                text = item.optString("text"),
                                startTimeMs = item.optLong("startTimeMs"),
                                endTimeMs = item.optLong("endTimeMs"),
                            ),
                        )
                    }
                }
                val romanizationSyllablesArray = line.optJSONArray("romanizationSyllables") ?: JSONArray()
                val romanizationSyllables = buildList {
                    for (s in 0 until romanizationSyllablesArray.length()) {
                        val item = romanizationSyllablesArray.optJSONObject(s) ?: continue
                        add(
                            LyricSyllable(
                                text = item.optString("text"),
                                startTimeMs = item.optLong("startTimeMs"),
                                endTimeMs = item.optLong("endTimeMs"),
                            ),
                        )
                    }
                }
                fun decodeAgent(objectValue: JSONObject): LyricAgent? {
                    val id = objectValue.optString("agentId")
                    if (id.isBlank()) return null
                    val alignment = runCatching { LyricAgentAlignment.valueOf(objectValue.optString("agentAlignment")) }
                        .getOrDefault(LyricAgentAlignment.Normal)
                    return LyricAgent(id, objectValue.optString("agentName").ifBlank { id }, alignment)
                }
                val accompanimentArray = line.optJSONArray("accompaniment") ?: JSONArray()
                val accompaniment = buildList {
                    for (a in 0 until accompanimentArray.length()) {
                        val vocal = accompanimentArray.optJSONObject(a) ?: continue
                        val vocalSyllablesArray = vocal.optJSONArray("syllables") ?: JSONArray()
                        val vocalSyllables = buildList {
                            for (s in 0 until vocalSyllablesArray.length()) {
                                val item = vocalSyllablesArray.optJSONObject(s) ?: continue
                                add(LyricSyllable(item.optString("text"), item.optLong("startTimeMs"), item.optLong("endTimeMs")))
                            }
                        }
                        add(LyricAccompaniment(vocal.optLong("timeMs"), vocal.optLong("durationMs", -1L).takeIf { it >= 0L }, vocal.optString("text"), vocalSyllables, agent = decodeAgent(vocal)))
                    }
                }
                add(
                    LyricLine(
                        timeMs = line.optLong("timeMs"),
                        durationMs = line.optLong("durationMs", -1L).takeIf { it >= 0L },
                        text = line.optString("text"),
                        syllables = syllables,
                        translation = line.optString("translation").takeIf(String::isNotBlank),
                        romanization = line.optString("romanization").takeIf(String::isNotBlank),
                        romanizationSyllables = romanizationSyllables,
                        agent = decodeAgent(line),
                        accompaniment = accompaniment,
                    ),
                )
            }
        }
        return LyricsDocument(lines)
    }

    private data class NativeIndexRead(
        val records: List<MeloXDownloadedSong> = emptyList(),
        val state: MeloXLocalDownloadIndexState = MeloXLocalDownloadIndexState(loading = false),
    )

    private fun readIndex(): NativeIndexRead {
        fun unavailable(issue: MeloXLocalDownloadIndexIssue) =
            NativeIndexRead(state = MeloXLocalDownloadIndexState(loading = false, issue = issue))
        if (!indexFile.exists()) {
            val contents = directory.listFiles() ?: return unavailable(MeloXLocalDownloadIndexIssue.UnreadableIndex)
            // Native stored audio is named by numeric song ID in this directory.
            // Do not scan other folders or guess a playlist/track from the loose files.
            val possibleMedia = contents.any {
                it.isFile && it.name.matches(Regex("[1-9][0-9]*\\.[a-z0-9]+")) && it.extension != "jpg"
            }
            return if (possibleMedia) unavailable(MeloXLocalDownloadIndexIssue.MissingIndex) else NativeIndexRead()
        }
        val array = runCatching {
            val bytes = readManagedDownloadBytes(directory, indexFile.name, 64 * 1024 * 1024) ?: return@runCatching null
            JSONArray(bytes.toString(Charsets.UTF_8))
        }.getOrNull()
            ?: return unavailable(MeloXLocalDownloadIndexIssue.UnreadableIndex)
        val restored = ArrayList<MeloXDownloadedSong>(array.length())
        var missingFiles = 0
        var skippedRecords = 0
        val restoredIds = HashSet<Long>()
        for (i in 0 until array.length()) {
            val value = array.optJSONObject(i)
            if (value == null) {
                skippedRecords++
                continue
            }
            val song = SearchSong(
                id = value.optLong("id", -1L),
                name = value.optString("name"),
                artists = value.optString("artists"),
                album = value.optString("album"),
                albumId = value.optLong("albumId").takeIf { it > 0L },
                artistId = value.optLong("artistId").takeIf { it > 0L },
                artworkUrl = value.optString("artworkUrl").takeIf(String::isNotBlank),
                durationMs = value.optLong("durationMs", 0L),
            )
            val fileName = value.optString("fileName")
            if (song.id <= 0L || fileName.isBlank() || fileName != File(fileName).name || song.id in restoredIds) {
                skippedRecords++
                continue
            }
            val file = File(directory, fileName)
            if (!file.isFile || file.length() == 0L) {
                missingFiles++
                continue
            }
            restoredIds += song.id
            val refsArray = value.optJSONArray("sourcePlaylists") ?: JSONArray()
            val refs = buildList {
                for (index in 0 until refsArray.length()) {
                    val ref = refsArray.optJSONObject(index) ?: continue
                    val id = ref.optLong("id", -1L)
                    if (id <= 0L) continue
                    add(
                        MeloXDownloadPlaylistRef(
                            id = id,
                            name = ref.optString("name").ifBlank { "已下载歌单" },
                            artworkUrl = ref.optString("artworkUrl").takeIf(String::isNotBlank),
                        ),
                    )
                }
            }
            restored += MeloXDownloadedSong(
                song = song,
                quality = MusicQuality.fromApiLevel(value.optString("quality")) ?: MusicQuality.Standard,
                fileName = fileName,
                byteCount = file.length(),
                bitrate = value.optInt("bitrate", -1).takeIf { it > 0 },
                format = value.optString("format").takeIf(String::isNotBlank),
                downloadedAt = value.optLong("downloadedAt", 0L),
                artworkFileName = value.optString("artworkFileName").takeIf(String::isNotBlank),
                lyricsFileName = value.optString("lyricsFileName").takeIf(String::isNotBlank),
                sourcePlaylists = refs,
                attachmentAudioBytes = value.optLong("attachmentAudioBytes",
                    value.optLong("byteCount", file.length())),
            )
        }
        return NativeIndexRead(restored,
            MeloXLocalDownloadIndexState(loading = false, unavailableFiles = missingFiles, skippedRecords = skippedRecords))
    }

    private fun enqueuePersist(
        fileNamesToDelete: Set<String> = emptySet(),
        cleanupPlaylistArtwork: Boolean = false,
    ) {
        storageCommands.trySend(
            StorageCommand.Persist(
                snapshot = downloads.toList(),
                fileNamesToDelete = fileNamesToDelete,
                cleanupPlaylistArtwork = cleanupPlaylistArtwork,
            ),
        )
    }

    private fun writeIndex(snapshot: List<MeloXDownloadedSong>) {
        val array = JSONArray()
        snapshot.forEach { record ->
            array.put(
                JSONObject()
                    .put("id", record.song.id)
                    .put("name", record.song.name)
                    .put("artists", record.song.artists)
                    .put("album", record.song.album)
                    .put("albumId", record.song.albumId ?: JSONObject.NULL)
                    .put("artistId", record.song.artistId ?: JSONObject.NULL)
                    .put("artworkUrl", record.song.artworkUrl ?: "")
                    .put("durationMs", record.song.durationMs)
                    .put("quality", record.quality.apiLevel)
                    .put("fileName", record.fileName)
                    .put("byteCount", record.byteCount)
                    .put("bitrate", record.bitrate ?: JSONObject.NULL)
                    .put("format", record.format ?: "")
                    .put("downloadedAt", record.downloadedAt)
                    .put("attachmentAudioBytes", record.attachmentAudioBytes)
                    .put("artworkFileName", record.artworkFileName ?: "")
                    .put("lyricsFileName", record.lyricsFileName ?: "")
                    .put(
                        "sourcePlaylists",
                        JSONArray().apply {
                            record.sourcePlaylists.forEach { ref ->
                                put(
                                    JSONObject()
                                        .put("id", ref.id)
                                        .put("name", ref.name)
                                        .put("artworkUrl", ref.artworkUrl ?: ""),
                                )
                            }
                        },
                    ),
            )
        }
        runCatching {
            directory.mkdirs()
            val temporary = File(directory, "index.json.tmp")
            temporary.writeText(array.toString())
            if (!temporary.renameTo(indexFile)) {
                temporary.copyTo(indexFile, overwrite = true)
                temporary.delete()
            }
        }
    }

    private fun removeMissingRecord(songId: Long) {
        downloads.removeAll { it.song.id == songId }
        downloadsBySongId.remove(songId)
        enqueuePersist(cleanupPlaylistArtwork = true)
    }

    private fun cleanupUnusedPlaylistArtwork(snapshot: List<MeloXDownloadedSong>) {
        val used = snapshot.flatMap { it.sourcePlaylists }.map { it.id }.toSet()
        directory.listFiles()?.forEach { file ->
            if (!file.name.startsWith("playlist_") || !file.name.endsWith(".jpg")) return@forEach
            val id = file.name.removePrefix("playlist_").removeSuffix(".jpg").toLongOrNull()
            if (id != null && id !in used) file.delete()
        }
    }

    private fun applyStorageCommand(command: StorageCommand) {
        when (command) {
            is StorageCommand.Delete -> command.fileNames.forEach { File(directory, it).delete() }
            is StorageCommand.Persist -> {
                command.fileNamesToDelete.forEach { File(directory, it).delete() }
                if (command.cleanupPlaylistArtwork) cleanupUnusedPlaylistArtwork(command.snapshot)
                writeIndex(command.snapshot)
            }
            StorageCommand.Reset -> {
                directory.listFiles()?.forEach { it.deleteRecursively() }
                directory.mkdirs()
                writeIndex(emptyList())
            }
        }
    }

    private fun contentStringFor(file: File): String = file.absolutePath

    private fun playlistArtworkFileName(playlistId: Long): String = "playlist_${playlistId}.jpg"

    private sealed interface StorageCommand {
        data class Delete(val fileNames: Set<String>) : StorageCommand
        data class Persist(
            val snapshot: List<MeloXDownloadedSong>,
            val fileNamesToDelete: Set<String>,
            val cleanupPlaylistArtwork: Boolean,
        ) : StorageCommand
        data object Reset : StorageCommand
    }

    companion object {
        @Volatile private var instance: MeloXDownloadStore? = null

        fun instance(): MeloXDownloadStore =
            instance ?: synchronized(this) {
                instance ?: MeloXDownloadStore().also { instance = it }
            }
    }
}
