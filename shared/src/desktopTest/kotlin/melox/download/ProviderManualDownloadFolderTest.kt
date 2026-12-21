package melox.download

import melox.platform.getPreferences
import melox.music.model.*
import melox.music.provider.*
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.*
import kotlin.test.*

class LocalWavProviderFixture(selectedSource:MusicSource=MusicSource.Spotify, appData:File?=null) : MusicProvider, DownloadCapability {
    override val displayName="Synthetic local source"
    override val capabilities=setOf(MusicCapability.Playback)
    override val source:MusicSource get()=builtin
    private val builtin=selectedSource
    val base=Files.createTempDirectory("melox-provider-fixture").toFile()
    val files=File(appData ?: File(base,"app"),"melox_provider_downloads").apply {mkdirs()}
    val outside=File(base,"output").apply {mkdirs()}
    val sourceFile=File(base,"fixture.wav")
    val prefs=getPreferences("provider_folder_test_"+UUID.randomUUID())
    val folder=DesktopManualDownloadFolder(files.parentFile,prefs)
    val quality=AudioQualityTier.Standard
    val input=wav()
    private val registry=MusicProviderRegistry(listOf(this))
    var denied=false
    var failNext=false
    var holdNext:CompletableDeferred<Unit>?=null
    init {sourceFile.writeBytes(input);folder.set(outside)}
    override suspend fun resolveDownload(track:MusicTrack, quality:AudioQualityTier):PlaybackResolution {
        holdNext?.let {it.complete(Unit);awaitCancellation()}
        if(denied) return PlaybackResolution.LoginRequired
        val uri=if(failNext) File(base,"missing-input.wav").toURI() else sourceFile.toURI()
        failNext=false
        return PlaybackResolution.Playable(uri.toString(),mapOf("Authorization" to "SYNTHETIC_FIXTURE_TOKEN"),
            requestedQuality=quality,format="wav")
    }
    fun track(id:String,name:String="Matched"):MusicTrack =
        MusicTrack(MusicResourceId(source,id),name,listOf(MusicArtistRef(name="Fixture")))
    fun store()=MeloXProviderDownloadStore(directory=files,folders=folder,registryFactory={registry})
    private fun wav():ByteArray {
        val n=8*1024
        return ByteBuffer.allocate(44+n).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray());putInt(36+n);put("WAVEfmt ".toByteArray());putInt(16);putShort(1);putShort(1)
            putInt(8000);putInt(8000);putShort(1);putShort(8);put("data".toByteArray());putInt(n)
            repeat(n){put(128.toByte())}
        }.array()
    }
    fun clear() { prefs.clear();base.deleteRecursively() }
}

class ProviderManualDownloadFolderTest {
    private suspend fun waitFor(check:()->Boolean) {withTimeout(14000){while(!withContext(Dispatchers.Main){check()})delay(35)}}
    @Test fun authorizedLocalWavPublishesNoOverwriteAndNeverDeletesUserFile()=runBlocking<Unit> {
        val f=LocalWavProviderFixture()
        val prefs=getPreferences("melox_downloads");val saved=prefs.getString("download_lyrics",null)
        prefs.putBoolean("download_lyrics",false)
        try {
            val s=f.store();val t=f.track("fixture-song")
            val untouched=File(f.outside,"Matched.wav").apply{writeText("existing user bytes")}
            withContext(Dispatchers.Main){s.startManual(t)}
            waitFor{s.manualFolderOutcome!=null && !s.isDownloading(t.id)}
            assertEquals(ProviderManualFolderOutcome.Status.Saved,s.manualFolderOutcome!!.status)
            assertEquals("Matched (2).wav",s.manualFolderOutcome!!.fileName)
            val published=File(f.outside,"Matched (2).wav")
            assertEquals("existing user bytes",untouched.readText())
            assertContentEquals(f.input,published.readBytes())
            assertContentEquals(f.input,File(java.net.URI(s.localPlaybackUri(t.id)!!)).readBytes())
            assertFalse(f.files.listFiles()!!.filter{it.extension=="json"}.any {it.readText().contains("SYNTHETIC_FIXTURE_TOKEN")})
            withContext(Dispatchers.Main){s.remove(t.id)}
            waitFor{!s.isDownloaded(t.id)}
            assertContentEquals(f.input,published.readBytes());assertEquals("existing user bytes",untouched.readText())
            val auto=f.track("private","Automatic")
            withContext(Dispatchers.Main){s.start(auto)}
            waitFor{s.isDownloaded(auto.id) && !s.isDownloading(auto.id)}
            assertFalse(File(f.outside,"Automatic.wav").exists())
        } finally {prefs.putValues(mapOf("download_lyrics" to saved));f.clear()}
    }

    @Test fun deniedRetryCancelAndVanishedFolderAreSeparated()=runBlocking<Unit>{
        val f=LocalWavProviderFixture()
        val prefs=getPreferences("melox_downloads");val saved=prefs.getString("download_lyrics",null)
        prefs.putBoolean("download_lyrics",false)
        try {
            val s=f.store();val t=f.track("denied","Retry later")
            f.denied=true
            withContext(Dispatchers.Main){s.startManual(t)}
            waitFor{!s.isDownloading(t.id)}
            assertFalse(s.isDownloaded(t.id));assertTrue(f.outside.listFiles()!!.isEmpty())

            f.denied=false;f.failNext=true
            withContext(Dispatchers.Main){s.retry(t.id)}
            waitFor{!s.isDownloading(t.id)}
            assertFalse(s.isDownloaded(t.id));assertTrue(f.outside.listFiles()!!.isEmpty())
            withContext(Dispatchers.Main){s.retry(t.id)}
            waitFor{s.manualFolderOutcome?.status==ProviderManualFolderOutcome.Status.Saved && !s.isDownloading(t.id)}
            assertTrue(File(f.outside,"Retry later.wav").isFile)

            val cancelled=f.track("cancel","Cancelled")
            val entered=CompletableDeferred<Unit>()
            f.holdNext=entered
            withContext(Dispatchers.Main){s.startManual(cancelled)}
            withTimeout(5000){entered.await()}
            withContext(Dispatchers.Main){s.remove(cancelled.id)}
            waitFor{!s.isDownloading(cancelled.id)}
            f.holdNext=null
            assertFalse(s.isDownloaded(cancelled.id))
            assertFalse(f.outside.listFiles()!!.any{it.name.contains("Cancelled") || it.extension=="part"})

            val lost=f.track("missing-volume","Missing folder")
            val old=File(f.base,"removed-output");assertTrue(f.outside.renameTo(old));assertTrue(f.outside.mkdir())
            withContext(Dispatchers.Main){s.startManual(lost)}
            waitFor{s.manualFolderOutcome?.title=="Missing folder" && !s.isDownloading(lost.id)}
            assertTrue(s.isDownloaded(lost.id))
            assertEquals(ProviderManualFolderOutcome.Status.Unavailable,s.manualFolderOutcome!!.status)
            assertTrue(f.outside.listFiles()!!.isEmpty());assertTrue(File(old,"Retry later.wav").isFile)
        } finally {prefs.putValues(mapOf("download_lyrics" to saved));f.clear()}
    }
}
