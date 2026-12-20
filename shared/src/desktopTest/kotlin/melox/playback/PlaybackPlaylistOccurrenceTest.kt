package melox.playback

import java.io.File
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.jar.Attributes
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import melox.library.playlistTrackOccurrences
import melox.model.SearchSong
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import melox.music.model.MusicTrack
import melox.settings.MeloXSettingsPreferences
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

private val collection = MusicResourceId(MusicSource.Local, "ci-occurrence-playlist")
private fun track(name: String, source: MusicSource = MusicSource.Local) = SearchSong(
    10L, name, "Synthetic artist", "Synthetic album", null,
    providerTrack = MusicTrack(MusicResourceId(source, name), name, emptyList()),
)
private val playlistRows = listOf(track("sand"), track("blue"), track("moon"), track("blue"), track("stone"))
private val originalOccurrences = playlistTrackOccurrences(collection, playlistRows)

class PlaybackPlaylistOccurrenceTest {
    @Test fun onlyExactSourceQualifiedRowsFromOnePlaylistMayCarryOccurrences() {
        val rows = listOf(playlistRows[1], playlistRows[3])
        val occurrences = listOf(originalOccurrences[1], originalOccurrences[3])
        assertEquals(occurrences, vettedLocalPlaylistOccurrences(rows, occurrences))
        assertTrue(vettedLocalPlaylistOccurrences(listOf(track("blue", MusicSource.QQMusic), rows[1]), occurrences).isEmpty())
        assertTrue(vettedLocalPlaylistOccurrences(rows, listOf(occurrences[0], occurrences[0])).isEmpty())
        val otherPlaylist = MusicResourceId(MusicSource.Local, "ci-different-playlist")
        val otherOccurrence = requireNotNull(occurrences[1]).copy(playlist = otherPlaylist)
        assertTrue(vettedLocalPlaylistOccurrences(rows, listOf(occurrences[0], otherOccurrence)).isEmpty())
        assertTrue(vettedLocalPlaylistOccurrences(rows, occurrences.dropLast(1)).isEmpty())
    }

    @Test fun queueOccurrenceCodecIgnoresBadOrLegacyDataWithoutReplacingTheTrack() {
        val row = playlistRows[3]
        val occurrence = requireNotNull(originalOccurrences[3])
        val raw = localPlaylistOccurrenceToJson(occurrence).toString()
        assertEquals(occurrence, localPlaylistOccurrenceFromJson(JSONObject(raw), row))
        assertNull(localPlaylistOccurrenceFromJson(null, row))
        assertNull(localPlaylistOccurrenceFromJson(JSONObject(raw), track("blue", MusicSource.QQMusic)))
        assertNull(localPlaylistOccurrenceFromJson(JSONObject(raw).put("track", "other-local-track"), row))
        assertNull(localPlaylistOccurrenceFromJson(JSONObject(raw).put("ordinal", -1), row))
        assertNull(localPlaylistOccurrenceFromJson(JSONObject(raw).put("ordinal", "1"), row))
        assertNull(localPlaylistOccurrenceFromJson(JSONObject(raw).put("count", 1), row))
        assertNull(localPlaylistOccurrenceFromJson(JSONObject(raw).put("revision", "invalid"), row))
    }

    @Test fun goodOccurrenceAndEntryIdSurviveReorderAndFreshJvmRestore() {
        val root = Files.createTempDirectory("melox-occurrence-regression-").toRealPath()
        try {
            // A small manifest JAR avoids the Windows command-length limit with Gradle's long test classpath.
            val classpath = createChildClasspath(root)
            runChild(root, classpath, "write")
            runChild(root, classpath, "restore")
        } finally {
            // No following symlinks or cleaning any parent directory. Children are stopped by runChild.
            Files.walk(root).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }
    }

    private fun createChildClasspath(root: Path): Path {
        val paths = linkedSetOf<String>()
        val loaders = listOf(javaClass.classLoader, Thread.currentThread().contextClassLoader)
        for (start in loaders) {
            var loader = start
            while (loader != null) {
                if (loader is URLClassLoader) loader.getURLs().filter { it.protocol == "file" }.mapTo(paths) { it.toURI().toASCIIString() }
                loader = loader.parent
            }
        }
        System.getProperty("java.class.path").split(File.pathSeparator).filter { it.isNotBlank() }
            .mapTo(paths) { File(it).absoluteFile.toURI().toASCIIString() }
        assertTrue("The isolated regression JVM needs a runtime classpath", paths.isNotEmpty())
        val manifest = Manifest().apply {
            mainAttributes.put(Attributes.Name.MANIFEST_VERSION, "1.0")
            mainAttributes.put(Attributes.Name.CLASS_PATH, paths.joinToString(" "))
        }
        val jar = root.resolve("occurrence-test-classpath.jar")
        JarOutputStream(Files.newOutputStream(jar), manifest).close()
        return jar
    }

