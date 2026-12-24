package it.polito.wa2.inventoryorders.common.store

import it.polito.wa2.inventoryorders.common.domain.Uuid7
import it.polito.wa2.inventoryorders.common.service.Envelope
import it.polito.wa2.inventoryorders.common.service.Outbox
import it.polito.wa2.inventoryorders.common.service.OutgoingMessage
import it.polito.wa2.inventoryorders.observability.CAUSATION_ID_KEY
import it.polito.wa2.inventoryorders.observability.CORRELATION_ID_KEY
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.springframework.stereotype.Repository
import org.springframework.transaction.support.TransactionSynchronizationManager
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Duration
import java.util.UUID

/**
 * The store of the outbox, and its relay (ADR-0004, ADR-0008).
 *
 * [write] runs in the transaction that changed the data: a rolled-back change never leaves a message,
 * and a committed one stays in the table until the relay publishes it. The relay claims a batch of
 * unpublished rows, publishes them, and marks only the rows the broker confirmed; a row that is
 * confirmed and lost by a crash is published again, and the inbox of the consumers absorbs it.
 */
@Repository
class JdbcOutbox(
    private val outbox: OutboxJpaRepository,
    private val publisher: OutboxPublisher,
    private val commands: Set<String>,
    private val clock: Clock,
    private val mapper: JsonMapper,
) : Outbox {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun write(message: OutgoingMessage) {
        outbox.save(
            OutboxEntity(
                id = Uuid7.next(),
                type = message.type,
                version = 1,
                key = message.key,
                correlationId = currentCorrelationId(),
                causationId = currentCausationId(),
                payload = mapper.writeValueAsString(message.payload),
                occurredAt = message.occurredAt,
            ),
        )
    }

    override fun relay(batchSize: Int): Int {
        val rows = outbox.claim(batchSize)
        if (rows.isEmpty()) return 0
        val confirmed = publisher.publish(rows, commands)
        if (confirmed.isEmpty()) {
            // The broker did not confirm anything: every row stays unpublished, and the next run tries again
            return 0
        }
        return outbox.markPublished(confirmed.toList(), clock.instant())
    }

    override fun purge(batchSize: Int, olderThan: Duration): Int =
        outbox.deleteOldestPublished(clock.instant() - olderThan, batchSize)

    /**
     * The identifier of the user action that the current work belongs to (ADR-0009). It is in the MDC
     * of a request, of a message or of a job run.
     */
    private fun currentCorrelationId(): UUID {
        val id = MDC.get(CORRELATION_ID_KEY)
            ?: error("a message was written outside a request, a consumer or a job: there is no correlation id")
        return UUID.fromString(id)
    }

    /** The identifier of what caused the current work: a message, a job run, or the request itself. */
    private fun currentCausationId(): UUID =
        MDC.get(CAUSATION_ID_KEY)?.let(UUID::fromString) ?: currentCorrelationId()
}
