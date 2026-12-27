package it.polito.wa2.inventoryorders.common.store

import it.polito.wa2.inventoryorders.common.service.EVENTS_DLQ
import it.polito.wa2.inventoryorders.common.service.EVENTS_QUEUE
import it.polito.wa2.inventoryorders.common.service.EnvelopeCodec
import it.polito.wa2.inventoryorders.config.MessagingProperties
import org.slf4j.LoggerFactory
import org.springframework.amqp.core.Binding
import org.springframework.amqp.core.DirectExchange
import org.springframework.amqp.core.QueueBuilder
import org.springframework.amqp.core.ReturnedMessage
import org.springframework.amqp.core.TopicExchange
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory
import org.springframework.amqp.rabbit.core.RabbitTemplate
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.retry.RetryContext
import org.springframework.retry.backoff.BackOffContext
import org.springframework.retry.backoff.BackOffPolicy
import org.springframework.retry.support.RetryTemplate

/**
 * The topology of the broker declared by this service (ADR-0008): the exchanges, the queue that
 * the service consumes on, its dead-letter queue and the bindings; and the templates that
 * publish the outbox. Declaring something that already exists with the same settings changes
 * nothing, so the services can start in any order.
 *
 * The queues are quorum queues: a message confirmed by the broker survives a restart of
 * RabbitMQ (ADR-0008).
 */
@Configuration
class AmqpConfiguration(
    private val props: MessagingProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** The types of events the service consumes, bound to its queue. */
    private val consumedEvents =
        setOf("payment.authorized", "payment.captured", "payment.voided", "payment.failed")

    // ---- The topology, declared by every service that publishes or consumes ----

    @Bean
    fun eventsExchange() = TopicExchange(EVENTS_EXCHANGE, true, false)

    @Bean
    fun commandsExchange() = DirectExchange(COMMANDS_EXCHANGE, true, false)

    @Bean
    fun deadLetterExchange() = TopicExchange(DEAD_LETTER_EXCHANGE, true, false)

    /**
     * The queue on which the service consumes, with its dead-letter queue (ADR-0008). A message
     * that always fails is retried, and then rejected without requeue, so it reaches the dead
     * letter through the exchange ticketing.dlx, with its original envelope.
     */
    @Bean
    fun eventsQueue() =
        QueueBuilder
            .durable(EVENTS_QUEUE)
            .withArgument("x-queue-type", "quorum")
            .withArgument("x-dead-letter-exchange", DEAD_LETTER_EXCHANGE)
            .withArgument("x-dead-letter-routing-key", EVENTS_QUEUE)
            .build()

    @Bean
    fun eventsDeadLetterQueue() =
        QueueBuilder
            .durable(EVENTS_DLQ)
            .withArgument("x-queue-type", "quorum")
            .build()

    /** One binding per consumed type, and the dead-letter queue of the events. */
    @Bean
    fun eventsBindings(): Array<Binding> =
        (
            consumedEvents
                .map { Binding(EVENTS_QUEUE, Binding.DestinationType.QUEUE, EVENTS_EXCHANGE, it, emptyMap()) } +
                Binding(EVENTS_DLQ, Binding.DestinationType.QUEUE, DEAD_LETTER_EXCHANGE, EVENTS_QUEUE, emptyMap())
        ).toTypedArray()

    // ---- The templates that publish the outbox ----

    @Bean
    fun confirmRegistry() = ConfirmRegistry()

    @Bean
    fun eventsPublisher(
        connectionFactory: CachingConnectionFactory,
        registry: ConfirmRegistry,
    ) = newTemplate(connectionFactory).apply {
        setConfirmCallback { correlationData, _, _ -> correlationData?.id?.let(registry::confirmed) }
    }

    /**
     * Commands are published with mandatory: a command that no queue accepts comes back to the
     * publisher, which logs the error and keeps the row in the outbox (ADR-0008).
     */
    @Bean
    fun commandsPublisher(
        connectionFactory: CachingConnectionFactory,
        registry: ConfirmRegistry,
    ) = newTemplate(connectionFactory).apply {
        setMandatory(true)
        setConfirmCallback { correlationData, _, _ -> correlationData?.id?.let(registry::confirmed) }
        setReturnsCallback { returned: ReturnedMessage ->
            returned.message.messageProperties.messageId
                ?.let { registry.back(it) }
            log.error(
                "the command of type {} came back to the publisher, no queue accepts it ({}): the row stays in the outbox",
                returned.message.messageProperties.type,
                returned.replyText,
            )
        }
    }

    @Bean
    fun outboxPublisher(
        eventsPublisher: RabbitTemplate,
        commandsPublisher: RabbitTemplate,
        registry: ConfirmRegistry,
        codec: EnvelopeCodec,
    ) = OutboxPublisher(eventsPublisher, commandsPublisher, registry, codec, props.confirmTimeout)

    // ---- The consumers ----

    /**
     * The retry of a message that fails, in the consumer, after 1, 5 and 30 seconds (ADR-0008).
     * After the last attempt the exception leaves the listener: the container rejects the message
     * without requeue, so it reaches the dead-letter queue, and the ones behind it keep flowing.
     */
    @Bean
    fun messageRetryTemplate() =
        RetryTemplate
            .builder()
            .maxAttempts(4)
            .customBackoff(IntervalsBackoff())
            .build()

    @Bean
    fun simpleRabbitListenerContainerFactory(connectionFactory: CachingConnectionFactory) =
        SimpleRabbitListenerContainerFactory().apply {
            setConnectionFactory(connectionFactory)
            setDefaultRequeueRejected(false)
            setPrefetchCount(1)
        }

    private fun newTemplate(connectionFactory: CachingConnectionFactory): RabbitTemplate =
        RabbitTemplate().apply { setConnectionFactory(connectionFactory) }
}

/**
 * The intervals of the retries of a message that fails: 1s, 5s and 30s (ADR-0008).
 * The sleep runs in the consumer, with a prefetch of one, so it only delays the failing message.
 */
private class IntervalsBackoff : BackOffPolicy {
    private val intervals = longArrayOf(1_000L, 5_000L, 30_000L)

    override fun start(context: RetryContext): BackOffContext {
        val index = context.retryCount.coerceIn(0, intervals.lastIndex)
        return Delay(intervals[index])
    }

    override fun backOff(context: BackOffContext) {
        Thread.sleep((context as Delay).delay)
    }

    private class Delay(
        val delay: Long,
    ) : BackOffContext
}
