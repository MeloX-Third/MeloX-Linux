package melox.ui.screens

import melox.music.model.MusicSource

/** Autocomplete belongs only to the direct public NetEase catalog, never to another search scope. */
internal fun desktopSuggestionPrefix(
    input: String,
    source: MusicSource?,
    desktop: Boolean,
    privateLibrary: Boolean,
    unifiedSongs: Boolean,
): String? {
    if (!desktop || source != MusicSource.Netease || privateLibrary || unifiedSongs) return null
    val keyword = input.trim()
    if (keyword.length !in 2..120 || keyword.any(Char::isISOControl) || SuggestionLink.containsMatchIn(keyword)) return null
    return keyword
}

private val SuggestionLink = Regex("""(?i)https?://|www\.|(?:file|content|spotify|melox):""")
