package it.polito.wa2.inventoryorders.saga

import it.polito.wa2.inventoryorders.common.service.Envelope
import it.polito.wa2.inventoryorders.common.service.Inbox
import it.polito.wa2.inventoryorders.common.service.Outbox
import it.polito.wa2.inventoryorders.common.store.JsonEnvelopeCodec
import it.polito.wa2.inventoryorders.common.store.OutboxPublisher
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.util.*

@Component
class PaymentSagaManager(
    private val outbox: Outbox,
    private val inbox: Inbox,
    private val outboxPublisher: OutboxPublisher,
    private val codec: JsonEnvelopeCodec,
    private val correlationIdGenerator: CorrelationIdGenerator
) {
    private val logger = LoggerFactory.getLogger(PaymentSagaManager::class.java)

    fun createOrder(orderId: UUID, amount: Double, description: String): UUID {
        val correlationId = correlationIdGenerator.generate()
        val causationId = correlationIdGenerator.generate()
        logger.info("Starting payment saga for order: {}. Correlation ID: {}", orderId, correlationId)

        // Step 1: Authorize payment
        val authorizePaymentCommand = Envelope(
            messageId = UUID.randomUUID(),
            type = "AuthorizePayment",
            version = 1,
            occurredAt = Instant.now(),
            correlationId = correlationId,
            causationId = causationId,
            key = orderId.toString(),
            payload = mapOf(
                "orderId" to orderId,
                "amount" to amount,
                "description" to description
            )
        )
        outboxPublisher.publish(listOf(OutboxEntity.fromEnvelope(authorizePaymentCommand)), setOf("AuthorizePayment"))
        return orderId
    }

    fun createOrder(orderId: UUID, amount: Double, description: String): UUID {
        logger.info("Starting payment saga for order: {}", orderId)

        // Step 1: Authorize payment
        val authorizePaymentCommand = Envelope(
            messageId = UUID.randomUUID(),
            type = "AuthorizePayment",
            version = 1,
            occurredAt = Instant.now(),
            correlationId = UUID.randomUUID(),
            causationId = UUID.randomUUID(),
            key = orderId.toString(),
            payload = mapOf(
                "orderId" to orderId,
                "amount" to amount,
                "description" to description
            )
        )
        outboxPublisher.publish(listOf(OutboxEntity.fromEnvelope(authorizePaymentCommand)), setOf("AuthorizePayment"))
        return orderId
    }

    fun handlePaymentEvent(event: Envelope) {
        when (event.type) {
            "PaymentAuthorized" -> {
                logger.info("Payment authorized for order: {}. Correlation ID: {}", event.payload["orderId"], event.correlationId)
                // Step 2: Reserve seats
                val reserveSeatsCommand = Envelope(
                    messageId = UUID.randomUUID(),
                    type = "ReserveSeats",
                    version = 1,
                    occurredAt = Instant.now(),
                    correlationId = event.correlationId,
                    causationId = correlationIdGenerator.generate(),
                    key = event.payload["orderId"].toString(),
                    payload = event.payload
                )
                outboxPublisher.publish(listOf(OutboxEntity.fromEnvelope(reserveSeatsCommand)), setOf("ReserveSeats"))
            }
            "SeatsReserved" -> {
                logger.info("Seats reserved for order: {}. Correlation ID: {}", event.payload["orderId"], event.correlationId)
                // Step 3: Confirm payment
                val confirmPaymentCommand = Envelope(
                    messageId = UUID.randomUUID(),
                    type = "ConfirmPayment",
                    version = 1,
                    occurredAt = Instant.now(),
                    correlationId = event.correlationId,
                    causationId = correlationIdGenerator.generate(),
                    key = event.payload["orderId"].toString(),
                    payload = event.payload
                )
                outboxPublisher.publish(listOf(OutboxEntity.fromEnvelope(confirmPaymentCommand)), setOf("ConfirmPayment"))
            }
            "PaymentConfirmed" -> {
                logger.info("Payment confirmed for order: {}. Correlation ID: {}", event.payload["orderId"], event.correlationId)
                // Step 4: Send confirmation email
                val sendConfirmationCommand = Envelope(
                    messageId = UUID.randomUUID(),
                    type = "SendConfirmation",
                    version = 1,
                    occurredAt = Instant.now(),
                    correlationId = event.correlationId,
                    causationId = correlationIdGenerator.generate(),
                    key = event.payload["orderId"].toString(),
                    payload = event.payload
                )
                outboxPublisher.publish(listOf(OutboxEntity.fromEnvelope(sendConfirmationCommand)), setOf("SendConfirmation"))
            }
            "PaymentFailed" -> {
                logger.error("Payment failed for order: {}. Correlation ID: {}", event.payload["orderId"], event.correlationId)
                // Step 5: Handle payment failure
                val handlePaymentFailureCommand = Envelope(
                    messageId = UUID.randomUUID(),
                    type = "HandlePaymentFailure",
                    version = 1,
                    occurredAt = Instant.now(),
                    correlationId = event.correlationId,
                    causationId = correlationIdGenerator.generate(),
                    key = event.payload["orderId"].toString(),
                    payload = event.payload
                )
                outboxPublisher.publish(listOf(OutboxEntity.fromEnvelope(handlePaymentFailureCommand)), setOf("HandlePaymentFailure"))
            }
            else -> logger.warn("Unknown payment event type: {}", event.type)
        }
    }
}