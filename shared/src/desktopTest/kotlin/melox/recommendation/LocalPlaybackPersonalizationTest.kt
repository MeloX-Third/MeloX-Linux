package melox.recommendation

import java.io.File
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.jar.Attributes
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import kotlin.test.*
import melox.music.model.MusicArtistRef
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import melox.music.model.MusicTrack
import melox.music.model.ProviderTrackMetadata
import melox.music.provider.ProviderAccountManager
import melox.platform.getPreferences
import melox.settings.DesktopPageAppearance
import melox.settings.DesktopPageAppearancePreference
import melox.settings.MeloXContentLayout

private fun syntheticSong(id: String, title: String = "Invented track", artist: String = "Fixture artist", source: MusicSource = MusicSource.Local) =
    MusicTrack(MusicResourceId(source, id), title, listOf(MusicArtistRef(name = artist)),
        providerMetadata = ProviderTrackMetadata.Local("file:///example-unread/generated.wav", "hidden-fixture-key"))

class LocalPlaybackPersonalizationTest {
    @Test fun consumptionStartsOnlyFromObservedPlaybackAndRejectsProviderLookalikes() {
        val ordinary = syntheticSong("path-is-not-stored")
        val external = syntheticSong("path-is-not-stored", source = MusicSource.Netease)
        assertNull(localPlaybackKey(external))
        assertNull(localPlaybackKey(ordinary.copy(providerMetadata = ProviderTrackMetadata.Empty)))
        val key = assertNotNull(localPlaybackKey(ordinary))
        assertTrue(key.matches(Regex("[a-f0-9]{64}")))
        assertFalse("path" in key)
        val capture = arrayListOf<LocalPlaybackSignal>()
        val monitor = LocalPlaybackSignalWindow { capture += it }
        val consent = LocalPlaybackConsent(13)
        fun sample(permit: LocalPlaybackConsent?, song: MusicTrack, position: Long, playing: Boolean = true) =
            monitor.sample(permit, "occurrence1", song, position, 5000L, playing)
        sample(null, ordinary, 1000)
        sample(null, ordinary, 2000)
        sample(consent, external, 1000)
        sample(consent, external, 2000)
        sample(consent, ordinary, 3000)
        sample(consent, ordinary, 3001, false)
        assertTrue(capture.isEmpty())
        sample(consent, ordinary, 3555)
        assertEquals(listOf(LocalPlaybackSignal(consent, key, LocalPlaybackSignalKind.Started)), capture)
    }

    @Test fun seekDoesNotProduceCompletionAndEarlySkipIsOncePerOccurrence() {
        val events = arrayListOf<LocalPlaybackSignal>()
        val monitor = LocalPlaybackSignalWindow { events += it }
        val permit = LocalPlaybackConsent(7)
        val music = syntheticSong("one")
        fun observe(owner: String, pos: Long) = monitor.sample(permit, owner, music, pos, 10_000, true)
        observe("1", 0)
        observe("1", 1000)
        observe("1", 9500)
        monitor.skip(permit, "1", music)
        monitor.skip(permit, "1", music)
        assertEquals(listOf(LocalPlaybackSignalKind.Started, LocalPlaybackSignalKind.Skipped), events.map { it.kind })
        (0L..9000L step 1000L).forEach { observe("2", it) }
        monitor.skip(permit, "2", music)
        assertEquals(listOf(LocalPlaybackSignalKind.Started, LocalPlaybackSignalKind.Skipped,
            LocalPlaybackSignalKind.Started, LocalPlaybackSignalKind.Completed), events.map { it.kind })
        monitor.sample(LocalPlaybackConsent(8), "2", music, 9700, 10_000, true)
        assertEquals(4, events.size)
    }

    @Test fun rankingUsesOnlyVisibleNativeIDsAndTheirStillPresentArtist() {
        val heard = syntheticSong("a", "Blue Fixture")
        val peer = syntheticSong("b", "Amber Fixture")
        val unrelated = syntheticSong("c", "Red Fixture", "Someone else")
        val foreignSameID = syntheticSong("b", "Foreign title", source = MusicSource.Netease)
        val tallies = mapOf(assertNotNull(localPlaybackKey(heard)) to LocalPlaybackTally(started = 3, completed = 3))
        assertEquals(listOf(peer.id, heard.id), localPlaybackRanking(listOf(foreignSameID, unrelated, heard, peer), tallies).map { it.id })
        assertTrue(localPlaybackRanking(listOf(foreignSameID, unrelated, peer), tallies).isEmpty())
    }

