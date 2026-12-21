package melox.ui.screens

import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import kotlin.random.Random

internal data class SonifyPoolScope(val source: MusicSource, val accountEpoch: Long)

/**
 * Keeps only source-qualified IDs, never a provider payload, URL, history,
 * account credential or local file path. The current live catalogue supplies
 * every displayed MusicTrack. A new source, an account epoch change or an
 * unverified sign-in boundary erases all retained order and queue provenance.
 */
internal class SonifyRecommendationPool(private val limit: Int = 512) {
    private var scope: SonifyPoolScope? = null
    private var lastQueueStamp: Int? = null
    private var lastEligibleQueue = emptySet<MusicResourceId>()
    private var known = emptyList<MusicResourceId>()
    private var visible = emptyList<MusicResourceId>()

    @Synchronized
    fun update(
        nextScope: SonifyPoolScope?,
        allowed: Set<MusicResourceId>,
        seeds: List<MusicResourceId>,
        submittedQueue: List<MusicResourceId>,
        indexReady: Boolean = true,
    ): List<MusicResourceId> {
        // A changed eligibility set must not impersonate a new playback event.
        // Retain only a comparison token; on collision we simply skip promotion.
        val queueStamp = submittedQueue.take(64).hashCode()
        val queue = submittedQueue.asSequence().filter { it in allowed }.distinct().take(64).toList()
        if (nextScope != scope || nextScope == null) {
            scope = nextScope
            known = emptyList()
            visible = emptyList()
            // On entry, this could be another source/session's still-playing
            // queue. It must not affect the newly activated presentation.
            lastQueueStamp = queueStamp
            lastEligibleQueue = queue.toSet()
        }
        if (nextScope == null) return emptyList()
        if (!indexReady) return visible.filter { it in allowed }

        val retained = known.filter { it in allowed }
        val additions = if (queueStamp != lastQueueStamp) queue.filterNot { it in retained || it in lastEligibleQueue } else emptyList()
        lastQueueStamp = queueStamp
        lastEligibleQueue = queue.toSet()
        val permittedSeeds = seeds.asSequence().filter { it in allowed }.distinct().take(limit).toList()
        val kept = (additions + retained + permittedSeeds).distinct().take(limit)
        known = kept
        val random = Random(nextScope.source.name.hashCode() + nextScope.accountEpoch.hashCode())
        val fresh = additions.shuffled(random)
        visible = (fresh + visible.filter { it in kept } + kept.shuffled(random)).distinct().take(5)
        return visible
    }
}

internal val desktopSonifyPool = SonifyRecommendationPool()
