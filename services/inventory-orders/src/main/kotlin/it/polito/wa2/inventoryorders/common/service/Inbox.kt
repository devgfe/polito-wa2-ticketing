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
 * A crash between the two transactions would bring back the problem the outbox solves.
 */
interface Inbox {
    /**
     * Records [messageId] if it is not there yet, in the transaction that is in progress.
     * @return true if the message was first sighted and its effect may be applied.
     */
    @Transactional
    fun firstSight(messageId: UUID, type: String): Boolean

    /**
     * Processes all messages in the inbox.
     */
    fun process(action: (Envelope) -> Unit)

    /**
     * Deletes the applied messages older than the retention, at most [batchSize] in one transaction
     * (ADR-0008). Returns the number of rows deleted.
     */
    @Transactional
    fun purge(batchSize: Int, olderThan: Duration): Int
}
