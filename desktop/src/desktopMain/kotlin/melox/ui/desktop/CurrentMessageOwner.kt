package melox.ui.desktop

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** An uninitialised profile is not user 0. Resolve the account before choosing
 * the other participant, cache only while this screen's session is current. */
internal class CurrentMessageOwner(private val requireCurrent: () -> Unit, private val readOwner: suspend () -> Long) {
    private var cached: Long? = null
    private val mutex = Mutex()
    suspend fun <T> withOwner(read: suspend (Long) -> T): Pair<Long, T> {
        requireCurrent()
        val id = mutex.withLock {
            requireCurrent()
            cached ?: readOwner().also { value ->
                requireCurrent()
                check(value > 0) { "Account identity unavailable" }
                cached = value
            }
        }
        requireCurrent()
        val value = read(id)
        requireCurrent()
        return id to value
    }
}
