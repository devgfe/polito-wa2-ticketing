package it.polito.wa2.payments.payments.handler

import it.polito.wa2.payments.common.service.EVENTS_QUEUE
import it.polito.wa2.payments.common.service.EnvelopeCodec
import it.polito.wa2.payments.common.service.Inbox
import it.polito.wa2.payments.observability.withCorrelation
import it.polito.wa2.payments.payments.service.PaymentService
import org.slf4j.LoggerFactory
import org.springframework.amqp.rabbit.annotation.RabbitListener
import org.springframework.retry.support.RetryTemplate
import org.springframework.stereotype.Component
import java.nio.charset.StandardCharsets

@Component
class OrderEventsListener(
    private val codec: EnvelopeCodec,
    private val inbox: Inbox,
    private val payments: PaymentService,
    private val retry: RetryTemplate,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @RabbitListener(queues = [EVENTS_QUEUE])
    fun onEvent(raw: ByteArray) {
        val envelope = codec.parse(String(raw, StandardCharsets.UTF_8))
        withCorrelation(envelope.correlationId, envelope.messageId) {
            try {
                retry.execute<Unit, Exception> {
                    when (envelope.type) {
                        "order.cancelled" -> payments.handleOrderCancelled(envelope.key.toLong(), envelope.messageId)
                        else -> log.warn("unknown event type {}: ignoring", envelope.type)
                    }
                    inbox.firstSight(envelope.messageId, envelope.type)
                }
            } catch (e: Exception) {
                log.error(
                    "event {} of order {} failed after last attempt: {}",
                    envelope.messageId,
                    envelope.key,
                    e.message,
                )
                throw e
            }
        }
    }
}
