package melox.provider.local

import melox.platform.MeloXPreferences
import melox.platform.getPreferences
import melox.lyrics.LyricsDocument
import melox.library.PlaylistTrackOccurrence
import melox.library.playlistTrackOccurrencesFromIdentities
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import org.json.JSONArray
import org.json.JSONObject

/** Small process-safe JSON index until the app adopts a database dependency. */
class LocalMusicRepository internal constructor(private val preferences: MeloXPreferences) {
    constructor() : this(getPreferences("melox_local_music"))
    private companion object { val lock = Any() }
    internal fun <T> transaction(block: () -> T): T = synchronized(lock, block)

    @Synchronized
    fun tracks(): List<LocalTrackRecord> = readArray("tracks")
        .mapNotNull(::decodeTrack)
        .filterNot { it.contentUri.isBlank() }

    /** Search must distinguish genuine no matches from a corrupt or unreadable index. */
     @Synchronized
     internal fun tracksForCatalogSearch(): List<LocalTrackRecord> {
         val raw=preferences.getString("tracks",null) ?: return emptyList()
         val values=JSONArray(raw)
         return List(values.length()) { idx ->
             checkNotNull(decodeTrack(values.optJSONObject(idx) ?: error("Malformed local catalog row")))
                 .also {check(it.contentUri.isNotBlank())}
         }
     }

     fun replaceTracks(value: List<LocalTrackRecord>) = transaction {
        val oldFavorites = tracks().associate { it.fileKey to it.isFavorite }
        writeTracks(value.map { track -> track.copy(isFavorite = oldFavorites[track.fileKey] ?: track.isFavorite) })
    }

    private fun writeTracks(value: List<LocalTrackRecord>) =
        preferences.putString("tracks", encodeTracks(value))

    private fun encodeTracks(value: List<LocalTrackRecord>) = JSONArray().apply {
        value.distinctBy(LocalTrackRecord::fileKey).forEach { put(encodeTrack(it)) }
    }.toString()

    /** Moving the selected scan root and its index together avoids a partial preference commit. */
    internal fun commitSelectedDirectoryScan(records: List<LocalTrackRecord>, root: LocalScanRoot) = transaction {
        val roots = scanRoots().filterNot { it.uri == root.uri } + root
        preferences.putValues(mapOf("tracks" to encodeTracks(records), "roots" to encodeRoots(roots)))
    }

    @Synchronized
    fun track(fileKey: String): LocalTrackRecord? = tracks().firstOrNull { it.fileKey == fileKey }

    fun setFavorite(fileKey: String, favorite: Boolean) = transaction {
        writeTracks(tracks().map { if (it.fileKey == fileKey) it.copy(isFavorite = favorite) else it })
    }

    /** The reconciliation already preserves only the verified file's favorite. */
    internal fun replaceScannedTracks(records: List<LocalTrackRecord>) = transaction { writeTracks(records) }

    fun updateRecognition(fileKey: String, song: melox.model.SearchSong): Boolean =
        track(fileKey)?.let { updateRecognition(it, song) != null } == true

    internal fun updateRecognition(expected: LocalTrackRecord, song: melox.model.SearchSong): LocalTrackRecord? {
        if (song.id <= 0L) return null
        val (observed, fingerprint) = expected.checkRecognitionDisk() ?: return null
        return transaction {
            val rows = tracks()
            val current = rows.firstOrNull { it.fileKey == expected.fileKey } ?: return@transaction null
            if (!current.hasSameIndexedSnapshot(expected) || !current.sameRecognition(expected) ||
                !current.stillHasDiskStamp(observed)) return@transaction null
            val updated = current.copy(
                recognizedNeteaseId = song.id,
                recognizedTitle = song.name,
                recognizedArtist = song.artists,
                recognizedAlbum = song.album,
                recognizedArtworkUrl = song.artworkUrl,
                cachedLyrics = current.cachedLyrics.takeIf { current.recognizedNeteaseId == null || current.recognizedNeteaseId == song.id },
                fileObjectKey = observed.objectKey,
                fileModifiedStamp = observed.modifiedStamp,
                recognitionFingerprint = fingerprint,
            )
            writeTracks(rows.map { if (it.fileKey == current.fileKey) updated else it })
            updated
        }
    }

    internal fun updateRecognizedLyrics(expected: LocalTrackRecord, lyrics: LyricsDocument): Boolean = transaction {
        val rows = tracks()
        val current = rows.firstOrNull { it.fileKey == expected.fileKey } ?: return@transaction false
        if (!current.hasSameIndexedSnapshot(expected) || !current.sameRecognition(expected) ||
            current.cachedLyrics != expected.cachedLyrics) return@transaction false
        writeTracks(rows.map { if (it.fileKey == current.fileKey) current.copy(cachedLyrics = lyrics) else it })
        true
    }

