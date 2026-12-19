package melox.provider.local

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.FileTime
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlin.test.*
import melox.model.SearchSong
import melox.platform.getPreferences

class LocalMetadataTest {
    private suspend fun withLocalFixture(block: suspend (File,LocalMusicRepository,LocalMediaScanner)->Unit) {
        val root=Files.createTempDirectory("l08-meta-").toFile()
        val prefs=getPreferences("l08_fixture_"+UUID.randomUUID())
        try {
            val repo=LocalMusicRepository(prefs)
            block(root,repo,LocalMediaScanner(repo))
        } finally { prefs.clear(); root.deleteRecursively() }
    }

    private fun recognized(name:String="Identified title")=SearchSong(98123,name,"Identified artist","Identified album",null)

    @Test fun unchangedAndPureTouchKeepRecognizedMetadataVisibleInLocalLibraryAndSearch()=runBlocking<Unit>{
        withLocalFixture { root,repo,scanner->
            val one=File(root,"one/Artist - Twin.wav").apply{writeSyntheticWav(this)}
            val two=File(root,"two/Artist - Twin.wav").apply{writeSyntheticWav(this,5)}
            val bytes=one.readBytes()
            val initial=scanner.importSelectedDirectory(root).single{it.contentUri==one.toURI().toString()}
            val saved=assertNotNull(repo.updateRecognition(initial,recognized()))
            assertEquals(64,assertNotNull(saved.recognitionFingerprint).length)
            repo.setFavorite(initial.fileKey,true)
            scanner.importSelectedDirectory(root)
            Files.setLastModifiedTime(one.toPath(),FileTime.fromMillis(initial.lastModifiedMs+60000))
            val rescanned=scanner.importSelectedDirectory(root)
            val current=rescanned.single{it.contentUri==one.toURI().toString()}
            assertEquals(initial.fileKey,current.fileKey)
            assertTrue(current.isFavorite)
            assertEquals(98123L,current.recognizedNeteaseId)
            val provider=LocalProvider(repository=repo)
            val shown=provider.aggregationTracks(1,25).items.single{it.id.value==initial.fileKey}
            assertEquals("Identified title",shown.title)
            assertEquals("Identified artist",shown.artistText)
            assertEquals("Identified album",shown.album?.name)
            assertEquals(1,provider.openCatalogSearch("identified title").count)
            assertEquals(2,provider.openCatalogSearch("Artist - Twin").count)
            assertNull(rescanned.single{it.contentUri==two.toURI().toString()}.recognizedNeteaseId)
            assertContentEquals(bytes,one.readBytes())
        }
    }

    @Test fun aReplacementAndAnInPlaceContentChangeDoNotInheritRecognition()=runBlocking<Unit>{
        withLocalFixture { root,repo,scanner->
            val one=File(root,"one/Twin.wav").apply{writeSyntheticWav(this)}
            val two=File(root,"two/Twin.wav").apply{writeSyntheticWav(this,5)}
            val initial=scanner.importSelectedDirectory(root).single{it.contentUri==one.toURI().toString()}
            assertNotNull(repo.updateRecognition(initial,recognized()))
            repo.setFavorite(initial.fileKey,true)
            // Same existing object, changed audio, same length: keep the file's favourite but not its old match.
            writeSyntheticWav(one,30)
            Files.setLastModifiedTime(one.toPath(),FileTime.fromMillis(initial.lastModifiedMs+30000))
            val edited=scanner.importSelectedDirectory(root).single{it.contentUri==one.toURI().toString()}
            assertNull(edited.recognizedNeteaseId)
            if (initial.fileObjectKey!=null) {
                assertTrue(edited.isFavorite)
                assertEquals(initial.fileKey,edited.fileKey)
            }
            assertNotNull(repo.updateRecognition(edited,recognized()))
            repo.setFavorite(edited.fileKey,true)
            val replacement=File(root,"one/new.wav").apply{writeSyntheticWav(this,45)}
            Files.setLastModifiedTime(replacement.toPath(),FileTime.fromMillis(edited.lastModifiedMs+60000))
            Files.move(replacement.toPath(),one.toPath(),REPLACE_EXISTING)
            val records=scanner.importSelectedDirectory(root)
            val new=records.single{it.contentUri==one.toURI().toString()}
            val untouched=records.single{it.contentUri==two.toURI().toString()}
            assertEquals(initial.sizeBytes,new.sizeBytes)
            assertNull(new.recognizedNeteaseId)
            assertFalse(new.isFavorite)
            assertNotEquals(edited.fileKey,new.fileKey)
            assertNull(untouched.recognizedNeteaseId)
            assertFalse(untouched.isFavorite)
            assertNotEquals(new.fileKey,untouched.fileKey)
            assertEquals(new.fileKey,scanner.importSelectedDirectory(root).single{it.contentUri==one.toURI().toString()}.fileKey)
            // Replacing again must not recycle the first file's key or retarget old playlist memberships.
            val history = mutableSetOf(initial.fileKey, new.fileKey)
            for (cycle in 1..2) {
                val step = File(root,"one/replacement-$cycle.tmp").apply { writeSyntheticWav(this,(cycle+80).toShort()) }
                Files.setLastModifiedTime(step.toPath(),FileTime.fromMillis(new.lastModifiedMs + cycle * 60000))
                if (cycle == 2) {
                    assertTrue(one.delete())
                    assertTrue(scanner.importSelectedDirectory(root).none { it.contentUri == one.toURI().toString() })
                }
                Files.move(step.toPath(),one.toPath(),REPLACE_EXISTING)
                val current = scanner.importSelectedDirectory(root).single { it.contentUri == one.toURI().toString() }
                assertTrue(history.add(current.fileKey), "A former file identity was recycled")
                assertFalse(current.isFavorite)
                assertNull(current.recognizedNeteaseId)
            }
        }
    }

    @Test fun staleRecognitionCannotBringBackAnExplicitlyClearedAssociation()=runBlocking<Unit>{
        withLocalFixture { root,repo,scanner->
            val file=File(root,"A.wav").apply{writeSyntheticWav(this)}
            val initial=scanner.importSelectedDirectory(root).single()
            val old=assertNotNull(repo.updateRecognition(initial,recognized()))
            repo.replaceTracks(listOf(old.copy(recognizedNeteaseId=null,recognizedTitle=null,
                recognizedArtist=null,recognizedAlbum=null,recognizedArtworkUrl=null,recognitionFingerprint=null)))
            assertNull(repo.updateRecognition(old,recognized("Late title")))
            assertNull(scanner.importSelectedDirectory(root).single().recognizedTitle)
            assertEquals(0,LocalProvider(repository=repo).openCatalogSearch("Late title").count)
            assertTrue(file.exists())
        }
    }
}

private fun writeSyntheticWav(file: File, amplitude: Short = 0, length: Int = 200) {
    file.parentFile?.mkdirs()
    val pcmBytes = length * 2
    val bytes = ByteBuffer.allocate(44 + pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
    bytes.put("RIFF".toByteArray()).putInt(36 + pcmBytes).put("WAVEfmt ".toByteArray())
        .putInt(16).putShort(1).putShort(1).putInt(8000).putInt(16000)
        .putShort(2).putShort(16).put("data".toByteArray()).putInt(pcmBytes)
    repeat(length) { bytes.putShort(if (it % 2 == 0) amplitude else (-amplitude.toInt()).toShort()) }
    file.writeBytes(bytes.array())
}
