package melox.provider.jellyfin

import melox.music.migration.*
import melox.music.model.MusicPlaylistSummary
import melox.music.model.MusicTrack
import org.json.JSONObject

/**
 * Parse only the public catalog response; no session, playback or write surface.
 * Jellyfin's returned StartIndex/TotalRecordCount count original playlist items.
 */
internal fun jellyfinTransferCatalogPage(
    playlist: MusicPlaylistSummary,
    requestedOffset: Int,
    limit: Int,
    json: JSONObject,
    toTrack: (JSONObject) -> MusicTrack,
): TransferCatalogPage {
    fun number(field: String): Long? = (json.opt(field) as? Number)?.toString()?.toLongOrNull()
    val offset = if (!json.has("StartIndex") && requestedOffset == 0) 0L else number("StartIndex")
    playlistProof(offset == requestedOffset.toLong(), PLAYLIST_READ_WRONG_IDENTITY)
    val total = number("TotalRecordCount") ?: -1L
    playlistProof(total >= 0L, PLAYLIST_READ_PROOF_MISSING)
    playlist.trackCount?.takeIf { it > 0 }?.let { playlistProof(it.toLong() == total, PLAYLIST_READ_COUNT_CHANGED) }
    val raw = json.optJSONArray("Items") ?: throw PlaylistReadProofException(PLAYLIST_READ_PROOF_MISSING)
    playlistProof(raw.length() <= limit, PLAYLIST_READ_PROOF_MISSING)
    val entries = List(raw.length()) { i ->
        val row = raw.optJSONObject(i) ?: throw PlaylistReadProofException(PLAYLIST_READ_PROOF_MISSING)
        val memberId = row.optString("PlaylistItemId").takeIf(String::isNotBlank)
        playlistProof(row.optString("Id").isNotBlank(), PLAYLIST_READ_WRONG_IDENTITY)
        TransferCatalogEntry(memberId?.let { "member:$it" } ?: "slot:${requestedOffset + i}",
            listOf(toTrack(row)), occurrenceIdProven = memberId != null)
    }
    return TransferCatalogPage(playlist.id, requestedOffset, entries, total, hasMore = requestedOffset.toLong() + entries.size < total)
}
