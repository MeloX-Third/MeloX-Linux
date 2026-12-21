package melox.download

import melox.network.DesktopTrafficCategory
import melox.network.trafficCategory
import melox.platform.meloXDataDir
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import melox.music.model.AudioQualityTier
import melox.music.model.MusicAlbumRef
import melox.music.model.MusicArtistRef
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import melox.music.model.MusicTrack
import melox.music.model.PlaybackResolution
import melox.music.model.ProviderTrackMetadata
import melox.music.provider.DownloadCapability
import melox.music.provider.MeloXMusicProviders
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

data class MeloXProviderDownloadedSong(
    val track: MusicTrack,
    val quality: AudioQualityTier,
    val fileName: String,
    val byteCount: Long,
    val format: String? = null,
    val bitrate: Int? = null,
    val downloadedAt: Long,
)

/** Persistent download store for provider-native IDs. Legacy NetEase downloads stay untouched. */
class MeloXProviderDownloadStore internal constructor(
    private val directory: File = File(meloXDataDir(), "melox_provider_downloads"),
    private val registryFactory: () -> melox.music.provider.MusicProviderRegistry = MeloXMusicProviders::create,
    private val folders: DesktopManualDownloadFolder = DesktopManualDownloadFolder(),
    private val http: okhttp3.OkHttpClient = melox.network.MeloXHttpClient.shared,
) {
    private val indexFile = File(directory.apply {mkdirs()}, "index.json")
    private val restoreReady=CompletableDeferred<Unit>()
    private val indexLock=Any()
    private val removing=ConcurrentHashMap.newKeySet<String>()
    private val retryChoices=ConcurrentHashMap<String, DesktopManualDownloadFolder.Selection>()
    private val retryTracks=ConcurrentHashMap<String,Pair<MusicTrack,AudioQualityTier>>()
    var manualFolderOutcome by androidx.compose.runtime.mutableStateOf<ProviderManualFolderOutcome?>(null)
        private set
    val downloadErrors=mutableStateMapOf<String,MusicTrack>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val recordsByKey = ConcurrentHashMap<String, MeloXProviderDownloadedSong>()

    val downloads = mutableStateListOf<MeloXProviderDownloadedSong>()
    val activeDownloads = mutableStateMapOf<String, Boolean>()
    private val activeProgress = mutableStateMapOf<String, ProviderDownloadProgress>()
    val activeTracks:List<MusicTrack> get()=activeDownloads.keys.mapNotNull {retryTracks[it]?.first}

    init {
        scope.launch {
            try {
                val restored=withContext(Dispatchers.IO) {readIndex()}
                restored.forEach { record ->
                    if(recordsByKey.putIfAbsent(key(record.track.id),record)==null) downloads+=record
                }
            } finally {restoreReady.complete(Unit)}
        }
    }

    fun isDownloaded(id: MusicResourceId): Boolean = recordsByKey[key(id)]?.let { record ->
        File(directory, record.fileName).isFile
    } == true

    fun isDownloading(id: MusicResourceId): Boolean = activeDownloads[key(id)] == true

    fun progressFor(id: MusicResourceId): ProviderDownloadProgress? = activeProgress[key(id)]

    fun recordFor(id: MusicResourceId): MeloXProviderDownloadedSong? = recordsByKey[key(id)]

    fun retry(id: MusicResourceId) {
        val identity=key(id)
        retryTracks[identity]?.let { (track,quality)->startOwned(track,quality,retryChoices[identity]) }
    }

    fun remove(id: MusicResourceId) {
        val identity=key(id)
        if(!removing.add(identity)) return
        val owner=jobs[identity]
        owner?.cancel()
        scope.launch {
            try {
                owner?.join();restoreReady.await()
                retryChoices.remove(identity);retryTracks.remove(identity);downloadErrors.remove(identity)
                recordsByKey.remove(identity)?.let { old ->
                    withContext(Dispatchers.IO) {
                        if(old.fileName.matches(Regex("[0-9a-f]{64}\\.[a-z0-9]+"))) File(directory,old.fileName).delete()
                    }
                    downloads.removeAll {key(it.track.id)==identity}
                }
                withContext(Dispatchers.IO) {writeIndex()}
            } finally {removing.remove(identity)}
        }
    }

    fun localPlaybackUri(id: MusicResourceId): String? = recordsByKey[key(id)]
        ?.let { File(directory, it.fileName) }
        ?.takeIf(File::isFile)
        ?.let { it.toURI().toString() }

    fun start(track: MusicTrack, quality: AudioQualityTier = AudioQualityTier.Standard) =
        startOwned(track,quality,null) // Private for every automatic or non-interactive caller.

    fun startManual(track: MusicTrack, quality: AudioQualityTier = AudioQualityTier.Standard) {
        val selected=try {folders.selected()} catch(_:Exception) {
            manualFolderOutcome=ProviderManualFolderOutcome(track.title,ProviderManualFolderOutcome.Status.Unavailable)
            return startOwned(track,quality,null)
        }
        startOwned(track,quality,selected)
    }

    private fun startOwned(track:MusicTrack,quality:AudioQualityTier,selected:DesktopManualDownloadFolder.Selection?) {
        val idKey=key(track.id)
        if(isDownloaded(track.id) || jobs.containsKey(idKey) || idKey in removing) return
        retryTracks[idKey]=track to quality
        activeDownloads[idKey]=true;downloadErrors.remove(idKey)
        if(selected!=null) retryChoices[idKey]=selected else retryChoices.remove(idKey)
        lateinit var owner:Job
        owner=scope.launch(Dispatchers.IO,start=CoroutineStart.LAZY) {
            var stage:File?=null
            var target:File?=null
            var committed=false
            try {
                restoreReady.await()
                if(isDownloaded(track.id)) return@launch
                val provider=registryFactory().require(track.id.source)
                val downloader=provider as? DownloadCapability ?: error("unsupported download")
                require(track.availability in setOf(melox.music.model.TrackAvailability.Unknown,melox.music.model.TrackAvailability.Playable))
                val playable=downloader.resolveDownload(track,quality) as? PlaybackResolution.Playable
                    ?: error("no authorized full track")
                val extension=extensionFor(playable.format)
                val fileName="${digest(idKey)}.$extension"
                val partial=java.nio.file.Files.createTempFile(directory.toPath(),".provider-download-",".part").toFile().also {stage=it}
                download(playable, partial) { progress ->
                    withContext(Dispatchers.Main) {
                        if (jobs[idKey] === owner && idKey !in removing) activeProgress[idKey] = progress
                    }
                }
                currentCoroutineContext().ensureActive()
                val dest=File(directory,fileName)
                java.nio.file.Files.move(partial.toPath(),dest.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                target=dest
                val record=MeloXProviderDownloadedSong(track,playable.actualQuality ?: quality,fileName,dest.length(),playable.format,playable.bitrate,System.currentTimeMillis())
                withContext(Dispatchers.Main) {
                    check(jobs[idKey]===owner && idKey !in removing)
                    recordsByKey[idKey]=record
                    downloads.removeAll {key(it.track.id)==idKey};downloads+=record
                }
                withContext(NonCancellable+Dispatchers.IO) {writeIndex();committed=true}
                val job=currentCoroutineContext()
                val result=publishManualProviderFile(folders,selected,track,track.id.source!=MusicSource.AppleMusic,dest) {job.ensureActive()}
                withContext(Dispatchers.Main) { if(result!=null) manualFolderOutcome=result }
                retryChoices.remove(idKey);retryTracks.remove(idKey)
            } catch(cancelled:CancellationException) {
                retryChoices.remove(idKey);retryTracks.remove(idKey)
                throw cancelled
            } catch(_:Exception) {
                withContext(Dispatchers.Main) { downloadErrors[idKey]=track }
            } finally {
                stage?.delete()
                if(!committed && target!=null) {
                    target.delete()
                    withContext(NonCancellable+Dispatchers.Main) {
                        recordsByKey.remove(idKey);downloads.removeAll {key(it.track.id)==idKey}
                    }
                }
                withContext(NonCancellable + Dispatchers.Main) {
                    if (jobs[idKey] === owner) {
                        activeProgress.remove(idKey)
                        activeDownloads.remove(idKey)
                    }
                }
            }
        }
        jobs[idKey]=owner
        owner.invokeOnCompletion {
            jobs.remove(idKey,owner)
            scope.launch {
                if (!jobs.containsKey(idKey)) {
                    activeProgress.remove(idKey)
                    activeDownloads.remove(idKey)
                }
            }
        }
        owner.start()
    }

    @OptIn(kotlinx.coroutines.InternalCoroutinesApi::class)
    private suspend fun download(
        resolution: PlaybackResolution.Playable,
        destination: File,
        onProgress: suspend (ProviderDownloadProgress) -> Unit,
    ) {
        if(resolution.url.startsWith("file:")) {
            val file=File(java.net.URI(resolution.url))
            file.inputStream().use {src->destination.outputStream().use {dst->copyFullAudio(src, dst, file.length(), onProgress)}}
            return
        }
        val request=Request.Builder().url(resolution.url).trafficCategory(DesktopTrafficCategory.Download).apply {
            resolution.requestHeaders.forEach(::header)
        }.build()
        val call=http.newCall(request)
        val owner=currentCoroutineContext()[Job]!!.invokeOnCompletion(onCancelling=true,invokeImmediately=true) {error->if(error!=null) call.cancel()}
        try {
            call.execute().use { response ->
                check(response.isSuccessful) {"Download failed"}
                val body=requireNotNull(response.body)
                body.byteStream().use {src->destination.outputStream().use {dst->copyFullAudio(src, dst, body.contentLength(), onProgress)}}
            }
        } finally {owner.dispose()}
    }

    private suspend fun copyFullAudio(
        input: java.io.InputStream, out: java.io.OutputStream, expected: Long,
        onProgress: suspend (ProviderDownloadProgress) -> Unit,
    ) {
        val maxBytes=512L*1024*1024
        require(expected<=maxBytes)
        val progress = ProviderDownloadProgressSampler(expected, System.nanoTime())
        onProgress(progress.initial())
        var count=0L;val data=ByteArray(64*1024)
        while(true) {
            currentCoroutineContext().ensureActive()
            val n=input.read(data)
            if(n<0) break
            count+=n;require(count<=maxBytes)
            out.write(data,0,n)
            progress.wrote(count, System.nanoTime())?.let { onProgress(it) }
        }
        require(count>0 && (expected<0 || count==expected))
    }

    private fun readIndex(): List<MeloXProviderDownloadedSong> = runCatching {
        if (!indexFile.isFile) return emptyList()
        val array = JSONArray(indexFile.readText())
        buildList {
            for (index in 0 until array.length()) {
                val json = array.getJSONObject(index)
                val source = MusicSource.fromStorageValue(json.optString("source"))
                val id = json.optString("id").takeIf(String::isNotBlank) ?: continue
                val fileName = json.optString("fileName").takeIf(String::isNotBlank) ?: continue
                val track = MusicTrack(
                    id = MusicResourceId(source, id),
                    title = json.optString("title", "未知歌曲"),
                    artists = json.optString("artists").split(" / ").filter(String::isNotBlank)
                        .map { name -> MusicArtistRef(name = name) },
                    album = json.optString("album").takeIf(String::isNotBlank)
                        ?.let { name -> MusicAlbumRef(name = name) },
                    artworkUrl = json.optString("artworkUrl").takeIf(String::isNotBlank),
                    durationMs = json.optLong("durationMs").takeIf { it > 0L },
                    providerMetadata = if (source == MusicSource.Spotify) {
                        ProviderTrackMetadata.Spotify(id)
                    } else ProviderTrackMetadata.Empty,
                )
                val file = File(directory, fileName)
                if (file.isFile) add(
                    MeloXProviderDownloadedSong(
                        track = track,
                        quality = AudioQualityTier.entries.firstOrNull { it.name == json.optString("quality") }
                            ?: AudioQualityTier.Standard,
                        fileName = fileName,
                        byteCount = file.length(),
                        format = json.optString("format").takeIf(String::isNotBlank),
                        bitrate = json.optInt("bitrate").takeIf { it > 0 },
                        downloadedAt = json.optLong("downloadedAt"),
                    ),
                )
            }
        }
    }.getOrDefault(emptyList())

    private fun writeIndex() = synchronized(indexLock) {
        val records=recordsByKey.values.toList()
        val array = JSONArray()
        records.forEach { record ->
            val track = record.track
            array.put(JSONObject().apply {
                put("source", track.id.source.storageValue)
                put("id", track.id.value)
                put("title", track.title)
                put("artists", track.artistText)
                put("album", track.album?.name.orEmpty())
                put("artworkUrl", track.artworkUrl.orEmpty())
                put("durationMs", track.durationMs ?: 0L)
                put("quality", record.quality.name)
                put("fileName", record.fileName)
                put("byteCount", record.byteCount)
                put("format", record.format.orEmpty())
                put("bitrate", record.bitrate ?: 0)
                put("downloadedAt", record.downloadedAt)
            })
        }
        val temp=java.nio.file.Files.createTempFile(directory.toPath(),".provider-index-",".tmp")
        try {
            java.nio.file.Files.writeString(temp,array.toString())
            java.nio.file.Files.move(temp,indexFile.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } finally {java.nio.file.Files.deleteIfExists(temp)}
        Unit
    }

    private fun extensionFor(format: String?): String = when (format?.lowercase()) {
        "mp3", "wav", "flac" -> format.lowercase()
        "m4a", "mp4" -> "m4a"
        "opus", "ogg" -> "ogg"
        else -> "audio"
    }

    private fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray())
        .joinToString("") { "%02x".format(it) }

    private fun key(id: MusicResourceId): String = "${id.source.storageValue}:${id.value}"

    companion object {
        @Volatile private var instance: MeloXProviderDownloadStore? = null

        fun get(): MeloXProviderDownloadStore =
            instance ?: synchronized(this) {
                instance ?: MeloXProviderDownloadStore().also { instance = it }
            }
    }
}
