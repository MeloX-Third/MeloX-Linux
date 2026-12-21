package melox.library

import java.security.MessageDigest
import melox.model.SearchSong
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource

/**
 * A typed, ordered occurrence from the complete local playlist before filtering
 * or sorting. Its revision excludes title/artwork and includes ordered identities.
 */
data class PlaylistTrackOccurrence(
    val playlist: MusicResourceId,
    val track: MusicResourceId,
    val ordinal: Int,
    val matchingCount: Int,
    val membershipRevision: String,
) {
    init {
        require(playlist.isLocalPlaylistResource() && track.isLocalPlaylistResource())
        require(ordinal in 0 until matchingCount)
        require(membershipRevision.length == 64 && membershipRevision.all { it in '0'..'9' || it in 'a'..'f' })
    }
}

internal fun MusicResourceId.isLocalPlaylistResource(): Boolean =
    this == MusicResourceId(MusicSource.Local, value)

/** Compute in register order; consumers carry the resulting token with each row thereafter. */
fun playlistTrackOccurrences(
    playlist: MusicResourceId,
    complete: List<SearchSong>,
): List<PlaylistTrackOccurrence?> {
    return playlistTrackOccurrencesFromIdentities(playlist, complete.map { it.playlistTrackIdentity() })
}

/** Use the same visible membership revision for rendering and for atomic local edits. */
internal fun playlistTrackOccurrencesFromIdentities(
    playlist: MusicResourceId,
    identities: List<MusicResourceId?>,
): List<PlaylistTrackOccurrence?> {
    if (!playlist.isLocalPlaylistResource()) return List(identities.size) { null }
    val counts = identities.filterNotNull().filter { it.isLocalPlaylistResource() }.groupingBy { it }.eachCount()
    val ordinals = mutableMapOf<MusicResourceId, Int>()
    val digest = MessageDigest.getInstance("SHA-256")
    fun number(value: Int) {
        for (shift in 24 downTo 0 step 8) digest.update((value ushr shift).toByte())
    }
    fun field(value: String) {
        val data = value.toByteArray(Charsets.UTF_8)
        number(data.size)
        digest.update(data)
    }
    field("MeloX-local-playlist-occurrence-v1")
    field(playlist.value)
    number(identities.size)
    identities.forEach { id ->
        if (id == null) {
            number(0)
        } else {
            number(1)
            // Built-in sources serialize identically across desktop implementations.
            // A foreign dynamic source (if present) is bound to its own typed ID,
            // rather than falling back to a local or numeric legacy identity.
            field(runCatching { id.source.storageValue }.getOrElse { id.toString() })
            field(id.value)
        }
    }
    val digits = "0123456789abcdef"
    val revision = buildString(64) {
        digest.digest().forEach { b ->
            val byte = b.toInt() and 255
            append(digits[byte ushr 4]); append(digits[byte and 15])
        }
    }
    return identities.map { id ->
        if (id == null || !id.isLocalPlaylistResource()) null
        else PlaylistTrackOccurrence(playlist, id, (ordinals[id] ?: 0).also { ordinals[id] = it + 1 },
            counts.getValue(id), revision)
    }
}

/** Missing provenance never matches, even when both inputs are absent. */
fun matchesPlaylistOccurrence(current: PlaylistTrackOccurrence?, row: PlaylistTrackOccurrence?): Boolean =
    current != null && current == row
