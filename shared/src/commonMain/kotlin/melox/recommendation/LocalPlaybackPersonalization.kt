package melox.recommendation

import java.security.MessageDigest
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import melox.music.model.MusicTrack
import melox.music.model.ProviderTrackMetadata

/** This permit refers to one opt-in generation, never to a provider account. */
internal data class LocalPlaybackConsent(val generation: Long)
internal enum class LocalPlaybackSignalKind { Started, Completed, Skipped }
internal data class LocalPlaybackSignal(
    val consent: LocalPlaybackConsent,
    val key: String,
    val kind: LocalPlaybackSignalKind,
)
internal data class LocalPlaybackTally(val started: Int = 0, val completed: Int = 0, val skipped: Int = 0) {
    fun adding(kind: LocalPlaybackSignalKind) = when (kind) {
        LocalPlaybackSignalKind.Started -> copy(started = (started + 1).coerceAtMost(1_000))
        LocalPlaybackSignalKind.Completed -> copy(completed = (completed + 1).coerceAtMost(1_000))
        LocalPlaybackSignalKind.Skipped -> copy(skipped = (skipped + 1).coerceAtMost(1_000))
    }
    val weight: Double get() = started * 0.25 + completed * 3.0 - skipped * 2.0
}

/** Digest only existing validated Local resource IDs. Never read file/network locators or copy song metadata into the log. */
internal fun localPlaybackKey(track: MusicTrack): String? {
    val id = track.id
    if (id != MusicResourceId(MusicSource.Local, id.value) || track.providerMetadata !is ProviderTrackMetadata.Local) return null
    val bytes = MessageDigest.getInstance("SHA-256").digest(("melox-local-playback-v1\u0000" + id.value).encodeToByteArray())
    val hex = "0123456789abcdef"
    return buildString(64) {
        bytes.forEach { byte ->
            val value = byte.toInt() and 0xff
            append(hex[value ushr 4])
            append(hex[value and 15])
        }
    }
}

internal class LocalPlaybackSignalWindow(private val record: (LocalPlaybackSignal) -> Unit) {
    private var owner: Triple<LocalPlaybackConsent, String, MusicResourceId>? = null
    private var key: String? = null
    private var lastPosition: Long? = null
    private var heardAdvanceMs = 0L
    private var started = false
    private var completed = false
    private var skipped = false

    @Synchronized
    fun sample(consent: LocalPlaybackConsent?, occurrence: String?, track: MusicTrack?, position: Long, duration: Long, playing: Boolean) {
        val selected = match(consent, occurrence, track) ?: return
        val updatedPosition = position.coerceAtLeast(0L)
        val previousPosition = lastPosition
        lastPosition = updatedPosition
        val advance = if (previousPosition != null) updatedPosition - previousPosition else 0L
        if (!playing || advance <= 0) return
        // The calling playback monitor runs once per second. A seek far ahead isn't listening time.
        if (advance <= 3_000) heardAdvanceMs += advance
        if (!started && heardAdvanceMs > 0) { started = true; record(selected.signal(LocalPlaybackSignalKind.Started)) }
        if (started && !completed && duration > 0L && heardAdvanceMs >= duration * 0.85) {
            completed = true
            record(selected.signal(LocalPlaybackSignalKind.Completed))
        }
    }

    @Synchronized
    fun skip(consent: LocalPlaybackConsent?, occurrence: String?, track: MusicTrack?) {
        val selected = match(consent, occurrence, track) ?: return
        if (started && !completed && !skipped && heardAdvanceMs < 30_000) {
            skipped = true
            record(selected.signal(LocalPlaybackSignalKind.Skipped))
        }
    }

    private fun match(consent: LocalPlaybackConsent?, occurrence: String?, track: MusicTrack?): Pair<LocalPlaybackConsent, String>? {
        val currentOwner = if (consent != null && occurrence != null && track != null) Triple(consent, occurrence, track.id) else null
        if (currentOwner != owner) {
            owner = currentOwner
            key = null
            lastPosition = null
            heardAdvanceMs = 0L
            started = false
            completed = false
            skipped = false
        }
        if (consent == null || track == null || currentOwner == null) return null
        return (key ?: localPlaybackKey(track)?.also { key = it })?.let { consent to it }
    }

    private fun Pair<LocalPlaybackConsent, String>.signal(kind: LocalPlaybackSignalKind) = LocalPlaybackSignal(first, second, kind)
}

/** Rank only still-indexed local tracks. No identity from a provider or old index enters the result. */
internal fun localPlaybackRanking(catalogue: List<MusicTrack>, tallies: Map<String, LocalPlaybackTally>): List<MusicTrack> {
    if (tallies.isEmpty()) return emptyList()
    val eligible = catalogue.distinctBy { it.id }.mapNotNull { track -> localPlaybackKey(track)?.let { it to track } }
    val artistWeights = eligible.fold(mutableMapOf<String, Double>()) { scores, (key, track) ->
        val artist = track.artistText.trim().lowercase()
        if (artist.isNotEmpty()) tallies[key]?.weight?.let { scores[artist] = (scores[artist] ?: 0.0) + it }
        scores
    }
    return eligible.mapNotNull { (key, track) ->
        val affinity = (artistWeights[track.artistText.trim().lowercase()] ?: 0.0) +
            (tallies[key]?.weight ?: 0.0).coerceAtMost(0.0)
        (track to affinity).takeIf { affinity > 0.0 }
    }.sortedWith(compareByDescending<Pair<MusicTrack, Double>> { it.second }.thenBy { it.first.title })
        .map { it.first }.take(5)
}
