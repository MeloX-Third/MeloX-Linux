package melox.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import melox.network.MeloXPodcast
import melox.network.MeloXPodcastPage
import melox.network.MeloXPodcastProgram
import melox.network.NeteaseUniversalSearchClient

/** The detail page's existing read-only inputs. Subscription and playback use their own paths. */
internal interface PodcastEpisodeReadSource {
    suspend fun detail(podcastId: Long): MeloXPodcast?
    suspend fun page(podcastId: Long, offset: Int, limit: Int, ascending: Boolean): MeloXPodcastPage<MeloXPodcastProgram>
}

internal val LocalPodcastEpisodeReadSource = staticCompositionLocalOf<PodcastEpisodeReadSource?> { null }

internal data class PodcastEpisodePagingState(
    val programs: List<MeloXPodcastProgram> = emptyList(),
    val offset: Int = 0,
    val total: Int = 0,
    val hasMore: Boolean = false,
    val loading: Boolean = true,
    val error: String? = null,
)

/** One job per detail page, not per lazy sentinel. Callbacks and state belong to the UI scope. */
internal class PodcastEpisodePager(
    private val scope: CoroutineScope,
    private val source: PodcastEpisodeReadSource,
    private val podcastId: Long,
    private val pageSize: Int,
    private val missingDetailIsError: Boolean,
    private val defaultError: String,
    private val onDetail: (MeloXPodcast) -> Unit,
) {
    private var owner: Job? = null
    private var generation = 0L
    private var ascending = false
    var state by mutableStateOf(PodcastEpisodePagingState())
        private set

    fun reset(ascending: Boolean) {
        generation++
        owner?.cancel()
        this.ascending = ascending
        state = PodcastEpisodePagingState()
        fetch(first = true)
    }

    fun loadNext() {
        if (!state.loading && state.error == null && state.hasMore) fetch(first = false)
    }

    fun retry() {
        if (state.loading || state.error == null) return
        if (state.offset == 0) reset(ascending) else fetch(first = false)
    }

    private fun fetch(first: Boolean) {
        val requestGeneration = generation
        val requestAscending = ascending
        val before = state
        state = before.copy(loading = true, error = null)
        owner = scope.launch {
            try {
                if (first) {
                    val detail = source.detail(podcastId)
                    currentCoroutineContext().ensureActive()
                    if (requestGeneration != generation) return@launch
                    if (detail == null && missingDetailIsError) error(defaultError)
                    if (detail != null && detail.id == podcastId) onDetail(detail)
                }
                val page = source.page(podcastId, before.offset, pageSize, requestAscending)
                currentCoroutineContext().ensureActive()
                if (requestGeneration != generation) return@launch
                val nextOffset = before.offset + page.values.size
                state = before.copy(
                    programs = (before.programs + page.values.filter { it.radioId <= 0L || it.radioId == podcastId }).distinctBy { it.id },
                    offset = nextOffset,
                    total = page.totalCount,
                    hasMore = page.hasMore && nextOffset > before.offset && (page.totalCount <= 0 || nextOffset < page.totalCount),
                    loading = false,
                    error = null,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (requestGeneration == generation) {
                    state = before.copy(loading = false, error = failure.message ?: defaultError)
                }
            }
        }
    }
}

@Composable
internal fun rememberPodcastEpisodePager(
    client: NeteaseUniversalSearchClient,
    podcastId: Long,
    pageSize: Int,
    missingDetailIsError: Boolean,
    defaultError: String,
    onDetail: (MeloXPodcast) -> Unit,
): PodcastEpisodePager {
    val scope = rememberCoroutineScope()
    val readSource = LocalPodcastEpisodeReadSource.current ?: remember(client) {
        object : PodcastEpisodeReadSource {
            override suspend fun detail(podcastId: Long) = client.podcastDetail(podcastId)
            override suspend fun page(podcastId: Long, offset: Int, limit: Int, ascending: Boolean) =
                client.podcastPrograms(podcastId, offset, limit, ascending)
        }
    }
    return remember(scope, readSource, podcastId, pageSize, missingDetailIsError, defaultError) {
        PodcastEpisodePager(scope, readSource, podcastId, pageSize, missingDetailIsError, defaultError, onDetail)
    }
}
