package melox.ui.navigation

import melox.model.SearchSong
import melox.music.model.MusicSource
import melox.music.model.ProviderTrackMetadata

/** Provider transport policy shared by both layouts, independent of their UI. */
internal fun songShareUrl(song: SearchSong): String? {
    song.neteaseSongId?.let { return "https://music.163.com/song?id=$it" }
    val track = song.providerTrack ?: return null
    val id = java.net.URLEncoder.encode(track.id.value, "UTF-8")
    return when (track.id.source) {
        MusicSource.QQMusic -> "https://y.qq.com/n/ryqq/songDetail/$id"
        MusicSource.Spotify -> "https://open.spotify.com/track/$id"
        MusicSource.YouTubeMusic -> "https://music.youtube.com/watch?v=$id"
        MusicSource.Bilibili -> (track.providerMetadata as? ProviderTrackMetadata.Bilibili)?.let { "https://www.bilibili.com/video/${it.bvid}" }
        else -> null
    }
}

// Start from typed local metadata, not the legacy share URL or a file/track identifier.
internal fun localSongDetailsCopyText(song: SearchSong): String? {
    val track = song.providerTrack?.takeIf { it.id.source == MusicSource.Local } ?: return null
    val title = clipboardDisplayField(track.title)
    val artists = track.artists.asSequence().take(16)
        .mapNotNull { clipboardDisplayField(it.name) }.distinct().take(8).joinToString(" / ")
    return listOfNotNull(title, artists.takeIf { it.isNotEmpty() })
        .joinToString(" · ").takeIf { it.isNotEmpty() }
}

private val clipboardSpacing = Regex("""[\p{Cc}\p{Z}\s]+""")
private val clipboardDirectionalControls = Regex("[\u061c\u200e\u200f\u202a-\u202e\u2066-\u2069]")
private val clipboardPrivateMarker = Regex(
    """(?:^|[\s"'(=\[])(?:[/\\]\S|~[/\\]|[a-z]:[/\\]|\.{1,2}[/\\]|(?:file|content|smb|mailto|data):)|""" +
        """[a-z][a-z0-9+.-]{1,16}:[/\\]{1,2}|""" +
        """\b(?:access[_ -]?token|api[_ -]?key|password|authorization|cookie)\s*[:=]|\bbearer\s+\S|""" +
        """\b[^\s/\\]+[/\\][^\s]+\.(?:mp3|m4a|wav|aif|aiff|flac|ape|ogg|opus|aac|wma)\b""",
    RegexOption.IGNORE_CASE,
)

private fun clipboardDisplayField(raw: String): String? {
    // Refuse malformed/oversized fields outright rather than partially revealing one.
    if (raw.length > 240) return null
    val value = raw.replace(clipboardDirectionalControls, "").replace(clipboardSpacing, " ").trim()
    return value.takeIf { it.isNotBlank() && !clipboardPrivateMarker.containsMatchIn(it) }
}
