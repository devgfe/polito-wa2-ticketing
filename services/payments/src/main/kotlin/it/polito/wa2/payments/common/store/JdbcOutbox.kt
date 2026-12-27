package it.polito.wa2.payments.common.store

import it.polito.wa2.payments.common.domain.Uuid7
import it.polito.wa2.payments.common.service.Outbox
import it.polito.wa2.payments.common.service.OutgoingMessage
import it.polito.wa2.payments.config.MessagingProperties
import it.polito.wa2.payments.observability.currentCausationId
import it.polito.wa2.payments.observability.currentCorrelationId
import org.springframework.stereotype.Repository
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Duration

@Repository
class JdbcOutbox(
    private val outbox: OutboxJpaRepository,
    private val publisher: OutboxPublisher,
    private val props: MessagingProperties,
    private val clock: Clock,
    private val mapper: JsonMapper,
) : Outbox {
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
        val confirmed = publisher.publish(rows, props.commandTypes)
        if (confirmed.isEmpty()) return 0
        return outbox.markPublished(confirmed.toList(), clock.instant())
    }

    override fun purge(
        batchSize: Int,
        olderThan: Duration,
    ): Int = outbox.deleteOldestPublished(clock.instant() - olderThan, batchSize)
}
