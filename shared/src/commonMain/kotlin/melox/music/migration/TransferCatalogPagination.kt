package melox.music.migration

import melox.music.model.MusicPlaylistDetail
import melox.music.model.MusicPlaylistSummary
import melox.music.model.MusicResourceId
import melox.music.model.MusicTrack

/**
 * Opt-in, read-only catalog view. Offsets and totals count source occurrences,
 * not the rows produced when an occurrence maps to multiple playable tracks.
 */
interface PlaylistTransferCatalogCapability {
    suspend fun transferCatalogPage(playlist: MusicPlaylistSummary, offset: Int, limit: Int): TransferCatalogPage
}

/** Optional evidence from the single detail response, not a pageable catalog capability. */
interface PlaylistTransferSnapshotCapability {
    suspend fun transferPlaylistSnapshot(playlist: MusicPlaylistSummary): PlaylistTransferSnapshot
}

data class PlaylistTransferSnapshot(
    val detail: MusicPlaylistDetail,
    val reportsUnreadMembers: Boolean,
)

data class TransferCatalogEntry(
    val memberId: String,
    val tracks: List<MusicTrack>,
    val occurrenceIdProven: Boolean = true,
)
data class TransferCatalogPage(
    val playlistId: MusicResourceId,
    val offset: Int,
    val entries: List<TransferCatalogEntry>,
    val totalEntries: Long?,
    val hasMore: Boolean?,
)

class PlaylistReadProofException(message: String) : IllegalStateException(message)

internal data class TransferCatalogRead(val tracks: List<MusicTrack>, val complete: Boolean)

/** A diagnostic view intentionally contains no confirmable plan. */
data class DesktopTransferReview(
    val name: String,
    val rows: List<TransferRow>,
    val verifiedPlan: LocalTransferPlan?,
) {
    val matched: Int get() = rows.count { it.local != null }
}
private const val PAGE_SIZE = 50
private const val MAX_PAGES = 1_000
private const val MAX_ENTRIES = 50_000
private const val MAX_TRACKS = 100_000

internal const val PLAYLIST_READ_PROOF_MISSING = "无法确认已读取整张歌单。当前内容仅供查看，未写入。"
internal const val PLAYLIST_READ_COUNT_CHANGED = "歌单数量在读取期间变化，请重新选择。未写入。"
internal const val PLAYLIST_READ_NO_PROGRESS = "歌单分页未前进，无法确认完整性。未写入。"
internal const val PLAYLIST_READ_WRONG_IDENTITY = "返回的歌单或曲目身份与所选来源不一致。未写入。"
internal const val PLAYLIST_READ_LIMIT = "歌单超过本地可核验的预览范围。未写入。"

internal fun playlistProof(value: Boolean, reason: String) {
    if (!value) throw PlaylistReadProofException(reason)
}

private fun checkTracks(playlist: MusicPlaylistSummary, tracks: List<MusicTrack>) =
    playlistProof(tracks.all { it.id.source == playlist.id.source && it.id.value.isNotBlank() }, PLAYLIST_READ_WRONG_IDENTITY)

