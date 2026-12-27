package it.polito.wa2.payments.common.store

import it.polito.wa2.payments.common.service.COMMANDS_DLQ
import it.polito.wa2.payments.common.service.COMMANDS_QUEUE
import it.polito.wa2.payments.common.service.EVENTS_DLQ
import it.polito.wa2.payments.common.service.EVENTS_QUEUE
import it.polito.wa2.payments.common.service.EnvelopeCodec
import it.polito.wa2.payments.config.MessagingProperties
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

@Configuration
class AmqpConfiguration(
    private val props: MessagingProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    private val consumedCommands = setOf("payment.capture", "payment.void")
    private val consumedEvents = setOf("order.cancelled")

    @Bean
    fun eventsExchange() = TopicExchange(EVENTS_EXCHANGE, true, false)

    @Bean
    fun commandsExchange() = DirectExchange(COMMANDS_EXCHANGE, true, false)

    @Bean
    fun deadLetterExchange() = TopicExchange(DEAD_LETTER_EXCHANGE, true, false)

    @Bean
    fun commandsQueue() =
        QueueBuilder
            .durable(COMMANDS_QUEUE)
            .withArgument("x-queue-type", "quorum")
            .withArgument("x-dead-letter-exchange", DEAD_LETTER_EXCHANGE)
            .withArgument("x-dead-letter-routing-key", COMMANDS_QUEUE)
            .build()

    @Bean
    fun commandsDeadLetterQueue() =
        QueueBuilder
            .durable(COMMANDS_DLQ)
            .withArgument("x-queue-type", "quorum")
            .build()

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

    @Bean
    fun topologyBindings(): Array<Binding> =
        (
            consumedCommands.map { Binding(COMMANDS_QUEUE, Binding.DestinationType.QUEUE, COMMANDS_EXCHANGE, it, emptyMap()) } +
                Binding(COMMANDS_DLQ, Binding.DestinationType.QUEUE, DEAD_LETTER_EXCHANGE, COMMANDS_QUEUE, emptyMap()) +
                consumedEvents.map { Binding(EVENTS_QUEUE, Binding.DestinationType.QUEUE, EVENTS_EXCHANGE, it, emptyMap()) } +
                Binding(EVENTS_DLQ, Binding.DestinationType.QUEUE, DEAD_LETTER_EXCHANGE, EVENTS_QUEUE, emptyMap())
        ).toTypedArray()

    @Bean
    fun confirmRegistry() = ConfirmRegistry()

    @Bean
    fun eventsPublisher(
        connectionFactory: CachingConnectionFactory,
        registry: ConfirmRegistry,
    ) = newTemplate(connectionFactory).apply {
        setConfirmCallback { correlationData, _, _ -> correlationData?.id?.let(registry::confirmed) }
    }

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
                "the command of type {} came back to the publisher ({}): the row stays in the outbox",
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
