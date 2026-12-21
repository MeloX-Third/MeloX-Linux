package melox.playback

import melox.model.SearchSong
import melox.music.model.MusicAlbumRef
import melox.music.model.MusicArtistRef
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import melox.music.model.MusicTrack
import melox.music.model.ProviderTrackMetadata
import melox.platform.getPreferences
import org.json.JSONArray
import org.json.JSONObject
import melox.settings.MeloXSettingsPreferences

internal data class MeloXPersistedQueue(
    val items: List<QueueEntry>,
    val index: Int,
    val positionMs: Long,
    val playWhenReady: Boolean,
)

internal object MeloXPlaybackQueueStore {
    private const val PREFS = "melox_playback_queue"
    private const val QUEUE = "queue"
    private const val INDEX = "index"
    private const val POSITION = "position"
    private const val PLAY_WHEN_READY = "playWhenReady"

    private const val CURRENT_ENTRY = "current_entry_id"

    /** Keep the identity at each raw slot; cheap position writes must not re-serialize the queue. */
    private var committedSlots: List<String?>? = null
    // A previous serializer could store JSON null as the literal string "null".
    private fun occurrenceId(value: String?): String? = value?.takeUnless { it.isBlank() || it == "null" }

    private fun slots(rows: JSONArray) = List(rows.length()) { idx ->
        occurrenceId(rows.optJSONObject(idx)?.optString("entryId"))
    }

    @Synchronized
    fun save(player: MeloXDesktopPlayer) {
        if (!MeloXSettingsPreferences.boolean("playback_save_queue", true)) return
        val entries=player.entries()
        // Startup observes an empty player before restoration; only explicit clear erases a saved queue.
        if(entries.isEmpty()) return
        val index=player.currentMediaItemIndex.coerceIn(entries.indices)
        val array=JSONArray()
        entries.forEach { entry ->
            array.put(songToJson(entry.song).apply {
                put("uri", playbackUri(entry))
                put("origin", entry.origin)
                put("originalIndex", entry.originalIndex)
                occurrenceId(entry.entryId)?.let { put("entryId", it) }
                entry.playlistOccurrence?.takeIf { validLocalPlaylistOccurrence(entry.song, it) }
                    ?.let { put("localPlaylistRow", localPlaylistOccurrenceToJson(it)) }
            })
        }
        getPreferences(PREFS).putValues(mapOf(QUEUE to array.toString(), INDEX to index.toString(),
            POSITION to player.currentPosition.coerceAtLeast(0L).toString(),
            CURRENT_ENTRY to occurrenceId(entries[index].entryId), PLAY_WHEN_READY to player.playWhenReady.toString()))
        committedSlots=entries.map { occurrenceId(it.entryId) }
    }

    @Synchronized
    fun clear() {
        getPreferences(PREFS).putValues(mapOf(QUEUE to null, INDEX to null, POSITION to null, CURRENT_ENTRY to null, PLAY_WHEN_READY to null))
        committedSlots=null
    }

    /** An old position sample from the decoder cannot move the checkpoint to a different queue occurrence. */
    @Synchronized
    fun savePosition(index:Int, positionMs:Long, entryId:String) {
        if(!MeloXSettingsPreferences.boolean("playback_save_queue",true) || occurrenceId(entryId)==null) return
        val preferences=getPreferences(PREFS)
        val layout=committedSlots ?: preferences.getString(QUEUE,null)?.let { raw ->
            runCatching {slots(JSONArray(raw))}.getOrNull()
        }?.also {committedSlots=it} ?: return
        if(layout.getOrNull(index)!=entryId || layout.count {it==entryId}!=1) return
        preferences.putValues(mapOf(INDEX to index.toString(), POSITION to positionMs.coerceAtLeast(0L).toString(), CURRENT_ENTRY to entryId))
    }

    @Synchronized
    fun read(): MeloXPersistedQueue? {
        committedSlots=null
        val prefs=getPreferences(PREFS)
        val raw=prefs.getString(QUEUE,null) ?: return null
        val array=runCatching{JSONArray(raw)}.getOrNull() ?: return null
        committedSlots=slots(array)
        val rows=buildList {
            for (rawIndex in 0 until array.length()) {
                val value=array.optJSONObject(rawIndex) ?: continue
                val song=songFromJson(value) ?: continue
                val savedId=occurrenceId(value.optString("entryId"))
                add(rawIndex to QueueEntry(
                    song=song,
                    origin=value.optString("origin").ifBlank { PlaybackCommands.QUEUE_ORIGIN_BASE },
                    originalIndex=value.optInt("originalIndex",PlaybackCommands.QUEUE_ORIGINAL_INDEX_UNSET),
                    entryId=savedId ?: java.util.UUID.randomUUID().toString(),
                    playlistOccurrence=localPlaylistOccurrenceFromJson(value.optJSONObject("localPlaylistRow"),song),
                ))
            }
        }
        if(rows.isEmpty()) return null
        val rawIndex=prefs.getInt(INDEX,0)
        val anchor=occurrenceId(prefs.getString(CURRENT_ENTRY,null))
        val exact=if(anchor!=null) rows.indices.filter {rows[it].second.entryId==anchor}.singleOrNull()
            else rows.indexOfFirst {it.first==rawIndex}.takeIf {it>=0}
        val index=exact ?: rows.indexOfFirst {it.first>=rawIndex}.takeIf {it>=0} ?: 0
        val duration=rows[index].second.song.durationMs.takeIf {it>0} ?: Long.MAX_VALUE
        val position=if(exact==null) 0L else prefs.getLong(POSITION,0L).coerceIn(0L,duration)
        return MeloXPersistedQueue(rows.map {it.second},index,position,prefs.getBoolean(PLAY_WHEN_READY,false))
    }