internal suspend fun verifiedTransferCatalog(
    playlist: MusicPlaylistSummary,
    reader: PlaylistTransferCatalogCapability,
    guard: () -> Unit,
): TransferCatalogRead {
    val tracks = mutableListOf<MusicTrack>()
    val seen = HashSet<String>()
    val recordingIdentities = HashMap<MusicResourceId, Boolean>()
    var identitiesComplete = true
    var offset = 0
    var declared: Long? = null
    repeat(MAX_PAGES) {
        guard()
        val page = reader.transferCatalogPage(playlist, offset, PAGE_SIZE)
        guard()
        playlistProof(page.playlistId == playlist.id && page.offset == offset, PLAYLIST_READ_WRONG_IDENTITY)
        playlistProof(page.entries.size <= PAGE_SIZE, PLAYLIST_READ_PROOF_MISSING)
        page.totalEntries?.let {
            playlistProof(it in 0..MAX_ENTRIES.toLong(), if (it < 0) PLAYLIST_READ_COUNT_CHANGED else PLAYLIST_READ_LIMIT)
            playlistProof(declared == null || declared == it, PLAYLIST_READ_COUNT_CHANGED)
            declared = it
        }
        if (page.entries.isEmpty()) {
            playlistProof(offset == 0 && page.hasMore != true && (declared == 0L || declared == null && page.hasMore == false),
                PLAYLIST_READ_NO_PROGRESS)
            return TransferCatalogRead(emptyList(), complete = true)
        }
        val end = offset + page.entries.size
        playlistProof(end <= MAX_ENTRIES, PLAYLIST_READ_LIMIT)
        val fromTotal = declared?.let {
            playlistProof(end <= it, PLAYLIST_READ_COUNT_CHANGED)
            end < it
        }
        if (fromTotal != null && page.hasMore != null) {
            playlistProof(fromTotal == page.hasMore, PLAYLIST_READ_COUNT_CHANGED)
        }
        for (entry in page.entries) {
            playlistProof(entry.memberId.isNotBlank(), PLAYLIST_READ_WRONG_IDENTITY)
            playlistProof(seen.add(entry.memberId), PLAYLIST_READ_NO_PROGRESS)
            playlistProof(entry.tracks.isNotEmpty(), PLAYLIST_READ_PROOF_MISSING)
            playlistProof(entry.tracks.size <= MAX_TRACKS - tracks.size, PLAYLIST_READ_LIMIT)
            checkTracks(playlist, entry.tracks)
            for (id in entry.tracks.map { it.id }.distinct()) {
                val previousStrong = recordingIdentities[id]
                // An echoed offset proves a slot, but repeating a recording
                // without its occurrence ID cannot distinguish a repeated item
                // from a server that repeated a slice. Retain diagnostic rows.
                if (previousStrong != null && (!previousStrong || !entry.occurrenceIdProven)) identitiesComplete = false
                recordingIdentities[id] = previousStrong != false && entry.occurrenceIdProven
            }
            tracks.addAll(entry.tracks)
        }
        when (page.hasMore ?: fromTotal) {
            false -> return TransferCatalogRead(tracks.toList(), complete = identitiesComplete)
            null -> return TransferCatalogRead(tracks.toList(), complete = false)
            true -> offset = end
        }
    }
    throw PlaylistReadProofException(PLAYLIST_READ_LIMIT)
}

internal enum class LegacyPlaylistEnd {
    // Existing count fields are defined in source track records, not expanded assets.
    StableTrackTotal,
    // Detail total can be synthesized from the current result; independent listed count is required.
    SummaryCount,
    // This source already exposes an explicit next/terminal state.
    ExplicitContinuation,
    // Continuation exists, but an independent song count must agree with the terminal result.
    ExplicitWithSummaryCount,
    // The current adapter fetches one snapshot even if given another page number.
    OneSnapshot,
    // Source total is in raw records but this old adapter exposes only flattened tracks.
    UnmappedRawTotal,
}

internal data class LegacyPlaylistPage(
    val summary: MusicPlaylistSummary,
    val tracks: List<MusicTrack>,
    val total: Long?,
    val hasMore: Boolean?,
)

