package it.polito.wa2.payments.common.store

import it.polito.wa2.payments.common.service.Envelope
import it.polito.wa2.payments.common.service.EnvelopeCodec
import org.slf4j.LoggerFactory
import org.springframework.amqp.core.Message
import org.springframework.amqp.core.MessageDeliveryMode
import org.springframework.amqp.core.MessageProperties
import org.springframework.amqp.rabbit.connection.CorrelationData
import org.springframework.amqp.rabbit.core.RabbitTemplate
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.UUID

const val EVENTS_EXCHANGE = "ticketing.events"
const val COMMANDS_EXCHANGE = "ticketing.commands"
const val DEAD_LETTER_EXCHANGE = "ticketing.dlx"

class OutboxPublisher(
    private val events: RabbitTemplate,
    private val commands: RabbitTemplate,
    private val registry: ConfirmRegistry,
    private val codec: EnvelopeCodec,
    private val confirmTimeout: Duration,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun publish(
        rows: List<OutboxEntity>,
        commandTypes: Set<String>,
    ): Set<UUID> {
        for (row in rows) {
            registry.start(row.id)
            val isCommand = row.type in commandTypes
            val template = if (isCommand) commands else events
            val exchange = if (isCommand) COMMANDS_EXCHANGE else EVENTS_EXCHANGE
            val envelope =
                Envelope(
                    messageId = row.id,
                    type = row.type,
                    version = row.version,
                    occurredAt = row.occurredAt,
                    correlationId = row.correlationId,
                    causationId = row.causationId,
                    key = row.key,
                    payload = codec.payloadOf(row.payload),
                )
            val bytes = codec.serialize(envelope).toByteArray(StandardCharsets.UTF_8)
            val properties =
                MessageProperties().apply {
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
                CorrelationData(row.id.toString()),
            )
        }
        val hasEvents = rows.any { it.type !in commandTypes }
        val hasCommands = rows.any { it.type in commandTypes }
        val eventsConfirmed = !hasEvents || events.waitForConfirms(confirmTimeout.toMillis())
        val commandsConfirmed = !hasCommands || commands.waitForConfirms(confirmTimeout.toMillis())
        if (!eventsConfirmed || !commandsConfirmed) {
            log.warn("the broker did not confirm the batch of the outbox: the rows stay unpublished for the next run")
            return emptySet()
        }
        val returned = registry.returned()
        val confirmed = rows.map { it.id }.filter { it.toString() !in returned }
        registry.forget(confirmed.map { it.toString() })
        return confirmed.toSet()
    }
}