    fun updateLyrics(fileKey: String, lyrics: LyricsDocument): Boolean = transaction {
        if (tracks().none { it.fileKey == fileKey }) return@transaction false
        replaceTracks(tracks().map { if (it.fileKey == fileKey) it.copy(cachedLyrics = lyrics) else it })
        true
    }

    @Synchronized
    fun playlists(): List<LocalPlaylist> = readArray("playlists").mapNotNull { value ->
        val item = value as? JSONObject ?: return@mapNotNull null
        val id = item.optString("id").takeIf(String::isNotBlank) ?: return@mapNotNull null
        val keys = item.optJSONArray("trackKeys")?.let { array ->
            buildList { for (index in 0 until array.length()) add(array.optString(index)) }
        }.orEmpty()
        LocalPlaylist(id, item.optString("name").ifBlank { "本地歌单" }, keys)
    }

    fun savePlaylist(playlist: LocalPlaylist) = transaction {
        writePlaylists(playlists().filterNot { it.id == playlist.id } + playlist)
    }

    /** Rename by stable local identity without moving the playlist or replacing its latest members. */
    internal fun renamePlaylistInPlace(id: String, name: String): Boolean = transaction {
        val all = playlists()
        val index = all.indexOfFirst { it.id == id }
        if (index < 0) return@transaction false
        val current = all[index]
        if (current.name != name) writePlaylists(all.toMutableList().apply { this[index] = current.copy(name = name) })
        true
    }

    /** A stale visible revision cannot remove a different occurrence; raw unindexed slots are untouched. */
    internal fun removePlaylistOccurrence(expected: PlaylistTrackOccurrence): Boolean = transaction {
        val all = playlists()
        val playlistIndex = all.indices.filter { all[it].id == expected.playlist.value }.singleOrNull()
            ?: return@transaction false
        val current = all[playlistIndex]
        val indexed = tracks().mapTo(hashSetOf(), LocalTrackRecord::fileKey)
        val visibleSlots = current.trackKeys.indices.filter { current.trackKeys[it] in indexed }
        val identities = visibleSlots.map { MusicResourceId(MusicSource.Local, current.trackKeys[it]) }
        val tokens = playlistTrackOccurrencesFromIdentities(expected.playlist, identities)
        val visibleIndex = tokens.indices.filter { tokens[it] == expected }.singleOrNull() ?: return@transaction false
        val nextKeys = current.trackKeys.toMutableList().apply { removeAt(visibleSlots[visibleIndex]) }
        writePlaylists(all.toMutableList().apply { this[playlistIndex] = current.copy(trackKeys = nextKeys) })
        true
    }

    /** Compare the visible neighbor under the same lock as the write, preserving any hidden slots. */
    internal fun moveAdjacentPlaylistTrack(id: String, key: String, expectedNeighbor: String, upward: Boolean): Boolean = transaction {
        if (key == expectedNeighbor) return@transaction false
        val all = playlists()
        val index = all.indexOfFirst { it.id == id }
        if (index < 0) return@transaction false
        val playlist = all[index]
        val membership = playlist.trackKeys
        val indexed = tracks().mapTo(hashSetOf()) { it.fileKey }
        val visible = membership.filter { it in indexed }
        val from = visible.indexOf(key)
        val delta = if (upward) -1 else 1
        if (from < 0 || visible.lastIndexOf(key) != from ||
            visible.getOrNull(from + delta) != expectedNeighbor ||
            visible.indexOf(expectedNeighbor) != visible.lastIndexOf(expectedNeighbor)) return@transaction false

        val realFrom = membership.indexOf(key)
        val realNeighbor = membership.indexOf(expectedNeighbor)
        val nextKeys = membership.toMutableList().apply {
            this[realFrom] = expectedNeighbor
            this[realNeighbor] = key
        }
        writePlaylists(all.toMutableList().apply { this[index] = playlist.copy(trackKeys = nextKeys) })
        true
    }

    private fun writePlaylists(playlists: List<LocalPlaylist>) {
        val array = JSONArray()
        playlists.forEach { value ->
            array.put(
                JSONObject()
                    .put("id", value.id)
                    .put("name", value.name)
                    .put("trackKeys", JSONArray(value.trackKeys)),
            )
        }
        preferences.putString("playlists", array.toString())
    }