internal suspend fun inspectLegacyTransferCatalog(
    playlist: MusicPlaylistSummary,
    evidence: LegacyPlaylistEnd,
    guard: () -> Unit,
    read: suspend (page: Int, size: Int) -> LegacyPlaylistPage,
): TransferCatalogRead {
    val tracks = mutableListOf<MusicTrack>()
    val seenPages = HashSet<List<MusicResourceId>>()
    var trackCount = playlist.trackCount?.takeIf { it > 0 }?.toLong()
    var declared: Long? = null
    var requiredNext = false
    for (pageIndex in 1..MAX_PAGES) {
        guard()
        val page = read(pageIndex, PAGE_SIZE)
        guard()
        playlistProof(page.summary.id == playlist.id, PLAYLIST_READ_WRONG_IDENTITY)
        checkTracks(playlist, page.tracks)
        if (evidence != LegacyPlaylistEnd.UnmappedRawTotal) {
            page.summary.trackCount?.takeIf { it > 0 }?.toLong()?.let {
                playlistProof(trackCount == null || trackCount == it, PLAYLIST_READ_COUNT_CHANGED)
                trackCount = it
            }
        }
        page.total?.let {
            playlistProof(it >= 0L, PLAYLIST_READ_COUNT_CHANGED)
            if (evidence == LegacyPlaylistEnd.StableTrackTotal ||
                evidence == LegacyPlaylistEnd.ExplicitContinuation || evidence == LegacyPlaylistEnd.UnmappedRawTotal) {
                playlistProof(declared == null || declared == it, PLAYLIST_READ_COUNT_CHANGED)
                declared = it
            } else if ((evidence == LegacyPlaylistEnd.SummaryCount || evidence == LegacyPlaylistEnd.ExplicitWithSummaryCount)
                && trackCount != null) {
                // Do not trust generated detail totals as proof, or bypass a known mismatch.
                playlistProof(trackCount == it, PLAYLIST_READ_COUNT_CHANGED)
            }
        }
        val expected = when (evidence) {
            LegacyPlaylistEnd.StableTrackTotal, LegacyPlaylistEnd.ExplicitContinuation -> {
                playlistProof(trackCount == null || declared == null || trackCount == declared, PLAYLIST_READ_COUNT_CHANGED)
                declared ?: trackCount
            }
            LegacyPlaylistEnd.SummaryCount, LegacyPlaylistEnd.ExplicitWithSummaryCount, LegacyPlaylistEnd.OneSnapshot -> trackCount
            LegacyPlaylistEnd.UnmappedRawTotal -> null
        }
        if (page.tracks.isEmpty()) {
            playlistProof(!requiredNext && page.hasMore != true && (expected == null || expected == 0L || tracks.size.toLong() == expected),
                PLAYLIST_READ_NO_PROGRESS)
            val emptyProof = tracks.isEmpty() && (expected == 0L ||
                evidence == LegacyPlaylistEnd.ExplicitContinuation && page.hasMore == false)
            return TransferCatalogRead(tracks.toList(), complete = emptyProof)
        }
        playlistProof(seenPages.add(page.tracks.map { it.id }), PLAYLIST_READ_NO_PROGRESS)
        playlistProof(page.tracks.size <= MAX_TRACKS - tracks.size, PLAYLIST_READ_LIMIT)
        tracks.addAll(page.tracks)
        val n = tracks.size.toLong()
        if (evidence == LegacyPlaylistEnd.UnmappedRawTotal) {
            if (page.hasMore != true) return TransferCatalogRead(tracks.toList(), complete = false)
            requiredNext = true
            continue
        }
        if (evidence == LegacyPlaylistEnd.OneSnapshot) {
            // This platform's reader ignores the requested page. Re-reading cannot prove a continuation.
            // A listed count can be stale. It cannot override a positive indication
            // from this snapshot that further members were not included.
            return TransferCatalogRead(tracks.toList(), complete = expected == n && page.hasMore != true)
        }
        val fromCount = expected?.let {
            playlistProof(n <= it, PLAYLIST_READ_COUNT_CHANGED)
            n < it
        }
        if (page.hasMore != null && fromCount != null) {
            playlistProof(page.hasMore == fromCount, PLAYLIST_READ_COUNT_CHANGED)
        }
        val more = page.hasMore ?: fromCount
        if (more == false) {
            val complete = fromCount == false || evidence == LegacyPlaylistEnd.ExplicitContinuation
            return TransferCatalogRead(tracks.toList(), complete)
        }
        if (more == null && page.tracks.size < PAGE_SIZE) {
            return TransferCatalogRead(tracks.toList(), complete = false)
        }
        requiredNext = more == true
    }
    throw PlaylistReadProofException(PLAYLIST_READ_LIMIT)
}
