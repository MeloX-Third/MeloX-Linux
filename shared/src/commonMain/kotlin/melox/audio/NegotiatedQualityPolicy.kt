package melox.audio

import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject

/** Read the provider response only; this does not grant playback rights or identify the output format. */
internal fun negotiatedQuality(source: JSONObject, candidate: MusicQuality): MusicQuality {
    MusicQuality.fromApiLevel(source.optString("level"))?.let { return it }
    if (candidate == MusicQuality.Dolby) {
        throw IOException("网易云未确认杜比全景声音质")
    }
    return candidate
}

internal fun parseQualityAvailability(response: JSONObject, songId: Long): SongAudioAvailability {
    fun findSong(rows: JSONArray?): JSONObject? = rows?.let { entries ->
        (0 until entries.length()).asSequence()
            .mapNotNull(entries::optJSONObject)
            .firstOrNull { it.optLong("id") == songId }
    }

    val song = findSong(response.optJSONArray("songs")) ?: return SongAudioAvailability.Unknown
    val privilege = findSong(response.optJSONArray("privileges"))
    val embeddedPrivilege = song.optJSONObject("privilege")

    fun maxQuality(privilege: JSONObject?): MusicQuality? {
        if (privilege == null) return null
        val level = privilege.optString("playMaxBrLevel").takeUnless { it.isBlank() || it == "null" }
            ?: privilege.optString("maxBrLevel")
        return MusicQuality.fromApiLevel(level)
    }

    fun resource(key: String): SongAudioResource? {
        val value = song.optJSONObject(key) ?: return null
        return SongAudioResource(
            bitrate = value.optInt("br").takeIf { it > 0 },
            sampleRate = value.optInt("sr").takeIf { it > 0 },
            size = value.optLong("size").takeIf { it > 0L },
        )
    }

    val keys = listOf("l", "m", "h", "sq", "hr", "je", "sk", "jm", "dl")
    val privilegeFlags = (privilege?.optInt("flag") ?: 0).coerceAtLeast(0) or
        (embeddedPrivilege?.optInt("flag") ?: 0).coerceAtLeast(0)
    val maxQuality = maxQuality(privilege) ?: maxQuality(embeddedPrivilege)

    return SongAudioAvailability(
        standard = resource("l"),
        medium = resource("m"),
        high = resource("h"),
        lossless = resource("sq"),
        hiResolution = resource("hr"),
        highDefinitionSurround = resource("je"),
        immersiveSurround = resource("sk"),
        ultraClearMaster = resource("jm"),
        dolby = resource("dl"),
        privilegeFlags = privilegeFlags,
        isKnown = keys.any(song::has) || maxQuality != null,
        maxQuality = maxQuality,
    )
}
