package melox.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import melox.network.MeloXCloudPage
import melox.network.MeloXCloudSong
import melox.ui.legal.pinnedString

/** A single mounted screen and signed-in session own this bounded in-memory list. */
internal class DesktopCloudLibrary(
    private val maxPages: Int = 100,
    private val read: suspend (limit: Int, offset: Int) -> MeloXCloudPage,
) {
    private var owner: Job? = null
    private var generation = 0

    data class State(
        val songs: List<MeloXCloudSong> = emptyList(),
        val quota: MeloXCloudPage? = null,
        val initial: Boolean = true,
        val initialFailed: Boolean = false,
        val appending: Boolean = false,
        val appendFailed: Boolean = false,
        val revision: Int = 0,
        val pagesLoaded: Int = 0,
        val nextOffset: Int = 0,
        val hasMore: Boolean = false,
        val incomplete: Boolean = false,
    ) {
        fun matches(query: String): List<MeloXCloudSong> {
            val keyword = query.trim()
            if (keyword.isEmpty()) return songs
            return songs.filter { item ->
                listOf(item.song.name, item.song.artists, item.song.album).any { it.contains(keyword, ignoreCase = true) }
            }
        }
    }

    var current by mutableStateOf(State())
        private set

    suspend fun refresh() {
        if (owner != null && current.initial) return
        val attempt = ++generation
        owner?.cancel()
        owner = currentCoroutineContext()[Job]
        current = current.copy(initial = true, initialFailed = false, appending = false, appendFailed = false)
        try {
            val page = read(PageSize, 0)
            currentCoroutineContext().ensureActive()
            if (generation == attempt) {
                current = accept(State(initial = false, revision = current.revision + 1), page)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (generation == attempt) current = current.copy(initialFailed = true)
        } finally {
            if (generation == attempt) {
                current = current.copy(initial = false)
                owner = null
            }
        }
    }

    suspend fun append(retry: Boolean = false) {
        val before = current
        if (!before.hasMore || before.initial || before.initialFailed || before.appending || (before.appendFailed && !retry)) return
        val attempt = generation
        owner = currentCoroutineContext()[Job]
        current = before.copy(appending = true, appendFailed = false)
        try {
            val page = read(PageSize, before.nextOffset)
            currentCoroutineContext().ensureActive()
            if (generation == attempt) current = accept(current, page)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (generation == attempt) current = current.copy(appendFailed = true)
        } finally {
            if (generation == attempt) {
                current = current.copy(appending = false)
                owner = null
            }
        }
    }

    private fun accept(before: State, page: MeloXCloudPage): State {
        // Raw entries returned by the provider include unparseable rows or repeated IDs.
        // Using only the displayed songs here would recreate earlier offsets and repeat pages.
        val consumed = page.consumedCount.coerceIn(0, PageSize)
        val pages = before.pagesLoaded + 1
        val hasMore = page.hasMore && consumed > 0 && pages < maxPages
        return before.copy(
            songs = (before.songs + page.values.filter { it.id > 0 && it.song.id > 0 }).distinctBy(MeloXCloudSong::id),
            quota = page.copy(values = emptyList()),
            pagesLoaded = pages,
            nextOffset = before.nextOffset + consumed,
            hasMore = hasMore,
            incomplete = page.hasMore && !hasMore,
        )
    }

    companion object { const val PageSize = 100 }
}

@Composable
internal fun SearchDesktopCloudPages(library: DesktopCloudLibrary, searching: Boolean) {
    val state = library.current
    LaunchedEffect(library, searching, state.revision, state.appendFailed) {
        if (!searching) return@LaunchedEffect
        while (true) {
            val ready = snapshotFlow { library.current }.first { !it.initial && !it.appending }
            if (!ready.hasMore || ready.initialFailed || ready.appendFailed) break
            // Only normal offset reads: keywords stay on this device.
            library.append()
        }
    }
}

@Composable
internal fun DesktopCloudPageFooter(library: DesktopCloudLibrary, searching: Boolean, retry: () -> Unit) {
    val state = library.current
    LaunchedEffect(library, searching, state.revision, state.nextOffset) {
        if (!searching) {
            // A mode change may replace the effect before the previous read finishes canceling.
            // Observe that release so the now-visible footer cannot stay idle at the same offset.
            val ready = snapshotFlow { library.current }.first { !it.initial && !it.appending }
            if (ready.revision == state.revision && ready.nextOffset == state.nextOffset) library.append()
        }
    }
    if (!state.hasMore && !state.incomplete && !state.appendFailed && !state.appending) return
    Row(Modifier.fillMaxWidth().padding(12.dp).testTag("cloud-page-footer"),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        when {
            state.appendFailed -> {
                Text(pinnedString("desktop_cloud_more_failed"), Modifier.weight(1f))
                OutlinedButton(retry, modifier = Modifier.testTag("cloud-page-retry")) {
                    Text(pinnedString("desktop_cloud_retry"))
                }
            }
            state.incomplete -> Text(pinnedString("desktop_cloud_incomplete"))
            else -> {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text(pinnedString(if (searching) "desktop_cloud_searching" else "desktop_cloud_loading_more"))
            }
        }
    }
}

internal fun desktopCloudEmptyLabel(state: DesktopCloudLibrary.State, searching: Boolean) = pinnedString(
    when {
        state.initialFailed -> "desktop_cloud_load_failed"
        state.incomplete || state.appendFailed -> "desktop_cloud_partial_empty"
        state.hasMore -> if (searching) "desktop_cloud_searching" else "desktop_cloud_loading_more"
        searching -> "desktop_cloud_no_matches"
        else -> "desktop_cloud_empty"
    }
)
