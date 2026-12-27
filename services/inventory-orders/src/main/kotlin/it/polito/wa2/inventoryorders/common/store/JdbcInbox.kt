package it.polito.wa2.inventoryorders.common.store

import it.polito.wa2.inventoryorders.common.service.Inbox
import org.springframework.stereotype.Repository
import java.time.Clock
import java.time.Duration
import java.util.UUID

/**
 * The store of the inbox (ADR-0008).
 *
 * [firstSight] runs in the transaction that applies the effect of the message, so a crash in
 * between rolls back both: the message is delivered again, and applies. The row stays after the
 * commit; a redelivery finds it, and the effect is not applied twice.
 */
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
