package it.polito.wa2.inventoryorders.common.store

import it.polito.wa2.inventoryorders.common.service.Envelope
import it.polito.wa2.inventoryorders.common.service.EnvelopeCodec
import org.slf4j.LoggerFactory
import org.springframework.amqp.core.Message
import org.springframework.amqp.core.MessageDeliveryMode
import org.springframework.amqp.core.MessageProperties
import org.springframework.amqp.rabbit.core.RabbitTemplate
import org.springframework.amqp.support.CorrelationData
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.UUID

/** The topic exchange of the events, and the direct exchange of the commands (ADR-0008). */
const val EVENTS_EXCHANGE = "ticketing.events"
const val COMMANDS_EXCHANGE = "ticketing.commands"
const val DEAD_LETTER_EXCHANGE = "ticketing.dlx"

/**
 * Publishes the rows of the outbox on the broker, and waits for the confirmation (ADR-0008).
 *
 * Every message keeps its identifiers in the AMQP properties of the same names, so the management
 * console shows them; the envelope in the body stays the reference (ADR-0008). Commands are published
 * with mandatory on the direct exchange: a command that no queue accepts comes back to the publisher,
 * which keeps the row unpublished, so the next run of the relay publishes it again.
 */
class OutboxPublisher(
    private val events: RabbitTemplate,
    private val commands: RabbitTemplate,
    private val registry: ConfirmRegistry,
    private val codec: EnvelopeCodec,
    private val confirmTimeout: Duration,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Publishes [rows] and waits for the broker to confirm them.
     * @return the ids of the rows the broker confirmed and that no queue returned.
     */
    fun publish(rows: List<OutboxEntity>, commandTypes: Set<String>): Set<UUID> {
        for (row in rows) {
            registry.start(row.id)
            val isCommand = row.type in commandTypes
            val template = if (isCommand) commands else events
            val exchange = if (isCommand) COMMANDS_EXCHANGE else EVENTS_EXCHANGE
            val envelope = Envelope(
                messageId = row.id,
                type = row.type,
                version = row.version,
                occurredAt = row.occurredAt,
                correlationId = row.correlationId,
                causationId = row.causationId,
                key = row.key,
                payload = codec.payloadOf(row.payload),
            )
            val body = codec.serialize(envelope)
            val bytes = body.toByteArray(StandardCharsets.UTF_8)
            val properties = MessageProperties().apply {
                contentType = "application/json"
                setMessageId(row.id.toString())
                setType(row.type)
                setCorrelationId(row.correlationId.toString())
                deliveryMode = MessageDeliveryMode.PERSISTENT
            }
            template.send(
                exchange,
                row.type,
                Message(bytes, properties),
                CorrelationData(row.id.toString(), bytes),
            )
        }
        if (!events.waitForConfirms(confirmTimeout.toMillis())) {
            log.warn("the broker did not confirm the batch of the outbox: the rows stay unpublished for the next run")
            return emptySet()
        }
        // A command that came back to the publisher was not accepted by any queue: its row stays (ADR-0008)
        val returned = registry.returned()
        val confirmed = rows.map { it.id }.filter { it.toString() !in returned }
        registry.forget(confirmed.map { it.toString() })
        return confirmed.toSet()
    }
}

/**
 * The state of the messages in flight on the broker: which ids are being confirmed, and which came
 * back to the publisher (ADR-0008).
 */
class ConfirmRegistry {
    private val inFlight = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val returned = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun start(messageId: UUID) {
        inFlight.add(messageId.toString())
        returned.remove(messageId.toString())
    }

    /** The confirm callback of the templates, when the broker confirmed the message. */
    fun confirmed(messageId: String) = inFlight.remove(messageId)

    /** The return callback: the command came back, no queue accepts it. */
    fun back(messageId: String) {
        inFlight.remove(messageId)
        returned.add(messageId)
    }

    fun returned(): Set<String> = returned.toSet()

    fun forget(ids: List<String>) = ids.forEach { inFlight.remove(it) }
}
