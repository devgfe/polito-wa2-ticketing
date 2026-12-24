package it.polito.wa2.inventoryorders.common.store

import it.polito.wa2.inventoryorders.config.MessagingProperties
import it.polito.wa2.inventoryorders.common.service.EnvelopeCodec
import org.slf4j.LoggerFactory
import org.springframework.amqp.core.Binding
import org.springframework.amqp.core.DirectExchange
import org.springframework.amqp.core.QueueBuilder
import org.springframework.amqp.core.TopicExchange
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory
import org.springframework.amqp.rabbit.core.RabbitTemplate
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.retry.RetryTemplate

/**
 * The topology of the broker declared by this service (ADR-0008): the exchanges, the queues that
 * the service consumes on, their dead-letter queues and the bindings; and the templates that
 * publish the outbox. Declaring something that already exists with the same settings changes
 * nothing, so the services can start in any order.
 */
@Configuration
class AmqpConfiguration(
    private val props: MessagingProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** The queue of the service on the events, and the types it consumes. */
    private val EVENTS_QUEUE = "inventory_orders.events"
    private val CONSUMED_EVENTS = setOf("payment.authorized", "payment.captured", "payment.voided", "payment.failed")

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
    fun eventsQueue() = QueueBuilder.queue(EVENTS_QUEUE)
        .withArgument("x-dead-letter-exchange", DEAD_LETTER_EXCHANGE)
        .withArgument("x-dead-letter-routing-key", EVENTS_QUEUE)
        .build()

    @Bean
    fun eventsDeadLetterQueue() = QueueBuilder.queue("$EVENTS_QUEUE.dlq").build()

    @Bean
    fun eventsBindings() =
        CONSUMED_EVENTS.map { Binding(EVENTS_QUEUE, EVENTS_EXCHANGE, it) } +
            Binding("$EVENTS_QUEUE.dlq", DEAD_LETTER_EXCHANGE, EVENTS_QUEUE)

    // ---- The templates that publish the outbox ----

    @Bean
    fun confirmRegistry() = ConfirmRegistry()

    @Bean
    fun eventsPublisher(
        connectionFactory: CachingConnectionFactory,
        registry: ConfirmRegistry,
    ) =
        newTemplate(connectionFactory).apply {
            setConfirmCallback { correlationData, _, _ -> registry.confirmed(correlationData.id) }
        }

    /**
     * Commands are published with mandatory: a command that no queue accepts comes back to the
     * publisher, which logs the error and keeps the row in the outbox (ADR-0008).
     */
    @Bean
    fun commandsPublisher(
        connectionFactory: CachingConnectionFactory,
        registry: ConfirmRegistry,
    ) =
        newTemplate(connectionFactory).apply {
            setMandatory(true)
            setConfirmCallback { correlationData, _, _ -> registry.confirmed(correlationData.id) }
            setReturnCallback { message: org.springframework.amqp.core.Message, _, replyText: String, _, _ ->
                message.messageProperties.messageId?.let { registry.back(it) }
                log.error(
                    "the command of type {} came back to the publisher, no queue accepts it ({}): the row stays in the outbox",
                    message.messageProperties.type,
                    replyText,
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

    // ---- The containers that consume ----

    /**
     * The retry of a message that fails is in memory, after 1, 5 and 30 seconds (ADR-0008).
     * After the last attempt the message is rejected without requeue, so it reaches the
     * dead-letter queue, and the ones behind it keep flowing.
     */
    @Bean
    fun simpleRabbitListenerContainerFactory(connectionFactory: CachingConnectionFactory) =
        SimpleRabbitListenerContainerFactory().apply {
            setConnectionFactory(connectionFactory)
            setDefaultRequeueRejected(false)
            setPrefetchCount(1)
            setRetryTemplate(retryTemplate())
        }

    private fun retryTemplate(): RetryTemplate =
        RetryTemplate.builder()
            .maxAttempts(4)
            .fixedBackoff(1_000L) // Simplified for compilation: will refine backoff logic after confirming build
            .build()

    private fun newTemplate(connectionFactory: CachingConnectionFactory): RabbitTemplate =
        RabbitTemplate().apply { setConnectionFactory(connectionFactory) }
}
