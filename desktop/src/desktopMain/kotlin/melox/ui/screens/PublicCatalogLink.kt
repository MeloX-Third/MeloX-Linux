package melox.ui.screens

import java.net.URI
import melox.network.MeloXSearchKind
import melox.network.MeloXSearchMediaItem
import melox.model.SearchSong

internal sealed interface PublicCatalogLink {
    data object Unsupported : PublicCatalogLink
    data class Reference(val kind: MeloXSearchKind, val id: Long) : PublicCatalogLink
}

private val catalogUrl = Regex("""https?://[^\s<>"'，。！？、；）》】]+""", RegexOption.IGNORE_CASE)
private val catalogRoute = Regex("""/(?:m/)?(song|playlist|album|artist)(?:/([0-9]+))?/?""")
private val publicMusicHosts = setOf("music.163.com", "y.music.163.com")

/** Interpret only supported canonical catalogue routes; never fetch the pasted URL. */
internal fun publicCatalogLink(text: String): PublicCatalogLink? {
    val urls = catalogUrl.findAll(text).take(2).toList()
    if (urls.isEmpty()) return null
    val url = urls.singleOrNull()?.let { runCatching { URI(it.value.trimEnd('.', ',', ')', ']', ';')) }.getOrNull() }
        ?: return PublicCatalogLink.Unsupported
    if (url.host?.lowercase() !in publicMusicHosts || url.userInfo != null || url.port != -1) return PublicCatalogLink.Unsupported
    val route = if (url.rawFragment != null) {
        if (url.rawPath !in setOf("", "/", "/m/") || url.rawQuery != null) return PublicCatalogLink.Unsupported
        runCatching { URI(url.rawFragment) }.getOrNull() ?: return PublicCatalogLink.Unsupported
    } else url
    val parts = catalogRoute.matchEntire(route.rawPath.orEmpty()) ?: return PublicCatalogLink.Unsupported
    val queryIds = route.rawQuery.orEmpty().split('&').filter { it.substringBefore('=') == "id" }
    val pathId = parts.groupValues[2].takeIf { it.isNotEmpty() }
    val idText = if (pathId != null && queryIds.isEmpty()) pathId
        else if (pathId == null && queryIds.size == 1) queryIds.single().substringAfter('=', "")
        else return PublicCatalogLink.Unsupported
    val id = idText.takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }?.toLongOrNull()?.takeIf { it > 0 }
        ?: return PublicCatalogLink.Unsupported
    val kind = when (parts.groupValues[1]) {
        "song" -> MeloXSearchKind.Songs
        "playlist" -> MeloXSearchKind.Playlists
        "album" -> MeloXSearchKind.Albums
        else -> MeloXSearchKind.Artists
    }
    return PublicCatalogLink.Reference(kind, id)
}

internal data class PublicCatalogResult(val song: SearchSong? = null, val media: MeloXSearchMediaItem? = null)

internal val LocalDesktopPublicCatalogLookup = androidx.compose.runtime.staticCompositionLocalOf<
    (suspend (PublicCatalogLink.Reference) -> PublicCatalogResult)?>{ null }
