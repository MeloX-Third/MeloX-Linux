package melox.ui.desktop

import java.text.Collator
import java.util.Locale
import kotlin.random.Random
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import melox.music.model.MusicTrack

internal enum class SonifyLocalTrackSort {
    Default, Name, Artist, Duration,
}

internal class SonifyLocalTrackQuery(
    val tracks: List<MusicTrack>,
    val text: String,
    val sort: SonifyLocalTrackSort,
    val descending: Boolean,
    val locale: Locale,
)

/** One presentation snapshot, also used for click-to-play and the Play/Shuffle buttons. */
internal fun sonifyVisibleLocalTracks(input: SonifyLocalTrackQuery): List<MusicTrack> {
    val eligible = input.tracks.asSequence()
        .filter { it.id == MusicResourceId(MusicSource.Local, it.id.value) }
        .distinctBy { it.id }
        .filter { track ->
            input.text.isBlank() || track.title.contains(input.text, ignoreCase = true) ||
                track.artists.joinToString(" / ") { it.name }.contains(input.text, ignoreCase = true) ||
                track.album?.name?.contains(input.text, ignoreCase = true) == true
        }.toList()

    val compareText by lazy {
        Collator.getInstance(input.locale).apply { strength = Collator.PRIMARY }
    }
    val ordered = when (input.sort) {
        SonifyLocalTrackSort.Default -> eligible
        SonifyLocalTrackSort.Name -> eligible.sortedWith { a, b -> compareText.compare(a.title, b.title) }
        SonifyLocalTrackSort.Artist -> eligible.sortedWith { a, b ->
            compareText.compare(a.artists.firstOrNull()?.name.orEmpty(), b.artists.firstOrNull()?.name.orEmpty())
        }
        SonifyLocalTrackSort.Duration -> eligible.sortedBy { (it.durationMs ?: 0L).coerceAtLeast(0L) }
    }
    return if (input.descending) ordered.asReversed() else ordered
}

internal data class SonifyLocalTrackPlayback(val tracks: List<MusicTrack>, val first: MusicResourceId)

internal fun sonifyLocalPlayback(
    visible: List<MusicTrack>,
    picked: MusicResourceId? = null,
    shuffle: Boolean = false,
    random: Random = Random.Default,
): SonifyLocalTrackPlayback? {
    val candidates = visible.filter { it.id == MusicResourceId(MusicSource.Local, it.id.value) }.distinctBy { it.id }
    if (candidates.isEmpty()) return null
    // Selection belongs to this rendered list; never fall back to a hidden item or another library.
    if (picked != null && candidates.none { it.id == picked }) return null
    val result = if (shuffle) candidates.shuffled(random) else candidates
    return SonifyLocalTrackPlayback(result, picked ?: result.first().id)
}
