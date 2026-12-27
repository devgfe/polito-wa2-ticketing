package it.polito.wa2.inventoryorders.common.service

import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.util.UUID

/**
 * Recognises the messages that reach the service (ADR-0008).
 *
 * A message is delivered at least once, so a consumer must apply it once, however many times it
 * receives it. The consumer calls [firstSight] in the same transaction that applies the effect:
 * if the row was already there, the message was already applied, and nothing else happens.
 * A crash between the two would bring back the problem the outbox solves.
 *
 * The table keeps only the identifier of the message: the effect of a message is applied by the
 * consumer, in its own words, from the envelope it received.
 */
interface Inbox {
    /**
     * Records [messageId] if it is not there yet, in the transaction that is in progress.
     * @return true if the message was first sighted and its effect may be applied.
     */
    @Transactional
    fun firstSight(
        messageId: UUID,
        type: String,
    ): Boolean

    /**
     * Deletes the applied messages older than the retention, at most [batchSize] in one transaction
     * (ADR-0008). Returns the number of rows deleted.
     */
    @Transactional
    fun purge(
        batchSize: Int,
        olderThan: Duration,
    ): Int
}
