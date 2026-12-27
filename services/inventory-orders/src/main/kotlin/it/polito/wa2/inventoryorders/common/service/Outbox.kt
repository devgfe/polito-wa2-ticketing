package it.polito.wa2.inventoryorders.common.service

import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.time.Instant

/**
 * A message that leaves the service on the broker, in the service's own words (ADR-0008).
 *
 * @param type the type of the message: an event is named entity-fact-in-the-past
 * (order.paid), a command entity-verb (payment.capture);
 * @param key the id of the object the message is about, as a string;
 * @param occurredAt when the change happened in this service, from the clock of the use case;
 * @param payload the business data, with the conventions of the API: ids as strings,
 * instants in ISO 8601, money as {"amount", "currency"} (ADR-0005).
 */
data class OutgoingMessage(
    val type: String,
    val key: String,
    val occurredAt: Instant,
    val payload: Map<String, Any?>,
)

/**
 * Writes the messages that leave the service (ADR-0004, ADR-0008).
 *
 * A use case writes its message in the same transaction that changed the data, so a rolled-back
 * change never announces itself and a committed one is never lost. The business code sees only
 * this port, and writes the message in the service's own words: the envelope, with its identifiers,
 * is built and stored by the store that implements this port.
 */
interface Outbox {
    /** Writes [message] in the transaction that is in progress. */
    fun write(message: OutgoingMessage)

    /**
     * Publishes the messages that were written but not yet sent (ADR-0008).
     *
     * At most [batchSize] rows, claimed with SKIP LOCKED, so two replicas never publish the same row.
     * A row is marked as published only after the broker confirmed it: a crash in between
     * publishes the message again, and the inbox of the consumers absorbs the duplicate.
     * Returns the number of messages published.
     */
    @Transactional
    fun relay(batchSize: Int): Int

    /**
     * Deletes the published messages older than the retention, at most [batchSize] in one transaction
     * (ADR-0008). Returns the number of rows deleted.
     */
    @Transactional
    fun purge(
        batchSize: Int,
        olderThan: Duration,
    ): Int
}