    @Test fun separateJvmPersistsAllowedEventsAndPreventsDisabledOrLateAccountWrites() {
        val root = Files.createTempDirectory("melox-local-playback-regression-")
        try {
            val selected = linkedSetOf<String>()
            for (start in listOf(javaClass.classLoader, Thread.currentThread().contextClassLoader)) {
                var loader = start
                while (loader != null) {
                    if (loader is URLClassLoader) loader.getURLs().filter { it.protocol == "file" }
                        .mapTo(selected) { it.toURI().toASCIIString() }
                    loader = loader.parent
                }
            }
            System.getProperty("java.class.path").split(File.pathSeparator).filter { it.isNotBlank() }
                .mapTo(selected) { File(it).absoluteFile.toURI().toASCIIString() }
            // Manifest classpath works around command-line length limits in native Windows CI.
            val jar = root.resolve("test-classpath.jar")
            val manifest = Manifest().apply {
                mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
                mainAttributes[Attributes.Name.CLASS_PATH] = selected.joinToString(" ")
            }
            JarOutputStream(Files.newOutputStream(jar), manifest).use { }
            val user = root.resolve("private-home")
            Files.createDirectory(user)
            val java = File(System.getProperty("java.home"), "bin/" + if (File.separatorChar == '\\') "java.exe" else "java")
            for (mode in listOf("persist", "reload-and-revoke", "verify-clean")) {
                val log = root.resolve("log-"+mode)
                val pb = ProcessBuilder(java.path, "-Duser.home=$user", "-cp", jar.toString(), LocalPlaybackPersonalizationProbe::class.java.name, mode)
                pb.environment().putAll(mapOf("HOME" to user.toString(), "USERPROFILE" to user.toString(),
                    "APPDATA" to user.resolve("config").toString(), "LOCALAPPDATA" to user.resolve("data").toString(),
                    "XDG_CONFIG_HOME" to user.resolve("config").toString(), "XDG_DATA_HOME" to user.resolve("data").toString()))
                val child = pb.directory(root.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start()
                try {
                    assertTrue(child.waitFor(30, TimeUnit.SECONDS), "Local personalization test subprocess timed out: $mode")
                    assertEquals(0, child.exitValue(), Files.readString(log))
                    assertTrue(Files.readString(log).contains("local-policy-pass:$mode"))
                } finally { if (child.isAlive) child.destroyForcibly().waitFor(5, TimeUnit.SECONDS) }
            }
        } finally { root.toFile().deleteRecursively() }
    }
}

object LocalPlaybackPersonalizationProbe {
    @JvmStatic fun main(args: Array<String>) {
        val home = Path.of(System.getProperty("user.home"))
        check(home.fileName.toString() == "private-home" && home.parent.fileName.toString().startsWith("melox-local-playback-regression-"))
        val store = LocalRecommendationStore
        val key = checkNotNull(localPlaybackKey(syntheticSong("persistent-fixture-reference")))
        val p = getPreferences("local_recommendation")
        val fileKey = "device_playback_tally_v1"
        fun start(consent: LocalPlaybackConsent) = LocalPlaybackSignal(consent, key, LocalPlaybackSignalKind.Started)
        DesktopPageAppearancePreference.select(DesktopPageAppearance.Sonify)
        fun localHome() = MeloXContentLayout.rootPageAvailable(MusicSource.Local, "Home")
        fun allow() {
            store.setAlgorithmEnabled(true)
            store.setPersonalizationConsent(true)
            store.setConsentAt(77)
        }
        when (args.single()) {
            "persist" -> {
                check(store.playbackConsent() == null && !localHome())
                store.setAlgorithmEnabled(true)
                check(store.playbackConsent() == null && !localHome())
                store.setPersonalizationConsent(true)
                check(store.playbackConsent() == null && !localHome())
                check(p.getString(fileKey, "") == "")
                allow()
                check(localHome())
                DesktopPageAppearancePreference.select(DesktopPageAppearance.MeloX)
                check(!localHome())
                DesktopPageAppearancePreference.select(DesktopPageAppearance.Sonify)
                check(localHome())
                val view = checkNotNull(store.openHomeRecommendations())
                val fixture = syntheticSong("persistent-fixture-reference")
                check(view.isCurrent() && view == store.openHomeRecommendations())
                check(view.rank(listOf(fixture)).isEmpty())
                check(view.savedTracks().isEmpty())
                val matching = LocalRecommendationItem("example", fixture.title, fixture.artistText, 1f, 1f, 0f)
                store.writeCandidateTracks(listOf(fixture))
                store.writeRecommendations(listOf(matching))
                check(view.savedTracks().map { it.id } == listOf(fixture.id))
                val candidates = org.json.JSONArray(p.getString("candidate_tracks", "[]"))
                val unrecognized = org.json.JSONObject().put("source", "unknown-service").put("id", fixture.id.value)
                    .put("title", fixture.title).put("artist", fixture.artistText)
                val legacy = org.json.JSONArray().put(unrecognized).put(org.json.JSONObject().put("source", "local"))
                    .put(candidates.getJSONObject(0))
                p.putString("candidate_tracks", legacy.toString())
                val kept = view.savedTracks().single()
                check(kept.id == fixture.id && kept.artworkUrl == null)


                val permit = checkNotNull(store.playbackConsent())
                check(store.recordLocalPlayback(start(permit)))
                check(store.localPlaybackTallies(permit)[key]?.started == 1)
                check(view == store.openHomeRecommendations() && view.rank(listOf(fixture)) == listOf(fixture))
                val serialized = p.getString(fileKey, "").orEmpty()
                check(key in serialized)
                check(listOf("persistent-fixture-reference", "hidden-fixture-key", "Fixture artist", "file:", "http", "account").none { it in serialized })
            }
            "reload-and-revoke" -> {
                val old = checkNotNull(store.playbackConsent())
                val oldView = checkNotNull(store.openHomeRecommendations())
                check(store.localPlaybackTallies(old)[key]?.started == 1)
                store.setAlgorithmEnabled(false)
                check(store.playbackConsent() == null)
                check(store.openHomeRecommendations() == null && !oldView.isCurrent())
                check(oldView.savedTracks().isEmpty())
                check(oldView.rank(listOf(syntheticSong("persistent-fixture-reference"))).isEmpty())
                check(store.localPlaybackTallies(old).isEmpty())
                check(!store.recordLocalPlayback(start(old)))
                store.setAlgorithmEnabled(true)
                val resumed = checkNotNull(store.playbackConsent())
                check(oldView != store.openHomeRecommendations() && !oldView.isCurrent())
                check(resumed != old)
                check(!store.recordLocalPlayback(start(old)))
                store.setPersonalizationConsent(false)
                check(store.playbackConsent() == null)
                check(p.getString(fileKey, "") == "")
                allow() // Deliberately reuse the same explicit timestamp; generation must still change.
                val new = checkNotNull(store.playbackConsent())
                check(new != resumed && !store.recordLocalPlayback(start(resumed)))
                check(store.localPlaybackTallies(new).isEmpty())
                check(store.recordLocalPlayback(start(new)))
                store.fencePlaybackCallbacks()
                val afterRelease = checkNotNull(store.playbackConsent())
                check(afterRelease != new && !store.recordLocalPlayback(start(new)))
                check(store.localPlaybackTallies(afterRelease)[key]?.started == 1)
                ProviderAccountManager().logout(MusicSource.Jellyfin)
                check(store.playbackConsent() == null && !localHome())
                check(!store.recordLocalPlayback(start(afterRelease)))
                check(!store.storeAnalysisResults(afterRelease, emptyList(), LocalModelMetadata(sampleCount = 44, trackCount = 44, trainedAtMs = 77)))
                check(p.getString(fileKey, "") == "")
            }
            "verify-clean" -> {
                check(store.playbackConsent() == null)
                allow()
                check(store.localPlaybackTallies(checkNotNull(store.playbackConsent())).isEmpty())
                store.clearPersonalization()
            }
            else -> error("unknown probe mode")
        }
        println("local-policy-pass:"+args.single())
    }
}