    fun removePlaylist(id: String) = transaction {
        val array = JSONArray()
        playlists().filterNot { it.id == id }.forEach { value ->
            array.put(
                JSONObject()
                    .put("id", value.id)
                    .put("name", value.name)
                    .put("trackKeys", JSONArray(value.trackKeys)),
            )
        }
        preferences.putString("playlists", array.toString())
    }

    @Synchronized
    fun scanRoots(): List<LocalScanRoot> = readArray("roots").mapNotNull { value ->
        val item = value as? JSONObject ?: return@mapNotNull null
        val uri = item.optString("uri").takeIf(String::isNotBlank) ?: return@mapNotNull null
        LocalScanRoot(uri, item.optInt("flags", 0))
    }

    @Synchronized
    fun addScanRoot(root: LocalScanRoot) {
        val roots = scanRoots().filterNot { it.uri == root.uri } + root
        preferences.putString("roots", encodeRoots(roots))
    }

    @Synchronized
    fun removeScanRoot(uri: String) {
        preferences.putString("roots", encodeRoots(scanRoots().filterNot { it.uri == uri }))
    }

    private fun encodeRoots(roots: List<LocalScanRoot>) = JSONArray().apply {
        roots.forEach { put(JSONObject().put("uri", it.uri).put("flags", it.persistedFlags)) }
    }.toString()

    private fun readArray(key: String): List<Any> {
        val raw = preferences.getString(key, null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return buildList { for (index in 0 until array.length()) add(array.opt(index)) }
    }

    private fun encodeTrack(track: LocalTrackRecord) = JSONObject()
        .put("fileKey", track.fileKey)
        .put("contentUri", track.contentUri)
        .put("displayName", track.displayName)
        .put("title", track.title)
        .put("artist", track.artist)
        .put("album", track.album)
        .put("durationMs", track.durationMs)
        .put("mimeType", track.mimeType)
        .put("sizeBytes", track.sizeBytes)
        .put("lastModifiedMs", track.lastModifiedMs)
        .put("sourceRootUri", track.sourceRootUri)
        .put("artworkUri", track.artworkUri)
        .put("isFavorite", track.isFavorite)
        .put("fileObjectKey", track.fileObjectKey)
        .put("fileModifiedStamp", track.fileModifiedStamp)
        .put("recognitionFingerprint", track.recognitionFingerprint)
        .put("recognizedNeteaseId", track.recognizedNeteaseId)
        .put("recognizedTitle", track.recognizedTitle)
        .put("recognizedArtist", track.recognizedArtist)
        .put("recognizedAlbum", track.recognizedAlbum)
        .put("recognizedArtworkUrl", track.recognizedArtworkUrl)
        .put("cachedLyrics", track.cachedLyrics?.let(LocalLyricsCodec::encode))

    private fun decodeTrack(value: Any): LocalTrackRecord? {
        val item = value as? JSONObject ?: return null
        val key = item.optString("fileKey").takeIf(String::isNotBlank) ?: return null
        return LocalTrackRecord(
            fileKey = key,
            contentUri = item.optString("contentUri"),
            displayName = item.optString("displayName"),
            title = item.optString("title"),
            artist = item.optString("artist"),
            album = item.optString("album"),
            durationMs = item.optLong("durationMs"),
            mimeType = item.optString("mimeType").takeIf(String::isNotBlank),
            sizeBytes = item.optLong("sizeBytes"),
            lastModifiedMs = item.optLong("lastModifiedMs"),
            sourceRootUri = item.optString("sourceRootUri").takeIf(String::isNotBlank),
            artworkUri = item.optString("artworkUri").takeIf(String::isNotBlank),
            isFavorite = item.optBoolean("isFavorite"),
            fileObjectKey = item.optString("fileObjectKey").takeIf { it.isNotBlank() && it != "null" },
            fileModifiedStamp = item.optString("fileModifiedStamp").takeIf { it.isNotBlank() && it != "null" },
            recognitionFingerprint = item.optString("recognitionFingerprint").takeIf { value -> value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' } },
            recognizedNeteaseId = item.optLong("recognizedNeteaseId").takeIf { it > 0L },
            recognizedTitle = item.optString("recognizedTitle").takeIf(String::isNotBlank),
            recognizedArtist = item.optString("recognizedArtist").takeIf(String::isNotBlank),
            recognizedAlbum = item.optString("recognizedAlbum").takeIf(String::isNotBlank),
            recognizedArtworkUrl = item.optString("recognizedArtworkUrl").takeIf(String::isNotBlank),
            cachedLyrics = item.optJSONObject("cachedLyrics")?.let(LocalLyricsCodec::decode),
        )
    }
}
