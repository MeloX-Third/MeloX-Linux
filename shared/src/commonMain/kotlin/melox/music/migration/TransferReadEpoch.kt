package melox.music.migration

/** UI-thread epoch: one source, one account revision and one read/preview may publish. */
class TransferReadEpoch<S : Any> {
    data class Ticket<S>(val source: S, val accountRevision: Long, internal val sequence: Long)

    private var epoch = 0L

    fun begin(source: S, accountRevision: Long): Ticket<S> = Ticket(source, accountRevision, ++epoch)

    fun invalidate() { ++epoch }

    fun isCurrent(ticket: Ticket<S>) = ticket.sequence == epoch

    fun canPublish(ticket: Ticket<S>, selected: S?, enabledSources: Set<S>, liveRevision: Long): Boolean =
        isCurrent(ticket) && ticket.source == selected && ticket.source in enabledSources && ticket.accountRevision == liveRevision
}
