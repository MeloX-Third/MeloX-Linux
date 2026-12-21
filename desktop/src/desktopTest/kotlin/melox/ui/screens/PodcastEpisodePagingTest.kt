package melox.ui.screens

import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.test.*
import kotlinx.coroutines.*
import melox.network.MeloXPodcast
import melox.network.MeloXPodcastPage
import melox.network.MeloXPodcastProgram

class PodcastEpisodePagingTest {
    @Test fun keepsOneLoadPerOffsetAndReachesBeyond100() = checkPager {
        val value = pager(50) { query ->
            delay(15)
            page((query.offset + 1..minOf(query.offset + query.limit, 121)).toList(), total = 121)
        }
        value.reset(false)
        until { !value.state.loading }
        assertEquals(50, value.state.programs.size)
        value.loadNext()
        value.loadNext()
        until { !value.state.loading }
        assertEquals(100, value.state.programs.size)
        value.loadNext()
        until { !value.state.loading }
        assertEquals(121L, value.state.programs.last().id)
        assertFalse(value.state.hasMore)
        value.loadNext()
        assertEquals(listOf(0, 50, 100), calls.map(Query::offset))
    }

    @Test fun orderSwitchInvalidatesLatePageEvenIfItsTransportIgnoresCancellation() = checkPager {
        lateinit var late: Continuation<MeloXPodcastPage<MeloXPodcastProgram>>
        val value = pager(30) { query ->
            when {
                query.ascending -> page(listOf(3, 2, 1), total = 3)
                query.offset == 0 -> page(listOf(1, 2, 3), total = 9)
                else -> suspendCoroutine { late = it }
            }
        }
        value.reset(false)
        until { !value.state.loading }
        value.loadNext()
        yield()
        value.reset(true)
        until { !value.state.loading }
        late.resume(page(listOf(4, 5, 6), total = 9))
        yield()
        assertEquals(listOf(3L, 2L, 1L), value.state.programs.map(MeloXPodcastProgram::id))
        assertEquals(listOf(Query(0,30,false), Query(3,30,false), Query(0,30,true)), calls)
        assertNull(value.state.error)
    }

    @Test fun failedLaterPageKeepsRowsAndRetriesTheSameRawOffset() = checkPager {
        var failures = 1
        val value = pager(30) { query ->
            if (query.offset == 0) page(listOf(1, 2), total = 5)
            else {
                if (failures-- > 0) error("Synthetic transient error")
                page(listOf(2, 3, 4), total = 5)
            }
        }
        value.reset(false)
        until { !value.state.loading }
        value.loadNext()
        until { value.state.error != null }
        assertEquals(listOf(1L,2L), value.state.programs.map(MeloXPodcastProgram::id))
        assertEquals(2, value.state.offset)
        value.loadNext()
        value.retry()
        until { !value.state.loading }
        assertEquals(listOf(0, 2, 2), calls.map(Query::offset))
        assertEquals(listOf(1L,2L,3L,4L), value.state.programs.map(MeloXPodcastProgram::id))
        assertEquals(5, value.state.offset) // duplicate counts in the service response, not in visible rows
        assertFalse(value.state.hasMore)
    }

    @Test fun emptyOrRepeatingEndPageAndRadioIdentityAreBounded() = checkPager {
        val value = pager(50) { query ->
            if (query.offset == 0) MeloXPodcastPage(
                listOf(program(1, radio=0), program(2, radio=444), program(3)),
                hasMore = true, totalCount = 20,
            ) else MeloXPodcastPage(emptyList(), hasMore = true, totalCount = 20)
        }
        value.reset(false)
        until { !value.state.loading }
        assertEquals(listOf(1L, 3L), value.state.programs.map(MeloXPodcastProgram::id))
        assertEquals(3, value.state.offset)
        value.loadNext()
        until { !value.state.loading }
        repeat(4) { value.loadNext() }
        assertEquals(listOf(0, 3), calls.map(Query::offset))
        assertFalse(value.state.hasMore)
    }

    @Test fun initialReadFailureCanRetryWithoutChangingOrder() = checkPager {
        var first = true
        val value = pager(30) { _ ->
            if (first) { first = false; error("Synthetic initial failure") }
            page(listOf(1), total = 1)
        }
        value.reset(true)
        until { value.state.error != null }
        assertEquals(emptyList(), value.state.programs)
        value.retry()
        until { !value.state.loading }
        assertEquals(listOf(Query(0,30,true),Query(0,30,true)), calls)
        assertEquals(listOf(1L), value.state.programs.map(MeloXPodcastProgram::id))
    }

    private fun checkPager(block: suspend Fixture.() -> Unit) = runBlocking {
        val owner = SupervisorJob(coroutineContext[Job])
        try { Fixture(CoroutineScope(coroutineContext + owner)).block() }
        finally { owner.cancelAndJoin() }
    }
    private data class Query(val offset: Int, val limit: Int, val ascending: Boolean)
    private class Fixture(private val scope: CoroutineScope) {
        val calls = mutableListOf<Query>()
        fun pager(size: Int, fetch: suspend (Query) -> MeloXPodcastPage<MeloXPodcastProgram>) =
            PodcastEpisodePager(scope, object : PodcastEpisodeReadSource {
                override suspend fun detail(podcastId: Long) = MeloXPodcast(podcastId, "Synthetic show")
                override suspend fun page(podcastId: Long, offset: Int, limit: Int, ascending: Boolean) =
                    Query(offset,limit,ascending).let { calls += it; fetch(it) }
            }, 77, size, true, "Read failed") {}
        fun program(id: Int, radio: Long = 77) = MeloXPodcastProgram(id.toLong(), "Episode $id", radioId = radio, radioName = "Fixture")
        fun page(ids: List<Int>, total: Int) = MeloXPodcastPage(ids.map { program(it) }, hasMore = true, totalCount = total)
        suspend fun until(predicate: () -> Boolean) = withTimeout(5_000) { while (!predicate()) delay(1) }
    }
}