    /** Shared by the queue store and the single "last song" fallback store. */
    internal fun songToJson(song: SearchSong): JSONObject = JSONObject().apply {
        val track = song.providerTrack
        put("id", song.id.toString())
        put("title", song.name)
        put("artist", song.artists)
        put("album", song.album)
        put("albumId", song.albumId ?: JSONObject.NULL)
        put("artistId", song.artistId ?: JSONObject.NULL)
        put("artwork", song.artworkUrl)
        put("durationMs", song.durationMs)
        if (track != null) {
            put("providerSource", track.id.source.storageValue)
            put("providerId", track.id.value)
            put("providerArtists", JSONArray(track.artists.map { it.name }))
            (track.providerMetadata as? ProviderTrackMetadata.YouTube)?.let {
                put("youtubeSetVideoId", it.setVideoId)
            }
            (track.providerMetadata as? ProviderTrackMetadata.Local)?.let {
                put("localContentUri", it.contentUri)
                put("localFileKey", it.fileKey)
            }
            (track.providerMetadata as? ProviderTrackMetadata.Jellyfin)?.let {
                put("jellyfinServer", it.serverIdentity)
                put("jellyfinPlaylist", it.playlistId)
                put("jellyfinEntry", it.playlistEntryId)
            }
        }
    }

    internal fun songFromJson(value: JSONObject): SearchSong? {
        // Legacy ids can be 0 or negative (provider bridge hashes); only an unparsable id is invalid.
        val id = value.optString("id").toLongOrNull() ?: return null
        val providerSource = value.optString("providerSource").takeIf(String::isNotBlank)
        val providerId = value.optString("providerId").takeIf(String::isNotBlank)
        val providerTrack = if (providerSource != null && providerId != null) {
            val source = MusicSource.fromStorageValue(providerSource)
            val names = value.optJSONArray("providerArtists")
            val artists = buildList {
                if (names != null) {
                    for (artistIndex in 0 until names.length()) {
                        names.optString(artistIndex).takeIf(String::isNotBlank)?.let {
                            add(MusicArtistRef(name = it))
                        }
                    }
                }
                if (isEmpty()) {
                    value.optString("artist").takeIf(String::isNotBlank)?.let {
                        add(MusicArtistRef(name = it))
                    }
                }
            }
            MusicTrack(
                id = MusicResourceId(source, providerId),
                title = value.optString("title"),
                artists = artists,
                album = value.optString("album").takeIf(String::isNotBlank)?.let { MusicAlbumRef(name = it) },
                artworkUrl = value.optString("artwork").takeIf(String::isNotBlank),
                durationMs = value.optLong("durationMs", 0L).takeIf { it > 0L },
                providerMetadata = if (source == MusicSource.YouTubeMusic) ProviderTrackMetadata.YouTube(
                    providerId, value.optString("youtubeSetVideoId").takeIf { it.isNotBlank() && it != "null" },
                ) else if (source == MusicSource.Jellyfin && value.optString("jellyfinServer").isNotBlank()) ProviderTrackMetadata.Jellyfin(
                    value.optString("jellyfinServer"),
                    value.optString("jellyfinPlaylist").takeIf { it.isNotBlank() && it != "null" },
                    value.optString("jellyfinEntry").takeIf { it.isNotBlank() && it != "null" },
                ) else if (source == MusicSource.Local && value.optString("localContentUri").isNotBlank()) ProviderTrackMetadata.Local(
                    value.getString("localContentUri"), value.optString("localFileKey", providerId),
                ) else ProviderTrackMetadata.Empty,
            )
        } else {
            null
        }
        return SearchSong(
            id = id,
            name = value.optString("title"),
            artists = value.optString("artist"),
            album = value.optString("album"),
            albumId = value.optLong("albumId").takeIf { it > 0L },
            artistId = value.optLong("artistId").takeIf { it > 0L },
            artworkUrl = value.optString("artwork").takeIf(String::isNotBlank),
            durationMs = value.optLong("durationMs", 0L),
            providerTrack = providerTrack,
        )
    }

    private fun playbackUri(entry: QueueEntry): String {
        val track = entry.song.providerTrack
        return if (track != null) {
            ProviderPlaybackResolver.uriForTrack(track, melox.audio.MusicQualityRuntime.selected.toCommonTier())
        } else {
            NeteasePlaybackResolver.uriForSong(
                songId = entry.song.id,
                title = entry.song.name,
                artist = entry.song.artists,
                durationMs = entry.song.durationMs,
            )
        }
    }
}
