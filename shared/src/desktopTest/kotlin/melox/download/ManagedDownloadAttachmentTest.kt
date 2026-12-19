package melox.download

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.json.JSONArray
import org.json.JSONObject

@OptIn(ExperimentalCoroutinesApi::class, DelicateCoroutinesApi::class)
class ManagedDownloadAttachmentTest {
    private fun runFixture(block: suspend (File) -> Unit) = runBlocking {
        val main = newSingleThreadContext("native-attachment-test")
        val folder = Files.createTempDirectory("native-attachment-test").toFile()
        Dispatchers.setMain(main)
        try { block(folder) }
        finally {
            Dispatchers.resetMain()
            main.close()
            folder.deleteRecursively()
        }
    }

    private fun seed(folder: File, id: Long, cover: String, lyric: String): JSONObject {
        val audio = File(folder,"$id.wav").apply { writeBytes(byteArrayOf(0,1,2,3)) }
        File(folder,"$id.jpg").writeText(cover)
        File(folder,"$id.lyrics.json").writeText(JSONObject().put("lines",JSONArray().put(
            JSONObject().put("timeMs",500).put("text",lyric))).toString())
        return JSONObject().put("id",id).put("name","Fixture $id").put("artists","One fixture")
            .put("fileName",audio.name).put("byteCount",audio.length()).put("downloadedAt",System.currentTimeMillis())
            .put("artworkFileName","$id.jpg").put("lyricsFileName","$id.lyrics.json")
    }

    private suspend fun load(folder: File, vararg rows: JSONObject): MeloXDownloadStore {
        File(folder,"index.json").writeText(JSONArray(rows.toList()).toString())
        return MeloXDownloadStore(folder).also { withTimeout(5_000) { it.awaitLocalPresentationIndex() } }
    }

    @Test fun coldIndexRestoresBothOwnedPairsWithNoCrossIdFallback() = runFixture { d ->
        val store = load(d,seed(d,701,"painting-one","lyric-one"),seed(d,702,"painting-two","lyric-two"))
        assertEquals("painting-one",store.readPlaybackArtwork(701)?.decodeToString())
        assertEquals("painting-two",store.readPlaybackArtwork(702)?.decodeToString())
        assertEquals("lyric-one",store.localLyrics(701)?.lines?.single()?.text)
        assertEquals("lyric-two",store.localLyrics(702)?.lines?.single()?.text)
        assertNull(store.readPlaybackArtwork(703))
        assertNull(store.localLyrics(703))
    }

    @Test fun wrongEmbeddedFilenameCannotUseAnotherSongsFilesOrTraverse() = runFixture { d ->
        val one = seed(d,701,"painting-one","lyric-one")
        val two = seed(d,702,"painting-two","lyric-two")
        one.put("artworkFileName","702.jpg").put("lyricsFileName","../702.lyrics.json")
        two.put("fileName","701.wav")
        val store = load(d,one,two)
        for (id in listOf(701L,702L)) {
            assertNull(store.readPlaybackArtwork(id)); assertNull(store.localLyrics(id))
        }
    }

    @Test fun disappearedOversizedOrSymlinkSiblingIsNotAnAttachment() = runFixture { d ->
        val item = seed(d,701,"painting-one","lyric-one")
        val store = load(d,item)
        val cover = File(d,"701.jpg")
        check(cover.delete())
        val arbitrary = File(d,"arbitrary-sibling").apply { writeText("not a cover") }
        // On systems that disallow symlink creation, pointer traversal is covered by the direct name test.
        runCatching { Files.createSymbolicLink(cover.toPath(),arbitrary.toPath()) }
        assertNull(store.readPlaybackArtwork(701))
        File(d,"701.lyrics.json").delete()
        assertNull(store.localLyrics(701))
        assertNull(readManagedDownloadBytes(d,arbitrary.name,4))
        assertNull(managedDownloadFile(d,"./arbitrary-sibling"))
        assertNull(managedDownloadFile(d,"../arbitrary-sibling"))
    }

    @Test fun replacedAudioDoesNotKeepOldPresentationAcrossColdHydration() = runFixture { d ->
        val item = seed(d,701,"painting-one","lyric-one")
        val audio = File(d,"701.wav")
        audio.writeBytes(byteArrayOf(9,9,9,9))
        Files.setLastModifiedTime(audio.toPath(),FileTime.fromMillis(item.getLong("downloadedAt") + 30_000))
        val store = load(d,item)
        assertNull(store.readPlaybackArtwork(701))
        assertNull(store.localLyrics(701))
    }

    @Test fun changedByteCountCannotBeTrustedFromRefreshedFileSize() = runFixture { d ->
        val item = seed(d,701,"painting-one","lyric-one")
        File(d,"701.wav").appendBytes(byteArrayOf(9,9))
        val store = load(d,item)
        assertNull(store.readPlaybackArtwork(701))
        assertNull(store.localLyrics(701))
    }
}
