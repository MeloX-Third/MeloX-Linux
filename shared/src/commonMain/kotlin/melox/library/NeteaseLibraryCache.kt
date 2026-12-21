package melox.library

import melox.platform.meloXDataDir
import melox.model.SearchSong
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Persistent metadata cache with one network refresh per cold-start process. */
class NeteaseLibraryCache(private val directory: File = File(meloXDataDir(), "netease_library_cache")) {

    suspend fun loadSnapshot(userId: Long): NeteaseLibrarySnapshot? =
        snapshotWrites.withLock { loadSnapshotWhileLocked(userId) }

    private fun snapshotFile(userId: Long) = File(directory, "library_$userId.json")

    private suspend fun loadSnapshotWhileLocked(userId: Long): NeteaseLibrarySnapshot? =
        readJson(snapshotFile(userId), ::decodeSnapshot)

    suspend fun saveSnapshot(userId: Long, snapshot: NeteaseLibrarySnapshot) {
        snapshotWrites.withLock { writeJson(snapshotFile(userId)) { encodeSnapshot(snapshot) } }
    }

    /** A transient order-source failure must not replace a verified offline snapshot. */
    suspend fun saveRefreshedSnapshot(userId: Long, snapshot: NeteaseLibrarySnapshot) {
        snapshotWrites.withLock {
            if (snapshot.favoriteOrderedIds == null && loadSnapshotWhileLocked(userId)?.favoriteOrderedIds != null) return
            writeJson(snapshotFile(userId)) { encodeSnapshot(snapshot) }
        }
    }

