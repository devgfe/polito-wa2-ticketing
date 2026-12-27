package it.polito.wa2.inventoryorders.orders.handler

import it.polito.wa2.inventoryorders.common.service.EVENTS_QUEUE
import it.polito.wa2.inventoryorders.common.service.EnvelopeCodec
import it.polito.wa2.inventoryorders.observability.withCorrelation
import it.polito.wa2.inventoryorders.saga.PaymentSagaManager
import org.slf4j.LoggerFactory
import org.springframework.amqp.rabbit.annotation.RabbitListener
import org.springframework.retry.support.RetryTemplate
import org.springframework.stereotype.Component
import java.nio.charset.StandardCharsets

/**
 * The consumer of the events of Payments on the queue of the service (ADR-0008, ADR-0010).
 *
 * The envelope is parsed, and the effect is applied by the saga in one transaction with the first
 * sight of the inbox: a redelivery is recognised and confirmed without effect. A failure is
 * retried, in memory, after 1, 5 and 30 seconds (ADR-0008); after the last attempt the exception
 * leaves the listener, the container rejects the message without requeue, and it goes to the
 * dead-letter queue, with its identifiers.
 */
@Component
class PaymentEventsListener(
    private val codec: EnvelopeCodec,
    private val saga: PaymentSagaManager,
    private val retry: RetryTemplate,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @RabbitListener(queues = [EVENTS_QUEUE])
    fun onEvent(raw: ByteArray) {
        val envelope = codec.parse(String(raw, StandardCharsets.UTF_8))
        withCorrelation(envelope.correlationId, envelope.causationId) {
            try {
                retry.execute<Unit, Exception> {
                    saga.handleEvent(envelope)
                }
            } catch (e: Exception) {
                log.error(
                    "the event {} of order {} failed after the last attempt: it goes to the dead-letter queue: {}",
                    envelope.messageId,
                    envelope.key,
                    e.message,
                )
                throw e
            }
        }
    }
}
