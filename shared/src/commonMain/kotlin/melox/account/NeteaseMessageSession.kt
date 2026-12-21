package melox.account

import kotlinx.coroutines.CancellationException

/** Short-lived binding for a single messages screen. Never persist or log this object.
 * Only the original, still-current session can supply credentials for its existing actions. */
class NeteaseMessageSession private constructor(
    private val generation: Long,
    private val credential: String,
    private val currentGeneration: () -> Long,
    private val currentCredential: () -> String,
) {
    fun current(): Boolean = currentGeneration() == generation &&
        currentCredential() == credential && currentGeneration() == generation
    fun credentialForRequest(): String {
        if (!current() || credential.isBlank()) throw CancellationException("Message session changed")
        return credential
    }
    fun requireCurrent() {
        if (!current()) throw CancellationException("Message session changed")
    }
    companion object {
        fun capture(generation: Long): NeteaseMessageSession = bound(
            generation, NeteaseSessionStore::readCookie, { NeteaseSessionStore.revision.value })
        internal fun bound(generation: Long, credential: () -> String, current: () -> Long) =
            NeteaseMessageSession(generation, credential(), current, credential)
    }
}