    /**
     * The wide screen requests only the visible section. It must not manufacture a full snapshot
     * or extend the lifetime of untouched history, favorites, or playlists by refreshing one field.
     */
    suspend fun updateExistingLibrarySnapshot(
        userId: Long,
        checkOwner: () -> Unit,
        update: (NeteaseLibrarySnapshot) -> NeteaseLibrarySnapshot,
    ) = withContext(Dispatchers.IO) {
        checkOwner()
        snapshotWrites.withLock {
            checkOwner()
            val file = snapshotFile(userId)
            val originalTimestamp = file.lastModified()
            val original = loadSnapshotWhileLocked(userId) ?: return@withLock
            val next = update(original)
            if (original == next) return@withLock
            // The cache's normal writer and budget remain authoritative. Other legacy section
            // readers keep the same total snapshot age as before this partial update.
            val encoded = encodeSnapshot(next)
            val temporary = File.createTempFile(file.name + ".", ".tmp", directory)
            try {
                temporary.writeText(encoded.toString())
                if (originalTimestamp <= 0 || !temporary.setLastModified(originalTimestamp)) return@withLock
                checkOwner()
                try {
                    java.nio.file.Files.move(temporary.toPath(), file.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                    // Keep the previous snapshot intact if we cannot uphold this guarded replacement.
                    return@withLock
                }
            } finally { temporary.delete() }
        }
    }

    suspend fun loadPlaylistDetail(playlistId: Long): NeteasePlaylistDetail? = readJson(
        file = File(directory, "playlist_$playlistId.json"),
        decode = ::decodePlaylistDetail,
    )

    suspend fun savePlaylistDetail(playlistId: Long, detail: NeteasePlaylistDetail) {
        writeJson(File(directory, "playlist_$playlistId.json")) { encodePlaylistDetail(detail) }
    }

    suspend fun loadHomeContent(cacheKey: String): NeteaseHomeContent? = readJson(File(directory, "home_${safeCacheKey(cacheKey)}.json")) { value ->
        NeteaseHomeContent(
            playlists = decodePlaylists(value.optJSONArray("playlists") ?: JSONArray()),
            newSongs = decodeSongs(value.optJSONArray("newSongs") ?: JSONArray()),
            recentlyTrending = decodeSongs(value.optJSONArray("recentlyTrending") ?: JSONArray()),
            tailoredSongs = decodeSongs(value.optJSONArray("tailoredSongs") ?: JSONArray()),
            chartPlaylists = decodePlaylists(value.optJSONArray("chartPlaylists") ?: JSONArray()),
            radarPlaylists = decodePlaylists(value.optJSONArray("radarPlaylists") ?: JSONArray()),
            personalPlaylists = decodePlaylists(value.optJSONArray("personalPlaylists") ?: JSONArray()),
            regionalSongs = decodeSongs(value.optJSONArray("regionalSongs") ?: JSONArray()),
            roamingSongs = decodeSongs(value.optJSONArray("roamingSongs") ?: JSONArray()),
            similarSongs = decodeSongs(value.optJSONArray("similarSongs") ?: JSONArray()),
            podcasts = decodeHomePodcasts(value.optJSONArray("podcasts") ?: JSONArray()),
            newAlbums = decodeAlbums(value.optJSONArray("newAlbums") ?: JSONArray()),
        )
    }
    suspend fun saveHomeContent(cacheKey: String, content: NeteaseHomeContent) {
        writeJson(File(directory, "home_${safeCacheKey(cacheKey)}.json")) { JSONObject()
            .put("playlists", encodePlaylists(content.playlists)).put("newSongs", encodeSongs(content.newSongs))
            .put("recentlyTrending", encodeSongs(content.recentlyTrending)).put("tailoredSongs", encodeSongs(content.tailoredSongs))
            .put("chartPlaylists", encodePlaylists(content.chartPlaylists))
            .put("radarPlaylists", encodePlaylists(content.radarPlaylists)).put("personalPlaylists", encodePlaylists(content.personalPlaylists))
            .put("regionalSongs", encodeSongs(content.regionalSongs)).put("roamingSongs", encodeSongs(content.roamingSongs))
            .put("similarSongs", encodeSongs(content.similarSongs)).put("podcasts", encodeHomePodcasts(content.podcasts))
            .put("newAlbums", encodeAlbums(content.newAlbums)) }
    }

    suspend fun loadExplore(category: String): List<NeteasePlaylistSummary>? = readJson(
        File(directory, "explore_${category.hashCode()}.json"),
    ) { value -> decodePlaylists(value.optJSONArray("playlists") ?: JSONArray()) }

    suspend fun saveExplore(category: String, playlists: List<NeteasePlaylistSummary>) {
        writeJson(
            File(directory, "explore_${category.hashCode()}.json"),
        ) { JSONObject().put("playlists", encodePlaylists(playlists)) }
    }

    private suspend fun <T> readJson(file: File, decode: (JSONObject) -> T): T? =
        withContext(Dispatchers.IO) {
            runCatching {
                if (!file.isFile) return@runCatching null
                if (System.currentTimeMillis() - file.lastModified() > MAX_CACHE_AGE_MS) {
                    file.delete()
                    return@runCatching null
                }
                decode(JSONObject(file.readText()))
            }.getOrNull()
        }

    private suspend fun writeJson(file: File, value: () -> JSONObject) = withContext(Dispatchers.IO) {
        directory.mkdirs()
        val encoded = value().toString()
        val temporary = File(file.parentFile, "${file.name}.tmp")
        temporary.writeText(encoded)
        if (!temporary.renameTo(file)) {
            file.writeText(encoded)
            temporary.delete()
        }
        pruneCache()
    }

    private fun pruneCache() = DesktopLibraryCacheBudget.applyTo(directory)

    companion object {
        private val snapshotWrites = Mutex()
        private val refreshedLibraries = mutableSetOf<Long>()
        private val refreshedPlaylists = mutableSetOf<Long>()
        private val refreshedHomes = mutableSetOf<String>()
        private val refreshedExplore = mutableSetOf<String>()

        /** Returns true only for the first automatic refresh in this app process. */
        @Synchronized
        fun beginLibraryColdStartRefresh(userId: Long): Boolean =
            boundedAdd(refreshedLibraries, userId)

        /** Each opened playlist is refreshed at most once in this app process. */
        @Synchronized
        fun beginPlaylistColdStartRefresh(playlistId: Long): Boolean =
            boundedAdd(refreshedPlaylists, playlistId)

        @Synchronized
        fun beginHomeColdStartRefresh(cacheKey: String): Boolean = boundedAdd(refreshedHomes, cacheKey)

        @Synchronized
        fun beginExploreColdStartRefresh(category: String): Boolean = boundedAdd(refreshedExplore, category)

        private fun <T> boundedAdd(values: MutableSet<T>, value: T): Boolean {
            if (!values.add(value)) return false
            while (values.size > MAX_REFRESH_KEYS) values.remove(values.first())
            return true
        }

        private const val MAX_CACHE_AGE_MS = 30L * 24L * 60L * 60L * 1_000L
        private const val MAX_REFRESH_KEYS = 256
    }
}

private fun encodeSnapshot(value: NeteaseLibrarySnapshot) = JSONObject()
    .put("playlists", encodePlaylists(value.playlists))
    .put("likedSongs", encodeSongs(value.likedSongs))
    .put("recentSongs", encodeSongs(value.recentSongs))
    .put("likedPlaylistId", value.likedPlaylistId)
    .apply { value.favoriteOrderedIds?.let { put("favoriteOrderedIds", JSONArray(it)) } }

private fun decodeSnapshot(value: JSONObject) = NeteaseLibrarySnapshot(
    playlists = decodePlaylists(value.optJSONArray("playlists") ?: JSONArray()),
    likedSongs = decodeSongs(value.optJSONArray("likedSongs") ?: JSONArray()),
    recentSongs = decodeSongs(value.optJSONArray("recentSongs") ?: JSONArray()),
    likedPlaylistId = value.optLong("likedPlaylistId", -1L).takeIf { it > 0L },
    favoriteOrderedIds = value.optJSONArray("favoriteOrderedIds")?.let { array ->
        mergeLikedSongIds(emptyList(), List(array.length()) { array.optLong(it) })
    },
)

private fun encodePlaylistDetail(value: NeteasePlaylistDetail) = JSONObject()
    .put("summary", encodePlaylist(value.summary))
    .put("songs", encodeSongs(value.songs))

private fun decodePlaylistDetail(value: JSONObject): NeteasePlaylistDetail {
    val summary = decodePlaylist(value.getJSONObject("summary"))
    return NeteasePlaylistDetail(
        summary = summary,
        songs = decodeSongs(value.optJSONArray("songs") ?: JSONArray()),
    )
}

private fun encodePlaylists(values: List<NeteasePlaylistSummary>) = JSONArray().apply {
    values.forEach { put(encodePlaylist(it)) }
}

private fun decodePlaylists(values: JSONArray) = buildList {
    for (index in 0 until values.length()) {
        values.optJSONObject(index)?.let { add(decodePlaylist(it)) }
    }
}

private fun encodePlaylist(value: NeteasePlaylistSummary) = JSONObject()
    .put("id", value.id)
    .put("name", value.name)
    .put("coverUrl", value.coverUrl)
    .put("trackCount", value.trackCount)
    .put("creatorName", value.creatorName)
    .put("creatorUserId", value.creatorUserId)
    .put("playCount", value.playCount)
    .put("description", value.description)
    .put("copywriter", value.copywriter)
    .put("specialType", value.specialType)

private fun decodePlaylist(value: JSONObject) = NeteasePlaylistSummary(
    id = value.getLong("id"),
    name = value.optString("name"),
    coverUrl = value.optNullableString("coverUrl"),
    trackCount = value.optInt("trackCount"),
    creatorName = value.optString("creatorName"),
    creatorUserId = value.optLong("creatorUserId", -1L).takeIf { it > 0L },
    playCount = value.optLong("playCount"),
    description = value.optNullableString("description"),
    copywriter = value.optNullableString("copywriter"),
    specialType = value.optInt("specialType", -1).takeIf { it >= 0 },
)

private fun encodeAlbums(values: List<melox.network.MeloXAlbumSummary>) = JSONArray().apply {
    values.forEach { album -> put(JSONObject().put("id", album.id).put("name", album.name)
        .put("artworkUrl", album.artworkUrl).put("artistText", album.artistText).put("type", album.type)
        .put("publishTime", album.publishTime).put("size", album.size)) }
}

private fun decodeAlbums(values: JSONArray) = buildList {
    for (index in 0 until values.length()) {
        val album = values.optJSONObject(index) ?: continue
        val id = album.optLong("id", 0L)
        if (id > 0) add(melox.network.MeloXAlbumSummary(id, album.optString("name"), album.optNullableString("artworkUrl"),
            album.optString("artistText"), album.optNullableString("type"),
            if (album.has("publishTime") && !album.isNull("publishTime")) album.optLong("publishTime") else null,
            if (album.has("size") && !album.isNull("size")) album.optInt("size") else null))
    }
}

private fun encodeSongs(values: List<SearchSong>) = JSONArray().apply {
    values.forEach { song ->
        put(
            JSONObject()
                .put("id", song.id)
                .put("name", song.name)
                .put("artists", song.artists)
                .put("album", song.album)
                .put("albumId", song.albumId ?: JSONObject.NULL)
                .put("artistId", song.artistId ?: JSONObject.NULL)
                .put("artworkUrl", song.artworkUrl)
                .put("durationMs", song.durationMs),
        )
    }
}

private fun decodeSongs(values: JSONArray) = buildList {
    for (index in 0 until values.length()) {
        val song = values.optJSONObject(index) ?: continue
        add(
            SearchSong(
                id = song.getLong("id"),
                name = song.optString("name"),
                artists = song.optString("artists"),
                album = song.optString("album"),
                albumId = song.optLong("albumId").takeIf { it > 0L },
                artistId = song.optLong("artistId").takeIf { it > 0L },
                artworkUrl = song.optNullableString("artworkUrl"),
                durationMs = song.optLong("durationMs"),
            ),
        )
    }
}

private fun encodeHomePodcasts(values: List<NeteaseHomePodcast>) = JSONArray().apply {
    values.forEach { podcast ->
        put(
            JSONObject()
                .put("id", podcast.id)
                .put("name", podcast.name)
                .put("artworkUrl", podcast.artworkUrl)
                .put("programId", podcast.programId ?: JSONObject.NULL)
                .put("playbackSong", podcast.playbackSong?.let { encodeSongs(listOf(it)).optJSONObject(0) } ?: JSONObject.NULL),
        )
    }
}
private fun decodeHomePodcasts(values: JSONArray) = buildList {
    for (index in 0 until values.length()) {
        val value = values.optJSONObject(index) ?: continue
        val id = value.optLong("id", -1L)
        if (id <= 0L) continue
        val song = value.optJSONObject("playbackSong")?.let { decodeSongs(JSONArray().put(it)).firstOrNull() }
        add(
            NeteaseHomePodcast(
                id,
                value.optString("name").ifBlank { "播客节目" },
                value.optNullableString("artworkUrl"),
                value.optLong("programId", 0L).takeIf { it > 0L },
                song,
            ),
        )
    }
}
private fun safeCacheKey(value: String): String = value.hashCode().toUInt().toString(16)
private fun JSONObject.optNullableString(name: String): String? = if (isNull(name)) null else optString(name).takeIf(String::isNotBlank)
