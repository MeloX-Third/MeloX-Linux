package melox.download

import kotlin.test.*
import melox.platform.getPreferences
import melox.audio.MusicQuality
import melox.audio.NeteasePlaybackSource
import melox.model.SearchSong
import melox.platform.meloXDataDir
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody

private fun wav(): ByteArray {
    val n=128*1024
    return ByteBuffer.allocate(44+n).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray());putInt(36+n);put("WAVEfmt ".toByteArray());putInt(16);putShort(1);putShort(1)
        putInt(8000);putInt(8000);putShort(1);putShort(8);put("data".toByteArray());putInt(n)
        repeat(n){put(128.toByte())}
    }.array()
}

class DesktopManualDownloadFolderTest {
    @Test fun nativeOnlyAtomicCollisionCancellationAndRemovedVolume() {
        val base=Files.createTempDirectory("melox-folder-core").toFile()
        val app=File(base,"app").apply{mkdirs()};val src=File(app,"melox_downloads").apply{mkdir()}
        val user=File(base,"external").apply{mkdir()}
        val prefs=getPreferences("manual_test_"+UUID.randomUUID())
        val store=DesktopManualDownloadFolder(app,prefs)
        try {
            store.set(user);val pick=DesktopManualDownloadFolder(app,prefs).selected()!!
            assertFailsWith<IOException>{store.set(src)}
            val existing=File(user,"_NUL.wav").apply{writeText("user data")}
            val input=File(src,"41.wav").apply{writeBytes(wav())}
            val exported=store.publishNative(pick,input,"NUL",input.length()){}
            assertEquals("_NUL (2).wav",exported.name);assertContentEquals(wav(),exported.readBytes());assertEquals("user data",existing.readText())
            var steps=0
            assertFailsWith<CancellationException>{store.publishNative(pick,input,"Cancelled",input.length()){if(++steps==3) throw CancellationException()}}
            assertFalse(user.listFiles()!!.any { it.name.contains("Cancelled") || it.name.endsWith(".part") })
            val fake=File(src,"index.json").apply{writeText("never leave settings")}
            assertFailsWith<IOException>{store.publishNative(pick,fake,"fake",fake.length()){}}
            val renamed=File(src,"index.wav").apply{writeText("not real audio")}
            assertFailsWith<IOException>{store.publishNative(pick,renamed,"fake",renamed.length()){}}
            assertFailsWith<IOException>{store.publishNative(pick,input,"wrong size",1){}}
            val removed=File(base,"unmounted")
            assertTrue(user.renameTo(removed)); assertTrue(user.mkdir())
            assertFailsWith<IOException>{store.publishNative(pick,input,"Not the same mount",input.length()){}}
            assertTrue(user.listFiles()!!.isEmpty());assertTrue(File(removed,exported.name).isFile)
            store.clear();assertNull(store.selected());assertTrue(File(removed,existing.name).isFile)
        } finally { prefs.clear();base.deleteRecursively() }
    }
    @Test fun realManualDownloadAutoCacheAndCancelUseDifferentBoundaries()=runBlocking<Unit> {
        val base=Files.createTempDirectory("melox-download-store-fixture").toFile()
        val private=File(base,"app/melox_downloads").apply {mkdirs()};val external=File(base,"mine").apply {mkdir()}
        val prefs=getPreferences("manual_integration_"+UUID.randomUUID());val folders=DesktopManualDownloadFolder(private.parentFile,prefs)
        val appPrefs=getPreferences("melox_downloads")
        val saved=mapOf("downloads_auto_cache" to appPrefs.getString("downloads_auto_cache",null),
            "downloads_auto_cache_threshold" to appPrefs.getString("downloads_auto_cache_threshold",null),
            "download_lyrics" to appPrefs.getString("download_lyrics",null))
        val started=CountDownLatch(1);val release=CountDownLatch(1); val audio=wav()
        val client=OkHttpClient.Builder().addInterceptor { chain ->
            val req=chain.request()
            check(req.url.host=="fixture.invalid" || req.url.host.endsWith("music.163.com"))
            val good=req.url.host=="fixture.invalid" && req.url.encodedPath=="/song" && req.method=="GET"
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(if(good)200 else 404).message("Offline")
                .body((if(good)audio else byteArrayOf()).toResponseBody("audio/wav".toMediaType())).build()
        }.build()
        val store=MeloXDownloadStore(private,client,folders) { id,quality ->
            if(id==45L) { started.countDown();check(release.await(10,TimeUnit.SECONDS)) }
            NeteasePlaybackSource("https://fixture.invalid/song",null,"wav",quality)
        }
        suspend fun done(id:Long) { withTimeout(10000){while(!store.contains(id)){delay(40)}} }
        fun track(id:Long)=SearchSong(id,"Fixture manual","Artist","Album",artworkUrl="https://fixture.invalid/cover",durationMs=18000)
        try {
            folders.set(external)
            appPrefs.putBoolean("download_lyrics",false)
            appPrefs.putBoolean("downloads_auto_cache",true)
            appPrefs.putInt("downloads_auto_cache_threshold",2)
            withContext(Dispatchers.Main){store.start(track(43),MusicQuality.Standard)}
            done(43)
            assertContentEquals(audio,File(external,"Fixture manual.wav").readBytes())
            assertContentEquals(audio,File(store.localPlaybackString(43)!!).readBytes())

            // Preseed artwork so automatic caching cannot try a song metadata lookup in this offline fixture.
            File(private,"44.jpg").writeBytes(byteArrayOf(1))
            withContext(Dispatchers.Main) {
                store.recordPlayback(44,"Fixture auto","Artist")
                store.recordPlayback(44,"Fixture auto","Artist")
            }
            done(44)
            assertTrue(File(private,"44.wav").isFile)
            assertEquals(listOf("Fixture manual.wav"),external.listFiles()!!.map{it.name})

            withContext(Dispatchers.Main){store.start(track(45),MusicQuality.Standard)}
            assertTrue(withContext(Dispatchers.IO){started.await(5,TimeUnit.SECONDS)})
            withContext(Dispatchers.Main){store.cancel(45)}
            release.countDown();delay(450)
            assertFalse(store.contains(45));assertFalse(File(private,"45.part").exists())
            assertEquals(listOf("Fixture manual.wav"),external.listFiles()!!.map{it.name})

            val gone=File(base,"removed");assertTrue(external.renameTo(gone))
            withContext(Dispatchers.Main){store.start(track(46),MusicQuality.Standard)}
            done(46);assertTrue(File(private,"46.wav").isFile);assertFalse(external.exists())
            assertNotNull(store.errorMessage)
            withContext(Dispatchers.Main){store.removeAll()};delay(300)
            assertContentEquals(audio,File(gone,"Fixture manual.wav").readBytes())
        } finally { release.countDown();appPrefs.putValues(saved);prefs.clear();base.deleteRecursively() }
    }
}
