package melox.search

/** Presentation of the path the app actually searches; this does not grant a new capability. */
data class DesktopSearchCopy(
    val catalogLabel: String,
    val libraryAvailable: Boolean,
    val librarySelected: Boolean,
    val promptKey: String,
    val idleKey: String,
    val emptyKey: String,
)

fun desktopCatalogLabel(sourceId: String?, sourceName: String?, label: (String) -> String): String =
    when (sourceId) {
        "netease" -> label("ui.common.netease_cloud_music")
        "local" -> label("ui.search.scope.local")
        "qq_music" -> label("ui.search.scope.qq")
        "kugou" -> label("ui.search.scope.kugou")
        "kugou_lite" -> label("ui.search.scope.kugou_lite")
        "kuwo" -> label("ui.search.scope.kuwo")
        "qishui" -> label("ui.search.scope.qishui")
        else -> sourceName?.takeIf(String::isNotBlank) ?: label("ui.search.scope.provider")
    }

fun desktopSearchCopy(
    sourceId: String?,
    sourceName: String?,
    aggregateSongs: Boolean,
    libraryRequested: Boolean,
    label: (String) -> String,
): DesktopSearchCopy {
    // The original Desktop library branch is a NetEase account library, not a general provider library.
    val libraryAvailable = sourceId == "netease"
    val library = libraryAvailable && libraryRequested
    val aggregate = aggregateSongs && !library
    val local = sourceId == "local" && !aggregate
    val catalog = if (aggregateSongs) label("ui.search.scope.aggregate") else desktopCatalogLabel(sourceId, sourceName, label)
    val prompt = when {
        library -> "ui.search.prompt.library"
        local -> "ui.search.prompt.local"
        aggregate -> "ui.search.prompt.aggregate"
        sourceId == "netease" -> "ui.search.prompt"
        else -> "ui.search.prompt.generic"
    }
    val idle = when {
        library -> "ui.desktop.search.hint.library"
        local -> "ui.desktop.search.hint.local"
        aggregate -> "ui.desktop.search.hint.aggregate"
        sourceId == "netease" -> "ui.desktop.search.hint.netease"
        else -> "ui.desktop.search.hint.provider"
    }
    val empty = when {
        library -> "ui.desktop.search.no_match.library"
        local -> "ui.desktop.search.no_match.local"
        aggregate -> "ui.desktop.search.no_match.aggregate"
        else -> "ui.desktop.search.no_match.provider"
    }
    return DesktopSearchCopy(catalog, libraryAvailable, library, prompt, idle, empty)
}