    private fun runChild(root: Path, classpath: Path, phase: String) {
        val executable = if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) "java.exe" else "java"
        val java = Path.of(System.getProperty("java.home"), "bin", executable)
        val output = root.resolve("$phase.log")
        val builder = ProcessBuilder(java.toString(), "-Duser.home=$root", "-Djava.util.prefs.userRoot=$root",
            "-Djava.io.tmpdir=$root", "-Dhttp.proxyHost=127.0.0.1", "-Dhttp.proxyPort=9",
            "-Dhttps.proxyHost=127.0.0.1", "-Dhttps.proxyPort=9", "-cp", classpath.toString(),
            PlaylistOccurrenceCheckpointChild::class.java.name, root.toString(), phase)
            .directory(root.toFile()).redirectErrorStream(true).redirectOutput(output.toFile())
        builder.environment().apply {
            put("HOME", root.toString())
            put("USERPROFILE", root.toString())
            put("XDG_CONFIG_HOME", root.resolve("config").toString())
            put("XDG_CACHE_HOME", root.resolve("cache").toString())
            put("XDG_DATA_HOME", root.resolve("data").toString())
            put("APPDATA", root.resolve("appdata").toString())
            put("LOCALAPPDATA", root.resolve("localappdata").toString())
        }
        val child = builder.start()
        try {
            assertTrue("Occurrence checkpoint JVM ($phase) did not finish", child.waitFor(90, TimeUnit.SECONDS))
            val log = Files.readString(output)
            assertEquals("Occurrence checkpoint JVM ($phase) failed:\n${log.takeLast(3000)}", 0, child.exitValue())
            assertTrue("Missing success marker from a real checkpoint JVM ($phase)", "OCCURRENCE_CHECKPOINT_OK:$phase" in log)
        } finally {
            if (child.isAlive) {
                child.destroyForcibly()
                assertTrue("Could not stop isolated occurrence test JVM ($phase)", child.waitFor(15, TimeUnit.SECONDS))
            }
        }
    }
}

/** Each invocation is a fresh JVM with its own private home; it never changes the test runner's global queue. */
object PlaylistOccurrenceCheckpointChild {
    @JvmStatic fun main(args: Array<String>) {
        try {
            require(args.size == 2 && args[1] in setOf("write", "restore"))
            val expected = Path.of(args[0]).toRealPath()
            require(expected.fileName.toString().startsWith("melox-occurrence-regression-"))
            require(expected == Path.of(System.getProperty("user.home")).toRealPath())
            require(expected == Path.of(System.getProperty("user.dir")).toRealPath())
            require(Files.isRegularFile(expected.resolve("occurrence-test-classpath.jar")))
            val token = requireNotNull(originalOccurrences[3])
            when (args[1]) {
                "write" -> {
                    MeloXSettingsPreferences.setBoolean("playback_save_queue", true)
                    val order = listOf(3, 1, 2)
                    val player = MeloXDesktopPlayer()
                    player.setMediaItems(order.map(playlistRows::get), 0, 0L, emptyList(), emptyList(), order.map(originalOccurrences::get))
                    PlaybackCommands.publishQueue(player)
                    val first = PlaybackCommands.queue.value
                    assertEquals(token, first.activePlaylistOccurrence)
                    val entry = first.entryIds[0]
                    player.move(0, 2)
                    val moved = PlaybackCommands.queue.value
                    assertEquals(2, moved.index)
                    assertEquals(entry, moved.entryIds[moved.index])
                    assertEquals(token, moved.activePlaylistOccurrence)
                    Files.writeString(expected.resolve("expected-entry-id"), entry)
                }
                "restore" -> {
                    val entry = Files.readString(expected.resolve("expected-entry-id"))
                    val stored = requireNotNull(MeloXPlaybackQueueStore.read())
                    assertEquals(2, stored.index)
                    assertEquals(entry, stored.items[stored.index].entryId)
                    assertEquals(token, stored.items[stored.index].playlistOccurrence)
                    val cold = MeloXDesktopPlayer()
                    cold.restore(stored.items, stored.index, stored.positionMs)
                    PlaybackCommands.publishQueue(cold)
                    assertEquals(entry, PlaybackCommands.queue.value.entryIds[2])
                    assertEquals(token, PlaybackCommands.queue.value.activePlaylistOccurrence)
                    assertFalse(cold.playWhenReady)
                }
            }
            println("OCCURRENCE_CHECKPOINT_OK:${args[1]}")
        } catch (failure: Throwable) {
            failure.printStackTrace()
            kotlin.system.exitProcess(1)
        }
        kotlin.system.exitProcess(0)
    }
}
