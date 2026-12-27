package it.polito.wa2.payments.common.store

import it.polito.wa2.payments.common.service.Inbox
import org.springframework.stereotype.Repository
import java.time.Clock
import java.time.Duration
import java.util.UUID

@Repository
class JdbcInbox(
    private val inbox: InboxJpaRepository,
    private val clock: Clock,
) : Inbox {
    override fun firstSight(
        messageId: UUID,
        type: String,
    ): Boolean = inbox.register(messageId, type, clock.instant()) == 1

    override fun purge(
        batchSize: Int,
        olderThan: Duration,
    ): Int = inbox.deleteOldest(clock.instant() - olderThan, batchSize)
}
