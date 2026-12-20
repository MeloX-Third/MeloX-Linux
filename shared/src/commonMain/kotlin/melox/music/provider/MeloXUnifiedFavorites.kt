package melox.music.provider

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import melox.music.model.*
import melox.platform.MeloXPreferences
import melox.platform.getPreferences
import melox.provider.local.LocalMusicRepository
import melox.provider.local.LocalTrackRecord
import org.json.JSONArray
import org.json.JSONObject

/** App-owned, opt-in Linux favorite list. Never writes back to an indexed file or provider.
 * We persist local keys and display names, not locators; playback resolves against the current local index. */
open class UnifiedLocalFavoritesStore(private val prefs: MeloXPreferences, private val indexed: () -> List<LocalTrackRecord>) {
    private val lock = Any()
    private val changed = MutableStateFlow(0L)
    val revision = changed.asStateFlow()
    private fun state() = prefs.getString("local_state_v1", null)?.let(::JSONObject) ?: JSONObject()
    private fun save(s: JSONObject) { prefs.putString("local_state_v1", s.toString()); changed.value++ }
    fun initialized() = synchronized(lock) { state().optBoolean("initialized") }
    fun enabled() = synchronized(lock) { val s=state(); s.optBoolean("initialized") && s.optBoolean("enabled") }
    fun setEnabled(value: Boolean) = synchronized(lock) { val s=state(); check(!value || s.optBoolean("initialized")); save(s.put("enabled",value)) }
    private fun rows(s: JSONObject): MutableList<JSONObject> {
        val a=s.optJSONArray("rows") ?: return mutableListOf()
        val seen=mutableSetOf<String>(); return (0 until a.length()).map {
            val row=a.getJSONObject(it)
            require(row.getString("id").isNotBlank() && seen.add(row.getString("id")) && row.getString("title").isNotBlank()) { "本地收藏包含无效条目，原始记录已保留" }
            row
        }.toMutableList()
    }
    private fun record(r: LocalTrackRecord) = JSONObject().put("id",r.fileKey)
        .put("title",r.recognizedTitle?.takeIf(String::isNotBlank) ?: r.title.ifBlank { r.displayName }).put("artist",r.recognizedArtist?.takeIf(String::isNotBlank) ?: r.artist)
        .put("album",r.recognizedAlbum?.takeIf(String::isNotBlank) ?: r.album)
    private fun toTrack(row:JSONObject, r:LocalTrackRecord?):MusicTrack {
        val key=row.getString("id");val title=r?.recognizedTitle?.takeIf(String::isNotBlank) ?: r?.title?.takeIf(String::isNotBlank) ?: row.getString("title")
        val artist=r?.recognizedArtist?.takeIf(String::isNotBlank) ?: r?.artist ?: row.optString("artist")
        val album=r?.recognizedAlbum?.takeIf(String::isNotBlank) ?: r?.album ?: row.optString("album")
        return MusicTrack(MusicResourceId(MusicSource.Local,key),title,listOf(MusicArtistRef(name=artist)),
            album.takeIf(String::isNotBlank)?.let { MusicAlbumRef(name=it) }, artworkUrl=r?.artworkUri, durationMs=r?.durationMs?.takeIf { it>0 },
            availability=if(r==null) TrackAvailability.Unavailable else TrackAvailability.Playable,
            providerMetadata=r?.let { ProviderTrackMetadata.Local(it.contentUri,it.fileKey) } ?: ProviderTrackMetadata.Empty)
    }
    fun count():Int = synchronized(lock) { rows(state()).size }
    fun tracks():List<MusicTrack> { val local=indexed().associateBy { it.fileKey }; return synchronized(lock) { rows(state()).map { toTrack(it,local[it.getString("id")]) } } }
    fun contains(track:MusicTrack)=synchronized(lock) { track.id.source==MusicSource.Local && rows(state()).any { it.getString("id")==track.id.value } }
    private fun update(s:JSONObject, list:List<JSONObject>){save(s.put("rows",JSONArray(list)))}
    fun set(track:MusicTrack,value:Boolean)=synchronized(lock) {
        require(track.id.source==MusicSource.Local);val s=state();check(s.optBoolean("enabled"));val list=rows(s);val pos=list.indexOfFirst { it.getString("id")==track.id.value }
        if(value) { val r=indexed().firstOrNull { it.fileKey==track.id.value } ?: error("本地索引中已找不到这首歌曲")
            if(pos<0) list.add(record(r)) else list[pos]=record(r)
        } else if(pos>=0) list.removeAt(pos)
        update(s,list)
    }
    fun reorder(track:MusicTrack,index:Int)=synchronized(lock) {
        require(track.id.source==MusicSource.Local);val s=state();check(s.optBoolean("enabled"));val list=rows(s)
        val from=list.indexOfFirst { it.getString("id")==track.id.value };if(from>=0) {val it=list.removeAt(from);list.add(index.coerceIn(0,list.size),it);update(s,list)}
    }
    fun initialize(importLocal:Boolean):Int=synchronized(lock) {
        val s=state();val list=rows(s);val seen=list.mapTo(mutableSetOf()) { it.getString("id") }
        if(importLocal) indexed().filter { it.isFavorite && seen.add(it.fileKey) }.forEach { list.add(record(it)) }
        update(s.put("enabled",true).put("initialized",true),list);list.size
    }
}
object MeloXUnifiedFavorites:UnifiedLocalFavoritesStore(getPreferences("melox_unified_favorites"),{LocalMusicRepository().tracks()})
